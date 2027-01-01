package com.kltyton.lumenfx.client.render.gpu.skinning;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.jspecify.annotations.Nullable;

/** Immutable LFM1/2 companion. Prepare on a worker against the exact LFSK used to build the instance. */
public final class GltfMorphAsset {
    private static final ByteOrder ORDER = ByteOrder.LITTLE_ENDIAN;
    private final GltfSkinAsset skin;
    private final float[][] weights;
    private final double duration;
    private final ByteBuffer planes;
    private final @Nullable ByteBuffer neighbors;

    public static GltfMorphAsset load(ResourceProvider resources, Identifier id, GltfSkinAsset skin) throws IOException {
        var path = Identifier.fromNamespaceAndPath(id.getNamespace(), "lumenfx/skins/" + id.getPath() + ".lfmorph");
        try (var input = resources.getResourceOrThrow(path).open()) {
            return read(input, skin);
        }
    }

    /** Caller owns the stream. Bad dimensions and mismatched assets fail before geometry allocation. */
    public static GltfMorphAsset read(InputStream input, GltfSkinAsset skin) throws IOException {
        var header = ByteBuffer.wrap(exact(input, 56)).order(ORDER);
        int format = header.getInt();
        if ((format != 0x314d464c && format != 0x324d464c) || header.getInt() != skin.vertexCount())
            throw new IOException("Invalid LFM1/2 header or vertex count");
        int stride = format == 0x324d464c ? 40 : 24;
        int count = header.getInt(), frames = header.getInt();
        double duration = header.getDouble();
        if (count < 1 || count > 64 || frames < 1 || frames > 256
                || !Double.isFinite(duration) || !(duration / frames > 0)
                || (long) stride * skin.vertexCount() * (count + 1) > 64L << 20)
            throw new IOException("Invalid LFM1/2 limits");
        byte[] expected = new byte[32];
        header.get(expected);
        if (!Arrays.equals(skin.bindingDigest(), expected)) throw new IOException("Mismatched LFM1 skin");
        var samples = ByteBuffer.wrap(exact(input, frames * count * 4)).order(ORDER).asFloatBuffer();
        float[][] weights = new float[frames][count];
        for (float[] row : weights) {
            samples.get(row);
            for (float weight : row) if (!(Math.abs(weight) <= 1e6f)) throw new IOException("Invalid LFM1 weight");
        }
        byte[] generate = exact(input, skin.vertexCount());
        boolean reconstruct = false;
        for (byte flag : generate) {
            if (flag != 0 && flag != 1) throw new IOException("Invalid LFM1 normal flag");
            reconstruct |= flag != 0;
        }
        var planes = ByteBuffer.allocateDirect(stride * skin.vertexCount() * (count + 1)).order(ORDER);
        byte[] chunk = new byte[16384];
        while (planes.hasRemaining()) {
            int size = Math.min(chunk.length, planes.remaining());
            if (input.readNBytes(chunk, 0, size) != size) throw new EOFException("Truncated LFM1 planes");
            planes.put(chunk, 0, size);
        }
        if (input.read() != -1) throw new IOException("Trailing LFM1 data");
        planes.flip();
        for (int i = 0; i < planes.limit(); i += 4) {
            float magnitude = Math.abs(planes.getFloat(i));
            if (!(magnitude <= (i % stride < 12 ? 1e15f : 1e6f)))
                throw new IOException("Invalid LFM1/2 position, normal or tangent");
            if (i % stride == 36 && magnitude != (i < stride * skin.vertexCount() ? 1 : 0))
                throw new IOException("Invalid LFM2 tangent handedness");
        }
        return new GltfMorphAsset(skin, weights, duration, planes, reconstruct ? fan(skin, generate) : null);
    }

    private static byte[] exact(InputStream input, int size) throws IOException {
        byte[] bytes = input.readNBytes(size);
        if (bytes.length != size) throw new EOFException("Truncated LFM1");
        return bytes;
    }

    // Each vertex gathers its own incident triangles. No device atomics or competing normal writes.
    private static ByteBuffer fan(GltfSkinAsset skin, byte[] generate) throws IOException {
        var indices = skin.triangleIndices().asIntBuffer();
        int n = skin.vertexCount();
        int[] cursor = new int[n];
        for (int i = 0; i < indices.limit(); i++) {
            int v = indices.get(i);
            if (generate[v] != 0 && ++cursor[v] > 4096) throw new IOException("LFM1 vertex fan exceeds 4096");
        }
        var result = ByteBuffer.allocateDirect(8 * (n + indices.limit())).order(ORDER);
        int offset = n;
        for (int v = 0; v < n; v++) {
            int count = cursor[v];
            result.putInt(offset).putInt(count);
            cursor[v] = offset;
            offset += count;
        }
        for (int i = 0; i < indices.limit(); i += 3) {
            for (int j = 0; j < 3; j++) {
                int v = indices.get(i + j);
                if (generate[v] == 0) continue;
                int dst = cursor[v]++ * 8;
                result.putInt(dst, indices.get(i + (j + 1) % 3));
                result.putInt(dst + 4, indices.get(i + (j + 2) % 3));
            }
        }
        return result.position(0).limit(offset * 8);
    }

    private GltfMorphAsset(GltfSkinAsset skin, float[][] weights, double duration,
                           ByteBuffer planes, @Nullable ByteBuffer neighbors) {
        this.skin = skin;
        this.weights = weights;
        this.duration = duration;
        this.planes = planes;
        this.neighbors = neighbors;
    }

    public int targetCount() { return weights[0].length; }
    public int frameCount() { return weights.length; }
    public double durationSeconds() { return duration; }
    public GltfSkinAsset skin() { return skin; }
    public boolean hasTangents() { return planes.capacity() == 40 * skin.vertexCount() * (targetCount() + 1); }

    float[] sample(double seconds) {
        if (!Double.isFinite(seconds)) throw new IllegalArgumentException("Invalid LFM1 time");
        int frame = (int) Math.nextUp(seconds / (duration / weights.length));
        return weights[Math.max(0, Math.min(weights.length - 1, frame))];
    }

    ByteBuffer planes() { return planes.asReadOnlyBuffer().order(ORDER); }
    @Nullable ByteBuffer neighbors() { return neighbors == null ? null : neighbors.asReadOnlyBuffer().order(ORDER); }
}
