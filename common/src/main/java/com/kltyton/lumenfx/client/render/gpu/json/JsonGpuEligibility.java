package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.GpuPhysics;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic eligibility gate for routing standard JSON v1 emitters onto the GPU-driven
 * compute simulation and indirect rendering pipeline.
 *
 * <p>Scene color is available to reconstructed liquid and explicit GPU opt-ins. Unsupported optional
 * emitters retain their compatibility paths. GPU-required emitters never fall back to CPU.</p>
 */
public final class JsonGpuEligibility {
    public static final int MAX_RIBBON_PARTICLES = 256;
    public static final int MAX_SPRITE_PARTICLES = 1 << 20;
    private static final boolean DISABLED = Boolean.getBoolean("lumenfx.disableJsonGpu");

    public static boolean isEnabled() {
        return !DISABLED;
    }

    public static boolean supportsEmitter(EffectDefinition effect, EmitterDefinition emitter,
                                          @Nullable MaterialDefinition material) {
        if (DISABLED || effect == null || emitter == null || material == null) return false;
        if (emitter.simulationPolicy() == EmitterDefinition.SimulationPolicy.CPU_COMPATIBLE) return false;
        if (effect.niagara() != null) return false;
        if (effect.unityRenderers().get(emitter.name()) != null) return false;
        if (emitter.integration() != EmitterDefinition.Integration.ANALYTIC) return false;
        if (emitter.ribbonSettings() != null) return false;
        if (emitter.spriteCutout() != null) return false;
        if (emitter.rateOverDistance() != null) return false;
        var renderer = emitter.renderer();
        if (renderer == EmitterDefinition.Renderer.SPRITE) {
            if (emitter.maximumParticles() > MAX_SPRITE_PARTICLES) return false;
        } else if (renderer == EmitterDefinition.Renderer.RIBBON) {
            if (emitter.maximumParticles() > MAX_RIBBON_PARTICLES) return false;
        } else {
            return false;
        }
        var shape = emitter.shape();
        if (shape.unity() != null) return false;
        if (shape.type() == EmitterDefinition.ShapeType.DONUT || shape.type() == EmitterDefinition.ShapeType.MESH) {
            return false;
        }
        // Both indirect draw kinds use the same immutable color capture. Preserve legacy
        // AUTO effects' ordering unless the author explicitly requests GPU simulation.
        var physics = emitter.gpuPhysics();
        boolean colorCapture = physics != null
                || emitter.simulationPolicy() == EmitterDefinition.SimulationPolicy.GPU_PREFERRED
                || emitter.simulationPolicy() == EmitterDefinition.SimulationPolicy.GPU_REQUIRED;
        if (material.macroUV() || (material.sceneColor() && !colorCapture) || material.sceneDepth()
                || material.depthProjection()
                || material.usesForwardTranslucency()
                || material.translucencyVolume() == MaterialDefinition.TranslucencyVolume.SURFACE_VOLUME
                || material.usesTranslucencyVolume()
                || material.vertexMaterial() != null
                || material.writesVelocity()
                || (material.dynamicSlots() & 14) != 0
                || material.ribbonParticleData()
                || material.usesVertexBasis()
                || material.customSceneTextures() != 0
                || material.deferredSceneTextures() != 0
                || material.dbufferTextures() != 0
                || material.renderSettings().blendColorSpace() == RenderSettings.BlendColorSpace.UNITY_GAMMA
                || EffectFrame.writesOpaqueDepth(material)) {
            return false;
        }
        if (material.depth().write()
                && material.depth().compare() != MaterialDepth.Compare.DISABLED
                && material.depth().compare() != MaterialDepth.Compare.NEVER) {
            // Reconstructed geometry is emitted in workgroup order. Let an opt-in
            // alpha material use the main pass depth buffer to resolve its nearest face.
            return physics != null && material.blend() == MaterialDefinition.Blend.ALPHA
                    && (physics.dynamics().clothSurface() || physics.solver() == GpuPhysics.Solver.LIQUID
                    && physics.medium().resolution() > 0);
        }
        return switch (material.blend()) {
            case ALPHA, ADD, ADDITIVE, SOFT_ADDITIVE, PREMULTIPLIED -> true;
            default -> false;
        };
    }

    public static boolean supportsAnyEmitter(EffectDefinition effect) {
        if (DISABLED || effect == null || effect.niagara() != null) return false;
        for (EmitterDefinition emitter : effect.emitters()) {
            MaterialDefinition material = effect.materials().get(emitter.material());
            if (supportsEmitter(effect, emitter, material)) return true;
        }
        return false;
    }
}
