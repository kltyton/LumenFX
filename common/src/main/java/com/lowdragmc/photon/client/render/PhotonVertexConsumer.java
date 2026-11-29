/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import javax.annotation.Nullable;
import org.lwjgl.system.MemoryUtil;

/**
 * Direct off-heap vertex writer matching {@link PhotonPipelines#PARTICLE_FORMAT} (32 bytes/vertex:
 * Position RGB32F @0, Color RGBA8UN @12, UV0 RG32F @16, UV2 RG16S @24, Normal RGBA8SN @28).
 * Works identically on MC 1.20.1 through 26.3 without MC BufferBuilder/VertexConsumer churn.
 */
public final class PhotonVertexConsumer implements AutoCloseable {
    public static final int STRIDE = 32;
    private static final int INITIAL_BYTES = 64 * 1024;

    private final LumenPrimitiveTopology topology;
    private ByteBuffer buffer;
    private int vertexCount;
    private int currentBase = -1;
    private boolean detached;

    public PhotonVertexConsumer(LumenPrimitiveTopology topology) {
        this.topology = topology;
        this.buffer = MemoryUtil.memAlloc(INITIAL_BYTES).order(ByteOrder.nativeOrder());
    }

    private void ensureCapacity(int neededBytes) {
        if (neededBytes <= buffer.capacity()) return;
        int next = Math.max(neededBytes, buffer.capacity() * 2);
        buffer = MemoryUtil.memRealloc(buffer, next).order(ByteOrder.nativeOrder());
    }

    public PhotonVertexConsumer addVertex(float x, float y, float z) {
        int base = vertexCount * STRIDE;
        ensureCapacity(base + STRIDE);
        vertexCount++;
        currentBase = base;
        buffer.putFloat(base, x);
        buffer.putFloat(base + 4, y);
        buffer.putFloat(base + 8, z);
        // Defaults: white opaque color, (0,0) uv, full-bright light, (0,1,0) normal
        buffer.putInt(base + 12, 0xFFFFFFFF);
        buffer.putFloat(base + 16, 0f);
        buffer.putFloat(base + 20, 0f);
        buffer.putShort(base + 24, (short) 240);
        buffer.putShort(base + 26, (short) 240);
        buffer.put(base + 28, (byte) 0);
        buffer.put(base + 29, (byte) 127);
        buffer.put(base + 30, (byte) 0);
        buffer.put(base + 31, (byte) 0);
        return this;
    }

    public PhotonVertexConsumer setColor(float r, float g, float b, float a) {
        return setColor(
                clampByte((int) (r * 255.0f)),
                clampByte((int) (g * 255.0f)),
                clampByte((int) (b * 255.0f)),
                clampByte((int) (a * 255.0f)));
    }

    public PhotonVertexConsumer setColor(int r, int g, int b, int a) {
        if (currentBase >= 0) {
            buffer.put(currentBase + 12, (byte) clampByte(r));
            buffer.put(currentBase + 13, (byte) clampByte(g));
            buffer.put(currentBase + 14, (byte) clampByte(b));
            buffer.put(currentBase + 15, (byte) clampByte(a));
        }
        return this;
    }

    public PhotonVertexConsumer setColor(int argb) {
        int a = (argb >>> 24) & 0xFF;
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return setColor(r, g, b, a);
    }

    public PhotonVertexConsumer setUv(float u, float v) {
        if (currentBase >= 0) {
            buffer.putFloat(currentBase + 16, u);
            buffer.putFloat(currentBase + 20, v);
        }
        return this;
    }

    public PhotonVertexConsumer setUv2(int u, int v) {
        if (currentBase >= 0) {
            buffer.putShort(currentBase + 24, (short) u);
            buffer.putShort(currentBase + 26, (short) v);
        }
        return this;
    }

    public PhotonVertexConsumer setLight(int packedLight) {
        return setUv2(packedLight & 0xFFFF, (packedLight >>> 16) & 0xFFFF);
    }

    public PhotonVertexConsumer setNormal(float x, float y, float z) {
        if (currentBase >= 0) {
            buffer.put(currentBase + 28, normByte(x));
            buffer.put(currentBase + 29, normByte(y));
            buffer.put(currentBase + 30, normByte(z));
            buffer.put(currentBase + 31, (byte) 0);
        }
        return this;
    }

    @Nullable
    public PhotonBakedMesh build() {
        if (vertexCount == 0) return null;
        buffer.position(0).limit(vertexCount * STRIDE);
        detached = true;
        return new PhotonBakedMesh(buffer, topology, vertexCount, STRIDE);
    }

    @Override
    public void close() {
        if (!detached && buffer != null) {
            MemoryUtil.memFree(buffer);
            buffer = null;
        }
    }

    private static int clampByte(int v) {
        return v < 0 ? 0 : Math.min(v, 255);
    }

    private static byte normByte(float v) {
        float clamped = Math.max(-1.0f, Math.min(1.0f, v));
        return (byte) Math.round(clamped * 127.0f);
    }
}
