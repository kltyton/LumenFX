package com.kltyton.lumenfx.gpu.pipeline;

public enum LumenIndexType {
    SHORT(2),
    INT(4);

    public final int bytes;

    LumenIndexType(int bytes) {
        this.bytes = bytes;
    }

    public static LumenIndexType least(int maxIndex) {
        return (maxIndex & 0xFFFF0000) != 0 ? INT : SHORT;
    }
}
