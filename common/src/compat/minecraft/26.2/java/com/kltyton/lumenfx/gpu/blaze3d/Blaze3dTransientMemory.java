package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.LumenTransientMemory;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.TransientMemory;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/** Zero-copy adapter forwarding {@link LumenTransientMemory} to MC 26.2/26.3 TransientMemory. */
public final class Blaze3dTransientMemory implements LumenTransientMemory {
    private final TransientMemory delegate;

    public Blaze3dTransientMemory(TransientMemory delegate) {
        this.delegate = delegate;
    }

    @Override
    public ByteBuffer allocateCpu(long size, long alignment, long minSize, long sizeGranularity) {
        return delegate.allocateCpu(size, alignment, minSize, sizeGranularity);
    }

    @Override
    public LumenGpuBufferSlice.MappedView allocateStaging(long size, long alignment, int usage, long minSize, long sizeGranularity) {
        return Blaze3dConversions.fromNative(delegate.allocateStaging(size, alignment, usage, minSize, sizeGranularity));
    }

    @Override
    public LumenGpuBufferSlice allocateGpu(long size, long alignment, int usage, long minSize, long sizeGranularity) {
        return Blaze3dConversions.fromNative(delegate.allocateGpu(size, alignment, usage, minSize, sizeGranularity));
    }

    @Override
    public LumenGpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, int usage, long minSize, long sizeGranularity) {
        return Blaze3dConversions.fromNative(delegate.allocateGpuMapped(size, alignment, usage, minSize, sizeGranularity));
    }

    @Override
    public LumenGpuBufferSlice uploadStaging(List<ByteBuffer> buffers, long alignment, int usage, long minSize, long sizeGranularity) {
        return Blaze3dConversions.fromNative(delegate.uploadStaging(buffers, alignment, usage, minSize, sizeGranularity));
    }

    @Override
    public LumenGpuBufferSlice uploadGpu(List<ByteBuffer> buffers, long alignment, int usage, long minSize, long sizeGranularity) {
        return Blaze3dConversions.fromNative(delegate.uploadGpu(buffers, alignment, usage, minSize, sizeGranularity));
    }

    @Override
    public List<LumenGpuBufferSlice> multiUploadStaging(List<ByteBuffer> buffers, long alignment, int usage) {
        return wrapSlices(delegate.multiUploadStaging(buffers, alignment, usage));
    }

    @Override
    public List<LumenGpuBufferSlice> multiUploadGpu(List<ByteBuffer> buffers, long alignment, int usage) {
        return wrapSlices(delegate.multiUploadGpu(buffers, alignment, usage));
    }

    private static List<LumenGpuBufferSlice> wrapSlices(List<GpuBufferSlice> slices) {
        List<LumenGpuBufferSlice> out = new ArrayList<>(slices.size());
        for (int i = 0; i < slices.size(); i++) {
            out.add(Blaze3dConversions.fromNative(slices.get(i)));
        }
        return out;
    }
}
