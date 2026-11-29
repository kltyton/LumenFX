/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.gameobject.emitter.data.material;
import com.kltyton.lumenfx.internal.photon.core.syncdata.annotation.Persisted;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendEquation;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendOp;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;

import javax.annotation.Nullable;

/** The serialized blend configuration of a material slot, baked into the pipeline by {@link #toBlendFunction()}. */
@Getter @Setter
@EqualsAndHashCode
public class BlendMode {
    /** Serialized by name. */
    public enum BlendFuc {
        ADD(LumenBlendOp.ADD),
        SUB(LumenBlendOp.SUBTRACT),
        REVERSE_SUB(LumenBlendOp.REVERSE_SUBTRACT),
        MIN(LumenBlendOp.MIN),
        MAX(LumenBlendOp.MAX);
        public final LumenBlendOp op;

        BlendFuc(LumenBlendOp op) {
            this.op = op;
        }
    }

    /** The blends nearly every effect uses, by name. */
    public enum Preset {
        ALPHA,
        ADDITIVE,
        /** {@code ONE / ONE_MINUS_SRC_ALPHA}: the shader premultiplies, and alpha 0 is purely additive. */
        PREMULTIPLIED,
        MULTIPLY,
        OPAQUE;

        public BlendMode create() {
            return switch (this) {
                case ALPHA -> new BlendMode();
                case ADDITIVE -> new BlendMode(LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE,
                        LumenBlendFactor.ONE, LumenBlendFactor.ZERO, BlendFuc.ADD);
                case PREMULTIPLIED -> new BlendMode(LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA,
                        LumenBlendFactor.ONE, LumenBlendFactor.ZERO, BlendFuc.ADD);
                case MULTIPLY -> new BlendMode(LumenBlendFactor.DST_COLOR, LumenBlendFactor.ZERO,
                        LumenBlendFactor.ONE, LumenBlendFactor.ZERO, BlendFuc.ADD);
                case OPAQUE -> new BlendMode(false, LumenBlendFactor.ONE, LumenBlendFactor.ZERO,
                        LumenBlendFactor.ONE, LumenBlendFactor.ZERO, BlendFuc.ADD);
            };
        }

        public String langKey() {
            return "photon.blend_preset." + name().toLowerCase();
        }

        // private: a BlendMode is mutable, so these never leave this class
        private static final BlendMode[] REFERENCE = new BlendMode[values().length];

        static {
            for (var preset : values()) REFERENCE[preset.ordinal()] = preset.create();
        }

        /** The preset {@code mode} is, judged by what it does to colour; null when it is none of them. */
        @javax.annotation.Nullable
        public static Preset of(BlendMode mode) {
            if (!mode.isEnableBlend()) return OPAQUE;
            if (mode.getBlendFunc() != BlendFuc.ADD) return null;
            for (var preset : values()) {
                if (preset == OPAQUE) continue;
                var candidate = REFERENCE[preset.ordinal()];
                if (candidate.getSrcColorFactor() == mode.getSrcColorFactor()
                        && candidate.getDstColorFactor() == mode.getDstColorFactor()) {
                    return preset;
                }
            }
            return null;
        }
    }

    @Persisted
    private boolean enableBlend;
    @Persisted
    private LumenBlendFactor srcColorFactor;
    @Persisted
    private LumenBlendFactor dstColorFactor;
    @Persisted
    private LumenBlendFactor srcAlphaFactor;
    @Persisted
    private LumenBlendFactor dstAlphaFactor;
    @Persisted
    private BlendFuc blendFunc;

    private BlendMode(boolean enableBlend, LumenBlendFactor srcColorFactor, LumenBlendFactor dstColorFactor, LumenBlendFactor srcAlphaFactor, LumenBlendFactor dstAlphaFactor, BlendFuc blendFunc) {
        this.srcColorFactor = srcColorFactor;
        this.dstColorFactor = dstColorFactor;
        this.srcAlphaFactor = srcAlphaFactor;
        this.dstAlphaFactor = dstAlphaFactor;
        this.enableBlend = enableBlend;
        this.blendFunc = blendFunc;
    }

    public BlendMode() {
        this(true, LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE_MINUS_SRC_ALPHA, LumenBlendFactor.ONE, LumenBlendFactor.ZERO, BlendFuc.ADD);
    }

    public BlendMode(LumenBlendFactor srcFactor, LumenBlendFactor dstFactor, BlendFuc blendFunc) {
        this(true, srcFactor, dstFactor, srcFactor, dstFactor, blendFunc);
    }

    public BlendMode(LumenBlendFactor srcColorFactor, LumenBlendFactor dstColorFactor, LumenBlendFactor srcAlphaFactor, LumenBlendFactor dstAlphaFactor, BlendFuc blendFunc) {
        this(true, srcColorFactor, dstColorFactor, srcAlphaFactor, dstAlphaFactor, blendFunc);
    }

    /**
     * Pipeline-side blend state; null = blending disabled (opaque pipeline variant).
     * <p>
     * The ALPHA channel always uses coverage semantics {@code (ONE, ONE_MINUS_SRC_ALPHA, ADD)} — the
     * configured alpha factors (1.21 default {@code (ONE, ZERO)}) never affected on-screen color,
     * but they would overwrite the render target's alpha/coverage channel, which the editor's
     * premultiplied PIP composite (and vanilla's translucency stages) trust. Matches vanilla's
     * {@code LumenBlendFunction.TRANSLUCENT} alpha behavior; the serialized fields stay untouched.
     * The authored operation applies to colour only.
     */
    @Nullable
    public LumenBlendFunction toBlendFunction() {
        if (!enableBlend) {
            return null;
        }
        var op = blendFunc == null ? LumenBlendOp.ADD : blendFunc.op;
        return new LumenBlendFunction(new LumenBlendEquation(srcColorFactor, dstColorFactor, op),
                new LumenBlendEquation(LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA, LumenBlendOp.ADD));
    }
}
