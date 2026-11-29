package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import java.nio.ByteBuffer;
import java.util.List;

/** Per-frame fenced transient ring allocator for staging & GPU-visible temporary uploads. */
public interface LumenTransientMemory {
    default ByteBuffer allocateCpu(long size, long alignment) {
        return allocateCpu(size, alignment, 0L, 0L);
    }

    ByteBuffer allocateCpu(long size, long alignment, long unusedA, long unusedB);

    default LumenGpuBufferSlice.MappedView allocateStaging(long size, long alignment, int usage) {
        return allocateStaging(size, alignment, usage, 0L, 0L);
    }

    LumenGpuBufferSlice.MappedView allocateStaging(long size, long alignment, int usage, long unusedA, long unusedB);

    default LumenGpuBufferSlice allocateGpu(long size, long alignment, int usage) {
        return allocateGpu(size, alignment, usage, 0L, 0L);
    }

    LumenGpuBufferSlice allocateGpu(long size, long alignment, int usage, long unusedA, long unusedB);

    default LumenGpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, int usage) {
        return allocateGpuMapped(size, alignment, usage, 0L, 0L);
    }

    LumenGpuBufferSlice.MappedView allocateGpuMapped(long size, long alignment, int usage, long unusedA, long unusedB);

    default LumenGpuBufferSlice uploadStaging(ByteBuffer data, long alignment, int usage) {
        return uploadStaging(List.of(data), alignment, usage, 0L, 0L);
    }

    default LumenGpuBufferSlice uploadStaging(List<ByteBuffer> buffers, long alignment, int usage) {
        return uploadStaging(buffers, alignment, usage, 0L, 0L);
    }

    LumenGpuBufferSlice uploadStaging(List<ByteBuffer> buffers, long alignment, int usage, long unusedA, long unusedB);

    default LumenGpuBufferSlice uploadGpu(ByteBuffer data, long alignment, int usage) {
        return uploadGpu(List.of(data), alignment, usage, 0L, 0L);
    }

    default LumenGpuBufferSlice uploadGpu(List<ByteBuffer> buffers, long alignment, int usage) {
        return uploadGpu(buffers, alignment, usage, 0L, 0L);
    }

    LumenGpuBufferSlice uploadGpu(List<ByteBuffer> buffers, long alignment, int usage, long unusedA, long unusedB);

    List<LumenGpuBufferSlice> multiUploadStaging(List<ByteBuffer> buffers, long alignment, int usage);

    List<LumenGpuBufferSlice> multiUploadGpu(List<ByteBuffer> buffers, long alignment, int usage);
}
