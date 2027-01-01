package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.api.client.geometry.ParticleSurface.Vertex;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.jspecify.annotations.Nullable;

/** Immutable bind-space placements and optional application-defined per-instance attributes. */
public final class GltfInstanceAsset {
    private static final ByteOrder ORDER = ByteOrder.LITTLE_ENDIAN;
    private static final int RIGID = 0x3149464c;
    private static final int SKELETAL = 0x3249464c;
    private final GltfSkinAsset skin;
    private final ByteBuffer placements;
    private final Map<String, Attribute> attributes;

    public enum Shape {
        SCALAR(1), VEC2(2), VEC3(3), VEC4(4), MAT2(4), MAT3(9), MAT4(16);
        private final int lanes;
        Shape(int lanes) { this.lanes = lanes; }
        public int lanes() { return lanes; }
    }

    /** Every decoded component is four little-endian bytes. Matrices are column-major. */
    public static final class Attribute {
        private final Shape shape;
        private final int component;
        private final boolean normalized;
        private final ByteBuffer bytes;

        private Attribute(Shape shape, int component, boolean normalized, ByteBuffer bytes) throws IOException {
            this.shape = shape;
            this.component = component;
            this.normalized = normalized;
            this.bytes = bytes;
            for (int i = 0; i < bytes.remaining(); i += 4) {
                double value = decode(i);
                boolean valid = normalized ? value >= (signed() ? -1 : 0) && value <= 1 : switch (component) {
                    case 5120 -> value >= -128 && value <= 127;
                    case 5121 -> value <= 255;
                    case 5122 -> value >= -32768 && value <= 32767;
                    case 5123 -> value <= 65535;
                    case 5125 -> true;
                    default -> Double.isFinite(value);
                };
                if (!valid) throw new IOException("Invalid LFA1 attribute value");
            }
        }

        public Shape shape() { return shape; }
        /** Original glTF accessor componentType. Normalized inputs are stored as decoded floats. */
        public int componentType() { return component; }
        public boolean normalized() { return normalized; }
        public ByteBuffer data() { return bytes.asReadOnlyBuffer().order(ORDER); }

        private boolean signed() { return component == 5120 || component == 5122; }

        private double decode(int offset) {
            if (normalized || component == 5126) return bytes.getFloat(offset);
            int raw = bytes.getInt(offset);
            return signed() ? raw : Integer.toUnsignedLong(raw);
        }

        /** Unsigned 32-bit IDs are represented exactly, including those above 2^24. */
        public double value(int index, int lane) {
            Objects.checkIndex(index, bytes.capacity() / (4 * shape.lanes));
            Objects.checkIndex(lane, shape.lanes);
            return decode(4 * (index * shape.lanes + lane));
        }
    }

    public static GltfInstanceAsset load(ResourceProvider resources, Identifier id, GltfSkinAsset skin) throws IOException {
        String stem = "lumenfx/skins/" + id.getPath();
        var path = Identifier.fromNamespaceAndPath(id.getNamespace(), stem + ".lfinstances");
        var companion = Identifier.fromNamespaceAndPath(id.getNamespace(), stem + ".lfattributes");
        var channels = resources.getResource(companion);
        try (var input = resources.getResourceOrThrow(path).open();
             var extra = channels.isPresent() ? channels.get().open() : null) {
            return read(input, extra, skin);
        }
    }

    public static GltfInstanceAsset read(InputStream input, GltfSkinAsset skin) throws IOException {
        return read(input, null, skin);
    }

    /** Caller owns the streams. Read during asset preparation, never on every frame. */
    public static GltfInstanceAsset read(InputStream input, @Nullable InputStream extra,
                                          GltfSkinAsset skin) throws IOException {
        byte[] header = exact(input, 40);
        ByteBuffer info = ByteBuffer.wrap(header).order(ORDER);
        int version = info.getInt(), count = info.getInt();
        if ((version != RIGID && version != SKELETAL) || (version == RIGID && skin.jointCount() != 1)
                || count < 1 || count > 4096 || !Arrays.equals(skin.bindingDigest(), Arrays.copyOfRange(header, 8, 40)))
            throw new IOException("Invalid or mismatched LFI1/2 placement header");
        byte[] raw = exact(input, count * 64);
        if (input.read() != -1) throw new IOException("Trailing placement data");
        var matrices = ByteBuffer.allocateDirect(raw.length).order(ORDER).put(raw).flip();
        for (int i = 0; i < count * 16; i++) {
            float v = matrices.getFloat(i * 4);
            if (!GltfSkinAsset.affineComponent(v, i) || (i % 4 == 3 && v != (i % 16 == 15 ? 1 : 0)))
                throw new IOException("Invalid placement transform " + i / 16);
        }
        Map<String, Attribute> channels = new LinkedHashMap<>();
        if (extra != null) {
            byte[] expected;
            try {
                var digest = MessageDigest.getInstance("SHA-256");
                digest.update(header);
                expected = digest.digest(raw);
            } catch (NoSuchAlgorithmException error) {
                throw new IOException("SHA-256 unavailable", error);
            }
            var fields = ByteBuffer.wrap(exact(extra, 12)).order(ORDER);
            if (fields.getInt() != 0x3141464c || fields.getInt() != count)
                throw new IOException("Invalid LFA1 instance count");
            int size = fields.getInt();
            if (size < 1 || size > 64 || !Arrays.equals(expected, exact(extra, 32)))
                throw new IOException("Invalid LFA1 channel count or placement digest");
            for (int i = 0; i < size; i++) {
                var channel = ByteBuffer.wrap(exact(extra, 8)).order(ORDER);
                int length = channel.getShort(), kind = channel.get(), normalized = channel.get();
                int code = channel.getInt();
                if (length < 2 || length > 128 || kind < 1 || kind > Shape.values().length
                        || (normalized != 0 && normalized != 1) || code < 5120 || code > 5126
                        || code == 5124 || (normalized == 1 && code > 5123))
                    throw new IOException("Invalid LFA1 channel type");
                String name = new String(exact(extra, length), StandardCharsets.US_ASCII);
                if (!name.matches("_[A-Za-z0-9_]+") || channels.containsKey(name))
                    throw new IOException("Invalid or duplicate LFA1 semantic");
                Shape shape = Shape.values()[kind - 1];
                int bytes = shape.lanes * 4 * count;
                var data = ByteBuffer.allocateDirect(bytes).order(ORDER).put(exact(extra, bytes)).flip();
                channels.put(name, new Attribute(shape, code, normalized != 0, data));
            }
            if (extra.read() != -1) throw new IOException("Trailing LFA1 data");
        }
        return new GltfInstanceAsset(skin, matrices, channels);
    }

    private static byte[] exact(InputStream input, int length) throws IOException {
        byte[] bytes = input.readNBytes(length);
        if (bytes.length != length) throw new EOFException("Truncated placement or attribute stream");
        return bytes;
    }

    private GltfInstanceAsset(GltfSkinAsset skin, ByteBuffer placements, Map<String, Attribute> attributes) {
        this.skin = skin;
        this.placements = placements;
        this.attributes = Map.copyOf(attributes);
    }

    public GltfSkinAsset skin() { return skin; }
    public int count() { return placements.capacity() / 64; }
    public Map<String, Attribute> attributes() { return attributes; }

    /**
     * Upper bound on copies sharing one deformation, before device-specific limits.
     * Zero means a single mesh already exceeds the particle triangle budget.
     */
    public int batchLimit(boolean forParticles) {
        int indices = forParticles ? 3 * 16_384 : 3_000_000;
        return Math.min(count(), Math.min(500_000 / skin.vertexCount(), indices / skin.indexCount()));
    }

    /** Read-only local mat4, suitable for direct GPU upload. */
    public ByteBuffer transform(int index) {
        return transforms(index, 1);
    }

    public ByteBuffer transforms(int first, int count) {
        if (count < 1) throw new IllegalArgumentException("Expected a non-empty placement range");
        Objects.checkFromIndexSize(first, count, count());
        return placements.slice(first * 64, count * 64).asReadOnlyBuffer().order(ORDER);
    }

    /**
     * Prepare a matching copy-major particle stream on a worker. Optional bind geometry supplies
     * UV0 and color. The named application attribute explicitly opts into RGB/RGBA multiplication.
     * Bind the result with withSkin() on the matching uploadBatch instance.
     */
    public ParticleSurface particleSurface(int first, int count, @Nullable StaticMeshGeometry mesh,
                                           @Nullable String tintSemantic) {
        ByteBuffer local = transforms(first, count);
        if (count > batchLimit(true))
            throw new IllegalArgumentException("Split or simplify the placement group for the particle surface budget");
        var indices = skin.triangleIndices().asIntBuffer();
        if (mesh != null) {
            if (mesh.vertexCount() != skin.vertexCount() || mesh.indexCount() != skin.indexCount())
                throw new IllegalArgumentException("Different LFSK and LFMesh dimensions");
            for (int i = 0; i < indices.limit(); i++)
                if (indices.get(i) != mesh.index(i)) throw new IllegalArgumentException("Different LFSK and LFMesh corners");
        }
        var tint = tintSemantic == null ? null : attributes.get(tintSemantic);
        if (tintSemantic != null && (tint == null || tint.shape() != Shape.VEC3 && tint.shape() != Shape.VEC4))
            throw new IllegalArgumentException("Expected a VEC3 or VEC4 tint attribute");
        var bind = skin.bindVertices();
        var writer = ParticleSurface.builder();
        var rgba = new float[4];
        var corners = new Vertex[3];
        for (int slot = 0; slot < count; slot++) {
            Arrays.fill(rgba, 1f);
            if (tint != null) {
                for (int k = 0; k < tint.shape().lanes(); k++) {
                    double value = tint.value(first + slot, k);
                    if (!(value >= 0 && value <= 1)) throw new IllegalArgumentException("Expected unit tint channels");
                    rgba[k] = (float) value;
                }
            }
            int m = slot * 64;
            for (int i = 0; i < indices.limit(); i++) {
                int v = indices.get(i);
                float x = bind.getFloat(v * 32), y = bind.getFloat(v * 32 + 4), z = bind.getFloat(v * 32 + 8);
                boolean uv = mesh != null && mesh.textureCoordinateCount() > 0;
                corners[i % 3] = new Vertex(axis(local, m, x, y, z), axis(local, m + 4, x, y, z),
                        axis(local, m + 8, x, y, z), uv ? mesh.textureCoordinate(0, v, 0) : 0,
                        uv ? mesh.textureCoordinate(0, v, 1) : 0,
                        rgba[0] * (mesh == null ? 1 : mesh.color(v, 0)),
                        rgba[1] * (mesh == null ? 1 : mesh.color(v, 1)),
                        rgba[2] * (mesh == null ? 1 : mesh.color(v, 2)),
                        rgba[3] * (mesh == null ? 1 : mesh.color(v, 3)));
                if (i % 3 == 2) {
                    int before = writer.triangleCount();
                    writer.triangle(corners[0], corners[1], corners[2]);
                    if (writer.triangleCount() == before)
                        throw new IllegalArgumentException("Collapsed rest triangle in placement " + (first + slot));
                }
            }
        }
        return writer.build();
    }

    private static float axis(ByteBuffer m, int at, float x, float y, float z) {
        return m.getFloat(at) * x + m.getFloat(at + 16) * y + m.getFloat(at + 32) * z + m.getFloat(at + 48);
    }
}
