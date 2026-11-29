package com.kltyton.lumenfx.client.render.niagara.gpu;

import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import org.jspecify.annotations.Nullable;

/** Snapshot of a particle dataset for a reader in an in-place GPU simulation stage. */
final class NiagaraGpuReaderSnapshot implements AutoCloseable {
    private final String name;
    private @Nullable NiagaraGpuDataBuffer data;
    private @Nullable LumenGpuBuffer idTable;
    private int countOffset = -1;

    NiagaraGpuReaderSnapshot(String name) { this.name = name; }

    void capture(LumenCommandEncoder encoder, NiagaraGpuParticleBuffers particles) {
        LumenGpu.assertOnRenderThread();
        NiagaraGpuDataBuffer source = particles.readerCurrentData();
        if (data == null || data.stride() != source.stride()) {
            NiagaraGpuDataBuffer replacement = new NiagaraGpuDataBuffer(name + ".ParticleReadSnapshot",
                    source.stride() - 1, particles.readerAttributes());
            if (data != null) data.close();
            data = replacement;
        }
        copy(encoder, source.floats(), data.floats());
        copy(encoder, source.integers(), data.integers());
        copy(encoder, source.halves(), data.halves());
        LumenGpuBuffer sourceIds = particles.readerIdTable();
        if (sourceIds != null) {
            if (idTable == null || idTable.size() != sourceIds.size()) {
                LumenGpuBuffer replacement = LumenGpu.getDevice().createBuffer(() -> name + ".ParticleReadIDs",
                        ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST | LumenGpuBuffer.USAGE_COPY_SRC), sourceIds.size());
                if (idTable != null) idTable.close();
                idTable = replacement;
            }
            encoder.copyToBuffer(sourceIds.slice(), idTable.slice());
        } else if (idTable != null) {
            idTable.close();
            idTable = null;
        }
        int sourceCountOffset = particles.readerCurrentCountOffset();
        countOffset = sourceCountOffset < 0 ? -1 : particles.readerSnapshotCountOffset();
        if (sourceCountOffset >= 0) {
            if (countOffset < 0) throw new IllegalStateException("Missing Niagara GPU particle-reader snapshot counter");
            var counts = particles.readerCountBuffer();
            if (sourceCountOffset != countOffset)
                encoder.copyToBuffer(counts.slice((long)sourceCountOffset * Integer.BYTES, Integer.BYTES),
                        counts.slice((long)countOffset * Integer.BYTES, Integer.BYTES));
        }
    }

    private static void copy(LumenCommandEncoder encoder, @Nullable LumenGpuBuffer source, @Nullable LumenGpuBuffer destination) {
        if (source == null && destination == null) return;
        if (source == null || destination == null || source.size() != destination.size())
            throw new IllegalStateException("Niagara GPU reader snapshot layout changed");
        encoder.copyToBuffer(source.slice(), destination.slice());
    }

    NiagaraGpuDataBuffer data() {
        if (data == null) throw new IllegalStateException("Niagara GPU reader snapshot is unavailable");
        return data;
    }
    @Nullable LumenGpuBuffer idTable() { return idTable; }
    int countOffset() { return countOffset; }

    @Override public void close() {
        if (data != null) data.close();
        if (idTable != null) idTable.close();
        data = null; idTable = null; countOffset = -1;
    }
}
