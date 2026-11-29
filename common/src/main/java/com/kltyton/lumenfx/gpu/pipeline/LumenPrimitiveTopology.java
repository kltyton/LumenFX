package com.kltyton.lumenfx.gpu.pipeline;

public enum LumenPrimitiveTopology {
    LINES(2, 2, false),
    DEBUG_LINES(2, 2, false),
    DEBUG_LINE_STRIP(2, 1, true),
    POINTS(1, 1, false),
    TRIANGLES(3, 3, false),
    TRIANGLE_STRIP(3, 1, true),
    TRIANGLE_FAN(3, 1, true),
    QUADS(4, 4, false);

    public final int primitiveLength;
    public final int primitiveStride;
    public final boolean connectedPrimitives;

    LumenPrimitiveTopology(int primitiveLength, int primitiveStride, boolean connectedPrimitives) {
        this.primitiveLength = primitiveLength;
        this.primitiveStride = primitiveStride;
        this.connectedPrimitives = connectedPrimitives;
    }

    public int indexCount(int vertices) {
        return switch (this) {
            case LINES, QUADS -> vertices / 4 * 6;
            default -> vertices;
        };
    }
}
