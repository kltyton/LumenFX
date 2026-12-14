package com.kltyton.lumenfx.client.render.niagara.gpu;

import com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.compat.LumenCollections;

/** Nonblocking particle-count snapshots; the GPU count remains authoritative for dispatch. */
public final class NiagaraGpuCountReadback implements AutoCloseable {
    public record Sample(long sequence, int count) { }
    private static final int SLOT_COUNT = 3;

    private static final class Slot {
        final LumenGpuBuffer buffer;
        LumenGpuFence fence;
        long sequence;
        Slot(LumenGpuBuffer buffer) { this.buffer = buffer; }
    }

    private final @Nullable NiagaraGpuBufferPool pool;
    private final ArrayDeque<Slot> free = new ArrayDeque<>();
    private final ArrayDeque<Slot> pending = new ArrayDeque<>();
    private boolean closed;

    public NiagaraGpuCountReadback(String name) {
        this(name, null);
    }

    public NiagaraGpuCountReadback(String name, @Nullable NiagaraGpuBufferPool pool) {
        LumenGpu.assertOnRenderThread();
        this.pool = pool;
        long profStart = NiagaraRuntimeProfiler.begin();
        try {
            for (int i = 0; i < SLOT_COUNT; i++) {
                String label = name + ".CountReadback" + i;
                LumenGpuBuffer buffer = pool != null
                        ? pool.acquireReadback(label, name)
                        : LumenGpu.getDevice().createBuffer(() -> label,
                                NiagaraGpuBufferPool.READBACK_USAGE, Integer.BYTES);
                free.addLast(new Slot(buffer));
            }
        } catch (RuntimeException | Error error) {
            for (Slot slot : free) releaseBuffer(slot.buffer, false);
            free.clear();
            throw error;
        }
        if (NiagaraRuntimeProfiler.ENABLED) {
            NiagaraRuntimeProfiler.recordEvent("NiagaraGpuCountReadback.<init>", name,
                    pool != null ? "pooled:3x4B" : "direct:3x4B", System.nanoTime() - profStart, pool != null);
        }
    }

    public boolean submit(LumenCommandEncoder encoder, LumenGpuBufferSlice count, long sequence) {
        LumenGpu.assertOnRenderThread();
        if (closed) throw new IllegalStateException("Niagara count readback is closed");
        if (count.length() != Integer.BYTES) throw new IllegalArgumentException("Count slice must contain one integer");
        Slot slot = free.pollFirst();
        if (slot == null) return false;
        try {
            encoder.copyToBuffer(count, slot.buffer.slice());
            slot.fence = encoder.createFence();
            slot.sequence = sequence;
            pending.addLast(slot);
            return true;
        } catch (RuntimeException | Error error) {
            slot.buffer.close();
            close();
            throw error;
        }
    }

    public @Nullable Sample poll() {
        LumenGpu.assertOnRenderThread();
        if (closed) throw new IllegalStateException("Niagara count readback is closed");
        Slot slot = pending.peekFirst();
        if (slot == null || !slot.fence.awaitCompletion(0L)) return null;
        LumenCollections.removeFirst(pending);
        int count;
        try (var mapped = slot.buffer.map(true, false)) {
            count = mapped.data().order(ByteOrder.nativeOrder()).getInt(0);
        } finally {
            slot.fence.close();
            slot.fence = null;
            free.addLast(slot);
        }
        return new Sample(slot.sequence, count);
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        if (closed) return;
        closed = true;
        for (Slot slot : pending) {
            slot.fence.close();
            releaseBuffer(slot.buffer, true);
        }
        for (Slot slot : free) releaseBuffer(slot.buffer, false);
        pending.clear();
        free.clear();
    }

    private void releaseBuffer(LumenGpuBuffer buffer, boolean inFlight) {
        if (pool != null) pool.releaseReadback(buffer, inFlight);
        else buffer.close();
    }
}
