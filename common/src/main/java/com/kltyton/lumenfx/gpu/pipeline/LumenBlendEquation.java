package com.kltyton.lumenfx.gpu.pipeline;

import java.util.Objects;

public record LumenBlendEquation(LumenBlendFactor sourceFactor, LumenBlendFactor destFactor, LumenBlendOp op) {
    public LumenBlendEquation {
        Objects.requireNonNull(sourceFactor, "sourceFactor");
        Objects.requireNonNull(destFactor, "destFactor");
        Objects.requireNonNull(op, "op");
    }
}
