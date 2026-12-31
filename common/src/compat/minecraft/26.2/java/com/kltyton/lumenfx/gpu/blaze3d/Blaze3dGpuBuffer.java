package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlBuffer;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Thin zero-copy wrapper exposing a MC 26.2/26.3 Blaze3D GpuBuffer through {@link LumenGpuBuffer}. */
public final class Blaze3dGpuBuffer implements LumenGpuBuffer {
    private final GpuBuffer delegate;
    private final @Nullable Set<Blaze3dGpuBuffer> owner;
    private final LumenGpuMemoryTracker.Category category;
    private final long trackedSize;

    public Blaze3dGpuBuffer(GpuBuffer delegate) {
        this(delegate, null);
    }

    Blaze3dGpuBuffer(GpuBuffer delegate, @Nullable Set<Blaze3dGpuBuffer> owner) {
        this.delegate = delegate;
        this.owner = owner;
        this.trackedSize = owner != null ? Math.max(0L, delegate.size()) : 0L;
        this.category = classifyUsage(delegate.usage());
        if (trackedSize > 0L) {
            LumenGpuMemoryTracker.INSTANCE.onAllocate(category, trackedSize);
        }
        if (owner != null) owner.add(this);
    }

    private static LumenGpuMemoryTracker.Category classifyUsage(int usage) {
        if ((usage & (USAGE_MAP_WRITE | USAGE_MAP_READ)) != 0) return LumenGpuMemoryTracker.Category.STAGING;
        if ((usage & (USAGE_INDIRECT_PARAMETERS | USAGE_STORAGE)) != 0) return LumenGpuMemoryTracker.Category.COMPUTE_SCRATCH;
        return LumenGpuMemoryTracker.Category.PARTICLE_BUFFER;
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
    @Override
    public void close() {
        if (owner != null && !owner.remove(this)) return;
        if (trackedSize > 0L) {
            LumenGpuMemoryTracker.INSTANCE.onRelease(category, trackedSize);
        }
        delegate.close();
    }
    @Override public boolean equals(Object obj) {
        return this == obj || (obj instanceof Blaze3dGpuBuffer other && delegate == other.delegate);
    }
    @Override public int hashCode() { return System.identityHashCode(delegate); }
}
