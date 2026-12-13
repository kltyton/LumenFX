package com.kltyton.lumenfx.client.render;

import com.kltyton.lumenfx.client.concurrent.VfxFrameExecutor;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.compat.LumenOffHeapCopy;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Fenced multi-frame ring vertex uploader for CPU-packed particle instance streams.
 *
 * <p>On OpenGL, allocates persistently-mapped {@code GL_ARB_buffer_storage} vertex rings ({@code USAGE_MAP_WRITE})
 * so worker threads copy particle instance floats directly into GPU-visible memory in parallel with zero
 * {@code glNamedBufferSubData} driver copies or staging double-copies. On non-GL backends (Vulkan), falls back
 * to a fenced reusable staging buffer + single {@link LumenCommandEncoder#writeToBuffer}.</p>
 */
final class VertexStreamRing implements AutoCloseable {
    private static final int RING_COUNT = 4;
    private static final long MIN_SLOT_BYTES = 65536L;
    private static final int DEFAULT_PREWARM_BYTES = 256 * 1024;
    private static final long PARALLEL_COPY_MIN_BYTES = 131072L;

    private static final class Slot {
        LumenGpuBuffer buffer;
        long capacity;
        boolean storageEnabled;
        boolean persistentMapped;
    }

    private final List<List<Slot>> rings;
    private final @Nullable LumenGpuFence[] ringFences = new LumenGpuFence[RING_COUNT];
    private @Nullable ByteBuffer staging;
    private LumenOffHeapCopy.@Nullable Target stagingTarget;
    private int ring;
    private int nextSlot;
    private @Nullable Object lastFrameIdentity;
    private EffectMesh[] flatMeshes = new EffectMesh[64];
    private long[] flatOffsets = new long[64];

    VertexStreamRing() {
        List<List<Slot>> list = new ArrayList<>(RING_COUNT);
        for (int i = 0; i < RING_COUNT; i++) list.add(new ArrayList<>());
        rings = List.copyOf(list);
    }

    void prewarm() {
        prewarm(DEFAULT_PREWARM_BYTES);
    }

    /**
     * Pre-allocates or grows the ring's primary GPU vertex buffers (and non-GL staging memory) to at
     * least {@code minBytes} ahead of gameplay so multi-ribbon casts avoid synchronous reallocations.
     */
    public void prewarm(int minBytes) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.getDevice();
        boolean usePersistentMap = device.isOpenGl();
        boolean storageBuffer = ComputeRuntime.supportsStorageBufferKernels(device);
        long targetBytes = Math.max(MIN_SLOT_BYTES, minBytes);
        if (!usePersistentMap) {
            ensureStaging((int) Math.min(Integer.MAX_VALUE - 16, targetBytes));
        }
        int usage = usePersistentMap
                ? (LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_MAP_WRITE | LumenGpuBuffer.USAGE_HINT_CLIENT_STORAGE)
                : (LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_COPY_DST);
        if (storageBuffer) usage = ComputeUsage.storageBuffer(usage);
        for (int i = 0; i < rings.size(); i++) {
            List<Slot> slots = rings.get(i);
            if (slots.isEmpty()) slots.add(new Slot());
            Slot slot = slots.get(0);
            if (slot.buffer == null || slot.capacity < targetBytes
                    || (storageBuffer && !slot.storageEnabled)
                    || slot.persistentMapped != usePersistentMap) {
                LumenGpuFence fence = ringFences[i];
                if (fence != null) {
                    fence.awaitCompletion(Long.MAX_VALUE);
                    fence.close();
                    ringFences[i] = null;
                }
                long nextCapacity = Math.max(targetBytes, slot.capacity);
                LumenGpuBuffer replacement = device.createBuffer(
                        () -> "LumenFX CPU instance vertices", usage, nextCapacity);
                if (slot.buffer != null) slot.buffer.close();
                slot.buffer = replacement;
                slot.capacity = nextCapacity;
                slot.storageEnabled = storageBuffer;
                slot.persistentMapped = usePersistentMap;
            }
        }
    }

    void beginDraw(Object frameIdentity, LumenCommandEncoder encoder) {
        LumenGpu.assertOnRenderThread();
        if (frameIdentity != lastFrameIdentity) {
            if (lastFrameIdentity != null && nextSlot > 0) {
                if (ringFences[ring] != null) ringFences[ring].close();
                ringFences[ring] = encoder.createFence();
            }
            ring = (ring + 1) % rings.size();
            nextSlot = 0;
            lastFrameIdentity = frameIdentity;
            LumenGpuFence prior = ringFences[ring];
            if (prior != null) {
                prior.awaitCompletion(Long.MAX_VALUE);
                prior.close();
                ringFences[ring] = null;
            }
        }
    }

    LumenGpuBufferSlice upload(LumenCommandEncoder encoder, long totalBytes, boolean storageBuffer, List<EffectGpuRenderer.Batch> drawing) {
        int byteLength = Math.toIntExact(totalBytes);
        int partCount = 0;
        long cursor = 0L;
        for (int i = 0, n = drawing.size(); i < n; i++) {
            List<EffectMesh> parts = drawing.get(i).parts;
            for (int j = 0, m = parts.size(); j < m; j++) {
                EffectMesh mesh = parts.get(j);
                int floatCount = mesh.floatCount();
                if (floatCount > 0) {
                    if (partCount == flatMeshes.length) {
                        int nextLen = flatMeshes.length * 2;
                        flatMeshes = Arrays.copyOf(flatMeshes, nextLen);
                        flatOffsets = Arrays.copyOf(flatOffsets, nextLen);
                    }
                    flatMeshes[partCount] = mesh;
                    flatOffsets[partCount] = cursor;
                    partCount++;
                    cursor += (long) floatCount * Float.BYTES;
                }
            }
        }

        boolean usePersistentMap = LumenGpu.getDevice().isOpenGl();
        Slot slot = acquireSlot(totalBytes, storageBuffer, usePersistentMap);
        try {
            if (slot.persistentMapped) {
                try (LumenGpuBufferSlice.MappedView mapped = slot.buffer.map(0L, totalBytes, false, true)) {
                    LumenOffHeapCopy.Target destination = LumenOffHeapCopy.ofBuffer(mapped.data());
                    copyParts(destination, partCount, totalBytes);
                }
                return slot.buffer.slice(0L, totalBytes);
            }
            ByteBuffer buffer = ensureStaging(byteLength);
            copyParts(stagingTarget, partCount, totalBytes);
            LumenGpuBufferSlice slice = slot.buffer.slice(0L, totalBytes);
            encoder.writeToBuffer(slice, buffer.slice(0, byteLength));
            return slice;
        } finally {
            Arrays.fill(flatMeshes, 0, partCount, null);
        }
    }

    private void copyParts(LumenOffHeapCopy.Target destination, int partCount, long totalBytes) {
        EffectMesh[] meshes = flatMeshes;
        long[] offsets = flatOffsets;
        var workers = VfxFrameExecutor.INSTANCE;
        if (totalBytes >= PARALLEL_COPY_MIN_BYTES && partCount >= 4 && workers.maximumWorkers() > 1) {
            int partitions = Math.min(workers.maximumWorkers(),
                    Math.min(partCount, Math.max(2, (int) (totalBytes / PARALLEL_COPY_MIN_BYTES))));
            workers.executeRanges(0, partCount, partitions, (partition, from, to) -> {
                for (int idx = from; idx < to; idx++) {
                    EffectMesh mesh = meshes[idx];
                    mesh.copyValuesTo(destination, 0, offsets[idx], mesh.floatCount());
                }
            });
            return;
        }
        for (int idx = 0; idx < partCount; idx++) {
            EffectMesh mesh = meshes[idx];
            mesh.copyValuesTo(destination, 0, offsets[idx], mesh.floatCount());
        }
    }

    private ByteBuffer ensureStaging(int byteLength) {
        ByteBuffer buffer = staging;
        if (buffer == null || buffer.capacity() < byteLength) {
            int nextCapacity = Math.max(byteLength, buffer == null ? (int) MIN_SLOT_BYTES
                    : Math.min(Integer.MAX_VALUE - 16, buffer.capacity() * 2));
            ByteBuffer replacement = MemoryUtil.memAlloc(nextCapacity);
            if (buffer != null) MemoryUtil.memFree(buffer);
            staging = buffer = replacement;
            stagingTarget = LumenOffHeapCopy.ofBuffer(buffer);
        }
        return buffer;
    }

    private Slot acquireSlot(long bytes, boolean storageBuffer, boolean usePersistentMap) {
        List<Slot> slots = rings.get(ring);
        if (nextSlot == slots.size()) slots.add(new Slot());
        Slot slot = slots.get(nextSlot++);
        if (slot.buffer == null || slot.capacity < bytes || (storageBuffer && !slot.storageEnabled)
                || slot.persistentMapped != usePersistentMap) {
            long targetCapacity = Math.max(bytes, Math.max(MIN_SLOT_BYTES, slot.capacity * 2L));
            int usage = usePersistentMap
                    ? (LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_MAP_WRITE | LumenGpuBuffer.USAGE_HINT_CLIENT_STORAGE)
                    : (LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_COPY_DST);
            if (storageBuffer) usage = ComputeUsage.storageBuffer(usage);
            LumenGpuBuffer replacement = LumenGpu.getDevice().createBuffer(
                    () -> "LumenFX CPU instance vertices", usage, targetCapacity);
            if (slot.buffer != null) slot.buffer.close();
            slot.buffer = replacement;
            slot.capacity = targetCapacity;
            slot.storageEnabled = storageBuffer;
            slot.persistentMapped = usePersistentMap;
        }
        return slot;
    }

    @Override
    public void close() {
        for (int i = 0; i < ringFences.length; i++) {
            if (ringFences[i] != null) {
                ringFences[i].close();
                ringFences[i] = null;
            }
        }
        for (List<Slot> slots : rings) {
            for (Slot slot : slots) {
                if (slot.buffer != null) slot.buffer.close();
            }
            slots.clear();
        }
        if (staging != null) {
            MemoryUtil.memFree(staging);
            staging = null;
            stagingTarget = null;
        }
        Arrays.fill(flatMeshes, null);
        lastFrameIdentity = null;
        nextSlot = 0;
    }
}
