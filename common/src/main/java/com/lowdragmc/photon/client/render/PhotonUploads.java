/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenStd140Builder;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenTransientMemory;
import org.lwjgl.system.MemoryUtil;

import javax.annotation.Nullable;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.function.Consumer;

/**
 * Per-frame vertex data and uniform blocks in {@link LumenTransientMemory}: every slice is fresh, so an emitter baked for
 * two views in one frame never overwrites data still to be read. Texel buffers go through {@link PhotonTexelPool}.
 */
public final class PhotonUploads {

    private static final long ALIGNMENT = 16;

    private PhotonUploads() {
    }

    private static LumenTransientMemory memory() {
        return LumenGpu.getDevice().createCommandEncoder().transientMemory();
    }

    /** A uniform block for this frame, aligned as a uniform binding requires. */
    public static LumenGpuBufferSlice block(ByteBuffer data) {
        var alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        return memory().uploadGpu(data, alignment, LumenGpuBuffer.USAGE_UNIFORM);
    }

    /** A std140 block of {@code size} bytes filled by {@code fill}, for this frame. */
    public static LumenGpuBufferSlice block(int size, Consumer<LumenStd140Builder> fill) {
        var alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var view = memory().allocateGpuMapped(size, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            var data = view.data();
            MemoryUtil.memSet(MemoryUtil.memAddress(data), 0, size);
            fill.accept(LumenStd140Builder.intoBuffer(data));
            return view.slice();
        }
    }

    public static LumenGpuBufferSlice vertices(ByteBuffer data) {
        return memory().uploadGpu(data, ALIGNMENT, LumenGpuBuffer.USAGE_VERTEX);
    }

    /** The blocks back to back in one slice. */
    public static LumenGpuBufferSlice vertices(List<ByteBuffer> blocks) {
        return memory().uploadGpu(blocks, ALIGNMENT, LumenGpuBuffer.USAGE_VERTEX);
    }

    /** Streams floating-point instance records without creating a separate CPU staging buffer. */
    public static LumenGpuBufferSlice records(LumenCommandEncoder encoder, long bytes, long alignment, int extraUsage,
                                         Consumer<FloatBuffer> fill) {
        try (var view = encoder.transientMemory().allocateGpuMapped(bytes, alignment, LumenGpuBuffer.USAGE_VERTEX | extraUsage)) {
            fill.accept(view.data().order(ByteOrder.nativeOrder()).asFloatBuffer());
            return view.slice();
        }
    }

    public static LumenGpuBufferSlice records(FloatBuffer staging) {
        return vertices(MemoryUtil.memByteBuffer(staging));
    }

    /**
     * Uploads record {@code order[i]} of {@code staging} as record {@code i}, for distance sorting. {@code order}
     * may be longer than {@code count}.
     */
    public static LumenGpuBufferSlice records(FloatBuffer staging, @Nullable int[] order, int count, int recordFloats) {
        if (order == null || recordFloats <= 0) {
            return records(staging);
        }
        var recordBytes = (long) recordFloats * Float.BYTES;
        var bytes = count * recordBytes;
        try (var view = memory().allocateGpuMapped(bytes, ALIGNMENT, LumenGpuBuffer.USAGE_VERTEX)) {
            var source = MemoryUtil.memAddress0(staging);
            var destination = MemoryUtil.memAddress(view.data());
            for (int i = 0; i < count; i++) {
                MemoryUtil.memCopy(source + order[i] * recordBytes, destination + i * recordBytes, recordBytes);
            }
            return view.slice();
        }
    }

    /** {@link #records(FloatBuffer, int[], int, int)} into a texel buffer. */
    public static LumenGpuBuffer texels(String label, FloatBuffer staging, @Nullable int[] order, int count,
                                   int recordFloats) {
        if (order == null || recordFloats <= 0) {
            return PhotonTexelPool.upload(label, MemoryUtil.memByteBuffer(staging));
        }
        var recordBytes = recordFloats * Float.BYTES;
        var scratch = MemoryUtil.memAlloc(count * recordBytes);
        try {
            var source = MemoryUtil.memAddress0(staging);
            var destination = MemoryUtil.memAddress(scratch);
            for (int i = 0; i < count; i++) {
                MemoryUtil.memCopy(source + (long) order[i] * recordBytes,
                        destination + (long) i * recordBytes, recordBytes);
            }
            return PhotonTexelPool.upload(label, scratch);
        } finally {
            MemoryUtil.memFree(scratch);
        }
    }
}
