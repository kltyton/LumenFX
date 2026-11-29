package com.kltyton.lumenfx.gpu.buffer;

/** Backend-agnostic GPU buffer resource (VBO / IBO / UBO / SSBO / Texel / Indirect / Staging). */
public interface LumenGpuBuffer extends AutoCloseable {
    int USAGE_MAP_READ = 1;
    int USAGE_MAP_WRITE = 2;
    int USAGE_HINT_CLIENT_STORAGE = 4;
    int USAGE_COPY_DST = 8;
    int USAGE_COPY_SRC = 16;
    int USAGE_VERTEX = 32;
    int USAGE_INDEX = 64;
    int USAGE_UNIFORM = 128;
    int USAGE_UNIFORM_TEXEL_BUFFER = 256;
    int USAGE_INDIRECT_PARAMETERS = 512;
    /** Extended storage-buffer bit (matches ComputeUsage.STORAGE_BUFFER on Blaze3D/Vulkan and SSBO on DirectGL). */
    int USAGE_STORAGE = 1 << 10;

    long size();
    int usage();
    boolean isClosed();

    default LumenGpuBufferSlice slice(long offset, long length) {
        if (offset < 0L || length < 0L || offset + length > size()) {
            throw new IllegalArgumentException("Buffer slice [" + offset + ", +" + length + ") exceeds size " + size());
        }
        return new LumenGpuBufferSlice(this, offset, length);
    }

    default LumenGpuBufferSlice slice() {
        return new LumenGpuBufferSlice(this, 0L, size());
    }

    default LumenGpuBufferSlice.MappedView map(boolean read, boolean write) {
        return map(0L, size(), read, write);
    }

    LumenGpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write);

    /** Native OpenGL buffer object name when running on an OpenGL backend, or 0 otherwise. */
    default int glHandle() { return 0; }

    /** Underlying backend buffer object (e.g., Blaze3D/RenderPearl GpuBuffer). */
    default Object nativeHandle() { return this; }

    @Override
    void close();
}
