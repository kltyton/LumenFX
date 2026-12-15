package com.kltyton.lumenfx.client.simulation.niagara.interfaces;

import com.kltyton.lumenfx.api.client.parameter.NiagaraCollisionWorld;
import com.kltyton.lumenfx.client.scene.physics.MinecraftChaosBridge;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop;
import com.kltyton.lumenfx.host.LumenMcCompat;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext.Block;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Maps the engine channels to the shapes and entities available in the Minecraft scene. */
public record MinecraftNiagaraCollisionWorld(ClientLevel level) implements NiagaraCollisionWorld {
    private static final int WORLD_STATIC = 0, WORLD_DYNAMIC = 1, PAWN = 2, VISIBILITY = 3,
            CAMERA = 4, PHYSICS_BODY = 5, VEHICLE = 6, DESTRUCTIBLE = 7;

    @Override
    public @Nullable Hit trace(Vec3 start, Vec3 end, int sourceChannel, boolean traceComplex) {
        Block blockShape = switch (sourceChannel) {
            case WORLD_STATIC, DESTRUCTIBLE -> traceComplex ? Block.OUTLINE : Block.COLLIDER;
            case VISIBILITY -> Block.OUTLINE;
            case CAMERA -> Block.VISUAL;
            case WORLD_DYNAMIC, PAWN, PHYSICS_BODY, VEHICLE -> null;
            default -> throw new IllegalArgumentException("Niagara collision channel " + sourceChannel
                    + " requires a collision world with the source project's channel mapping");
        };
        Hit closest = null;
        if (blockShape != null) {
            var context = sourceChannel == DESTRUCTIBLE
                    ? LumenMcCompat.destructibleClipContext(start, end, blockShape)
                    : LumenMcCompat.emptyClipContext(start, end, blockShape);
            var hit = level.clip(context);
            if (hit.getType() == HitResult.Type.BLOCK) closest = hit(hit);
        }
        if (sourceChannel == WORLD_STATIC || sourceChannel == CAMERA || sourceChannel == DESTRUCTIBLE) return closest;

        Hit entityHit = raycastEntities(level, start, end, sourceChannel);
        if (entityHit != null && (closest == null
                || start.distanceToSqr(entityHit.position()) < start.distanceToSqr(closest.position()))) {
            closest = entityHit;
        }
        if (sourceChannel == WORLD_DYNAMIC || sourceChannel == VISIBILITY
                || sourceChannel == PHYSICS_BODY || sourceChannel == VEHICLE) {
            var rigidBodies = MinecraftChaosBridge.latestInterop(level).rigidBodies();
            if (!rigidBodies.isEmpty()) {
                var bodyHit = PhysicsModInterop.raycastRigidBodies(rigidBodies, start, end, sourceChannel == VEHICLE);
                if (bodyHit != null && (closest == null
                        || start.distanceToSqr(bodyHit.position()) < start.distanceToSqr(closest.position()))) {
                    closest = bodyHit;
                }
            }
        }
        return closest;
    }

    private static @Nullable Hit raycastEntities(ClientLevel level, Vec3 start, Vec3 end, int sourceChannel) {
        AABB sweep = new AABB(start, end).inflate(0.1);
        List<Entity> candidates = level.getEntities((Entity) null, sweep,
                entity -> matchesEntity(entity, sourceChannel));
        if (candidates.isEmpty()) return null;

        Vec3 delta = end.subtract(start);
        double len = delta.length();
        Vec3 oppositeDir = len > 1e-9 ? delta.scale(-1.0 / len) : new Vec3(0.0, 1.0, 0.0);

        double bestDistSq = Double.POSITIVE_INFINITY;
        Hit best = null;
        for (Entity entity : candidates) {
            AABB box = entity.getBoundingBox();
            if (box.contains(start)) {
                return new Hit(start, oppositeDir, true, 0f, 0f, 0);
            }
            Optional<Vec3> clipped = box.clip(start, end);
            if (clipped.isEmpty()) continue;
            Vec3 point = clipped.get();
            double distSq = start.distanceToSqr(point);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = new Hit(point, surfaceNormal(box, point, oppositeDir), false, 0f, 0f, 0);
            }
        }
        return best;
    }

    private static Vec3 surfaceNormal(AABB box, Vec3 point, Vec3 fallback) {
        double dxMin = Math.abs(point.x - box.minX);
        double dxMax = Math.abs(point.x - box.maxX);
        double dyMin = Math.abs(point.y - box.minY);
        double dyMax = Math.abs(point.y - box.maxY);
        double dzMin = Math.abs(point.z - box.minZ);
        double dzMax = Math.abs(point.z - box.maxZ);
        double best = dxMin;
        Vec3 normal = new Vec3(-1.0, 0.0, 0.0);
        if (dxMax < best) { best = dxMax; normal = new Vec3(1.0, 0.0, 0.0); }
        if (dyMin < best) { best = dyMin; normal = new Vec3(0.0, -1.0, 0.0); }
        if (dyMax < best) { best = dyMax; normal = new Vec3(0.0, 1.0, 0.0); }
        if (dzMin < best) { best = dzMin; normal = new Vec3(0.0, 0.0, -1.0); }
        if (dzMax < best) { best = dzMax; normal = new Vec3(0.0, 0.0, 1.0); }
        return best <= 1e-4 ? normal : fallback;
    }

    private static boolean matchesEntity(Entity entity, int channel) {
        if (entity.isSpectator()) return false;
        return switch (channel) {
            case WORLD_DYNAMIC, VISIBILITY -> entity.isPickable();
            case PAWN -> entity instanceof LivingEntity && entity.isPickable();
            case PHYSICS_BODY -> entity.isPushable();
            case VEHICLE -> LumenMcCompat.isVehicle(entity);
            default -> false;
        };
    }

    private static Hit hit(BlockHitResult hit) {
        Direction direction = hit.getDirection();
        return new Hit(hit.getLocation(), new Vec3(direction.getStepX(), direction.getStepY(), direction.getStepZ()),
                hit.isInside(), 0f, 0f, 0);
    }
}
