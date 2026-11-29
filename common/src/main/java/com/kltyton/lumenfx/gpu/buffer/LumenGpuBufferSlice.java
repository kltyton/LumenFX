package com.kltyton.lumenfx.gpu.buffer;

import java.nio.ByteBuffer;
import java.util.Objects;

/** Immutable sub-range view of a {@link LumenGpuBuffer}. */
public record LumenGpuBufferSlice(LumenGpuBuffer buffer, long offset, long length) {
    public LumenGpuBufferSlice {
        Objects.requireNonNull(buffer, "buffer");
        if (offset < 0L || length < 0L || offset + length > buffer.size()) {
            throw new IllegalArgumentException("Buffer slice [" + offset + ", +" + length
                    + ") exceeds buffer size " + buffer.size());
        }
    }

    public LumenGpuBufferSlice slice(long subOffset, long subLength) {
        if (subOffset < 0L || subLength < 0L || subOffset + subLength > length) {
            throw new IllegalArgumentException("Sub-slice [" + subOffset + ", +" + subLength
                    + ") exceeds slice length " + length);
        }
        return new LumenGpuBufferSlice(buffer, offset + subOffset, subLength);
    }

    public MappedView map(boolean read, boolean write) {
        return buffer.map(offset, length, read, write);
    }

    public record MappedView(LumenGpuBufferSlice slice, ByteBuffer data, Runnable onClose) implements AutoCloseable {
        public MappedView {
            Objects.requireNonNull(slice, "slice");
            Objects.requireNonNull(data, "data");
            Objects.requireNonNull(onClose, "onClose");
        }

        @Override
        public void close() {
            onClose.run();
        }
    }
}
