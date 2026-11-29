package com.kltyton.lumenfx.gpu.pipeline;

import java.util.Objects;

public record LumenDepthStencilState(LumenCompareOp depthTest, boolean writeDepth,
                                     float depthBiasScaleFactor, float depthBiasConstant) {
    public static final LumenDepthStencilState DEFAULT = new LumenDepthStencilState(
            LumenCompareOp.LESS_THAN_OR_EQUAL, true, 0.0f, 0.0f);

    public LumenDepthStencilState {
        Objects.requireNonNull(depthTest, "depthTest");
    }

    public LumenDepthStencilState(LumenCompareOp depthTest, boolean writeDepth) {
        this(depthTest, writeDepth, 0.0f, 0.0f);
    }
}
