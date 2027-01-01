// SPDX-License-Identifier: MIT
package example;

import com.kltyton.lumenfx.api.client.physics.ParticleFields;
import com.kltyton.lumenfx.api.client.physics.ParticleFields.Field;
import com.kltyton.lumenfx.api.client.physics.ParticleFields.Kind;
import com.kltyton.lumenfx.api.client.physics.ParticleFields.Shape;
import com.kltyton.lumenfx.api.client.physics.SweptMesh;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.world.phys.Vec3;

/** Bounded, standalone host adapter. Prepare snapshots on workers before publishing them to EffectHandle. */
public final class BlenderPhysicsClip {
    private final double step, duration;
    private final int[] indices;
    private final Field[][] fields;
    private final float[][] positions;

    private BlenderPhysicsClip(double step, double duration, int[] indices, Field[][] fields, float[][] positions) {
        this.step = step;
        this.duration = duration;
        this.indices = indices;
        this.fields = fields;
        this.positions = positions;
    }

    private static ByteBuffer bytes(InputStream source, int count) throws IOException {
        byte[] data = source.readNBytes(count);
        if (data.length != count) throw new EOFException("Truncated LPC1");
        return ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static Vec3 vector(ByteBuffer raw) {
        return new Vec3(raw.getFloat(), raw.getFloat(), raw.getFloat());
    }

    /** Input ownership remains with the caller. Validate before constructing any BVH. */
    public static BlenderPhysicsClip read(InputStream source) throws IOException {
        var header = bytes(source, 36);
        if (header.getInt() != 0x3143504c) throw new IOException("Expected LPC1");
        int count = header.getInt(), n = header.getInt(), vertices = header.getInt(), size = header.getInt();
        double step = header.getDouble(), duration = header.getDouble();
        if (count < 1 || count > 256 || n < 0 || n > 32 || vertices < 0 || vertices > 6144
                || size < 0 || size > SweptMesh.MAX_TRIANGLES * 3 || size % 3 != 0
                || (size == 0) != (vertices == 0) || size + n == 0
                || !(Double.isFinite(step) && step > 0 && Double.isFinite(duration)
                && duration > step * (count - 1) && duration <= step * count * 1.000001))
            throw new IOException("Invalid LPC1 dimensions or timing");
        var metadata = bytes(source, n * 2 + size * 4);
        Kind[] kinds = new Kind[n];
        Shape[] shapes = new Shape[n];
        for (int i = 0; i < n; i++) {
            kinds[i] = switch (metadata.get()) {
                case 1 -> Kind.DIRECTIONAL;
                case 2 -> Kind.RADIAL;
                case 3 -> Kind.VORTEX;
                case 4 -> Kind.DRAG;
                case 5 -> Kind.MAGNETIC;
                default -> throw new IOException("Unknown LPC1 field");
            };
            shapes[i] = switch (metadata.get()) {
                case 1 -> Shape.SPHERE;
                case 2 -> Shape.CYLINDER;
                case 3 -> Shape.CONE;
                default -> throw new IOException("Unknown LPC1 shape");
            };
        }
        int[] indices = new int[size];
        for (int i = 0; i < size; i++) {
            indices[i] = metadata.getInt();
            if (indices[i] < 0 || indices[i] >= vertices) throw new IOException("Invalid LPC1 index");
        }
        Field[][] fields = new Field[count][n];
        float[][] positions = new float[count][vertices * 3];
        for (int i = 0; i < count; i++) {
            var raw = bytes(source, 40 * n + 12 * vertices);
            for (int j = 0; j < n; j++) {
                try {
                    fields[i][j] = new Field(kinds[j], shapes[j], vector(raw), vector(raw),
                            raw.getFloat(), raw.getFloat(), raw.getFloat(), raw.getFloat());
                } catch (IllegalArgumentException invalid) {
                    throw new IOException("Invalid LPC1 field " + j + " at sample " + i, invalid);
                }
            }
            raw.asFloatBuffer().get(positions[i]);
            for (float p : positions[i]) if (!(Math.abs(p) <= 4096)) throw new IOException("Invalid LPC1 position");
        }
        if (source.read() != -1) throw new IOException("Trailing LPC1 data");
        return new BlenderPhysicsClip(step, duration, indices, fields, positions);
    }

    public int sampleCount() { return fields.length; }
    public double stepSeconds() { return step; }
    public double durationSeconds() { return duration; }

    private double cursor(double seconds) {
        if (!Double.isFinite(seconds)) throw new IllegalArgumentException("Non-finite clip time");
        return Math.max(0, Math.min(seconds / step, fields.length - 1));
    }

    private static float mix(float a, float b, double fraction) {
        return (float) (a + ((double) b - a) * fraction);
    }

    private float[] pose(double cursor, Vec3 delta) {
        int i = (int) cursor, j = Math.min(i + 1, fields.length - 1);
        float[] a = positions[i], b = positions[j];
        if (i == cursor && delta.lengthSqr() == 0) return a;
        float[] result = new float[a.length];
        for (int k = 0; k < result.length; k += 3) {
            result[k] = mix(a[k], b[k], cursor - i) + (float) delta.x;
            result[k+1] = mix(a[k+1], b[k+1], cursor - i) + (float) delta.y;
            result[k+2] = mix(a[k+2], b[k+2], cursor - i) + (float) delta.z;
        }
        return result;
    }

    /** Clamp at clip ends. For a cut or loop jump use identical times and anchors to avoid a false sweep. */
    public ParticleFields sample(Vec3 previousOrigin, Vec3 origin, double before, double now) {
        double from = cursor(before), to = cursor(now);
        int i = (int) to, j = Math.min(i + 1, fields.length - 1);
        double t = to - i;
        var current = new ArrayList<Field>(fields[i].length);
        for (int k = 0; k < fields[i].length; k++) {
            var a = fields[i][k];
            var b = fields[j][k];
            Vec3 axis = a.axis().lerp(b.axis(), t);
            if (axis.lengthSqr() < 1e-8) axis = t < .5 ? a.axis() : b.axis();
            current.add(new Field(a.kind(), a.shape(), origin.add(a.center().lerp(b.center(), t)), axis,
                    mix(a.radius(), b.radius(), t), mix(a.halfLength(), b.halfLength(), t),
                    mix(a.strength(), b.strength(), t), mix(a.falloff(), b.falloff(), t)));
        }
        if (indices.length == 0) return new ParticleFields(current);
        return new ParticleFields(current, SweptMesh.of(origin, pose(from, previousOrigin.subtract(origin)),
                pose(to, Vec3.ZERO), indices));
    }

    public CompletableFuture<ParticleFields> prepare(Vec3 previousOrigin, Vec3 origin, double before,
                                                      double now, Executor workers) {
        return CompletableFuture.supplyAsync(() -> sample(previousOrigin, origin, before, now), workers);
    }
}
