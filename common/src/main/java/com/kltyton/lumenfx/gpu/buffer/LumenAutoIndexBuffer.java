package com.kltyton.lumenfx.gpu.buffer;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

/** Auto-growing sequential index buffer across all GPU backends (quad triangulation for QUADS, identity indices otherwise). */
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

    public static void fillIndices(LumenPrimitiveTopology topology, ByteBuffer data, int indexCount, LumenIndexType indexType) {
        if (indexCount < 0) {
            throw new IllegalArgumentException("indexCount must be non-negative: " + indexCount);
        }
        if (topology == LumenPrimitiveTopology.QUADS) {
            if (indexCount % 6 != 0) {
                throw new IllegalArgumentException("QUADS indexCount must be a multiple of 6: " + indexCount);
            }
            int primitives = indexCount / 6;
            if (indexType == LumenIndexType.SHORT) {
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
            return;
        }
        if (indexType == LumenIndexType.SHORT) {
            for (int i = 0; i < indexCount; i++) {
                data.putShort((short) i);
            }
        } else {
            for (int i = 0; i < indexCount; i++) {
                data.putInt(i);
            }
        }
    }

    public LumenGpuBuffer getBuffer(int requiredIndices) {
        if (hasStorage(requiredIndices)) {
            return buffer;
        }
        int nextCount;
        int maxVertex;
        if (topology == LumenPrimitiveTopology.QUADS) {
            int primitives = Math.max(16, (requiredIndices + 5) / 6);
            nextCount = primitives * 6;
            maxVertex = primitives * 4 - 1;
        } else {
            int groups = Math.max(16, (Math.max(1, requiredIndices) + 5) / 6);
            nextCount = groups * 6;
            maxVertex = nextCount - 1;
        }
        LumenIndexType nextType = LumenIndexType.least(maxVertex);
        int bytes = nextCount * nextType.bytes;
        ByteBuffer data = MemoryUtil.memAlloc(bytes).order(ByteOrder.LITTLE_ENDIAN);
        try {
            fillIndices(topology, data, nextCount, nextType);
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
