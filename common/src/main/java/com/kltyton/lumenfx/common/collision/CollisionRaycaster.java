package com.kltyton.lumenfx.common.collision;

import java.util.List;
import java.util.function.Predicate;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Thread-local scratch workspace and analytical entity raycaster for particle collision queries.
 */
public final class CollisionRaycaster {
    private static final double EPS = 1e-12;
    private static final ThreadLocal<CollisionRaycaster> LOCAL = ThreadLocal.withInitial(CollisionRaycaster::new);

    final AabbList scratchBoxes = new AabbList();

    private CollisionRaycaster() { }

    public static CollisionRaycaster get() {
        return LOCAL.get();
    }

    /**
     * Performs a segment-vs-AABB raycast against entities matching {@code filter}, recording the closest hit
     * (including start-inside hits at {@code t = 0}) into {@code out}.
     */
    public static boolean raycastEntitiesWithVanillaClip(Level level, Vec3 start, Vec3 end,
                                                         Predicate<Entity> filter, CollisionHit out) {
        double dx = end.x - start.x;
        double dy = end.y - start.y;
        double dz = end.z - start.z;
        AABB sweep = new AABB(
                Math.min(start.x, end.x), Math.min(start.y, end.y), Math.min(start.z, end.z),
                Math.max(start.x, end.x), Math.max(start.y, end.y), Math.max(start.z, end.z)).inflate(0.1);
        List<Entity> candidates = level.getEntities((Entity) null, sweep, filter);
        if (candidates.isEmpty()) return false;

        double bestT = Double.POSITIVE_INFINITY;
        Entity bestEntity = null;
        double hitNx = 0.0, hitNy = 1.0, hitNz = 0.0;
        boolean startedInside = false;

        double dirLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double invNx = dirLen > EPS ? -dx / dirLen : 0.0;
        double invNy = dirLen > EPS ? -dy / dirLen : 1.0;
        double invNz = dirLen > EPS ? -dz / dirLen : 0.0;

        for (Entity entity : candidates) {
            AABB box = entity.getBoundingBox();
            if (box.contains(start)) {
                out.set(CollisionHit.ENTITY, entity.getId(), start.x, start.y, start.z, invNx, invNy, invNz, true);
                return true;
            }
            double tMin = 0.0;
            double tMax = 1.0;
            double nx = 0.0, ny = 0.0, nz = 0.0;

            // X slab
            if (Math.abs(dx) < EPS) {
                if (start.x < box.minX || start.x > box.maxX) continue;
            } else {
                double inv = 1.0 / dx;
                double t1 = (box.minX - start.x) * inv;
                double t2 = (box.maxX - start.x) * inv;
                double sNx = -1.0;
                if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; sNx = 1.0; }
                if (t1 > tMin) { tMin = t1; nx = sNx; ny = 0.0; nz = 0.0; }
                if (t2 < tMax) tMax = t2;
                if (tMin > tMax) continue;
            }

            // Y slab
            if (Math.abs(dy) < EPS) {
                if (start.y < box.minY || start.y > box.maxY) continue;
            } else {
                double inv = 1.0 / dy;
                double t1 = (box.minY - start.y) * inv;
                double t2 = (box.maxY - start.y) * inv;
                double sNy = -1.0;
                if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; sNy = 1.0; }
                if (t1 > tMin) { tMin = t1; nx = 0.0; ny = sNy; nz = 0.0; }
                if (t2 < tMax) tMax = t2;
                if (tMin > tMax) continue;
            }

            // Z slab
            if (Math.abs(dz) < EPS) {
                if (start.z < box.minZ || start.z > box.maxZ) continue;
            } else {
                double inv = 1.0 / dz;
                double t1 = (box.minZ - start.z) * inv;
                double t2 = (box.maxZ - start.z) * inv;
                double sNz = -1.0;
                if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; sNz = 1.0; }
                if (t1 > tMin) { tMin = t1; nx = 0.0; ny = 0.0; nz = sNz; }
                if (t2 < tMax) tMax = t2;
                if (tMin > tMax) continue;
            }

            if (tMin >= 0.0 && tMin <= 1.0 && tMin < bestT) {
                bestT = tMin;
                bestEntity = entity;
                hitNx = nx; hitNy = ny; hitNz = nz;
                startedInside = false;
            }
        }

        if (bestEntity == null) return false;
        out.set(CollisionHit.ENTITY, bestEntity.getId(),
                start.x + dx * bestT, start.y + dy * bestT, start.z + dz * bestT,
                hitNx, hitNy, hitNz, startedInside);
        return true;
    }
}
