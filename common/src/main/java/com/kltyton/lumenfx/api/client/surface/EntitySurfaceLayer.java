package com.kltyton.lumenfx.api.client.surface;

import net.minecraft.resources.Identifier;

/**
 * Pluggable ordered surface layer contributing dynamic PBR channel modulation to an entity's
 * composited LabPBR 1.3 surface (Albedo, Normal, Specular).
 *
 * <p>Wetness and sliding raindrops are implemented as a built-in layer
 * ({@code lumenfx:wetness_raindrops}); additional layers (frost, scorch, oil sheen, mud, or
 * third-party mod effects) may be registered through {@link EntitySurfaceOverlays#registerLayer}.</p>
 */
public interface EntitySurfaceLayer {
    /** Unique identifier of this surface layer. */
    Identifier id();

    /** Execution order (lower values evaluate earlier in the layer stack). */
    default int order() {
        return 100;
    }

    /** Returns true when this layer currently modifies the entity's surface output. */
    boolean isActive(EntitySurfaceProfile profile, EntitySurfaceState state);

    /**
     * Contributes this layer's evaluated parameters into the mutable compositor uniform payload.
     */
    void populateUniforms(EntitySurfaceProfile profile, EntitySurfaceState state, UniformSink sink);

    /**
     * Mutable parameter sink consumed by the GPU PBR surface compositor for a single entity draw.
     */
    final class UniformSink {
        public float wetness;
        public float rainExposure;
        public float submersion;
        public float dropletActivity;
        public float sheenBoost;
        public float frostLevel;
        public float customLayerWeight;
        public float customTintR = 1.0f;
        public float customTintG = 1.0f;
        public float customTintB = 1.0f;

        public void reset() {
            wetness = 0.0f;
            rainExposure = 0.0f;
            submersion = 0.0f;
            dropletActivity = 0.0f;
            sheenBoost = 0.0f;
            frostLevel = 0.0f;
            customLayerWeight = 0.0f;
            customTintR = 1.0f;
            customTintG = 1.0f;
            customTintB = 1.0f;
        }
    }
}
