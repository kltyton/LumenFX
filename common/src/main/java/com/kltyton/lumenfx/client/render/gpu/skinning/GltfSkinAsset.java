package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.api.client.geometry.ParticleSurface.Vertex;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.BitSet;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;

/**
 * Immutable LFSK v1 bind geometry. Load during resource preparation, without touching the graphics device.
 * All coordinates are Y-up blocks. Matrices use glTF column-major order.
 */
public final class GltfSkinAsset {
    private static final int HEADER_BYTES = 24;
    private static final int MAGIC = 0x4b53464c;
    private static final ByteOrder ORDER = ByteOrder.LITTLE_ENDIAN;
    // Shared by uploads without retaining the host's vertex stream.
    final Object topology = new Object();
    private final int[] nodeIds;
    private final ByteBuffer inverseBind;
    private final ByteBuffer examplePose;
    private final ByteBuffer vertices;
    private final ByteBuffer influences;
    private final ByteBuffer indices;

    /** Resolves namespace:path to assets/namespace/lumenfx/skins/path.lfskin. */
    public static GltfSkinAsset load(ResourceProvider resources, Identifier id) throws IOException {
        var path = Identifier.fromNamespaceAndPath(id.getNamespace(), "lumenfx/skins/" + id.getPath() + ".lfskin");
        try (var input = resources.getResourceOrThrow(path).open()) {
            return read(input);
        }
    }

    public static GltfSkinAsset read(byte[] data) throws IOException {
        return read(new ByteArrayInputStream(data));
    }

    /** Does not close the caller's stream. Counts are bounded before the first large allocation. */
    public static GltfSkinAsset read(InputStream input) throws IOException {
        byte[] header = input.readNBytes(HEADER_BYTES);
        if (header.length != HEADER_BYTES) throw new EOFException("Truncated LFSK header");
        ByteBuffer info = ByteBuffer.wrap(header).order(ORDER);
        if (info.getInt() != MAGIC || info.getInt() != 1) throw new IOException("Expected LFSK version 1");
        int vertexCount = range(info.getInt(), 1, 500_000, "vertices");
        int jointCount = range(info.getInt(), 1, 65_536, "joints");
        int influenceCount = range(info.getInt(), vertexCount, Math.min(8_000_000, vertexCount * 64), "weights");
        int indexCount = range(info.getInt(), 3, 3_000_000, "indices");
        if (indexCount % 3 != 0) throw new IOException("Incomplete LFSK triangle");
        int size = jointCount * 132 + vertexCount * 32 + influenceCount * 8 + indexCount * 4;
        ByteBuffer data = ByteBuffer.allocateDirect(size).order(ORDER);
        byte[] scratch = new byte[Math.min(size, 16384)];
        while (data.hasRemaining()) {
            int n = input.readNBytes(scratch, 0, Math.min(data.remaining(), scratch.length));
            if (n == 0) throw new EOFException("Truncated LFSK stream");
            data.put(scratch, 0, n);
        }
        if (input.read() != -1) throw new IOException("Trailing LFSK data");
        return new GltfSkinAsset(data.flip(), vertexCount, jointCount, influenceCount, indexCount);
    }

    private GltfSkinAsset(ByteBuffer data, int n, int joints, int weights, int elements) throws IOException {
        nodeIds = new int[joints];
        BitSet seen = new BitSet();
        for (int j = 0; j < joints; j++) {
            int id = range(data.getInt(), 0, 65535, "joint node");
            if (seen.get(id)) throw new IOException("Duplicate LFSK joint node " + id);
            seen.set(id);
            nodeIds[j] = id;
        }
        inverseBind = take(data, joints * 64);
        examplePose = take(data, joints * 64);
        vertices = take(data, n * 32);
        influences = take(data, weights * 8);
        indices = take(data, elements * 4);
        for (int i = 0; i < joints * 16; i++) {
            if (!affineComponent(inverseBind.getFloat(4 * i), i) || !affineComponent(examplePose.getFloat(4 * i), i)) {
                throw new IOException("Invalid LFSK affine matrix at joint " + i / 16);
            }
        }
        int next = 0;
        for (int v = 0; v < n; v++) {
            int start = v * 32;
            for (int axis = 0; axis < 3; axis++) {
                float p = vertices.getFloat(start + 4 * axis);
                float normal = vertices.getFloat(start + 16 + 4 * axis);
                if (!(Math.abs(p) <= 1e15f && Math.abs(normal) <= 1.0001f)) {
                    throw new IOException("Invalid LFSK position or normal at vertex " + v);
                }
            }
            int count = range(vertices.getInt(start + 28), 1, 64, "influences per vertex");
            if (vertices.getInt(start + 12) != next || next + count > weights) {
                throw new IOException("Noncontiguous LFSK weights at vertex " + v);
            }
            double sum = 0;
            for (int i = 0; i < count; i++, next++) {
                range(influences.getInt(next * 8), 0, joints - 1, "joint index");
                float w = influences.getFloat(next * 8 + 4);
                if (!(w > 0 && w <= 1)) throw new IOException("Invalid LFSK weight");
                sum += w;
            }
            if (Math.abs(sum - 1) > 1e-5) throw new IOException("Unnormalized LFSK weights at vertex " + v);
        }
        if (next != weights) throw new IOException("Unreferenced LFSK weights");
        for (int i = 0; i < elements; i++) range(indices.getInt(i * 4), 0, n - 1, "triangle index");
    }

    static boolean affineComponent(float value, int index) {
        if (!(Math.abs(value) <= 1e15f)) return false;
        return (index & 3) != 3 || Math.abs(value - ((index & 15) == 15 ? 1f : 0f)) < 1e-5f;
    }

    private static ByteBuffer take(ByteBuffer data, int bytes) {
        ByteBuffer block = data.slice(data.position(), bytes).asReadOnlyBuffer().order(ORDER);
        data.position(data.position() + bytes);
        return block;
    }

    private static int range(int value, int min, int max, String label) throws IOException {
        if (value < min || value > max) throw new IOException("Invalid LFSK " + label + ": " + value);
        return value;
    }

    public int vertexCount() { return vertices.capacity() / 32; }
    public int indexCount() { return indices.capacity() / 4; }
    public int jointCount() { return nodeIds.length; }
    public int jointNode(int joint) { return nodeIds[joint]; }

    /** Convenience CPU copy for animation systems. Only the caller owns the returned array. */
    public float[] exampleWorldMatrices() {
        float[] result = new float[jointCount() * 16];
        examplePose.asFloatBuffer().get(result);
        return result;
    }

    /**
     * Build once during preparation. LFSK has no texture channels. For textured effects supply
     * a matching LFMesh or a custom ParticleSurface with the same triangle and corner order.
     */
    public ParticleSurface restSurface() {
        if (indexCount() / 3 > 16384) throw new IllegalArgumentException("Particle surface triangle budget exceeded");
        var builder = ParticleSurface.builder();
        for (int i = 0; i < indexCount(); i += 3) {
            builder.triangle(corner(i), corner(i + 1), corner(i + 2));
            if (builder.triangleCount() != i / 3 + 1)
                throw new IllegalArgumentException("Degenerate LFSK triangle at " + (i / 3));
        }
        return builder.build();
    }

    private Vertex corner(int i) {
        int offset = indices.getInt(i * 4) * 32;
        return new Vertex(vertices.getFloat(offset), vertices.getFloat(offset + 4), vertices.getFloat(offset + 8),
                0, 0, 1, 1, 1, 1);
    }

    // Reconstruct the canonical stream only when a companion is loaded on the preparation thread.
    byte[] bindingDigest() throws IOException {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            var header = ByteBuffer.allocate(HEADER_BYTES + nodeIds.length * 4).order(ORDER);
            header.putInt(MAGIC).putInt(1).putInt(vertexCount()).putInt(jointCount())
                    .putInt(influences.capacity() / 8).putInt(indexCount());
            for (int node : nodeIds) header.putInt(node);
            digest.update(header.flip());
            digest.update(inverseBind.duplicate());
            digest.update(examplePose.duplicate());
            digest.update(vertices.duplicate());
            digest.update(influences.duplicate());
            digest.update(indices.duplicate());
            return digest.digest();
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 unavailable", error);
        }
    }

    ByteBuffer bindVertices() { return vertices.duplicate().order(ORDER); }
    ByteBuffer jointWeights() { return influences.duplicate().order(ORDER); }
    ByteBuffer inverseBindMatrices() { return inverseBind.duplicate().order(ORDER); }
    ByteBuffer initialPose() { return examplePose.duplicate().order(ORDER); }
    ByteBuffer triangleIndices() { return indices.duplicate().order(ORDER); }
}
