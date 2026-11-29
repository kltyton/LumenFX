package com.kltyton.lumenfx.gpu.pipeline;

import java.util.Objects;

public record LumenBlendFunction(LumenBlendEquation color, LumenBlendEquation alpha) {
    public static final LumenBlendFunction LIGHTNING = new LumenBlendFunction(
            LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE);
    public static final LumenBlendFunction GLINT = new LumenBlendFunction(
            LumenBlendFactor.SRC_COLOR, LumenBlendFactor.ONE, LumenBlendFactor.ZERO, LumenBlendFactor.ONE);
    public static final LumenBlendFunction OVERLAY = new LumenBlendFunction(
            LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE, LumenBlendFactor.ONE, LumenBlendFactor.ZERO);
    public static final LumenBlendFunction TRANSLUCENT = new LumenBlendFunction(
            LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE_MINUS_SRC_ALPHA,
            LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA);
    public static final LumenBlendFunction TRANSLUCENT_PREMULTIPLIED_ALPHA = new LumenBlendFunction(
            LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA,
            LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA);
    public static final LumenBlendFunction ADDITIVE = new LumenBlendFunction(
            LumenBlendFactor.ONE, LumenBlendFactor.ONE);
    public static final LumenBlendFunction ENTITY_OUTLINE_BLIT = new LumenBlendFunction(
            LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE_MINUS_SRC_ALPHA,
            LumenBlendFactor.ZERO, LumenBlendFactor.ONE);
    public static final LumenBlendFunction INVERT = new LumenBlendFunction(
            LumenBlendFactor.ONE_MINUS_DST_COLOR, LumenBlendFactor.ONE_MINUS_SRC_COLOR,
            LumenBlendFactor.ONE, LumenBlendFactor.ZERO);

    public LumenBlendFunction {
        Objects.requireNonNull(color, "color");
        Objects.requireNonNull(alpha, "alpha");
    }

    public LumenBlendFunction(LumenBlendFactor srcColor, LumenBlendFactor dstColor, LumenBlendOp colorOp,
                              LumenBlendFactor srcAlpha, LumenBlendFactor dstAlpha, LumenBlendOp alphaOp) {
        this(new LumenBlendEquation(srcColor, dstColor, colorOp),
                new LumenBlendEquation(srcAlpha, dstAlpha, alphaOp));
    }

    public LumenBlendFunction(LumenBlendFactor srcColor, LumenBlendFactor dstColor,
                              LumenBlendFactor srcAlpha, LumenBlendFactor dstAlpha) {
        this(srcColor, dstColor, LumenBlendOp.ADD, srcAlpha, dstAlpha, LumenBlendOp.ADD);
    }

    public LumenBlendFunction(LumenBlendEquation both) {
        this(both, both);
    }

    public LumenBlendFunction(LumenBlendFactor src, LumenBlendFactor dst, LumenBlendOp op) {
        this(new LumenBlendEquation(src, dst, op));
    }

    public LumenBlendFunction(LumenBlendFactor src, LumenBlendFactor dst) {
        this(src, dst, LumenBlendOp.ADD);
    }
}
