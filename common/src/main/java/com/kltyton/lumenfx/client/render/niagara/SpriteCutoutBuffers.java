package com.kltyton.lumenfx.client.render.niagara;

import com.kltyton.lumenfx.effect.render.SpriteCutout;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteOrder;

/** Immutable cutout UVs and reusable four/eight-vertex triangle indices. */
public final class SpriteCutoutBuffers implements AutoCloseable {
    private final LumenGpuBuffer coordinates, indices, info;

    public SpriteCutoutBuffers(LumenCommandEncoder encoder, SpriteCutout cutout) {
        LumenGpu.assertOnRenderThread();
        LumenGpuBuffer positions = null, triangles = null, parameters = null;
        try {
            float[] values = cutout.coordinates();
            long positionBytes = Math.multiplyExact((long)values.length, Float.BYTES);
            positions = LumenGpu.getDevice().createBuffer(() -> "Niagara sprite cutout UVs",
                    LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER | LumenGpuBuffer.USAGE_COPY_DST, positionBytes);
            LumenGpuBufferSlice positionUpload;
            try (var mapped = encoder.transientMemory().allocateGpuMapped(positionBytes, 4, LumenGpuBuffer.USAGE_COPY_SRC)) {
                mapped.data().order(ByteOrder.nativeOrder()).asFloatBuffer().put(values);
                positionUpload = mapped.slice();
            }
            encoder.copyToBuffer(positionUpload, positions.slice());
            int[] indexValues = cutout.verticesPerFrame() == 4 ? new int[]{0, 2, 3, 0, 1, 2}
                    : new int[]{0, 1, 2, 0, 2, 3, 0, 3, 4, 0, 4, 5, 0, 5, 6, 0, 6, 7};
            long indexBytes = (long)indexValues.length * Integer.BYTES;
            triangles = LumenGpu.getDevice().createBuffer(() -> "Niagara sprite cutout indices",
                    LumenGpuBuffer.USAGE_INDEX | LumenGpuBuffer.USAGE_COPY_DST, indexBytes);
            LumenGpuBufferSlice indexUpload;
            try (var mapped = encoder.transientMemory().allocateGpuMapped(indexBytes, 4, LumenGpuBuffer.USAGE_COPY_SRC)) {
                mapped.data().order(ByteOrder.nativeOrder()).asIntBuffer().put(indexValues);
                indexUpload = mapped.slice();
            }
            encoder.copyToBuffer(indexUpload, triangles.slice());
            parameters = LumenGpu.getDevice().createBuffer(() -> "Niagara sprite cutout parameters",
                    LumenGpuBuffer.USAGE_UNIFORM | LumenGpuBuffer.USAGE_COPY_DST, 16);
            LumenGpuBufferSlice parameterUpload;
            try (var mapped = encoder.transientMemory().allocateGpuMapped(16, 4, LumenGpuBuffer.USAGE_COPY_SRC)) {
                mapped.data().order(ByteOrder.nativeOrder()).putInt(cutout.verticesPerFrame()).putInt(cutout.frames()).putInt(0).putInt(0);
                parameterUpload = mapped.slice();
            }
            encoder.copyToBuffer(parameterUpload, parameters.slice());
            coordinates = positions; indices = triangles; info = parameters;
        } catch (RuntimeException | Error error) {
            if (parameters != null) parameters.close();
            if (triangles != null) triangles.close();
            if (positions != null) positions.close();
            throw error;
        }
    }

    public LumenGpuBuffer coordinates() { return coordinates; }
    public LumenGpuBuffer indices() { return indices; }
    public LumenGpuBuffer info() { return info; }

    @Override public void close() { info.close(); indices.close(); coordinates.close(); }
}
