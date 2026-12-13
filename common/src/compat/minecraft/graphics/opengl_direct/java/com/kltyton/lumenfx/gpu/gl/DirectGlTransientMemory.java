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
 * High-performance fenced ring allocator for per-frame UBO / vertex / indirect transient uploads
 * on MC 1.20.1 / 1.21.1 / 26.1.2 DirectGL.
 * Reuses pre-allocated bump-allocated ring slabs, polls fences non-blockingly before rotating or
 * growing overflow rings up to a bounded cap, and uses unsynchronized/persistent sub-range writes.
 */
public final class DirectGlTransientMemory implements LumenTransientMemory, AutoCloseable {
    private static final int INITIAL_RING_COUNT = 4;
    private static final int MAX_RING_COUNT = 8;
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

    private static final class RingSlot {
        final List<Chunk> chunks = new ArrayList<>();
        @Nullable DirectGlFence fence;
        boolean dirty;
        long lastUsedFrame;

        boolean pollReady() {
            if (fence == null) return true;
            if (fence.isSignaled()) {
                fence.close();
                fence = null;
                return true;
            }
            return false;
        }

        void resetForReuse() {
            if (fence != null) {
                fence.close();
                fence = null;
            }
            dirty = false;
            for (int i = 0; i < chunks.size(); i++) {
                chunks.get(i).cursor = 0L;
            }
        }

        void close() {
            if (fence != null) {
                fence.close();
                fence = null;
            }
            dirty = false;
            for (int i = 0; i < chunks.size(); i++) {
                chunks.get(i).buffer.close();
            }
            chunks.clear();
        }
    }

    private final List<RingSlot> rings = new ArrayList<>(MAX_RING_COUNT);
    private final List<ByteBuffer> cpuAllocations = new ArrayList<>();
    private int currentRing;
    private long frameCounter;

    public DirectGlTransientMemory() {
        for (int i = 0; i < INITIAL_RING_COUNT; i++) {
            rings.add(new RingSlot());
        }
    }

    public void advanceFrame() {
        RingSlot finished = rings.get(currentRing);
        if (finished.dirty) {
            if (finished.fence != null) finished.fence.close();
            finished.fence = new DirectGlFence();
            finished.dirty = false;
            finished.lastUsedFrame = ++frameCounter;
        }

        int ringCount = rings.size();
        int chosen = -1;
        for (int step = 1; step <= ringCount; step++) {
            int candidate = (currentRing + step) % ringCount;
            if (candidate == currentRing && finished.fence != null) continue;
            if (rings.get(candidate).pollReady()) {
                chosen = candidate;
                break;
            }
        }

        if (chosen < 0) {
            if (ringCount < MAX_RING_COUNT) {
                RingSlot overflow = new RingSlot();
                rings.add(overflow);
                chosen = ringCount;
            } else {
                // All bounded ring slots are genuinely in flight on the GPU: wait on the oldest slot.
                int oldest = (currentRing + 1) % ringCount;
                long oldestFrame = rings.get(oldest).lastUsedFrame;
                for (int i = 0; i < ringCount; i++) {
                    long used = rings.get(i).lastUsedFrame;
                    if (used < oldestFrame) {
                        oldestFrame = used;
                        oldest = i;
                    }
                }
                RingSlot slot = rings.get(oldest);
                if (slot.fence != null) {
                    slot.fence.awaitCompletion(Long.MAX_VALUE);
                }
                chosen = oldest;
            }
        }

        currentRing = chosen;
        rings.get(currentRing).resetForReuse();

        for (int i = 0; i < cpuAllocations.size(); i++) {
            MemoryUtil.memFree(cpuAllocations.get(i));
        }
        cpuAllocations.clear();
    }

    private LumenGpuBufferSlice allocateSlice(long size, long alignment) {
        long align = Math.max(16L, alignment);
        long bytes = Math.max(16L, size);
        boolean powerOfTwo = (align & (align - 1L)) == 0L;
        RingSlot slot = rings.get(currentRing);
        slot.dirty = true;
        List<Chunk> ring = slot.chunks;
        for (int i = 0; i < ring.size(); i++) {
            Chunk c = ring.get(i);
            long aligned = powerOfTwo
                    ? ((c.cursor + align - 1L) & ~(align - 1L))
                    : (((c.cursor + align - 1L) / align) * align);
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
        return ((DirectGlBuffer) slice.buffer()).mapWriteUnsynchronized(slice.offset(), slice.length());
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
        try (LumenGpuBufferSlice.MappedView view = ((DirectGlBuffer) slice.buffer()).mapWriteUnsynchronized(slice.offset(), slice.length())) {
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
        for (int i = 0; i < rings.size(); i++) {
            rings.get(i).close();
        }
        rings.clear();
        for (int i = 0; i < INITIAL_RING_COUNT; i++) {
            rings.add(new RingSlot());
        }
        currentRing = 0;
        frameCounter = 0L;
        for (ByteBuffer buf : cpuAllocations) MemoryUtil.memFree(buf);
        cpuAllocations.clear();
    }
}
