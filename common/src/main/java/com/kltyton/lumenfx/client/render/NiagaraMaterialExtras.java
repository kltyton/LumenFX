package com.kltyton.lumenfx.client.render;

import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.compat.LumenOffHeapCopy;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Fenced per-frame texel buffers for Niagara material and ribbon particle attributes.
 *
 * <p>Packs all sprite/ribbon extra data across the frame into shared texel buffers (one upload per GPU buffer
 * instead of one per batch) and batches all {@code NiagaraExtraInfo} uniform blocks into one transient allocation.</p>
 */
final class NiagaraMaterialExtras implements AutoCloseable {
    private static final int RING_COUNT = 4;
    private static final long MIN_SLOT_BYTES = 4096L;
    private static final int INFO_BYTES = 16;

    record Chunk(int firstInstance, int instances, LumenGpuBuffer buffer, LumenGpuBufferSlice info, EffectMesh source) { }

    private static final class Slot {
        LumenGpuBuffer buffer;
        long capacity;
    }

    private record PendingWrite(EffectGpuRenderer.Batch batch, EffectMesh mesh, int batchFirstInstance,
                                int meshFirstInstance, int instances, int stride, int componentVelocity,
                                int basisOffset, int slotIndex, int floatOffsetInSlot) { }

    private final List<List<Slot>> rings;
    private @Nullable ByteBuffer staging;
    private LumenOffHeapCopy.@Nullable Target stagingTarget;
    private long maximumBytes;
    private int ring, nextSlot;
    private final List<PendingWrite> pendingWrites = new ArrayList<>();
    private final List<Long> slotByteSizes = new ArrayList<>();
    private final List<Slot> frameSlots = new ArrayList<>();

    NiagaraMaterialExtras() {
        List<List<Slot>> list = new ArrayList<>(RING_COUNT);
        for (int i = 0; i < RING_COUNT; i++) list.add(new ArrayList<>());
        rings = List.copyOf(list);
    }

    void prewarm() {
        LumenGpu.assertOnRenderThread();
        if (maximumBytes == 0) {
            try (ComputeRuntime runtime = ComputeRuntime.create(LumenGpu.getDevice())) {
                maximumBytes = Math.min(runtime.maxTexelBufferElements() * Float.BYTES,
                        Math.min(runtime.maxStorageBufferBytes(), LumenGpu.getDevice().getDeviceInfo().limits().maxMemoryAllocationSize()));
            }
        }
        ensureStaging(65536);
        int firstRing = (ring + 1) % rings.size();
        List<Slot> slots = rings.get(firstRing);
        if (slots.isEmpty()) {
            long targetCapacity = Math.min(maximumBytes, MIN_SLOT_BYTES);
            if (targetCapacity > 0L) {
                Slot prewarmed = new Slot();
                prewarmed.buffer = LumenGpu.getDevice().createBuffer(() -> "Niagara dynamic material data",
                        com.kltyton.lumenfx.client.render.compute.ComputeUsage.storageBuffer(
                                LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | LumenGpuBuffer.USAGE_COPY_DST),
                        targetCapacity);
                prewarmed.capacity = targetCapacity;
                slots.add(prewarmed);
            }
        }
    }

    void beginFrame() {
        LumenGpu.assertOnRenderThread();
        ring = (ring + 1) % rings.size();
        nextSlot = 0;
        if (maximumBytes == 0) {
            try (ComputeRuntime runtime = ComputeRuntime.create(LumenGpu.getDevice())) {
                maximumBytes = Math.min(runtime.maxTexelBufferElements() * Float.BYTES,
                        Math.min(runtime.maxStorageBufferBytes(), LumenGpu.getDevice().getDeviceInfo().limits().maxMemoryAllocationSize()));
            }
        }
    }

    /** Packs extra CPU attributes for all eligible batches in the frame using shared texel buffers and one UBO. */
    void prepareAll(LumenCommandEncoder encoder, List<EffectGpuRenderer.Batch> drawing) {
        pendingWrites.clear();
        slotByteSizes.clear();
        frameSlots.clear();

        int sharedSlotIndex = -1;
        long sharedBytes = 0L;

        for (int b = 0, bn = drawing.size(); b < bn; b++) {
            var batch = drawing.get(b);
            if (!needsExtraCpuData(batch)) continue;
            boolean isMesh = batch.key.kind() == EffectMesh.Kind.MESH;
            List<EffectMesh> parts = batch.parts;
            int batchInstance = 0;
            for (int p = 0, pn = parts.size(); p < pn; p++) {
                EffectMesh mesh = parts.get(p);
                int instanceCount = mesh.instanceCount();
                if (instanceCount <= 0) continue;
                int stride = mesh.extraFloatsPerInstance();
                long bytesPerInstance = (long) stride * Float.BYTES;
                int maxInstances = (int) Math.min(Integer.MAX_VALUE, maximumBytes / bytesPerInstance);
                if (maxInstances < 1) throw new IllegalStateException("Device cannot fit Niagara dynamic material data");
                int componentVelocity = mesh.key().componentVelocity() ? 1 : 0;
                int basisOffset = mesh.needsMaterialBasis() ? mesh.materialBasisOffset() : 0;

                for (int first = 0; first < instanceCount; ) {
                    int count = Math.min(maxInstances, instanceCount - first);
                    long bytes = (long) Math.multiplyExact(count, stride) * Float.BYTES;
                    int targetSlot;
                    int floatOffset;
                    if (isMesh) {
                        // niagara_mesh_main.glsl subtracts ExtraInfo.x as a base instance index, so meshes stay at 0.
                        targetSlot = slotByteSizes.size();
                        slotByteSizes.add(bytes);
                        floatOffset = 0;
                    } else {
                        if (sharedSlotIndex < 0 || sharedBytes + bytes > maximumBytes) {
                            sharedSlotIndex = slotByteSizes.size();
                            slotByteSizes.add(0L);
                            sharedBytes = 0L;
                        }
                        targetSlot = sharedSlotIndex;
                        floatOffset = Math.toIntExact(sharedBytes / Float.BYTES);
                        sharedBytes += bytes;
                        slotByteSizes.set(sharedSlotIndex, sharedBytes);
                    }
                    pendingWrites.add(new PendingWrite(batch, mesh, batchInstance + first, first, count,
                            stride, componentVelocity, basisOffset, targetSlot, floatOffset));
                    first += count;
                }
                batchInstance += instanceCount;
            }
        }

        int totalChunks = pendingWrites.size();
        if (totalChunks == 0) return;

        // Allocate/acquire one GPU buffer per packed slot and upload each slot in a single writeToBuffer call.
        int slotCount = slotByteSizes.size();
        for (int s = 0; s < slotCount; s++) {
            frameSlots.add(slot(slotByteSizes.get(s)));
        }

        // Pack and upload slot-by-slot (typically just 1 shared slot for the entire frame!).
        int writeIdx = 0;
        for (int s = 0; s < slotCount; s++) {
            int slotBytes = Math.toIntExact(slotByteSizes.get(s));
            ByteBuffer stageBuf = ensureStaging(slotBytes);
            LumenOffHeapCopy.Target dstTarget = stagingTarget;
            long curByteOff = 0L;
            for (int w = 0; w < totalChunks; w++) {
                var pw = pendingWrites.get(w);
                if (pw.slotIndex != s) continue;
                int floatCount = pw.instances * pw.stride;
                long byteOff = (long) pw.floatOffsetInSlot * Float.BYTES;
                pw.mesh.copyExtraValuesTo(dstTarget, pw.meshFirstInstance * pw.stride, byteOff, floatCount);
                curByteOff = Math.max(curByteOff, byteOff + (long) floatCount * Float.BYTES);
            }
            encoder.writeToBuffer(frameSlots.get(s).buffer.slice(0, curByteOff), stageBuf.slice(0, (int) curByteOff));
            writeIdx++;
        }
        if (writeIdx == 0) return;

        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        int infoStride = ((INFO_BYTES + alignment - 1) / alignment) * alignment;

        // Coalesce contiguous compatible writes within the same batch & slot into a single Chunk (one draw call!).
        var merged = new ArrayList<PendingWrite>(totalChunks);
        for (int w = 0; w < totalChunks; w++) {
            var pw = pendingWrites.get(w);
            if (!merged.isEmpty()) {
                var prev = com.kltyton.lumenfx.compat.LumenCollections.last(merged);
                if (prev.batch == pw.batch
                        && prev.batch.key.kind() != EffectMesh.Kind.MESH
                        && prev.slotIndex == pw.slotIndex
                        && prev.stride == pw.stride
                        && prev.componentVelocity == pw.componentVelocity
                        && prev.basisOffset == pw.basisOffset
                        && prev.batchFirstInstance + prev.instances == pw.batchFirstInstance
                        && prev.floatOffsetInSlot + prev.instances * prev.stride == pw.floatOffsetInSlot) {
                    merged.set(merged.size() - 1, new PendingWrite(prev.batch, prev.mesh, prev.batchFirstInstance,
                            prev.meshFirstInstance, prev.instances + pw.instances, prev.stride,
                            prev.componentVelocity, prev.basisOffset, prev.slotIndex, prev.floatOffsetInSlot));
                    continue;
                }
            }
            merged.add(pw);
        }

        int mergedCount = merged.size();
        try (var mappedInfo = encoder.transientMemory().allocateGpuMapped(
                (long) mergedCount * infoStride, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            ByteBuffer infoData = mappedInfo.data().order(ByteOrder.nativeOrder());
            LumenGpuBufferSlice infoBase = mappedInfo.slice();
            for (int w = 0; w < mergedCount; w++) {
                var pw = merged.get(w);
                long infoOffset = (long) w * infoStride;
                infoData.position((int) infoOffset);
                infoData.putInt(pw.floatOffsetInSlot).putInt(pw.stride)
                        .putInt(pw.componentVelocity).putInt(pw.basisOffset);
                LumenGpuBufferSlice info = infoBase.slice(infoOffset, INFO_BYTES);
                var chunk = new Chunk(pw.batchFirstInstance, pw.instances, frameSlots.get(pw.slotIndex).buffer, info, pw.mesh);
                if (pw.batch.extraChunks.isEmpty()) pw.batch.extraChunks = new ArrayList<>(1);
                pw.batch.extraChunks.add(chunk);
            }
        }
        pendingWrites.clear();
        slotByteSizes.clear();
        frameSlots.clear();
    }

    static boolean needsExtraCpuData(EffectGpuRenderer.Batch batch) {
        return batch.jsonGpu == null && batch.gpuSprite == null && batch.gpuRibbon == null && batch.gpuMesh == null
                && (batch.key.kind() == EffectMesh.Kind.MESH || batch.key.particleMotion()
                || (batch.key.material().dynamicSlots() & 14) != 0
                || batch.key.kind() == EffectMesh.Kind.RIBBON && (batch.key.material().ribbonParticleData()
                || !batch.parts.isEmpty() && com.kltyton.lumenfx.compat.LumenCollections.first(batch.parts).needsMaterialBasis()));
    }

    private ByteBuffer ensureStaging(int byteLength) {
        ByteBuffer buffer = staging;
        if (buffer == null || buffer.capacity() < byteLength) {
            int nextCap = Math.max(byteLength, buffer == null ? 65536 : Math.min(Integer.MAX_VALUE - 16, buffer.capacity() * 2));
            ByteBuffer replacement = MemoryUtil.memAlloc(nextCap);
            if (buffer != null) MemoryUtil.memFree(buffer);
            staging = buffer = replacement;
            stagingTarget = LumenOffHeapCopy.ofBuffer(buffer);
        }
        return buffer;
    }

    private Slot slot(long bytes) {
        List<Slot> slots = rings.get(ring);
        if (nextSlot == slots.size()) slots.add(new Slot());
        Slot slot = slots.get(nextSlot++);
        if (slot.buffer == null || slot.capacity < bytes) {
            long targetCapacity = Math.min(maximumBytes, Math.max(bytes, Math.max(MIN_SLOT_BYTES, slot.capacity * 2L)));
            LumenGpuBuffer replacement = LumenGpu.getDevice().createBuffer(() -> "Niagara dynamic material data",
                    com.kltyton.lumenfx.client.render.compute.ComputeUsage.storageBuffer(
                            LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | LumenGpuBuffer.USAGE_COPY_DST), targetCapacity);
            if (slot.buffer != null) slot.buffer.close();
            slot.buffer = replacement;
            slot.capacity = targetCapacity;
        }
        return slot;
    }

    @Override public void close() {
        for (List<Slot> slots : rings) {
            for (Slot slot : slots) if (slot.buffer != null) slot.buffer.close();
            slots.clear();
        }
        if (staging != null) {
            MemoryUtil.memFree(staging);
            staging = null;
            stagingTarget = null;
        }
        pendingWrites.clear();
        slotByteSizes.clear();
        frameSlots.clear();
        maximumBytes = 0;
    }
}
