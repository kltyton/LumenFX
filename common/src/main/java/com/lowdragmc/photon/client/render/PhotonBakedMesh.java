/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryUtil;

/**
 * Off-heap baked vertex payload for Photon CPU-baked particle geometry.
 * Replaces MC 26.2 {@code MeshData} + {@code ByteBufferBuilder} across all Minecraft versions.
 */
public final class PhotonBakedMesh implements AutoCloseable {
    private ByteBuffer buffer;
    private final LumenPrimitiveTopology topology;
    private final int vertexCount;
    private final int indexCount;
    private final int stride;
    private boolean closed;

    PhotonBakedMesh(ByteBuffer buffer, LumenPrimitiveTopology topology, int vertexCount, int stride) {
        this.buffer = buffer;
        this.topology = topology;
        this.vertexCount = vertexCount;
        this.indexCount = topology == LumenPrimitiveTopology.QUADS ? (vertexCount / 4) * 6 : vertexCount;
        this.stride = stride;
    }

    public ByteBuffer vertexBuffer() {
        return buffer;
    }

    public LumenPrimitiveTopology primitiveTopology() {
        return topology;
    }

    public int vertexCount() {
        return vertexCount;
    }

    public int indexCount() {
        return indexCount;
    }

    public int stride() {
        return stride;
    }

    @Override
    public void close() {
        if (!closed && buffer != null) {
            closed = true;
            MemoryUtil.memFree(buffer);
            buffer = null;
        }
    }
}
