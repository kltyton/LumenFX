package com.kltyton.lumenfx.gpu.buffer;

import java.nio.ByteBuffer;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Immutable sub-range view of a {@link LumenGpuBuffer}, optionally preserving a backend-native slice handle. */
public final class LumenGpuBufferSlice {
    private final LumenGpuBuffer buffer;
    private final long offset;
    private final long length;
    private final @Nullable Object nativeHandle;

    public LumenGpuBufferSlice(LumenGpuBuffer buffer, long offset, long length) {
        this(buffer, offset, length, null);
    }

    public LumenGpuBufferSlice(LumenGpuBuffer buffer, long offset, long length, @Nullable Object nativeHandle) {
        this.buffer = Objects.requireNonNull(buffer, "buffer");
        if (offset < 0L || length < 0L || offset + length > buffer.size()) {
            throw new IllegalArgumentException("Buffer slice [" + offset + ", +" + length
                    + ") exceeds buffer size " + buffer.size());
        }
        this.offset = offset;
        this.length = length;
        this.nativeHandle = nativeHandle;
    }

    public LumenGpuBuffer buffer() { return buffer; }
    public long offset() { return offset; }
    public long length() { return length; }
    public @Nullable Object nativeHandle() { return nativeHandle; }

    public LumenGpuBufferSlice slice(long subOffset, long subLength) {
        if (subOffset < 0L || subLength < 0L || subOffset + subLength > length) {
            throw new IllegalArgumentException("Sub-slice [" + subOffset + ", +" + subLength
                    + ") exceeds slice length " + length);
        }
        if (subOffset == 0L && subLength == length) {
            return this;
        }
        return new LumenGpuBufferSlice(buffer, offset + subOffset, subLength, nativeHandle);
    }

    public MappedView map(boolean read, boolean write) {
        return buffer.map(offset, length, read, write);
    }

    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof LumenGpuBufferSlice other)) return false;
        return offset == other.offset && length == other.length && buffer.equals(other.buffer);
    }

    @Override
    public int hashCode() {
        return Objects.hash(buffer, offset, length);
    }

    @Override
    public String toString() {
        return "LumenGpuBufferSlice[buffer=" + buffer + ", offset=" + offset + ", length=" + length + "]";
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
