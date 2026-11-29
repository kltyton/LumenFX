package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlBuffer;

/** Thin zero-copy wrapper exposing a MC 26.2/26.3 Blaze3D GpuBuffer through {@link LumenGpuBuffer}. */
public final class Blaze3dGpuBuffer implements LumenGpuBuffer {
    private final GpuBuffer delegate;

    public Blaze3dGpuBuffer(GpuBuffer delegate) {
        this.delegate = delegate;
    }

    public GpuBuffer unwrap() { return delegate; }

    @Override public long size() { return delegate.size(); }
    @Override public int usage() { return delegate.usage(); }
    @Override public boolean isClosed() { return delegate.isClosed(); }

    @Override
    public LumenGpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
        var mapped = delegate.map(offset, length, read, write);
        return new LumenGpuBufferSlice.MappedView(slice(offset, length), mapped.data(), mapped::close);
    }

    @Override
    public int glHandle() {
        return delegate instanceof GlBuffer gl ? gl.handle() : 0;
    }

    @Override public Object nativeHandle() { return delegate; }
    @Override public void close() { delegate.close(); }
    @Override public boolean equals(Object obj) {
        return this == obj || (obj instanceof Blaze3dGpuBuffer other && delegate == other.delegate);
    }
    @Override public int hashCode() { return System.identityHashCode(delegate); }
}
