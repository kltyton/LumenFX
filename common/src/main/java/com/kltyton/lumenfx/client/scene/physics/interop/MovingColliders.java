package com.kltyton.lumenfx.client.scene.physics.interop;

import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.SlabResult;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/** Immutable local-space hierarchy shared by successive rigid poses. Ray parameters remain world segment fractions. */
public final class MovingColliders {
    private final Vec3 origin;
    private final Quaterniond rotation;
    private final Shape shape;

    public MovingColliders(Shape shape, Vec3 origin, Quaternionfc rotation) {
        this.shape = shape;
        this.origin = origin;
        this.rotation = new Quaterniond(rotation).normalize();
    }

    public static final class Shape {
        private final AABB[] boxes;
        private final Node root;

        public Shape(List<AABB> colliders) {
            if (colliders.isEmpty()) throw new IllegalArgumentException("Empty collider set");
            boxes = colliders.toArray(AABB[]::new);
            root = build(0, boxes.length);
        }

        private Node build(int start, int end) {
            AABB bounds = boxes[start];
            for (int i = start + 1; i < end; i++) bounds = bounds.minmax(boxes[i]);
            if (end - start <= 6) return new Node(bounds, start, end, null, null);
            double x = bounds.maxX - bounds.minX, y = bounds.maxY - bounds.minY, z = bounds.maxZ - bounds.minZ;
            int axis = x >= y && x >= z ? 0 : y >= z ? 1 : 2;
            Arrays.sort(boxes, start, end, Comparator.comparingDouble(b -> axis == 0 ? b.minX + b.maxX
                    : axis == 1 ? b.minY + b.maxY : b.minZ + b.maxZ));
            int mid = (start + end) >>> 1;
            return new Node(bounds, start, end, build(start, mid), build(mid, end));
        }

        private @Nullable SlabResult ray(Node node, Vec3 start, Vec3 dir, double limit) {
            SlabResult bounds = PhysicsModInterop.intersectAabb(start, dir, node.bounds);
            if (bounds == null || bounds.t() >= limit) return null;
            if (node.left != null && node.right != null) {
                SlabResult left = ray(node.left, start, dir, limit);
                SlabResult right = ray(node.right, start, dir, left == null ? limit : left.t());
                return right == null ? left : right;
            }
            SlabResult best = null;
            for (int i = node.first; i < node.end; i++) {
                SlabResult hit = PhysicsModInterop.intersectAabb(start, dir, boxes[i]);
                if (hit != null && hit.t() < limit) {
                    best = hit;
                    limit = hit.t();
                }
            }
            return best;
        }
    }

    private record Node(AABB bounds, int first, int end, @Nullable Node left, @Nullable Node right) {}

    private Vec3 rotate(Vec3 v, boolean inverse) {
        Vector3d p = new Vector3d(v.x, v.y, v.z);
        if (inverse) rotation.transformInverse(p);
        else rotation.transform(p);
        return new Vec3(p.x, p.y, p.z);
    }

    @Nullable SlabResult raycast(Vec3 start, Vec3 dir, double limit) {
        SlabResult hit = shape.ray(shape.root, rotate(start.subtract(origin), true), rotate(dir, true), limit);
        return hit == null ? null : new SlabResult(hit.t(), rotate(hit.normal(), false));
    }
}
