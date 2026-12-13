package com.kltyton.lumenfx.client.render.niagara.gpu;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Produces one indexed draw command from the authoritative GPU particle count. */
public final class NiagaraGpuIndirectDraw implements AutoCloseable {
    private static final byte[] SINGLE_TASK_COUNT = ByteBuffer.allocate(4 * Integer.BYTES)
            .order(ByteOrder.LITTLE_ENDIAN).putInt(0).putInt(1).putInt(0).putInt(1).array();
    private static final int ROLE_TASK_INFOS = 0;
    private static final int ROLE_CULLED_COUNTS = 1;
    private static final int ROLE_INSTANCE_COUNTS = 2;
    private static final int ROLE_DRAW_ARGS = 3;

    private record StorageSlot(String name, ComputeAccess access, int role) { }
    private record CountKey(LumenGpuBuffer buffer, long byteOffset, int elementOffset) { }

    private static @Nullable BatchScope activeBatch;

    /**
     * Scoped render-thread batcher for indirect-draw argument generation waves.
     * Tasks sharing the same {@code (countBuffer, countOffset)} or reusing the same
     * {@link NiagaraGpuIndirectDraw} instance flush into separate waves to avoid write hazards.
     */
    public static final class BatchScope implements AutoCloseable {
        private final @Nullable BatchScope parent;
        private @Nullable NiagaraGpuComputeStage currentStage;
        private final List<ComputeKernel.Dispatch> currentWave = new ArrayList<>();
        private final Set<NiagaraGpuIndirectDraw> currentDraws = Collections.newSetFromMap(new IdentityHashMap<>());
        private final Set<CountKey> currentCounts = new HashSet<>();
        private boolean closed;

        private BatchScope(@Nullable BatchScope parent) {
            this.parent = parent;
        }

        boolean containsDraw(NiagaraGpuIndirectDraw draw) {
            return currentDraws.contains(draw);
        }

        void enqueue(NiagaraGpuIndirectDraw draw, NiagaraGpuComputeStage stage, ComputeKernel.Dispatch dispatch,
                     CountKey rwCountKey, CountKey particleCountKey, @Nullable CountKey culledCountKey) {
            boolean collides = (currentStage != null && currentStage != stage)
                    || currentDraws.contains(draw)
                    || currentCounts.contains(rwCountKey)
                    || currentCounts.contains(particleCountKey)
                    || (culledCountKey != null && currentCounts.contains(culledCountKey));
            if (collides) {
                flush();
            }
            currentStage = stage;
            currentWave.add(dispatch);
            currentDraws.add(draw);
            currentCounts.add(rwCountKey);
            currentCounts.add(particleCountKey);
            if (culledCountKey != null) {
                currentCounts.add(culledCountKey);
            }
        }

        public void flush() {
            if (currentStage == null || currentWave.isEmpty()) {
                currentStage = null;
                currentWave.clear();
                currentDraws.clear();
                currentCounts.clear();
                return;
            }
            NiagaraGpuComputeStage stage = currentStage;
            List<ComputeKernel.Dispatch> wave = List.copyOf(currentWave);
            currentStage = null;
            currentWave.clear();
            currentDraws.clear();
            currentCounts.clear();
            stage.dispatchIndependentBatch(wave);
        }

        @Override
        public void close() {
            LumenGpu.assertOnRenderThread();
            if (closed) return;
            closed = true;
            try {
                flush();
            } finally {
                if (activeBatch == this) {
                    activeBatch = parent;
                }
            }
        }
    }

    /** Opens a render-thread batching scope for independent indirect-draw preparation dispatches. */
    public static BatchScope beginBatch() {
        LumenGpu.assertOnRenderThread();
        if (activeBatch != null) {
            activeBatch.flush();
        }
        BatchScope scope = new BatchScope(activeBatch);
        activeBatch = scope;
        return scope;
    }

    /** Pre-allocates pooled indirect-draw task and command buffers ahead of first sprite or mesh render. */
    public static void prewarm(NiagaraGpuPrograms programs) {
        prewarm(programs, false);
    }

    public static void prewarm(NiagaraGpuPrograms programs, boolean includePostOpaque) {
        LumenGpu.assertOnRenderThread();
        if (programs == null) return;
        programs.drawIndirect();
        programs.bufferPool().prewarmIndirectDraws(includePostOpaque ? 48 : 32);
    }

    private final NiagaraGpuComputeStage stage;
    private final NiagaraGpuBufferPool pool;
    private final LumenGpuBuffer task;
    private final LumenGpuBuffer command;
    private final StorageSlot[] storageSlots;
    private boolean closed;

    public NiagaraGpuIndirectDraw(String name, NiagaraGpuPrograms programs) {
        LumenGpu.assertOnRenderThread();
        stage = programs.drawIndirect();
        pool = programs.bufferPool();
        var slots = new java.util.ArrayList<StorageSlot>(4);
        for (ShaderBinding binding : stage.shader().bindings()) {
            if (!(binding instanceof ShaderBinding.StorageBuffer storage)) continue;
            int role = switch (storage.name()) {
                case "TaskInfos" -> ROLE_TASK_INFOS;
                case "CulledInstanceCounts" -> ROLE_CULLED_COUNTS;
                case "RWInstanceCounts" -> ROLE_INSTANCE_COUNTS;
                case "RWDrawIndirectArgs" -> ROLE_DRAW_ARGS;
                default -> throw new IllegalArgumentException("Unknown Niagara indirect draw buffer " + storage.name());
            };
            slots.add(new StorageSlot(storage.name(), storage.access(), role));
        }
        storageSlots = slots.toArray(StorageSlot[]::new);
        LumenGpuBuffer taskBuffer = null, commandBuffer = null;
        try {
            taskBuffer = pool.acquireIndirectTask(name + ".DrawTask");
            commandBuffer = pool.acquireIndirectCommand(name + ".DrawCommand");
            task = taskBuffer;
            command = commandBuffer;
        } catch (RuntimeException | Error error) {
            if (commandBuffer != null) pool.releaseIndirectCommand(commandBuffer);
            if (taskBuffer != null) pool.releaseIndirectTask(taskBuffer);
            throw error;
        }
    }

    /** Instance prewarm hook; task and command buffers are already acquired from the pool at construction. */
    public void prewarm() {
        LumenGpu.assertOnRenderThread();
    }

    public LumenGpuBufferSlice prepare(LumenCommandEncoder encoder, NiagaraGpuParticleView particles, int indicesPerInstance,
                                  int firstIndex, @Nullable LumenGpuBufferSlice culledCounts, int culledOffset,
                                  boolean stereo, boolean postOpaque) {
        LumenGpu.assertOnRenderThread();
        if (closed) throw new IllegalStateException("Niagara indirect draw is closed");
        if (indicesPerInstance < 0 || firstIndex < 0 || culledCounts != null
                && (culledOffset < 0 || ((long)culledOffset + 1) * Integer.BYTES > culledCounts.length()))
            throw new IllegalArgumentException("Invalid Niagara indirect draw task");
        BatchScope batch = activeBatch;
        if (batch != null && batch.containsDraw(this)) {
            batch.flush();
        }
        int flags = (culledCounts == null ? 0 : 1) | (stereo ? 2 : 0) | (postOpaque ? 4 : 0);
        int countOffset = culledCounts == null ? particles.currentCountOffset() : culledOffset;
        LumenGpuBufferSlice taskUpload;
        try (var upload = encoder.transientMemory().allocateGpuMapped(5L * Integer.BYTES, Integer.BYTES, LumenGpuBuffer.USAGE_COPY_SRC)) {
            upload.data().order(ByteOrder.nativeOrder()).putInt(0).putInt(countOffset)
                    .putInt(indicesPerInstance).putInt(firstIndex).putInt(flags);
            taskUpload = upload.slice();
        }
        LumenGpuBufferSlice taskSlice = task.slice();
        LumenGpuBufferSlice commandSlice = command.slice();
        encoder.copyToBuffer(taskUpload, taskSlice);
        ComputeBindings.Builder bindings = ComputeBindings.builder();
        for (StorageSlot slot : storageSlots) {
            LumenGpuBufferSlice slice = switch (slot.role()) {
                case ROLE_TASK_INFOS -> taskSlice;
                case ROLE_CULLED_COUNTS -> culledCounts == null ? particles.countBuffer() : culledCounts;
                case ROLE_INSTANCE_COUNTS -> particles.countBuffer();
                case ROLE_DRAW_ARGS -> commandSlice;
                default -> throw new IllegalStateException();
            };
            bindings.storage(slot.name(), slice, slot.access());
        }
        if (batch != null) {
            ComputeKernel.Dispatch dispatch = stage.prepareDispatch(encoder, bindings,
                    name -> name.equals("TaskCount") ? SINGLE_TASK_COUNT : null, 1, 1, 1);
            LumenGpuBufferSlice instanceCounts = particles.countBuffer();
            CountKey rwCountKey = new CountKey(instanceCounts.buffer(), instanceCounts.offset(), countOffset);
            CountKey particleCountKey = countOffset == particles.currentCountOffset()
                    ? rwCountKey
                    : new CountKey(instanceCounts.buffer(), instanceCounts.offset(), particles.currentCountOffset());
            CountKey culledCountKey = culledCounts == null
                    ? null
                    : new CountKey(culledCounts.buffer(), culledCounts.offset(), culledOffset);
            batch.enqueue(this, stage, dispatch, rwCountKey, particleCountKey, culledCountKey);
        } else {
            stage.dispatch(encoder, bindings, name -> name.equals("TaskCount") ? SINGLE_TASK_COUNT : null, 1, 1, 1);
        }
        return commandSlice;
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        if (closed) return;
        if (activeBatch != null && activeBatch.containsDraw(this)) {
            activeBatch.flush();
        }
        closed = true;
        pool.releaseIndirectCommand(command);
        pool.releaseIndirectTask(task);
    }
}
