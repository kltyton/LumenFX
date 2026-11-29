package com.kltyton.lumenfx.client.scene.physics;

import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.Batch;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.Body;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.Bounds;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.Breaking;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.Collision;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.EventDemand;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.Solver;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.Trailing;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.BreakSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.FrameData;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.ImpactSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.RigidBodySample;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Automatically maps Minecraft block breaks, explosions, entity/projectile impact spikes,
 * falling-block trails, and optional {@link PhysicsModInterop} rigid-body events into
 * {@link NiagaraChaosScene} batches using Unreal centimeter Z-up coordinates.
 */
public final class MinecraftChaosBridge {
    private static final double SCAN_RADIUS = 48.0;
    private static final double ENTITY_IMPACT_DELTA_V_MPS = 6.5;
    private static final double TRAILING_MIN_SPEED_MPS = 1.5;
    private static final int MAX_EVENTS_PER_BATCH = 64;
    private static final long DEMAND_IDLE_TICKS = 100L;

    private static final AtomicLong SEQUENCE = new AtomicLong(1L);

    private static final class WorldState {
        volatile NiagaraChaosScene scene = NiagaraChaosScene.EMPTY;
        volatile FrameData latestInterop = FrameData.EMPTY;
        final List<Breaking> pendingBreakings = new ArrayList<>();
        final List<Collision> pendingCollisions = new ArrayList<>();
        final Map<Integer, Vec3> lastEntityVelocity = new HashMap<>();
        long lastDemandTick = Long.MIN_VALUE;
    }

    private static final Map<ClientLevel, WorldState> STATES = new ConcurrentHashMap<>();

    private MinecraftChaosBridge() { }

    public static void markDemand(ClientLevel level) {
        WorldState state = STATES.computeIfAbsent(level, ignored -> new WorldState());
        state.lastDemandTick = level.getGameTime();
    }

    public static void onDemand(ClientLevel level, EventDemand demand) {
        markDemand(level);
    }

    public static void recordBlockBreak(ClientLevel level, BlockPos pos, BlockState brokenState) {
        if (brokenState.isAir()) return;
        WorldState state = STATES.get(level);
        if (state == null) return;
        long now = level.getGameTime();
        if (now - state.lastDemandTick > DEMAND_IDLE_TICKS) return;

        float destroySpeed = Math.max(0.2f, brokenState.getDestroySpeed(level, pos));
        float mass = Math.min(5000.0f, destroySpeed * 120.0f);
        String material = BuiltInRegistries.BLOCK.getKey(brokenState.getBlock()).toString();
        Vec3 centerMc = new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        AABB boxMc = new AABB(pos.getX(), pos.getY(), pos.getZ(), pos.getX() + 1.0, pos.getY() + 1.0, pos.getZ() + 1.0);

        Breaking breaking = toChaosBreaking(new BreakSample(
                centerMc, new Vec3(0.0, 1.2, 0.0), Vec3.ZERO, mass, boxMc, material));
        synchronized (state.pendingBreakings) {
            if (state.pendingBreakings.size() < MAX_EVENTS_PER_BATCH) {
                state.pendingBreakings.add(breaking);
            }
        }
    }

    public static void recordExplosion(ClientLevel level, Vec3 centerMc, float radiusMeters, float strengthMps) {
        MinecraftPhysicsFieldBridge.recordExplosion(level, centerMc, radiusMeters, strengthMps);
        WorldState state = STATES.get(level);
        if (state == null) return;
        long now = level.getGameTime();
        if (now - state.lastDemandTick > DEMAND_IDLE_TICKS) return;

        float r = Math.max(0.5f, radiusMeters);
        AABB boxMc = new AABB(centerMc.x - r, centerMc.y - r, centerMc.z - r,
                centerMc.x + r, centerMc.y + r, centerMc.z + r);
        Breaking breaking = toChaosBreaking(new BreakSample(
                centerMc, new Vec3(0.0, strengthMps * 0.5, 0.0), Vec3.ZERO, r * 250.0f, boxMc, "minecraft:explosion"));
        Collision shock = toChaosCollision(new ImpactSample(
                centerMc, new Vec3(0.0, strengthMps * 200.0, 0.0), new Vec3(0.0, 1.0, 0.0),
                new Vec3(0.0, strengthMps, 0.0), Vec3.ZERO, r * 250.0f, 0.0f, "minecraft:explosion"));
        synchronized (state.pendingBreakings) {
            if (state.pendingBreakings.size() < MAX_EVENTS_PER_BATCH) state.pendingBreakings.add(breaking);
        }
        synchronized (state.pendingCollisions) {
            if (state.pendingCollisions.size() < MAX_EVENTS_PER_BATCH) state.pendingCollisions.add(shock);
        }
    }

    public static FrameData tickAndCollectInterop(ClientLevel level) {
        Minecraft mc = Minecraft.getInstance();
        var camEntity = com.kltyton.lumenfx.host.LumenMcCompat.mainCameraEntity();
        Vec3 focus = mc != null && mc.player != null ? mc.player.position()
                : (camEntity != null ? camEntity.position() : Vec3.ZERO);

        FrameData interop = PhysicsModInterop.collectFrame(level, focus, SCAN_RADIUS);
        WorldState state = STATES.get(level);
        if (state == null) {
            if (!interop.isEmpty()) {
                state = STATES.computeIfAbsent(level, ignored -> new WorldState());
                state.latestInterop = interop;
            }
            return interop;
        }
        state.latestInterop = interop;

        long now = level.getGameTime();
        if (now - state.lastDemandTick > DEMAND_IDLE_TICKS) {
            return interop;
        }

        List<Collision> collisions = new ArrayList<>();
        List<Breaking> breakings = new ArrayList<>();
        List<Trailing> trailings = new ArrayList<>();

        synchronized (state.pendingCollisions) {
            collisions.addAll(state.pendingCollisions);
            state.pendingCollisions.clear();
        }
        synchronized (state.pendingBreakings) {
            breakings.addAll(state.pendingBreakings);
            state.pendingBreakings.clear();
        }

        for (ImpactSample imp : interop.impacts()) {
            if (collisions.size() >= MAX_EVENTS_PER_BATCH) break;
            collisions.add(toChaosCollision(imp));
        }
        for (BreakSample brk : interop.breaks()) {
            if (breakings.size() >= MAX_EVENTS_PER_BATCH) break;
            breakings.add(toChaosBreaking(brk));
        }
        for (RigidBodySample rb : interop.rigidBodies()) {
            if (trailings.size() >= MAX_EVENTS_PER_BATCH) break;
            if (rb.linearVelocityMc().lengthSqr() >= TRAILING_MIN_SPEED_MPS * TRAILING_MIN_SPEED_MPS) {
                trailings.add(toChaosTrailing(rb));
            }
        }

        // Scan vanilla entities for high-delta-V collisions and falling-block debris trails
        double maxDistSq = SCAN_RADIUS * SCAN_RADIUS;
        Map<Integer, Vec3> nextVelocities = new HashMap<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity == null || !entity.isAlive() || entity.isSpectator()) continue;
            Vec3 pos = entity.position();
            if (pos.distanceToSqr(focus) > maxDistSq) continue;

            Vec3 velMps = entity.getDeltaMovement().scale(20.0);
            int id = entity.getId();
            nextVelocities.put(id, velMps);

            Vec3 prevVel = state.lastEntityVelocity.get(id);
            if (prevVel != null && collisions.size() < MAX_EVENTS_PER_BATCH) {
                Vec3 dv = velMps.subtract(prevVel);
                double dvLen = dv.length();
                if (dvLen >= ENTITY_IMPACT_DELTA_V_MPS) {
                    AABB box = entity.getBoundingBox();
                    float mass = estimateEntityMass(box);
                    Vec3 normal = dv.scale(1.0 / dvLen);
                    collisions.add(toChaosCollision(new ImpactSample(
                            box.getCenter(), dv.scale(mass), normal,
                            prevVel, Vec3.ZERO, mass, 0.0f,
                            BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString()
                    )));
                }
            }

            if (entity instanceof FallingBlockEntity falling && trailings.size() < MAX_EVENTS_PER_BATCH) {
                if (velMps.lengthSqr() >= TRAILING_MIN_SPEED_MPS * TRAILING_MIN_SPEED_MPS) {
                    AABB box = falling.getBoundingBox();
                    String mat = BuiltInRegistries.BLOCK.getKey(falling.getBlockState().getBlock()).toString();
                    trailings.add(toChaosTrailing(new RigidBodySample(
                            "falling_" + id, box.getCenter(), velMps, Vec3.ZERO,
                            estimateEntityMass(box), box, false, mat)));
                }
            }
        }
        state.lastEntityVelocity.clear();
        state.lastEntityVelocity.putAll(nextVelocities);

        float solverTime = Math.max(0.05f, now * 0.05f);
        state.scene = buildScene(solverTime, collisions, breakings, trailings);
        return interop;
    }

    public static FrameData latestInterop(@Nullable ClientLevel level) {
        if (level == null) return FrameData.EMPTY;
        WorldState state = STATES.get(level);
        return state == null ? FrameData.EMPTY : state.latestInterop;
    }

    public static NiagaraChaosScene snapshot(ClientLevel level) {
        markDemand(level);
        WorldState state = STATES.get(level);
        return state == null ? NiagaraChaosScene.EMPTY : state.scene;
    }

    public static void remove(ClientLevel level) {
        STATES.remove(level);
    }

    public static void clear() {
        STATES.clear();
    }

    /** Pure deterministic builder for Chaos solver scenes (unit-testable without a Minecraft ClientLevel). */
    public static NiagaraChaosScene buildScene(float solverTimeSeconds,
                                               List<Collision> collisions,
                                               List<Breaking> breakings,
                                               List<Trailing> trailings) {
        Batch<Collision> colBatch = collisions.isEmpty() ? null : new Batch<>(SEQUENCE.getAndIncrement(), collisions);
        Batch<Breaking> brkBatch = breakings.isEmpty() ? null : new Batch<>(SEQUENCE.getAndIncrement(), breakings);
        Batch<Trailing> trlBatch = trailings.isEmpty() ? null : new Batch<>(SEQUENCE.getAndIncrement(), trailings);
        if (colBatch == null && brkBatch == null && trlBatch == null) {
            return NiagaraChaosScene.EMPTY;
        }
        Solver solver = new Solver(solverTimeSeconds, true, true, true, colBatch, brkBatch, trlBatch);
        return new NiagaraChaosScene(solver, Map.of());
    }

    public static Collision toChaosCollision(ImpactSample sample) {
        Body first = new Body(toUe(sample.velocityFirstMc()), Vec3.ZERO, sample.massFirstKg(), 0, sample.materialName());
        Body second = new Body(toUe(sample.velocitySecondMc()), Vec3.ZERO, sample.massSecondKg(), 0, "minecraft:world");
        return new Collision(
                toUe(sample.locationMc()),
                toUe(sample.impulseMc()),
                toUeDirection(sample.normalMc()),
                first,
                second
        );
    }

    public static Breaking toChaosBreaking(BreakSample sample) {
        Body body = new Body(toUe(sample.velocityMc()), toUeDirection(sample.angularVelocityRad()),
                sample.massKg(), 0, sample.materialName());
        return new Breaking(toUe(sample.locationMc()), body, toUeBounds(sample.boundsMc()));
    }

    public static Trailing toChaosTrailing(RigidBodySample sample) {
        Body body = new Body(toUe(sample.linearVelocityMc()), toUeDirection(sample.angularVelocityRad()),
                sample.massKg(), 0, sample.materialName());
        return new Trailing(toUe(sample.centerMc()), body, toUeBounds(sample.boundsMc()), true);
    }

    private static float estimateEntityMass(AABB box) {
        double vol = Math.max(0.05, box.getXsize() * box.getYsize() * box.getZsize());
        return (float) Math.min(2000.0, vol * 100.0);
    }

    private static Vec3 toUe(Vec3 mc) {
        return new Vec3(mc.x * 100.0, mc.z * 100.0, mc.y * 100.0);
    }

    private static Vec3 toUeDirection(Vec3 mc) {
        return new Vec3(mc.x, mc.z, mc.y);
    }

    private static Bounds toUeBounds(AABB box) {
        return new Bounds(
                new Vec3(box.minX * 100.0, box.minZ * 100.0, box.minY * 100.0),
                new Vec3(box.maxX * 100.0, box.maxZ * 100.0, box.maxY * 100.0)
        );
    }
}
