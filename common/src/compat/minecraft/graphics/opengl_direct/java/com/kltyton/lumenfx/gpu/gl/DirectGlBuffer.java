package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GL44C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryUtil;

/**
 * Direct LWJGL OpenGL 3.3–4.6 implementation of {@link LumenGpuBuffer}.
 * Uses persistent coherent {@code GL_ARB_buffer_storage} when requested and supported for zero-copy streaming.
 */
public final class DirectGlBuffer implements LumenGpuBuffer {
    private final int glId;
    private final int usage;
    private final long size;
    private final boolean persistentMapped;
    private @Nullable ByteBuffer persistentPointer;
    private int texelBufferTexture;
    private int texelBufferInternalFormat;
    private long texelBufferOffset = -1L;
    private long texelBufferLength = -1L;
    private boolean closed;

    public DirectGlBuffer(int usage, long size, @Nullable ByteBuffer initialData) {
        this.usage = usage;
        this.size = Math.max(4L, size);
        this.glId = GL15C.glGenBuffers();
        LumenGpuMemoryTracker.INSTANCE.onAllocate(classifyUsage(usage), this.size);

        GLCapabilities caps = GL.getCapabilities();
        boolean wantPersistent = (usage & (USAGE_MAP_WRITE | USAGE_MAP_READ)) != 0
                && (usage & USAGE_HINT_CLIENT_STORAGE) != 0
                && DirectGlDispatch.bufferStorageRoute(caps) != DirectGlDispatch.Route.FALLBACK;

        int prev = GL15C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, glId);
        try {
            if (wantPersistent) {
                int storageFlags = GL44C.GL_MAP_PERSISTENT_BIT | GL44C.GL_MAP_COHERENT_BIT;
                if ((usage & USAGE_MAP_WRITE) != 0) storageFlags |= GL30C.GL_MAP_WRITE_BIT;
                if ((usage & USAGE_MAP_READ) != 0) storageFlags |= GL30C.GL_MAP_READ_BIT;
                if ((usage & USAGE_COPY_DST) != 0) storageFlags |= GL44C.GL_DYNAMIC_STORAGE_BIT;
                if (initialData != null) {
                    DirectGlDispatch.bufferStorage(caps, GL31C.GL_COPY_WRITE_BUFFER, initialData, storageFlags);
                } else {
                    DirectGlDispatch.bufferStorage(caps, GL31C.GL_COPY_WRITE_BUFFER, this.size, storageFlags);
                }
                int mapFlags = GL44C.GL_MAP_PERSISTENT_BIT | GL44C.GL_MAP_COHERENT_BIT;
                if ((usage & USAGE_MAP_WRITE) != 0) mapFlags |= GL30C.GL_MAP_WRITE_BIT;
                if ((usage & USAGE_MAP_READ) != 0) mapFlags |= GL30C.GL_MAP_READ_BIT;
                ByteBuffer mapped = GL30C.glMapBufferRange(GL31C.GL_COPY_WRITE_BUFFER, 0L, this.size, mapFlags);
                if (mapped != null) {
                    this.persistentPointer = mapped.order(ByteOrder.nativeOrder());
                    this.persistentMapped = true;
                } else {
                    this.persistentMapped = false;
                }
            } else {
                int hint = (usage & (USAGE_MAP_WRITE | USAGE_HINT_CLIENT_STORAGE)) != 0
                        ? GL15C.GL_DYNAMIC_DRAW : GL15C.GL_STATIC_DRAW;
                if ((usage & USAGE_MAP_READ) != 0) hint = GL15C.GL_STREAM_READ;
                if (initialData != null) {
                    GL15C.glBufferData(GL31C.GL_COPY_WRITE_BUFFER, initialData, hint);
                } else {
                    GL15C.glBufferData(GL31C.GL_COPY_WRITE_BUFFER, this.size, hint);
                }
                this.persistentMapped = false;
            }
        } finally {
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, prev);
        }
    }

    @Override public long size() { return size; }
    @Override public int usage() { return usage; }
    @Override public boolean isClosed() { return closed; }
    @Override public int glHandle() { return glId; }

    public boolean isPersistentMapped() { return persistentMapped; }

    /** Lazily creates and caches a GL_TEXTURE_BUFFER object for uniform texel buffer bindings. */
    public int getOrCreateTexelTexture(int glInternalFormat, long offset, long length) {
        long clampedOffset = Math.max(0L, Math.min(offset, size));
        long clampedLength = Math.max(4L, Math.min(length, size - clampedOffset));
        if (texelBufferTexture != 0
                && texelBufferInternalFormat == glInternalFormat
                && texelBufferOffset == clampedOffset
                && texelBufferLength == clampedLength) {
            return texelBufferTexture;
        }
        if (texelBufferTexture == 0) {
            texelBufferTexture = GL15C.glGenTextures();
        }
        int prev = GL15C.glGetInteger(GL31C.GL_TEXTURE_BINDING_BUFFER);
        GL15C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, texelBufferTexture);
        boolean subrange = clampedOffset > 0L || clampedLength < size;
        GLCapabilities caps = GL.getCapabilities();
        if (subrange && DirectGlDispatch.texBufferRangeRoute(caps) != DirectGlDispatch.Route.FALLBACK) {
            DirectGlDispatch.texBufferRange(caps, GL31C.GL_TEXTURE_BUFFER, glInternalFormat, glId, clampedOffset, clampedLength);
        } else {
            GL31C.glTexBuffer(GL31C.GL_TEXTURE_BUFFER, glInternalFormat, glId);
        }
        GL15C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, prev);
        texelBufferInternalFormat = glInternalFormat;
        texelBufferOffset = clampedOffset;
        texelBufferLength = clampedLength;
        return texelBufferTexture;
    }

    /**
     * Maps a disjoint write-only sub-range without driver synchronization.
     * Caller must guarantee via fences and sub-range allocation that the GPU is not reading this range.
     */
    public LumenGpuBufferSlice.MappedView mapWriteUnsynchronized(long offset, long length) {
        if (closed) throw new IllegalStateException("Cannot map closed DirectGlBuffer");
        LumenGpuBufferSlice slice = slice(offset, length);
        if (persistentMapped && persistentPointer != null) {
            long addr = MemoryUtil.memAddress(persistentPointer) + offset;
            ByteBuffer view = MemoryUtil.memByteBuffer(addr, Math.toIntExact(length)).order(ByteOrder.nativeOrder());
            return new LumenGpuBufferSlice.MappedView(slice, view, () -> { });
        }
        int access = GL30C.GL_MAP_WRITE_BIT | GL30C.GL_MAP_UNSYNCHRONIZED_BIT;
        int prev = GL15C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, glId);
        ByteBuffer mapped = GL30C.glMapBufferRange(GL31C.GL_COPY_WRITE_BUFFER, offset, length, access);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, prev);
        if (mapped == null) {
            throw new IllegalStateException("glMapBufferRange(unsynchronized) returned null for buffer " + glId);
        }
        ByteBuffer ordered = mapped.order(ByteOrder.nativeOrder());
        return new LumenGpuBufferSlice.MappedView(slice, ordered, () -> {
            int p = GL15C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, glId);
            GL15C.glUnmapBuffer(GL31C.GL_COPY_WRITE_BUFFER);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, p);
        });
    }

    @Override
    public LumenGpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
        if (closed) throw new IllegalStateException("Cannot map closed DirectGlBuffer");
        LumenGpuBufferSlice slice = slice(offset, length);
        if (persistentMapped && persistentPointer != null) {
            long addr = MemoryUtil.memAddress(persistentPointer) + offset;
            ByteBuffer view = MemoryUtil.memByteBuffer(addr, Math.toIntExact(length)).order(ByteOrder.nativeOrder());
            return new LumenGpuBufferSlice.MappedView(slice, view, () -> { });
        }
        int access = 0;
        if (read) access |= GL30C.GL_MAP_READ_BIT;
        if (write) access |= GL30C.GL_MAP_WRITE_BIT;
        int prev = GL15C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, glId);
        ByteBuffer mapped = GL30C.glMapBufferRange(GL31C.GL_COPY_WRITE_BUFFER, offset, length, access);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, prev);
        if (mapped == null) {
            throw new IllegalStateException("glMapBufferRange returned null for buffer " + glId);
        }
        ByteBuffer ordered = mapped.order(ByteOrder.nativeOrder());
        return new LumenGpuBufferSlice.MappedView(slice, ordered, () -> {
            int p = GL15C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, glId);
            GL15C.glUnmapBuffer(GL31C.GL_COPY_WRITE_BUFFER);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, p);
        });
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (texelBufferTexture != 0) {
            GL15C.glDeleteTextures(texelBufferTexture);
            texelBufferTexture = 0;
        }
        if (persistentMapped) {
            int prev = GL15C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, glId);
            GL15C.glUnmapBuffer(GL31C.GL_COPY_WRITE_BUFFER);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, prev);
            persistentPointer = null;
        }
        GL15C.glDeleteBuffers(glId);
        LumenGpuMemoryTracker.INSTANCE.onRelease(classifyUsage(usage), this.size);
    }

    private static LumenGpuMemoryTracker.Category classifyUsage(int usage) {
        if ((usage & (USAGE_MAP_WRITE | USAGE_MAP_READ)) != 0) return LumenGpuMemoryTracker.Category.STAGING;
        if ((usage & (USAGE_INDIRECT_PARAMETERS | USAGE_STORAGE)) != 0) return LumenGpuMemoryTracker.Category.COMPUTE_SCRATCH;
        return LumenGpuMemoryTracker.Category.PARTICLE_BUFFER;
    }
}
