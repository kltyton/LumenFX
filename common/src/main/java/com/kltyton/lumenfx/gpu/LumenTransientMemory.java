package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import java.nio.ByteBuffer;
import java.util.List;

/** Per-frame fenced transient ring allocator for staging & GPU-visible temporary uploads. */
public interface LumenTransientMemory {
    default ByteBuffer allocateCpu(long size, long alignment) {
        return allocateCpu(size, alignment, size, 1L);
    }

    ByteBuffer allocateCpu(long size, long alignment, long minSize, long sizeGranularity);

    default LumenGpuBufferSlice.MappedView allocateStaging(long size, long alignment, int usage) {
        return allocateStaging(size, alignment, usage, size, 1L);
    }

    LumenGpuBufferSlice.MappedView allocateStaging(long size, long alignment, int usage, long minSize, long sizeGranularity);

    default LumenGpuBufferSlice allocateGpu(long size, long alignment, int usage) {
        return allocateGpu(size, alignment, usage, size, 1L);
    }

    LumenGpuBufferSlice allocateGpu(long size, long alignment, int usage, long minSize, long sizeGranularity);

    default LumenGpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, int usage) {
        return allocateGpuMapped(size, alignment, usage, size, 1L);
    }

    LumenGpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, int usage, long minSize, long sizeGranularity);

    default LumenGpuBufferSlice uploadStaging(ByteBuffer data, long alignment, int usage) {
        return uploadStaging(List.of(data), alignment, usage, data.remaining(), 1L);
    }

    default LumenGpuBufferSlice uploadStaging(List<ByteBuffer> buffers, long alignment, int usage) {
        long total = 0L;
        for (ByteBuffer buffer : buffers) total += buffer.remaining();
        return uploadStaging(buffers, alignment, usage, total, 1L);
    }

    LumenGpuBufferSlice uploadStaging(List<ByteBuffer> buffers, long alignment, int usage, long minSize, long sizeGranularity);

    default LumenGpuBufferSlice uploadGpu(ByteBuffer data, long alignment, int usage) {
        return uploadGpu(List.of(data), alignment, usage, data.remaining(), 1L);
    }

    default LumenGpuBufferSlice uploadGpu(List<ByteBuffer> buffers, long alignment, int usage) {
        long total = 0L;
        for (ByteBuffer buffer : buffers) total += buffer.remaining();
        return uploadGpu(buffers, alignment, usage, total, 1L);
    }

    LumenGpuBufferSlice uploadGpu(List<ByteBuffer> buffers, long alignment, int usage, long minSize, long sizeGranularity);

    List<LumenGpuBufferSlice> multiUploadStaging(List<ByteBuffer> buffers, long alignment, int usage);

    List<LumenGpuBufferSlice> multiUploadGpu(List<ByteBuffer> buffers, long alignment, int usage);
}
