package com.kltyton.lumenfx.api.client.physics;

import com.kltyton.lumenfx.client.render.gpu.skinning.GpuSkinning;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import org.jspecify.annotations.Nullable;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.world.phys.Vec3;

/**
 * Immutable two-pose triangle collider. Provide local XYZ in blocks, indexed triangles and a
 * world anchor. The poses bracket one simulation step. Submit the current pose twice for
 * subsequent stationary steps. A host may combine multiple objects into a single snapshot.
 * Building has no world or driver dependency. Reuse the snapshot across effects.
 */
public final class SweptMesh {
    public static final int MAX_TRIANGLES = 2048;
    private final Vec3 origin;
    private final float[] nodes;
    private final GpuSkinning.@Nullable Instance previousPose;
    private final GpuSkinning.@Nullable Instance currentPose;

    /** Borrow two uploads of the same asset, both in the same local block frame.
     * Update them before rendering. Passing one upload twice selects a stationary surface.
     * Releasing either instance disables contact until a new pair is bound. */
    public static SweptMesh fromSkin(Vec3 origin, GpuSkinning.Instance previous, GpuSkinning.Instance current) {
        if (!current.sharesTopology(previous) || !(origin.lengthSqr() <= 1e18)
                || current.triangleCount() < 1 || current.triangleCount() > MAX_TRIANGLES)
            throw new IllegalArgumentException("Use corresponding LFSK poses of a bounded collision proxy");
        return new SweptMesh(origin, previous, current);
    }

    private SweptMesh(Vec3 origin, GpuSkinning.Instance previous, GpuSkinning.Instance current) {
        this.origin = origin;
        previousPose = previous;
        currentPose = current;
        nodes = new float[current.collisionFloats()];
        // Safe skip if the host closes the skin between submission and the dispatch.
        Arrays.fill(nodes, 0, 3, 1e30f);
        nodes[3] = nodes.length / 4;
    }

    public int applyPose(LumenGpuBuffer parameters, int firstVec4) {
        if (currentPose == null || previousPose == null) return 0;
        return currentPose.writeSweptNodes(previousPose, parameters.slice(0, firstVec4 * 16L + nodes.length * 4L));
    }

    private SweptMesh(Vec3 origin, float[] previous, float[] current, int[] indices) {
        this.origin = origin;
        previousPose = currentPose = null;
        int count = indices.length / 3;
        Face[] faces = new Face[count];
        for (int i = 0; i < count; i++) {
            float[] xyz = new float[18];
            for (int v = 0; v < 3; v++) {
                int index = indices[3 * i + v];
                if (index < 0 || index >= previous.length / 3) throw new IllegalArgumentException("Vertex index " + index);
                for (int k = 0; k < 3; k++) {
                    float a = previous[index * 3 + k], b = current[index * 3 + k];
                    if (!(Math.abs(a) <= 4096 && Math.abs(b) <= 4096))
                        throw new IllegalArgumentException("Invalid swept vertex " + index);
                    xyz[v * 3 + k] = a;
                    xyz[9 + v * 3 + k] = b - a;
                }
            }
            faces[i] = new Face(xyz);
        }
        nodes = new float[count * 32 + (count - 1) * 8];
        build(faces, 0, count, 0);
    }

    private static void validate(Vec3 origin, float[] a, float[] b, int[] indices) {
        if (!(origin.lengthSqr() <= 1e18) || a.length != b.length || a.length % 3 != 0
                || a.length > 9 * MAX_TRIANGLES || indices.length == 0 || indices.length % 3 != 0
                || indices.length > MAX_TRIANGLES * 3) throw new IllegalArgumentException("Invalid swept mesh dimensions");
    }

    public static SweptMesh of(Vec3 origin, float[] previous, float[] current, int[] indices) {
        validate(origin, previous, current, indices);
        return new SweptMesh(origin, previous, current, indices);
    }

    public static CompletableFuture<SweptMesh> prepare(Vec3 origin, float[] previous, float[] current,
                                                        int[] indices, Executor executor) {
        Objects.requireNonNull(executor);
        validate(origin, previous, current, indices);
        float[] a = previous.clone(), b = current.clone();
        int[] triangles = indices.clone();
        return CompletableFuture.supplyAsync(() -> new SweptMesh(origin, a, b, triangles), executor);
    }

    public Vec3 origin() { return origin; }
    public int storageFloats() { return nodes.length; }
    public void copyTo(float[] destination, int offset) {
        System.arraycopy(nodes, 0, destination, offset, nodes.length);
    }

    private record Face(float[] xyz) {
        double center(int k) {
            return xyz[k] + xyz[k+3] + xyz[k+6] + .5 * (xyz[k+9] + xyz[k+12] + xyz[k+15]);
        }
    }

    // Preorder linear BVH. Each node stores the relative skip distance in vec4s.
    private int build(Face[] faces, int lo, int hi, int start) {
        int axis = 0;
        float largest = -1;
        for (int k = 0; k < 3; k++) {
            float min = Float.POSITIVE_INFINITY, max = Float.NEGATIVE_INFINITY;
            for (int i = lo; i < hi; i++) {
                float[] data = faces[i].xyz;
                for (int v = k; v < 9; v += 3) {
                    float a = data[v], b = a + data[v + 9];
                    min = Math.min(min, Math.min(a, b));
                    max = Math.max(max, Math.max(a, b));
                }
            }
            nodes[start+k] = min;
            nodes[start+4+k] = max;
            if (max - min > largest) {
                largest = max - min;
                axis = k;
            }
        }
        int end = start + 8;
        if (hi - lo == 1) {
            nodes[start+7] = 1;
            for (int k = 0; k < 18; k += 3) {
                System.arraycopy(faces[lo].xyz, k, nodes, end, 3);
                end += 4;
            }
        } else {
            final int key = axis;
            Arrays.sort(faces, lo, hi, Comparator.comparingDouble(f -> f.center(key)));
            int mid = (lo + hi) >>> 1;
            end = build(faces, mid, hi, build(faces, lo, mid, end));
        }
        nodes[start+3] = (end - start) / 4;
        return end;
    }
}
