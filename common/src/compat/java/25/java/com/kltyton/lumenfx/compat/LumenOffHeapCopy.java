package com.kltyton.lumenfx.compat;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;

/**
 * Java 25 zero-allocation off-heap float copy via Foreign Function & Memory ({@link MemorySegment#copy}).
 * Thread-safe across parallel worker partitions.
 */
public final class LumenOffHeapCopy {
    private LumenOffHeapCopy() { }

    public static final class Target {
        private final MemorySegment segment;

        private Target(MemorySegment segment) {
            this.segment = segment;
        }

        public void copyFloats(float[] source, int sourceFloatOffset, long dstByteOffset, int floatCount) {
            if (floatCount <= 0) return;
            MemorySegment.copy(source, sourceFloatOffset, segment, ValueLayout.JAVA_FLOAT_UNALIGNED,
                    dstByteOffset, floatCount);
        }
    }

    public static Target ofBuffer(ByteBuffer directBuffer) {
        if (!directBuffer.isDirect()) {
            throw new IllegalArgumentException("Expected a direct ByteBuffer");
        }
        return new Target(MemorySegment.ofBuffer(directBuffer));
    }
}
