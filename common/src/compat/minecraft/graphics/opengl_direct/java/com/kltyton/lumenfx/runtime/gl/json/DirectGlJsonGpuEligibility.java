package com.kltyton.lumenfx.runtime.gl.json;

import com.kltyton.lumenfx.runtime.model.UnityEmitterModel;
import com.kltyton.lumenfx.runtime.model.UnityEmitterModel.IntegratorKind;
import com.kltyton.lumenfx.runtime.model.UnityEmitterModel.RendererKind;
import com.kltyton.lumenfx.runtime.model.UnityEmitterModel.ShapeType;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;

/**
 * Determines whether the direct OpenGL 4.3+ GPU JSON particle engine is enabled and whether
 * a given {@link UnityEmitterModel} can execute cleanly on the GPU compute pipeline.
 */
public final class DirectGlJsonGpuEligibility {
    public static final int MAX_PARTICLES_PER_EMITTER = 16384;
    private static final boolean DISABLED_BY_PROPERTY = Boolean.getBoolean("lumenfx.disableJsonGpu");

    private DirectGlJsonGpuEligibility() {
    }

    public static boolean isDisabledByProperty() {
        return DISABLED_BY_PROPERTY;
    }

    public static boolean isGlComputeSupported() {
        if (DISABLED_BY_PROPERTY) return false;
        try {
            GLCapabilities caps = GL.getCapabilities();
            return caps != null && caps.OpenGL43;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    public static boolean isEligible(UnityEmitterModel spec) {
        if (DISABLED_BY_PROPERTY || spec == null) return false;
        if (spec.integrator() != IntegratorKind.ANALYTIC) return false;
        RendererKind rk = spec.renderer();
        if (rk == RendererKind.SPRITE) {
            if (spec.stretchedBillboard() || spec.trail().enabled()) return false;
        } else if (rk == RendererKind.RIBBON) {
            if (spec.trail().enabled()) return false;
        } else {
            return false;
        }
        if (spec.collision().enabled()) return false;
        if (!spec.subEmitters().isEmpty()) return false;
        if (spec.shape().type() == ShapeType.MESH) return false;
        int cap = spec.maxParticles();
        return cap > 0 && cap <= MAX_PARTICLES_PER_EMITTER;
    }
}
