package com.kltyton.lumenfx.client.render.niagara.gpu;

import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Render-thread pool for Niagara GPU count-readback staging buffers and particle storage buffers.
 *
 * <p>Reuse boundary: strictly scoped to one graphics device ({@link LumenGpuDevice#nativeHandle()})
 * and one {@link NiagaraGpuPrograms} resource generation. All recycled buffers wait for a GPU fence
 * ({@link LumenGpu#queueFencedTask}) when potentially in-flight before re-entering the pool, and
 * {@link #close()} releases all pooled buffers (and causes any late-fenced returns to close
 * immediately) on resource reload, device reset, or render-resource teardown.
 */
public final class NiagaraGpuBufferPool implements AutoCloseable {
    public static final int READBACK_USAGE = LumenGpuBuffer.USAGE_MAP_READ | LumenGpuBuffer.USAGE_COPY_DST;
    public static final int PARTICLE_DATA_USAGE = ComputeUsage.storageBuffer(
            LumenGpuBuffer.USAGE_COPY_SRC | LumenGpuBuffer.USAGE_COPY_DST | LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER);
    public static final int INDIRECT_TASK_USAGE = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST);
    public static final int INDIRECT_COMMAND_USAGE = ComputeUsage.storageBuffer(
            LumenGpuBuffer.USAGE_COPY_DST | LumenGpuBuffer.USAGE_INDIRECT_PARAMETERS | LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER);
    public static final long INDIRECT_BUFFER_BYTES = 5L * Integer.BYTES;
    public static final int COUNTS_USAGE = ComputeUsage.storageBuffer(
            LumenGpuBuffer.USAGE_COPY_DST | LumenGpuBuffer.USAGE_COPY_SRC);
    public static final long COUNTS_BUFFER_BYTES = (NiagaraGpuParticleBuffers.DATA_BUFFERS + 1L) * Integer.BYTES;

    static final int DEFAULT_MAX_READBACK_BUFFERS = 48;
    static final int DEFAULT_MAX_PARTICLE_BUFFERS = 160;
    static final int DEFAULT_MAX_INDIRECT_BUFFERS = 64;
    static final int DEFAULT_MAX_COUNTS_BUFFERS = 64;
    static final long DEFAULT_MAX_PARTICLE_BYTES = 32L * 1024L * 1024L;

    private final Object deviceHandle;
    private final int maxReadbackBuffers;
    private final int maxParticleBuffers;
    private final int maxIndirectBuffers;
    private final int maxCountsBuffers;
    private final long maxParticleBytes;
    private final ArrayDeque<LumenGpuBuffer> freeReadbacks = new ArrayDeque<>();
    private final ArrayDeque<LumenGpuBuffer> freeIndirectTasks = new ArrayDeque<>();
    private final ArrayDeque<LumenGpuBuffer> freeIndirectCommands = new ArrayDeque<>();
    private final ArrayDeque<LumenGpuBuffer> freeCounts = new ArrayDeque<>();
    private final Map<Long, ArrayDeque<LumenGpuBuffer>> freeParticleData = new HashMap<>();
    private int pooledParticleCount;
    private long pooledParticleBytes;
    private boolean closed;

    public NiagaraGpuBufferPool() {
        this(DEFAULT_MAX_READBACK_BUFFERS, DEFAULT_MAX_PARTICLE_BUFFERS, DEFAULT_MAX_PARTICLE_BYTES);
    }

    NiagaraGpuBufferPool(int maxReadbackBuffers, int maxParticleBuffers, long maxParticleBytes) {
        LumenGpu.assertOnRenderThread();
        this.deviceHandle = LumenGpu.getDevice().nativeHandle();
        this.maxReadbackBuffers = Math.max(0, maxReadbackBuffers);
        this.maxParticleBuffers = Math.max(0, maxParticleBuffers);
        this.maxIndirectBuffers = DEFAULT_MAX_INDIRECT_BUFFERS;
        this.maxCountsBuffers = DEFAULT_MAX_COUNTS_BUFFERS;
        this.maxParticleBytes = Math.max(0L, maxParticleBytes);
    }

    /** Pre-allocates per-emitter live-count storage buffers so emitter activation avoids synchronous allocations. */
    public void prewarmCounts(int count) {
        LumenGpu.assertOnRenderThread();
        if (closed || !matchesCurrentDevice()) return;
        int limit = Math.min(Math.max(0, count), maxCountsBuffers);
        LumenGpuDevice device = LumenGpu.getDevice();
        while (freeCounts.size() < limit) {
            int slot = freeCounts.size();
            freeCounts.addLast(device.createBuffer(() -> "Niagara.Pool.Counts" + slot,
                    COUNTS_USAGE, COUNTS_BUFFER_BYTES));
        }
    }

    public LumenGpuBuffer acquireCounts(String label, long bytes) {
        LumenGpu.assertOnRenderThread();
        if (closed) throw new IllegalStateException("Niagara GPU buffer pool is closed");
        if (bytes <= 0L) throw new IllegalArgumentException("Non-positive Niagara counts buffer size: " + bytes);
        long profStart = NiagaraRuntimeProfiler.begin();
        LumenGpuBuffer reused = bytes == COUNTS_BUFFER_BYTES && matchesCurrentDevice() ? pollLive(freeCounts) : null;
        if (reused != null) {
            NiagaraRuntimeProfiler.record("NiagaraGpuBufferPool.counts", label, "counts:" + bytes + "B", profStart, true);
            return reused;
        }
        LumenGpuBuffer created = LumenGpu.getDevice().createBuffer(() -> label, COUNTS_USAGE, bytes);
        NiagaraRuntimeProfiler.record("NiagaraGpuBufferPool.counts", label, "counts:" + bytes + "B", profStart, false);
        return created;
    }

    public void releaseCounts(LumenGpuBuffer buffer) {
        LumenGpu.assertOnRenderThread();
        Objects.requireNonNull(buffer, "buffer");
        if (buffer.isClosed()) return;
        if (closed) {
            LumenGpu.queueFencedTask(() -> closeQuietly(buffer));
            return;
        }
        LumenGpu.queueFencedTask(() -> {
            if (buffer.isClosed()) return;
            if (closed || !matchesCurrentDevice()
                    || buffer.size() != COUNTS_BUFFER_BYTES
                    || freeCounts.size() >= maxCountsBuffers) {
                closeQuietly(buffer);
                return;
            }
            freeCounts.addLast(buffer);
        });
    }

    /** Pre-allocates indirect-draw task and command buffers so first sprite/mesh renders avoid VMA allocations. */
    public void prewarmIndirectDraws(int targetCount) {
        LumenGpu.assertOnRenderThread();
        if (closed || !matchesCurrentDevice()) return;
        int limit = Math.min(Math.max(0, targetCount), maxIndirectBuffers);
        LumenGpuDevice device = LumenGpu.getDevice();
        while (freeIndirectTasks.size() < limit) {
            int slot = freeIndirectTasks.size();
            freeIndirectTasks.addLast(device.createBuffer(() -> "Niagara.Pool.DrawTask" + slot,
                    INDIRECT_TASK_USAGE, INDIRECT_BUFFER_BYTES));
        }
        while (freeIndirectCommands.size() < limit) {
            int slot = freeIndirectCommands.size();
            freeIndirectCommands.addLast(device.createBuffer(() -> "Niagara.Pool.DrawCommand" + slot,
                    INDIRECT_COMMAND_USAGE, INDIRECT_BUFFER_BYTES));
        }
    }

    public LumenGpuBuffer acquireIndirectTask(String label) {
        LumenGpu.assertOnRenderThread();
        if (closed) throw new IllegalStateException("Niagara GPU buffer pool is closed");
        LumenGpuBuffer reused = matchesCurrentDevice() ? pollLive(freeIndirectTasks) : null;
        if (reused != null) return reused;
        return LumenGpu.getDevice().createBuffer(() -> label, INDIRECT_TASK_USAGE, INDIRECT_BUFFER_BYTES);
    }

    public LumenGpuBuffer acquireIndirectCommand(String label) {
        LumenGpu.assertOnRenderThread();
        if (closed) throw new IllegalStateException("Niagara GPU buffer pool is closed");
        LumenGpuBuffer reused = matchesCurrentDevice() ? pollLive(freeIndirectCommands) : null;
        if (reused != null) return reused;
        return LumenGpu.getDevice().createBuffer(() -> label, INDIRECT_COMMAND_USAGE, INDIRECT_BUFFER_BYTES);
    }

    public void releaseIndirectTask(LumenGpuBuffer buffer) {
        releaseIndirect(buffer, freeIndirectTasks);
    }

    public void releaseIndirectCommand(LumenGpuBuffer buffer) {
        releaseIndirect(buffer, freeIndirectCommands);
    }

    private void releaseIndirect(LumenGpuBuffer buffer, ArrayDeque<LumenGpuBuffer> target) {
        LumenGpu.assertOnRenderThread();
        Objects.requireNonNull(buffer, "buffer");
        if (buffer.isClosed()) return;
        if (closed) {
            LumenGpu.queueFencedTask(() -> closeQuietly(buffer));
            return;
        }
        LumenGpu.queueFencedTask(() -> {
            if (buffer.isClosed()) return;
            if (closed || !matchesCurrentDevice() || target.size() >= maxIndirectBuffers) {
                closeQuietly(buffer);
                return;
            }
            target.addLast(buffer);
        });
    }

    /** Pre-allocates readback staging slots so VMA allocates the readback heap during load/prewarm. */
    public void prewarmReadbacks(int targetCount) {
        LumenGpu.assertOnRenderThread();
        if (closed || !matchesCurrentDevice()) return;
        int limit = Math.min(Math.max(0, targetCount), maxReadbackBuffers);
        LumenGpuDevice device = LumenGpu.getDevice();
        while (freeReadbacks.size() < limit) {
            int slot = freeReadbacks.size();
            freeReadbacks.addLast(device.createBuffer(() -> "Niagara.Pool.CountReadback" + slot,
                    READBACK_USAGE, Integer.BYTES));
        }
    }

    /** Pre-allocates exact-byte-size particle storage buffers up to the requested per-size count. */
    public void prewarmParticleData(long bytes, int targetCount) {
        LumenGpu.assertOnRenderThread();
        if (closed || bytes <= 0L || targetCount <= 0 || !matchesCurrentDevice()) return;
        ArrayDeque<LumenGpuBuffer> bucket = freeParticleData.computeIfAbsent(bytes, ignored -> new ArrayDeque<>());
        LumenGpuDevice device = LumenGpu.getDevice();
        while (bucket.size() < targetCount
                && pooledParticleCount < maxParticleBuffers
                && pooledParticleBytes + bytes <= maxParticleBytes) {
            int slot = bucket.size();
            LumenGpuBuffer buffer = device.createBuffer(() -> "Niagara.Pool.ParticleData." + bytes + "." + slot,
                    PARTICLE_DATA_USAGE, bytes);
            bucket.addLast(buffer);
            pooledParticleCount++;
            pooledParticleBytes += bytes;
        }
        if (bucket.isEmpty()) freeParticleData.remove(bytes);
    }

    public LumenGpuBuffer acquireReadback(String label, String emitter) {
        LumenGpu.assertOnRenderThread();
        if (closed) throw new IllegalStateException("Niagara GPU buffer pool is closed");
        long profStart = NiagaraRuntimeProfiler.begin();
        LumenGpuBuffer reused = matchesCurrentDevice() ? pollLive(freeReadbacks) : null;
        if (reused != null) {
            NiagaraRuntimeProfiler.record("NiagaraGpuBufferPool.readback", emitter, "readback:4B", profStart, true);
            return reused;
        }
        LumenGpuBuffer created = LumenGpu.getDevice().createBuffer(() -> label, READBACK_USAGE, Integer.BYTES);
        NiagaraRuntimeProfiler.record("NiagaraGpuBufferPool.readback", emitter, "readback:4B", profStart, false);
        return created;
    }

    public void releaseReadback(LumenGpuBuffer buffer, boolean inFlight) {
        LumenGpu.assertOnRenderThread();
        Objects.requireNonNull(buffer, "buffer");
        if (buffer.isClosed()) return;
        if (closed) {
            if (inFlight) LumenGpu.queueFencedTask(() -> closeQuietly(buffer));
            else closeQuietly(buffer);
            return;
        }
        if (inFlight) {
            LumenGpu.queueFencedTask(() -> returnReadback(buffer));
        } else {
            returnReadback(buffer);
        }
    }

    private void returnReadback(LumenGpuBuffer buffer) {
        if (buffer.isClosed()) return;
        if (closed || !matchesCurrentDevice() || freeReadbacks.size() >= maxReadbackBuffers) {
            closeQuietly(buffer);
            return;
        }
        freeReadbacks.addLast(buffer);
    }

    public LumenGpuBuffer acquireParticleData(String label, long bytes, String emitter) {
        LumenGpu.assertOnRenderThread();
        if (closed) throw new IllegalStateException("Niagara GPU buffer pool is closed");
        if (bytes <= 0L) throw new IllegalArgumentException("Non-positive Niagara particle buffer size: " + bytes);
        long profStart = NiagaraRuntimeProfiler.begin();
        LumenGpuBuffer reused = null;
        if (matchesCurrentDevice()) {
            ArrayDeque<LumenGpuBuffer> bucket = freeParticleData.get(bytes);
            if (bucket != null) {
                while (!bucket.isEmpty()) {
                    LumenGpuBuffer candidate = bucket.pollFirst();
                    pooledParticleCount--;
                    pooledParticleBytes -= bytes;
                    if (candidate != null && !candidate.isClosed()) {
                        reused = candidate;
                        break;
                    }
                }
                if (bucket.isEmpty()) freeParticleData.remove(bytes);
            }
        }
        String cacheKey = "storage:" + bytes + "B";
        if (reused != null) {
            NiagaraRuntimeProfiler.record("NiagaraGpuBufferPool.particleData", emitter, cacheKey, profStart, true);
            return reused;
        }
        LumenGpuBuffer created = LumenGpu.getDevice().createBuffer(() -> label, PARTICLE_DATA_USAGE, bytes);
        NiagaraRuntimeProfiler.record("NiagaraGpuBufferPool.particleData", emitter, cacheKey, profStart, false);
        return created;
    }

    public void releaseParticleData(LumenGpuBuffer buffer, long bytes) {
        LumenGpu.assertOnRenderThread();
        Objects.requireNonNull(buffer, "buffer");
        if (buffer.isClosed()) return;
        if (closed) {
            closeQuietly(buffer);
            return;
        }
        LumenGpu.queueFencedTask(() -> returnParticleData(buffer, bytes));
    }

    private void returnParticleData(LumenGpuBuffer buffer, long bytes) {
        if (buffer.isClosed()) return;
        if (closed || !matchesCurrentDevice()
                || pooledParticleCount >= maxParticleBuffers
                || pooledParticleBytes + bytes > maxParticleBytes) {
            closeQuietly(buffer);
            return;
        }
        freeParticleData.computeIfAbsent(bytes, ignored -> new ArrayDeque<>()).addLast(buffer);
        pooledParticleCount++;
        pooledParticleBytes += bytes;
    }

    private boolean matchesCurrentDevice() {
        LumenGpuDevice current = LumenGpu.tryGetDevice();
        return current != null && current.nativeHandle() == deviceHandle;
    }

    private static LumenGpuBuffer pollLive(ArrayDeque<LumenGpuBuffer> queue) {
        while (!queue.isEmpty()) {
            LumenGpuBuffer candidate = queue.pollFirst();
            if (candidate != null && !candidate.isClosed()) return candidate;
        }
        return null;
    }

    private static void closeQuietly(LumenGpuBuffer buffer) {
        if (!buffer.isClosed()) buffer.close();
    }

    int pooledReadbackCount() { return freeReadbacks.size(); }
    int pooledIndirectTaskCount() { return freeIndirectTasks.size(); }
    int pooledIndirectCommandCount() { return freeIndirectCommands.size(); }
    int pooledCountsCount() { return freeCounts.size(); }
    int pooledParticleCount() { return pooledParticleCount; }
    long pooledParticleBytes() { return pooledParticleBytes; }
    boolean isClosed() { return closed; }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        if (closed) return;
        closed = true;
        while (!freeReadbacks.isEmpty()) {
            closeQuietly(freeReadbacks.pollFirst());
        }
        while (!freeIndirectTasks.isEmpty()) {
            closeQuietly(freeIndirectTasks.pollFirst());
        }
        while (!freeIndirectCommands.isEmpty()) {
            closeQuietly(freeIndirectCommands.pollFirst());
        }
        while (!freeCounts.isEmpty()) {
            closeQuietly(freeCounts.pollFirst());
        }
        for (var bucket : freeParticleData.values()) {
            while (!bucket.isEmpty()) {
                closeQuietly(bucket.pollFirst());
            }
        }
        freeParticleData.clear();
        pooledParticleCount = 0;
        pooledParticleBytes = 0L;
    }
}
