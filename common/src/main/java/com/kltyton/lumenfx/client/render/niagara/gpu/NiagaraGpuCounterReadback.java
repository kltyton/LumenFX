package com.kltyton.lumenfx.client.render.niagara.gpu;

import com.kltyton.lumenfx.client.simulation.niagara.NiagaraInterfaces;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import com.kltyton.lumenfx.compat.LumenCollections;

/** Ordered nonblocking counter readbacks for one system data-interface instance. */
final class NiagaraGpuCounterReadback implements AutoCloseable {
    private record Pending(LumenGpuBuffer buffer, LumenGpuFence fence, long cacheEpoch) { }
    private final String name;
    private final NiagaraInterfaces.CounterState target;
    private final ArrayDeque<Pending> pending = new ArrayDeque<>();
    private boolean closed;

    NiagaraGpuCounterReadback(String name, NiagaraInterfaces.CounterState target) {
        this.name = name; this.target = target;
    }

    void submit(LumenCommandEncoder encoder, LumenGpuBufferSlice source) {
        if (closed || source.length() != Integer.BYTES) throw new IllegalArgumentException("Invalid Niagara counter readback");
        LumenGpuBuffer buffer = LumenGpu.getDevice().createBuffer(() -> name + ".CounterReadback",
                LumenGpuBuffer.USAGE_MAP_READ | LumenGpuBuffer.USAGE_COPY_DST, Integer.BYTES);
        LumenGpuFence fence = null;
        try {
            encoder.copyToBuffer(source, buffer.slice());
            fence = encoder.createFence();
            pending.addLast(new Pending(buffer, fence, target.cacheEpoch()));
        } catch (RuntimeException | Error error) {
            if (fence != null) fence.close();
            buffer.close();
            throw error;
        }
    }

    void poll() {
        while (!pending.isEmpty() && pending.peekFirst().fence().awaitCompletion(0L)) {
            Pending readback = LumenCollections.removeFirst(pending);
            try (var mapped = readback.buffer().map(true, false)) {
                target.fromGpu(mapped.data().order(ByteOrder.nativeOrder()).getInt(0), readback.cacheEpoch());
            } finally {
                readback.fence().close(); readback.buffer().close();
            }
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        for (Pending readback : pending) { readback.fence().close(); readback.buffer().close(); }
        pending.clear();
    }
}
