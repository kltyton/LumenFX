package com.kltyton.lumenfx.api.client.geometry;

import com.kltyton.lumenfx.client.render.gpu.skinning.GpuSkinning;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * Immutable posed triangles, in emitter-local blocks. Build on the producer thread and publish
 * through EffectHandle. An optional skin is borrowed on the render thread only. The immutable
 * rest stream remains the fallback when the skin is closed before the effect is detached.
 */
public final class ParticleSurface {
    public enum Motion { FOLLOW, DISSOLVE, REASSEMBLE, MORPH }
    public enum Sampling { AREA, VERTEX, EDGE }
    public record Vertex(float x, float y, float z, float u, float v, float r, float g, float b, float a) {
        public Vertex {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                    || !Float.isFinite(u) || !Float.isFinite(v)
                    || !unit(r) || !unit(g) || !unit(b) || !unit(a))
                throw new IllegalArgumentException("Invalid particle surface vertex");
        }
    }

    /** A progress of -1 uses normalized particle age. Morph targets may use a different topology. */
    public record Binding(ParticleSurface source, Motion motion, Sampling sampling, float progress,
                          float scatter, float alphaCutoff, float minLuminance, @Nullable ParticleSurface target) {
        public Binding {
            Objects.requireNonNull(source);
            Objects.requireNonNull(motion);
            Objects.requireNonNull(sampling);
            if ((motion == Motion.MORPH) != (target != null) || !unit(progress) && progress != -1
                    || !unit(alphaCutoff) || !unit(minLuminance) || !(scatter >= 0 && scatter <= 256))
                throw new IllegalArgumentException("Invalid particle surface binding or missing morph target");
        }
        public Binding(ParticleSurface source, Motion motion, float scatter) {
            this(source, motion, Sampling.AREA, -1, scatter, 0.01f, 0, null);
        }
        public int storageFloats() {
            return 8 + source.data.length + (target == null ? 0 : target.data.length);
        }
    }

    private static boolean unit(float x) { return x >= 0 && x <= 1; }
    private static final int TRIANGLE_FLOATS = 28;
    private final float[] data;
    private final GpuSkinning.@Nullable Instance skin;

    private ParticleSurface(float[] packed) { this(packed, null); }

    private ParticleSurface(float[] packed, GpuSkinning.@Nullable Instance skin) {
        data = packed;
        this.skin = skin;
    }

    /**
     * Bind this triangle stream to a GPU pose with the same triangle and corner order. Supply
     * joint matrices in emitter-local blocks. UVs, color, texture and rest sampling weights
     * remain unchanged. The caller owns the skin and must close it on the render thread.
     */
    public ParticleSurface withSkin(GpuSkinning.Instance instance) {
        if (instance.triangleCount() != triangleCount())
            throw new IllegalArgumentException("Skin and particle surface have different triangle counts");
        return new ParticleSurface(data, instance);
    }

    /** Internal render hook, after upload and before sampling. The texture tail is excluded. */
    public void applyPose(LumenGpuBuffer parameters, int firstVec4) {
        if (skin == null) return;
        if (firstVec4 < 0) throw new IllegalArgumentException("Negative surface offset");
        long end = (firstVec4 + 1L) * 16L + (long) triangleCount() * TRIANGLE_FLOATS * Float.BYTES;
        skin.writeParticlePositions(parameters.slice(0, end));
    }

    public int triangleCount() { return (int) data[0]; }
    public int storageFloats() { return data.length; }
    public void copyTo(float[] dst, int offset) { System.arraycopy(data, 0, dst, offset, data.length); }
    public static Builder builder() { return new Builder(); }

    public static final class Builder {
        private float[] data = new float[4 + 16 * TRIANGLE_FLOATS];
        private int count, width, height;
        private double area;
        private int[] pixels;

        public int triangleCount() { return count; }

        /** Supply a CPU-side texture snapshot in ARGB8, top-left UV origin. No GPU readback. */
        public Builder texture(int width, int height, int[] argb) {
            if (width < 1 || height < 1 || (long) width * height > 262144L || width * height != argb.length)
                throw new IllegalArgumentException("Texture must contain 1..262144 texels");
            this.width = width;
            this.height = height;
            this.pixels = argb.clone();
            return this;
        }

        /** Zero-area triangles are omitted, including collapsed faces in a posed mesh. */
        public Builder triangle(Vertex a, Vertex b, Vertex c) {
            double ux = b.x - a.x, uy = b.y - a.y, uz = b.z - a.z;
            double vx = c.x - a.x, vy = c.y - a.y, vz = c.z - a.z;
            double nx = uy * vz - uz * vy, ny = uz * vx - ux * vz, nz = ux * vy - uy * vx;
            double weight = Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (weight == 0) return this;
            if (count >= 16384 || !Float.isFinite((float) (area + weight)))
                throw new IllegalArgumentException("Particle surface exceeds triangle or coordinate budget");
            int off = 4 + count * TRIANGLE_FLOATS;
            if (off + TRIANGLE_FLOATS > data.length) data = Arrays.copyOf(data, data.length * 2);
            area += weight;
            data[off] = (float) area;
            data[off + 1] = a.v;
            data[off + 2] = b.v;
            data[off + 3] = c.v;
            vertex(off + 4, a);
            vertex(off + 12, b);
            vertex(off + 20, c);
            count++;
            return this;
        }

        private void vertex(int i, Vertex v) {
            data[i] = v.x; data[i + 1] = v.y; data[i + 2] = v.z; data[i + 3] = v.u;
            data[i + 4] = v.r; data[i + 5] = v.g; data[i + 6] = v.b; data[i + 7] = v.a;
        }

        /** Select material sections of an LFMesh or its deformed snapshot. Specify source units explicitly. */
        public Builder mesh(StaticMeshGeometry mesh, float blocksPerUnit, Predicate<String> material) {
            if (!Float.isFinite(blocksPerUnit) || blocksPerUnit <= 0) throw new IllegalArgumentException("Bad mesh scale");
            for (var section : mesh.sections()) {
                if (!material.test(section.materialSlot())) continue;
                for (int i = section.firstIndex(); i < section.firstIndex() + section.indexCount(); i += 3) {
                    triangle(read(mesh, i, blocksPerUnit), read(mesh, i + 1, blocksPerUnit), read(mesh, i + 2, blocksPerUnit));
                }
            }
            return this;
        }

        private static Vertex read(StaticMeshGeometry m, int i, float s) {
            int v = m.index(i);
            return new Vertex(m.position(v, 0) * s, m.position(v, 1) * s, m.position(v, 2) * s,
                    m.textureCoordinateCount() == 0 ? 0 : m.textureCoordinate(0, v, 0),
                    m.textureCoordinateCount() == 0 ? 0 : m.textureCoordinate(0, v, 1),
                    m.color(v, 0), m.color(v, 1), m.color(v, 2), m.color(v, 3));
        }

        public ParticleSurface build() { return buildLike(null); }

        /**
         * Keep a reference pose's sampling weights as a mesh stretches. Faces must be in
         * the same order. Rebind if visibility, topology or material selection changes.
         */
        public ParticleSurface buildLike(@Nullable ParticleSurface reference) {
            if (reference != null && count != reference.triangleCount())
                throw new IllegalArgumentException("The posed surface topology has changed");
            if (count == 0) throw new IllegalStateException("No non-degenerate triangles");
            int end = 4 + count * TRIANGLE_FLOATS;
            // Two exactly representable integers per pixel avoid NaN payload canonicalization.
            float[] out = Arrays.copyOf(data, end + ((width * height + 1) & ~1) * 2);
            out[0] = count; out[1] = width; out[2] = height;
            for (int i = 4; i < end; i += TRIANGLE_FLOATS)
                out[i] = reference == null ? out[i] / (float) area : reference.data[i];
            if (pixels != null) {
                for (int pixel : pixels) {
                    out[end++] = pixel & 65535;
                    out[end++] = pixel >>> 16;
                }
            }
            return new ParticleSurface(out);
        }
    }
}
