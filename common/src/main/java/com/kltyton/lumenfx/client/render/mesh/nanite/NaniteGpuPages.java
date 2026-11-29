package com.kltyton.lumenfx.client.render.mesh.nanite;

import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import org.jspecify.annotations.Nullable;

/** One resource's hierarchy and roots address the world-owned cluster buffer. */
final class NaniteGpuPages implements AutoCloseable {
    private record Transfer(LumenGpuBufferSlice source, LumenGpuBufferSlice target) { }

    private final NanitePhysicalPagePool pool;
    private final LumenGpuBuffer hierarchy, roots, assembly;

    private NaniteGpuPages(NanitePhysicalPagePool pool, LumenGpuBuffer hierarchy, LumenGpuBuffer roots, LumenGpuBuffer assembly) {
        this.pool = pool;
        this.hierarchy = hierarchy;
        this.roots = roots;
        this.assembly = assembly;
    }

    static NaniteGpuPages upload(LumenCommandEncoder encoder, NanitePhysicalPagePool pool, NaniteResidentPages source,
                                  @Nullable NaniteResidentPages previous, int rootCount) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.getDevice();
        var hierarchy = source.hierarchy();
        var roots = source.roots();
        var assembly = source.assemblyTransforms();
        long maximum = device.getDeviceInfo().limits().maxMemoryAllocationSize();
        if (hierarchy.remaining() > maximum || roots.remaining() > maximum || assembly.remaining() > maximum)
            throw new IllegalArgumentException("Nanite hierarchy or assembly exceeds the device allocation size");
        int usage = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST);
        LumenGpuBuffer hierarchyBuffer = null, rootBuffer = null, assemblyBuffer = null;
        try {
            hierarchyBuffer = device.createBuffer(() -> "LumenFX Nanite hierarchy", usage, hierarchy.remaining());
            rootBuffer = device.createBuffer(() -> "LumenFX Nanite root nodes", usage, roots.remaining());
            assemblyBuffer = device.createBuffer(() -> "LumenFX Nanite assembly transforms", usage, Math.max(16, assembly.remaining()));
            var transfers = new ArrayList<Transfer>();
            transfers.add(stage(encoder, hierarchyBuffer, 0, hierarchy));
            transfers.add(stage(encoder, rootBuffer, 0, roots));
            if (assembly.hasRemaining()) transfers.add(stage(encoder, assemblyBuffer, 0, assembly));
            for (var page : source.uploads(previous))
                transfers.add(stage(encoder, pool.buffer(), pool.byteOffset(page.sourcePage(), page.slot(), rootCount), page.data()));
            for (var transfer : transfers) encoder.copyToBuffer(transfer.source(), transfer.target());
            return new NaniteGpuPages(pool, hierarchyBuffer, rootBuffer, assemblyBuffer);
        } catch (RuntimeException | Error failure) {
            if (assemblyBuffer != null) assemblyBuffer.close();
            if (rootBuffer != null) rootBuffer.close();
            if (hierarchyBuffer != null) hierarchyBuffer.close();
            throw failure;
        }
    }

    private static Transfer stage(LumenCommandEncoder encoder, LumenGpuBuffer target, long offset, ByteBuffer data) {
        int size = data.remaining();
        LumenGpuBufferSlice copy;
        try (var staging = encoder.transientMemory().allocateGpuMapped(size, Integer.BYTES, LumenGpuBuffer.USAGE_COPY_SRC)) {
            staging.data().put(data);
            copy = staging.slice();
        }
        return new Transfer(copy, target.slice(offset, size));
    }

    LumenGpuBuffer pages() { return pool.buffer(); }
    LumenGpuBuffer hierarchy() { return hierarchy; }
    LumenGpuBuffer roots() { return roots; }
    LumenGpuBuffer assembly() { return assembly; }
    int streamingSlots() { return pool.streamingSlots(); }

    @Override public void close() {
        try { assembly.close(); }
        finally {
            try { roots.close(); }
            finally { hierarchy.close(); }
        }
    }
}
