package com.kltyton.lumenfx.gpu.buffer;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** Auto-growing sequential index buffer for QUADS and LINES topologies across all GPU backends. */
public final class LumenAutoIndexBuffer implements AutoCloseable {
    private final LumenPrimitiveTopology topology;
    private @Nullable LumenGpuBuffer buffer;
    private LumenIndexType type = LumenIndexType.SHORT;
    private int indexCount;

    public LumenAutoIndexBuffer(LumenPrimitiveTopology topology) {
        this.topology = topology;
    }

    public boolean hasStorage(int requiredIndices) {
        return buffer != null && !buffer.isClosed() && requiredIndices <= indexCount;
    }

    public LumenIndexType type() {
        return type;
    }

    public LumenGpuBuffer getBuffer(int requiredIndices) {
        if (hasStorage(requiredIndices)) {
            return buffer;
        }
        int primitives = Math.max(16, (requiredIndices + 5) / 6);
        int nextCount = primitives * 6;
        int maxVertex = primitives * 4 - 1;
        LumenIndexType nextType = LumenIndexType.least(maxVertex);
        int bytes = nextCount * nextType.bytes;
        ByteBuffer data = MemoryUtil.memAlloc(bytes).order(ByteOrder.LITTLE_ENDIAN);
        try {
            if (nextType == LumenIndexType.SHORT) {
                for (int p = 0; p < primitives; p++) {
                    int base = p * 4;
                    data.putShort((short) base).putShort((short) (base + 1)).putShort((short) (base + 2));
                    data.putShort((short) (base + 2)).putShort((short) (base + 3)).putShort((short) base);
                }
            } else {
                for (int p = 0; p < primitives; p++) {
                    int base = p * 4;
                    data.putInt(base).putInt(base + 1).putInt(base + 2);
                    data.putInt(base + 2).putInt(base + 3).putInt(base);
                }
            }
            data.flip();
            LumenGpuBuffer replacement = LumenGpu.getDevice().createBuffer(
                    () -> "LumenFX sequential indices (" + topology + ")",
                    LumenGpuBuffer.USAGE_INDEX | LumenGpuBuffer.USAGE_COPY_DST, data);
            if (buffer != null) buffer.close();
            buffer = replacement;
            type = nextType;
            indexCount = nextCount;
            return buffer;
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    @Override
    public void close() {
        if (buffer != null) {
            buffer.close();
            buffer = null;
        }
        indexCount = 0;
    }
}
