package com.kltyton.lumenfx.client.render.niagara.gpu.geometry;

import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.geometry.GeometryCollectionFrame;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.geometry.GeometryCollectionFrame.Buffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteOrder;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** Render-side buffers owned by each physical Geometry Collection data interface. */
public final class NiagaraGpuGeometryBuffers implements AutoCloseable {
    static final class Entry {
        private final Map<Buffer, LumenGpuBuffer> buffers = new EnumMap<>(Buffer.class);
        private @Nullable GeometryCollectionFrame frame;
        private final int count;

        Entry(String identity, GeometryCollectionFrame data, long limit) {
            count = data.count();
            try {
                for (var buffer : Buffer.values()) {
                    int bytes = data.bytes(buffer);
                    if (bytes == 0) continue;
                    if (bytes > limit) throw new IllegalArgumentException("Niagara Geometry Collection buffer exceeds storage limits: " + identity);
                    buffers.put(buffer, LumenGpu.getDevice().createBuffer(() -> identity + ".Geometry." + buffer,
                            ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST), bytes));
                }
            } catch (RuntimeException | Error failure) {
                buffers.values().forEach(LumenGpuBuffer::close);
                throw failure;
            }
        }

        @Nullable LumenGpuBufferSlice buffer(Buffer kind) {
            var buffer = buffers.get(kind);
            return buffer == null ? null : buffer.slice();
        }

        void upload(LumenCommandEncoder encoder, GeometryCollectionFrame data) {
            if (frame == data) return;
            int largest = 0;
            for (var buffer : buffers.keySet()) largest = Math.max(largest, data.bytes(buffer));
            var bytes = MemoryUtil.memAlloc(largest).order(ByteOrder.LITTLE_ENDIAN);
            try {
                for (var item : buffers.entrySet()) {
                    bytes.clear();
                    data.write(item.getKey(), bytes);
                    bytes.flip();
                    encoder.writeToBuffer(item.getValue().slice(), bytes);
                }
                frame = data;
            } finally {
                MemoryUtil.memFree(bytes);
            }
        }

        void retire() { LumenGpu.queueFencedTask(() -> buffers.values().forEach(LumenGpuBuffer::close)); }
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private final ComputeRuntime runtime;

    public NiagaraGpuGeometryBuffers(ComputeRuntime runtime) { this.runtime = runtime; }

    Entry prepare(LumenCommandEncoder encoder, String identity, GeometryCollectionFrame frame) {
        var previous = entries.get(identity);
        if (previous != null && previous.count == frame.count()) {
            previous.upload(encoder, frame);
            return previous;
        }
        var next = new Entry(identity, frame, runtime.maxStorageBufferBytes());
        try { next.upload(encoder, frame); }
        catch (RuntimeException | Error failure) { next.retire(); throw failure; }
        entries.put(identity, next);
        if (previous != null) previous.retire();
        return next;
    }

    @Override public void close() {
        entries.values().forEach(Entry::retire);
        entries.clear();
    }
}
