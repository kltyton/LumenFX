package com.kltyton.lumenfx.compat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.lwjgl.system.MemoryUtil;

/**
 * Java 17/21 high-throughput off-heap float copy into a direct {@link ByteBuffer}.
 * Thread-safe for parallel worker partitions: each copy writes through an independent native-order slice
 * backed by HotSpot's {@code Unsafe.copyMemory} bulk intrinsic without mutating shared buffer cursors.
 */
public final class LumenOffHeapCopy {
    private LumenOffHeapCopy() { }

    public static final class Target {
        private final long baseAddress;
        private final long capacityBytes;

        private Target(long baseAddress, long capacityBytes) {
            this.baseAddress = baseAddress;
            this.capacityBytes = capacityBytes;
        }

        public void copyFloats(float[] source, int sourceFloatOffset, long dstByteOffset, int floatCount) {
            if (floatCount <= 0) return;
            long bytes = (long) floatCount * Float.BYTES;
            if (dstByteOffset < 0L || dstByteOffset + bytes > capacityBytes) {
                throw new IndexOutOfBoundsException("Off-heap float copy out of bounds: offset=" + dstByteOffset
                        + ", bytes=" + bytes + ", capacity=" + capacityBytes);
            }
            MemoryUtil.memByteBuffer(baseAddress + dstByteOffset, (int) bytes)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                    .put(source, sourceFloatOffset, floatCount);
        }
    }

    public static Target ofBuffer(ByteBuffer directBuffer) {
        if (!directBuffer.isDirect()) {
            throw new IllegalArgumentException("Expected a direct ByteBuffer");
        }
        return new Target(MemoryUtil.memAddress(directBuffer), directBuffer.remaining());
    }
}
