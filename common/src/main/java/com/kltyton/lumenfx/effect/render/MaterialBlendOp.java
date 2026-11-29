package com.kltyton.lumenfx.effect.render;

import com.kltyton.lumenfx.gpu.pipeline.LumenBlendOp;

/** Hardware blend operation applied to particle colour targets. */
public enum MaterialBlendOp {
    ADD(LumenBlendOp.ADD),
    SUBTRACT(LumenBlendOp.SUBTRACT),
    REVERSE_SUBTRACT(LumenBlendOp.REVERSE_SUBTRACT),
    MIN(LumenBlendOp.MIN),
    MAX(LumenBlendOp.MAX);

    private final LumenBlendOp gpu;

    MaterialBlendOp(LumenBlendOp gpu) {
        this.gpu = gpu;
    }

    public LumenBlendOp gpu() {
        return gpu;
    }
}
