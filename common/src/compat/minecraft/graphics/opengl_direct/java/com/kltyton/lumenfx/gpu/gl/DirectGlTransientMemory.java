package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.LumenTransientMemory;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * High-performance fenced 4-frame ring allocator for per-frame UBO / vertex / indirect transient uploads
 * on MC 1.20.1 / 1.21.1 / 26.1.2 DirectGL.
 */
public final class DirectGlTransientMemory implements LumenTransientMemory, AutoCloseable {
    private static final int RING_COUNT = 4;
    private static final long INITIAL_CHUNK_BYTES = 1024L * 1024L;

    private static final class Chunk {
        final DirectGlBuffer buffer;
        long cursor;

        Chunk(long capacity) {
            int usage = LumenGpuBuffer.USAGE_UNIFORM | LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_INDEX
                    | LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST
                    | LumenGpuBuffer.USAGE_MAP_WRITE | LumenGpuBuffer.USAGE_HINT_CLIENT_STORAGE
                    | LumenGpuBuffer.USAGE_INDIRECT_PARAMETERS | LumenGpuBuffer.USAGE_STORAGE;
            this.buffer = new DirectGlBuffer(usage, capacity, null);
        }
    }

    private final List<List<Chunk>> rings = new ArrayList<>(RING_COUNT);
    private final @Nullable DirectGlFence[] fences = new DirectGlFence[RING_COUNT];
    private final List<ByteBuffer> cpuAllocations = new ArrayList<>();
    private int currentRing;

    public DirectGlTransientMemory() {
        for (int i = 0; i < RING_COUNT; i++) {
            rings.add(new ArrayList<>());
        }
    }

    public void advanceFrame() {
        if (fences[currentRing] != null) fences[currentRing].close();
        fences[currentRing] = new DirectGlFence();
        currentRing = (currentRing + 1) % RING_COUNT;
        if (fences[currentRing] != null) {
            fences[currentRing].awaitCompletion(Long.MAX_VALUE);
            fences[currentRing].close();
            fences[currentRing] = null;
        }
        List<Chunk> ring = rings.get(currentRing);
        for (int i = 0; i < ring.size(); i++) {
            ring.get(i).cursor = 0L;
        }
        for (int i = 0; i < cpuAllocations.size(); i++) {
            MemoryUtil.memFree(cpuAllocations.get(i));
        }
        cpuAllocations.clear();
    }

    private LumenGpuBufferSlice allocateSlice(long size, long alignment) {
        long align = Math.max(16L, alignment);
        long bytes = Math.max(16L, size);
        List<Chunk> ring = rings.get(currentRing);
        for (int i = 0; i < ring.size(); i++) {
            Chunk c = ring.get(i);
            long aligned = (c.cursor + align - 1L) & ~(align - 1L);
            if (aligned + bytes <= c.buffer.size()) {
                c.cursor = aligned + bytes;
                return c.buffer.slice(aligned, bytes);
            }
        }
        long nextCap = Math.max(INITIAL_CHUNK_BYTES, Long.highestOneBit(bytes) << 1);
        Chunk created = new Chunk(nextCap);
        ring.add(created);
        created.cursor = bytes;
        return created.buffer.slice(0L, bytes);
    }

    @Override
    public ByteBuffer allocateCpu(long size, long alignment, long unusedA, long unusedB) {
        ByteBuffer buf = MemoryUtil.memAlloc(Math.toIntExact(Math.max(16L, size))).order(ByteOrder.nativeOrder());
        cpuAllocations.add(buf);
        return buf;
    }

    @Override
    public LumenGpuBufferSlice.MappedView allocateStaging(long size, long alignment, int usage, long unusedA, long unusedB) {
        return allocateGpuMapped(size, alignment, usage, unusedA, unusedB);
    }

    @Override
    public LumenGpuBufferSlice allocateGpu(long size, long alignment, int usage, long unusedA, long unusedB) {
        return allocateSlice(size, alignment);
    }

    @Override
    public LumenGpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, int usage, long unusedA, long unusedB) {
        LumenGpuBufferSlice slice = allocateSlice(size, alignment);
        return slice.map(false, true);
    }

    @Override
    public LumenGpuBufferSlice uploadStaging(List<ByteBuffer> buffers, long alignment, int usage, long unusedA, long unusedB) {
        return uploadGpu(buffers, alignment, usage, unusedA, unusedB);
    }

    @Override
    public LumenGpuBufferSlice uploadGpu(List<ByteBuffer> buffers, long alignment, int usage, long unusedA, long unusedB) {
        long total = 0L;
        for (int i = 0; i < buffers.size(); i++) total += buffers.get(i).remaining();
        if (total == 0L) total = 16L;
        LumenGpuBufferSlice slice = allocateSlice(total, alignment);
        try (LumenGpuBufferSlice.MappedView view = slice.map(false, true)) {
            ByteBuffer dst = view.data();
            for (int i = 0; i < buffers.size(); i++) {
                ByteBuffer src = buffers.get(i).duplicate();
                dst.put(src);
            }
        }
        return slice;
    }

    @Override
    public List<LumenGpuBufferSlice> multiUploadStaging(List<ByteBuffer> buffers, long alignment, int usage) {
        return multiUploadGpu(buffers, alignment, usage);
    }

    @Override
    public List<LumenGpuBufferSlice> multiUploadGpu(List<ByteBuffer> buffers, long alignment, int usage) {
        List<LumenGpuBufferSlice> out = new ArrayList<>(buffers.size());
        for (int i = 0; i < buffers.size(); i++) {
            out.add(uploadGpu(buffers.get(i), alignment, usage));
        }
        return out;
    }

    @Override
    public void close() {
        for (int i = 0; i < RING_COUNT; i++) {
            if (fences[i] != null) { fences[i].close(); fences[i] = null; }
            for (Chunk c : rings.get(i)) c.buffer.close();
            rings.get(i).clear();
        }
        for (ByteBuffer buf : cpuAllocations) MemoryUtil.memFree(buf);
        cpuAllocations.clear();
    }
}
