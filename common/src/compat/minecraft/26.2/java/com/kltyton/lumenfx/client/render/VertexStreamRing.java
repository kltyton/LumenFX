package com.kltyton.lumenfx.client.render;

import com.kltyton.lumenfx.client.concurrent.VfxFrameExecutor;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.buffers.GpuFence;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderSystem;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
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
 * to a fenced reusable staging buffer + single {@link CommandEncoder#writeToBuffer}.</p>
 */
final class VertexStreamRing implements AutoCloseable {
    private static final int RING_COUNT = 4;
    private static final long MIN_SLOT_BYTES = 65536L;
    private static final long PARALLEL_COPY_MIN_BYTES = 131072L;

    private static final class Slot {
        GpuBuffer buffer;
        long capacity;
        boolean storageEnabled;
        boolean persistentMapped;
    }

    private final List<List<Slot>> rings;
    private final @Nullable GpuFence[] ringFences = new GpuFence[RING_COUNT];
    private @Nullable ByteBuffer staging;
    private @Nullable MemorySegment stagingSegment;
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

    void beginDraw(Object frameIdentity, CommandEncoder encoder) {
        RenderSystem.assertOnRenderThread();
        if (frameIdentity != lastFrameIdentity) {
            if (lastFrameIdentity != null && nextSlot > 0) {
                if (ringFences[ring] != null) ringFences[ring].close();
                ringFences[ring] = encoder.createFence();
            }
            ring = (ring + 1) % rings.size();
            nextSlot = 0;
            lastFrameIdentity = frameIdentity;
            GpuFence prior = ringFences[ring];
            if (prior != null) {
                prior.awaitCompletion(Long.MAX_VALUE);
                prior.close();
                ringFences[ring] = null;
            }
        }
    }

    GpuBufferSlice upload(CommandEncoder encoder, long totalBytes, boolean storageBuffer, List<EffectGpuRenderer.Batch> drawing) {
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

        boolean usePersistentMap = RenderSystem.getDevice().backend instanceof GlDevice;
        Slot slot = acquireSlot(totalBytes, storageBuffer, usePersistentMap);
        try {
            if (slot.persistentMapped) {
                try (GpuBufferSlice.MappedView mapped = slot.buffer.map(0L, totalBytes, false, true)) {
                    MemorySegment destination = MemorySegment.ofBuffer(mapped.data());
                    copyParts(destination, partCount, totalBytes);
                }
                return slot.buffer.slice(0L, totalBytes);
            }
            ByteBuffer buffer = ensureStaging(byteLength);
            copyParts(stagingSegment, partCount, totalBytes);
            GpuBufferSlice slice = slot.buffer.slice(0L, totalBytes);
            encoder.writeToBuffer(slice, buffer.slice(0, byteLength));
            return slice;
        } finally {
            Arrays.fill(flatMeshes, 0, partCount, null);
        }
    }

    private void copyParts(MemorySegment destination, int partCount, long totalBytes) {
        EffectMesh[] meshes = flatMeshes;
        long[] offsets = flatOffsets;
        var workers = VfxFrameExecutor.INSTANCE;
        if (totalBytes >= PARALLEL_COPY_MIN_BYTES && partCount >= 4 && workers.maximumWorkers() > 1) {
            int partitions = Math.min(workers.maximumWorkers(),
                    Math.min(partCount, Math.max(2, (int) (totalBytes / PARALLEL_COPY_MIN_BYTES))));
            workers.executeRanges(0, partCount, partitions, (partition, from, to) -> {
                for (int idx = from; idx < to; idx++) {
                    EffectMesh mesh = meshes[idx];
                    MemorySegment.copy(mesh.values(), 0, destination, ValueLayout.JAVA_FLOAT_UNALIGNED,
                            offsets[idx], mesh.floatCount());
                }
            });
            return;
        }
        for (int idx = 0; idx < partCount; idx++) {
            EffectMesh mesh = meshes[idx];
            MemorySegment.copy(mesh.values(), 0, destination, ValueLayout.JAVA_FLOAT_UNALIGNED,
                    offsets[idx], mesh.floatCount());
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
            stagingSegment = MemorySegment.ofBuffer(buffer);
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
                    ? (GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_MAP_WRITE | GpuBuffer.USAGE_HINT_CLIENT_STORAGE)
                    : (GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST);
            if (storageBuffer) usage = ComputeUsage.storageBuffer(usage);
            GpuBuffer replacement = RenderSystem.getDevice().createBuffer(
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
            stagingSegment = null;
        }
        Arrays.fill(flatMeshes, null);
        lastFrameIdentity = null;
        nextSlot = 0;
    }
}
