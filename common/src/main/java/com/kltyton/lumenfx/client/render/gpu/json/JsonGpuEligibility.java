package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import org.jspecify.annotations.Nullable;

/**
 * Deterministic eligibility gate for routing standard JSON v1 emitters onto the GPU-driven
 * compute simulation and indirect rendering pipeline.
 *
 * <p>Any emitter using Niagara, Unity Shuriken bindings, world collisions, custom vertex materials,
 * scene color/depth reads, motion-vector output, or unsupported shapes transparently remains on the
 * existing CPU / Niagara paths with zero behavioral change.</p>
 */
public final class JsonGpuEligibility {
    public static final int MAX_RIBBON_PARTICLES = 256;
    public static final int MAX_SPRITE_PARTICLES = 16384;
    private static final boolean DISABLED = Boolean.getBoolean("lumenfx.disableJsonGpu");

    private JsonGpuEligibility() { }

    public static boolean isEnabled() {
        return !DISABLED;
    }

    public static boolean supportsEmitter(EffectDefinition effect, EmitterDefinition emitter,
                                          @Nullable MaterialDefinition material) {
        if (DISABLED || effect == null || emitter == null || material == null) return false;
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
        if (material.macroUV() || material.sceneColor() || material.sceneDepth()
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
            return false;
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
