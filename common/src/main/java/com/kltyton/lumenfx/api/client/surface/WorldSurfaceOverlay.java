package com.kltyton.lumenfx.api.client.surface;

import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * Client-side extension hook for mods that render custom world-space surface overlays or track
 * dynamic per-entity contact state on top of LumenFX's {@code LumenGpu} pipeline.
 *
 * <p>LumenFX only schedules the callbacks and handles post-shaderpack composite ordering; all
 * domain logic, simulation, and shaders belong to the registering mod.</p>
 */
public interface WorldSurfaceOverlay {
    /** Called on first use and resource reload with Minecraft's config directory. */
    default void onConfigReload(Path configDirectory) { }

    /** Called once per unpaused client tick while a level is loaded. */
    default void onClientTick(Minecraft client, boolean entitySurfacesEnabled) { }

    /** Called when entity surfaces become inactive or policy rules change. */
    default void onEntitySurfacesCleared() { }

    /** Called when leaving a level or clearing world-scoped state. */
    default void onWorldClear() { }

    /** Called on renderer shutdown or GPU resource teardown. */
    default void onRendererClose() { }

    /** Fallback opt-in for unprofiled entities; player and explicit API rules always take precedence. */
    default boolean includeUnprofiledEntities() { return false; }

    /**
     * Optional environmental base state evaluated before debug overrides, material-slot scalar
     * overrides, and registered {@link EntitySurfaceStateProvider} plugins.
     */
    default @Nullable EntitySurfaceState sampleBaseEntityState(Entity entity, float partialTick,
                                                               double distanceToCameraSq) {
        return null;
    }

    /**
     * Called after LumenFX finishes evaluating an entity's surface state so the overlay can
     * refine continuous timing or note whether rain exposure was externally authored.
     */
    default EntitySurfaceState finalizeEntityState(Entity entity, float partialTick,
                                                   EntitySurfaceState state, boolean authoredExposure) {
        return state;
    }

    /** Called when LumenFX resolves a dynamic PBR profile for an observed entity. */
    default void onEntitySurfaceObserved(ClientLevel level, Entity entity,
                                         EntitySurfaceProfile profile, EntitySurfaceState state) { }

    /**
     * Optional 16-vec4 ({@code float[64]}) body-local contact path uniform buffer for an entity,
     * or {@code null} to fall back to authored surface behavior.
     */
    default @Nullable float[] entityContactPaths(int entityId) { return null; }

    /** Called on the render thread once per frame at the post-world / post-shaderpack composite stage. */
    default void onRenderWorld(WorldRenderContext context) { }

    /** Render-thread frame view passed to {@link #onRenderWorld(WorldRenderContext)}. */
    interface WorldRenderContext {
        ClientLevel level();

        Vec3 cameraPosition();

        Matrix4fc modelView();

        Matrix4fc projection();

        LumenRenderTarget target();

        float partialTick();

        boolean hdrComposing();

        /** Copies the current color target for refraction sampling; may return {@code null} if unavailable. */
        @Nullable LumenGpuTextureView copySceneColor(LumenCommandEncoder encoder);

        /** Schedules a GPU resource to close safely at the end of the current frame. */
        void releaseAtFrameEnd(@Nullable AutoCloseable resource);
    }
}
