package com.kltyton.lumenfx.client.surface;

import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceState;
import com.kltyton.lumenfx.api.client.surface.WorldSurfaceOverlay;
import com.kltyton.lumenfx.api.client.surface.WorldSurfaceOverlay.WorldRenderContext;
import com.kltyton.lumenfx.client.VfxEngine.FrameInput;
import com.kltyton.lumenfx.client.render.gpu.LumenFramePipeline;
import com.kltyton.lumenfx.client.render.gpu.LumenGpuTexturePool;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.client.surface.policy.EntitySurfacePolicy;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.host.LumenMcCompat;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/** Schedules registered {@link WorldSurfaceOverlay} extensions across ticks, world clears, and Iris composite boundaries. */
public final class WorldSurfaceOverlayRuntime {
    private static final CopyOnWriteArrayList<WorldSurfaceOverlay> OVERLAYS = new CopyOnWriteArrayList<>();
    private static final float[] DEFAULT_CONTACT_PATHS = new float[64];
    static { DEFAULT_CONTACT_PATHS[3] = -1.0f; }

    private static final Matrix4f PROJECTION = new Matrix4f();
    private static final Matrix4f PENDING_VIEW = new Matrix4f();
    private static final LumenGpuTexturePool.StagingTexture SCENE_COLOR =
            new LumenGpuTexturePool.StagingTexture("LumenFX surface overlay refraction");

    private static volatile @Nullable Path configDirectory;
    private static @Nullable ClientLevel activeLevel;
    private static @Nullable FrameInput pendingFrame;
    private static @Nullable Runnable pendingWorldEffects;
    private static boolean awaitingComposite;

    public static synchronized void register(WorldSurfaceOverlay overlay) {
        Objects.requireNonNull(overlay, "overlay");
        if (OVERLAYS.contains(overlay)) return;
        if (configDirectory != null) overlay.onConfigReload(configDirectory);
        OVERLAYS.add(overlay);
        refreshFallback();
    }

    public static synchronized void unregister(WorldSurfaceOverlay overlay) {
        if (OVERLAYS.remove(overlay)) refreshFallback();
    }

    public static boolean hasOverlays() { return !OVERLAYS.isEmpty(); }

    public static synchronized void reload(Path directory) {
        configDirectory = directory;
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            overlay.onConfigReload(directory);
        }
        refreshFallback();
    }

    public static synchronized void refreshFallback() {
        EntitySurfacePolicy.instance().setEnvironmentFallback(
                OVERLAYS.stream().anyMatch(WorldSurfaceOverlay::includeUnprofiledEntities));
    }

    public static void tick(Minecraft client, boolean entitySurfacesEnabled) {
        ClientLevel level = client == null ? null : client.level;
        if (activeLevel != null && (level != activeLevel || OVERLAYS.isEmpty())) {
            clearWorld();
        }
        if (level == null || OVERLAYS.isEmpty() || client.isPaused()) return;
        if (configDirectory == null) reload(client.gameDirectory.toPath().resolve("config"));
        activeLevel = level;
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            overlay.onClientTick(client, entitySurfacesEnabled);
        }
    }

    public static @Nullable EntitySurfaceState sampleBaseEntityState(Entity entity, float partialTick,
                                                                     double distanceToCameraSq) {
        if (OVERLAYS.isEmpty()) return null;
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            EntitySurfaceState base = overlay.sampleBaseEntityState(entity, partialTick, distanceToCameraSq);
            if (base != null) return base;
        }
        return null;
    }

    public static EntitySurfaceState finalizeEntityState(Entity entity, float partialTick,
                                                         EntitySurfaceState state, boolean authoredExposure) {
        if (OVERLAYS.isEmpty()) return state;
        EntitySurfaceState current = state;
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            EntitySurfaceState updated = overlay.finalizeEntityState(entity, partialTick, current, authoredExposure);
            if (updated != null) current = updated;
        }
        return current;
    }

    public static void observeEntitySurface(ClientLevel level, Entity entity,
                                            EntitySurfaceProfile profile, EntitySurfaceState state) {
        if (OVERLAYS.isEmpty()) return;
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            overlay.onEntitySurfaceObserved(level, entity, profile, state);
        }
    }

    public static float[] entityContactPaths(int entityId) {
        if (OVERLAYS.isEmpty()) return DEFAULT_CONTACT_PATHS;
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            float[] paths = overlay.entityContactPaths(entityId);
            if (paths != null && paths.length >= 64) {
                return paths;
            }
        }
        return DEFAULT_CONTACT_PATHS;
    }

    public static void clearEntityObservations() {
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            overlay.onEntitySurfacesCleared();
        }
    }

    public static void clearWorld() {
        activeLevel = null;
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            overlay.onWorldClear();
        }
    }

    public static void closeAndClear() {
        cancelShaderpackWorld();
        SCENE_COLOR.close();
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            overlay.onRendererClose();
        }
        clearWorld();
    }

    public static void beginShaderpackWorld() {
        pendingFrame = null;
        pendingWorldEffects = null;
        awaitingComposite = true;
    }

    public static boolean awaitingShaderpackComposite() {
        return awaitingComposite;
    }

    /** Render-thread only. Keep the last main view within this world pass, never a GPU frame. */
    public static void deferWorldEffects(Runnable effects) {
        if (!awaitingComposite) throw new IllegalStateException("No shaderpack world pass");
        pendingWorldEffects = Objects.requireNonNull(effects);
    }

    public static void finishShaderpackWorld() {
        FrameInput frame;
        try {
            Runnable effects = pendingWorldEffects;
            pendingWorldEffects = null;
            // Keep draw() in overlay-capture mode until the underlying world effects are complete.
            if (effects != null) effects.run();
            frame = pendingFrame;
        } finally {
            cancelShaderpackWorld();
        }
        if (frame != null && frame.level() == Minecraft.getInstance().level) {
            dispatchRender(frame, PENDING_VIEW, LumenGpu.mainRenderTarget(), false);
        }
    }

    public static void cancelShaderpackWorld() {
        pendingFrame = null;
        pendingWorldEffects = null;
        awaitingComposite = false;
    }

    public static void draw(FrameInput frame, Matrix4fc modelView, LumenRenderTarget target) {
        if (OVERLAYS.isEmpty()) return;
        if (awaitingComposite) {
            WorldHdrCapture.INSTANCE.copyUnjitteredProjection(PROJECTION);
            PENDING_VIEW.set(modelView);
            pendingFrame = frame;
            return;
        }
        dispatchRender(frame, modelView, target, true);
    }

    private static void dispatchRender(FrameInput frame, Matrix4fc modelView,
                                       LumenRenderTarget target, boolean captureActive) {
        if (OVERLAYS.isEmpty()) return;
        var color = target.getColorTextureView();
        var depth = target.getDepthTextureView();
        if (color == null || depth == null) return;
        var hdr = WorldHdrCapture.INSTANCE;
        if (captureActive) {
            hdr.ensureLinearDepth();
            hdr.copyProjection(PROJECTION);
        }
        if (PROJECTION.m00() == 0.0f || PROJECTION.m11() == 0.0f) return;
        float partial = LumenMcCompat.partialTick(Minecraft.getInstance());
        boolean hdrComposing = captureActive && hdr.composing();
        WorldRenderContext context = new RenderContext(
                frame.level(), frame.camera(), modelView, PROJECTION, target, partial, hdrComposing);
        for (WorldSurfaceOverlay overlay : OVERLAYS) {
            overlay.onRenderWorld(context);
        }
    }

    private record RenderContext(
            ClientLevel level,
            Vec3 cameraPosition,
            Matrix4fc modelView,
            Matrix4fc projection,
            LumenRenderTarget target,
            float partialTick,
            boolean hdrComposing
    ) implements WorldRenderContext {
        @Override
        public @Nullable LumenGpuTextureView copySceneColor(LumenCommandEncoder encoder) {
            var color = target.getColorTextureView();
            return color == null ? null : SCENE_COLOR.stageFull(encoder, color);
        }

        @Override
        public void releaseAtFrameEnd(@Nullable AutoCloseable resource) {
            LumenFramePipeline.deferRelease(resource);
        }
    }
}
