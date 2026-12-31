package com.kltyton.lumenfx.client;

import com.kltyton.lumenfx.api.client.attachment.EntityLocatorAttachments;
import com.kltyton.lumenfx.client.audio.MinecraftNiagaraAudio;
import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.kltyton.lumenfx.client.event.WorldFxClientEvents;
import com.kltyton.lumenfx.client.keyframe.KeyframeEffectManager;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import com.kltyton.lumenfx.client.resource.EffectLoadFailureNotifier;
import com.kltyton.lumenfx.client.resource.EffectResources;
import com.kltyton.lumenfx.gpu.LumenGpuBootstrap;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenStd140Builder;
import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.host.LumenCameraState;
import com.kltyton.lumenfx.client.render.gpu.LumenGpuTexturePool;
import com.kltyton.lumenfx.host.LumenMcCompat;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileLoader;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import com.kltyton.lumenfx.client.simulation.clock.VfxGameClock;

/**
 * Unified OpenGL direct client host runtime for MC 1.20.1, 1.21.1, and 26.1.2.
 * Drives the shared {@link VfxEngine} and {@link WorldHdrCapture} via {@link DirectGlLumenGpuBackend}.
 */
public final class DirectGlHostRuntime {
    private static volatile boolean initialized;
    private static long directBudgetFrameSequence = 1L;
    private static final EntitySurfaceProfileLoader SURFACE_PROFILES =
            new EntitySurfaceProfileLoader(EntitySurfaceCoordinator::onResourceReload);

    public static void ensureInitialized() {
        LumenGpuBootstrap.ensureInstalled();
        if (initialized) return;
        initialized = true;
        IrisBridge.initialize();
        WorldFxClientEvents.ensureInitialized();
    }

    public static PreparableReloadListener createEffectReloadListener() {
        return new EffectResources();
    }

    public static void onClientResourcesReloaded(ResourceManager manager) {
        ensureInitialized();
        WorldSurfaceOverlayRuntime.cancelShaderpackWorld();
        SURFACE_PROFILES.onResourceManagerReload(manager);
        DirectGlLumenGpuBackend backend = LumenGpuBootstrap.directBackend();
        if (backend != null) {
            backend.directDevice().invalidateFramebuffers();
        }
    }

    public static void onClientTickPost() {
        ensureInitialized();
        EffectLoadFailureNotifier.flushPending();
        Minecraft client = Minecraft.getInstance();
        EntitySurfaceCoordinator.onClientTick(client);
        ClientLevel level = client.level;
        EntityLocatorAttachments.tickAll(level);
        KeyframeEffectManager.onClientTick(level);
        if (level == null) {
            VfxEngine.INSTANCE.disconnected();
        } else {
            VfxEngine.INSTANCE.finishClientTick(level);
            MinecraftNiagaraAudio.INSTANCE.tickCues();
        }
    }

    public static void onChunkChanged(@Nullable ClientLevel level, ChunkPos pos) {
        if (level == null) return;
        VfxEngine.INSTANCE.distanceFieldChunkChanged(level, pos);
        WorldFxClientEvents.onChunkChanged(level, pos);
    }

    public static void onClientTagsUpdated() {
        WorldFxClientEvents.onClientTagsUpdated();
    }

    public static void onLevelUnload(@Nullable ClientLevel level) {
        WorldSurfaceOverlayRuntime.cancelShaderpackWorld();
        if (level != null) {
            WorldFxClientEvents.onLevelUnload(level);
            EntitySurfaceCoordinator.onLevelUnload();
        }
        VfxEngine.INSTANCE.disconnected();
    }

    public static void renderWorld(Matrix4fc projection, Matrix4fc modelView,
                                   double camX, double camY, double camZ,
                                   float xRot, float yRot, float partialTick,
                                   @Nullable Object targetRenderTarget) {
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc != null ? mc.level : null;
        if (level == null) {
            return;
        }
        ensureInitialized();
        if (IrisBridge.isRenderingShadowPass()) return;
        // Iris/Oculus still owns the final colour write on early world events. Later events
        // (notably NeoForge 26.1.2 AfterLevel) already have the correct main target.
        if (WorldSurfaceOverlayRuntime.awaitingShaderpackComposite()) {
            if (!IrisBridge.isShaderPackInUse()) {
                WorldSurfaceOverlayRuntime.cancelShaderpackWorld();
            } else if (targetRenderTarget == null || targetRenderTarget == mc.getMainRenderTarget()) {
                DirectGlShaderpackFrame snapshot = DirectGlShaderpackFrame.capture(mc, projection, modelView);
                WorldSurfaceOverlayRuntime.deferWorldEffects(() -> {
                    if (snapshot.isCurrent(mc)) {
                        renderWorldNow(mc, level, snapshot.projection(), snapshot.modelView(),
                                camX, camY, camZ, xRot, yRot, partialTick, targetRenderTarget);
                    }
                });
                return;
            }
        }
        renderWorldNow(mc, level, projection, modelView, camX, camY, camZ, xRot, yRot, partialTick, targetRenderTarget);
    }

    private static void renderWorldNow(Minecraft mc, ClientLevel level, Matrix4fc projection, Matrix4fc modelView,
                                       double camX, double camY, double camZ, float xRot, float yRot,
                                       float partialTick, @Nullable Object targetRenderTarget) {
        DirectGlLumenGpuBackend backend = LumenGpuBootstrap.directBackend();
        if (backend == null) {
            return;
        }

        backend.beginFrame();
        VfxEngine.INSTANCE.beginRenderBudgetFrame(directBudgetFrameSequence++);
        WorldFxClientEvents.onFrameStart();
        VfxEngine.INSTANCE.ensureRenderResources();

        LumenRenderTarget target = targetRenderTarget != null
                ? backend.wrapMcRenderTarget(targetRenderTarget)
                : backend.mainRenderTarget();
        int width = Math.max(1, target.width());
        int height = Math.max(1, target.height());

        int align = backend.directDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice projSlice;
        LumenGpuBufferSlice fogSlice;
        LumenGpuBufferSlice globalsSlice;
        float effectivePartial = VfxGameClock.effectivePartialTick(level, partialTick);
        double timeSec = VfxGameClock.sampleGameTimeSeconds(
                level, level.getGameTime(), effectivePartial);
        KeyframeEffectManager.sampleSocketsForRender(level, effectivePartial);
        int camBlockX = (int) Math.floor(camX);
        int camBlockY = (int) Math.floor(camY);
        int camBlockZ = (int) Math.floor(camZ);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var projBuf = LumenStd140Builder.onStack(stack, 64)
                    .putMat4f(projection)
                    .get();
            projSlice = backend.directDevice().transientMemory().uploadGpu(projBuf, align, LumenGpuBuffer.USAGE_UNIFORM);

            // Neutral non-obscuring Fog UBO matching minecraft:shaders/include/fog.glsl
            var fogBuf = LumenStd140Builder.onStack(stack, 48)
                    .putVec4(0f, 0f, 0f, 0f)
                    .putFloat(1e9f)
                    .putFloat(2e9f)
                    .putFloat(1e9f)
                    .putFloat(2e9f)
                    .putFloat(2e9f)
                    .putFloat(2e9f)
                    .get();
            fogSlice = backend.directDevice().transientMemory().uploadGpu(fogBuf, align, LumenGpuBuffer.USAGE_UNIFORM);

            // Globals UBO matching minecraft:shaders/include/globals.glsl
            var globalsBuf = LumenStd140Builder.onStack(stack, 64)
                    .putIVec3(camBlockX, camBlockY, camBlockZ)
                    .putVec3((float) (camX - camBlockX), (float) (camY - camBlockY), (float) (camZ - camBlockZ))
                    .putVec2(width, height)
                    .putFloat(1.0f)
                    .putFloat((float) (timeSec / 1200.0))
                    .putInt(0)
                    .putInt(0)
                    .get();
            globalsSlice = backend.directDevice().transientMemory().uploadGpu(globalsBuf, align, LumenGpuBuffer.USAGE_UNIFORM);
        }

        Matrix4f effectiveModelView = new Matrix4f(modelView);
        if (isNearlyIdentity(effectiveModelView) && (Math.abs(xRot) > 1e-3f || Math.abs(yRot) > 1e-3f)) {
            effectiveModelView.identity()
                    .rotateX((float) Math.toRadians(xRot))
                    .rotateY((float) Math.toRadians(yRot + 180.0f));
        }

        backend.directDevice().setHostDepthReversedZ(projection.m32() > 0.0f);
        backend.setProjectionMatrix(projSlice, LumenProjectionType.PERSPECTIVE);
        backend.setShaderFog(fogSlice);
        backend.setGlobalSettingsUniform(globalsSlice);
        backend.setModelViewMatrix(effectiveModelView);

        Camera mainCamera = LumenMcCompat.mainCamera();
        LumenCameraState camState = new LumenCameraState();
        camState.pos = new Vec3(camX, camY, camZ);
        camState.blockPos = BlockPos.containing(camX, camY, camZ);
        camState.xRot = xRot;
        camState.yRot = yRot;
        camState.initialized = true;
        camState.depthFar = 1024.0f;
        camState.projectionMatrix.set(projection);
        camState.viewRotationMatrix.set(effectiveModelView);
        camState.viewRotationMatrix.m30(0f).m31(0f).m32(0f);
        // Always derive orientation from viewRotationMatrix so MC 1.20.1's +Z Camera.rotation()
        // never flips CameraRight or billboard winding relative to 1.21.1+ / 26.x.
        camState.viewRotationMatrix.getNormalizedRotation(camState.orientation).conjugate();
        Frustum cullFrustum = new Frustum(new Matrix4f(camState.viewRotationMatrix), new Matrix4f(projection));
        cullFrustum.prepare(camX, camY, camZ);
        camState.cullFrustum = cullFrustum;

        long previousScene = VfxEngine.INSTANCE.beginSceneFrame();
        WorldHdrCapture capture = WorldHdrCapture.INSTANCE;
        VfxEngine.FrameInput frame = null;
        try {
            capture.beginRenderFrame();
            capture.begin(target, VfxEngine.INSTANCE.viewSettings(), fogSlice);
            capture.prepareProjection(new Matrix4f(projection), mc.isPaused());
            capture.captureCameraProjection(projection);
            if (capture.capturingNative()) {
                LumenGpuTexturePool.requestSceneDepth();
            }
            LumenGpuTexturePool.captureMainSceneDepth();
            frame = VfxEngine.INSTANCE.capture(level, camState, timeSec);
            capture.beginComposition();
            if (frame != null) {
                VfxEngine.INSTANCE.renderVirtualTexturePages(frame);
                if (capture.composing()) {
                    capture.prepareFogView(effectiveModelView, frame.camera(), frame.level(), mc.getCameraEntity());
                }
                LumenRenderTarget drawTarget = capture.composing() ? capture.linearTarget() : target;
                WorldSurfaceOverlayRuntime.draw(frame, effectiveModelView, drawTarget);
                VfxEngine.INSTANCE.draw(frame, effectiveModelView, drawTarget);
            }
            capture.finishComposition();
        } finally {
            try {
                capture.end();
            } finally {
                if (frame != null) {
                    VfxEngine.INSTANCE.endNativeGpuFrame(frame);
                }
                VfxEngine.INSTANCE.endSceneFrame(previousScene);
                WorldFxClientEvents.onFrameEnd();
            }
        }
    }

    private static boolean isNearlyIdentity(Matrix4fc m) {
        return Math.abs(m.m00() - 1f) < 1e-4f && Math.abs(m.m11() - 1f) < 1e-4f
                && Math.abs(m.m22() - 1f) < 1e-4f && Math.abs(m.m33() - 1f) < 1e-4f
                && Math.abs(m.m01()) < 1e-4f && Math.abs(m.m02()) < 1e-4f
                && Math.abs(m.m10()) < 1e-4f && Math.abs(m.m12()) < 1e-4f
                && Math.abs(m.m20()) < 1e-4f && Math.abs(m.m21()) < 1e-4f;
    }
}
