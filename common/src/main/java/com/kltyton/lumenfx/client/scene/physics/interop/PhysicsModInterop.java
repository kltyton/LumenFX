package com.kltyton.lumenfx.client.scene.physics.interop;

import com.kltyton.lumenfx.api.client.parameter.NiagaraCollisionWorld;
import com.kltyton.lumenfx.client.compat.interop.CreateStructures;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Optional soft-interop hub connecting third-party Minecraft physics engines / mods
 * (such as Valkyrien Skies, Machine-Max, Jolt/Bullet bridges, or custom mods) into
 * LumenFX's Niagara CollisionWorld, PhysicsField, and Chaos Destruction pipelines.
 *
 * <p>All built-in adapters use lazy reflection probing and carry zero overhead when the
 * corresponding mod is not installed.</p>
 */
public final class PhysicsModInterop {
    /** World-space rigid body sample in Minecraft meters (Y-up) and m/s. */
    public record RigidBodySample(
            String id,
            Vec3 centerMc,
            Vec3 linearVelocityMc,
            Vec3 angularVelocityRad,
            float massKg,
            AABB boundsMc,
            boolean vehicle,
            String materialName,
            @Nullable MovingColliders colliders
    ) {
        public RigidBodySample(String id, Vec3 centerMc, Vec3 linearVelocityMc, Vec3 angularVelocityRad,
                float massKg, AABB boundsMc, boolean vehicle, String materialName) {
            this(id, centerMc, linearVelocityMc, angularVelocityRad, massKg, boundsMc, vehicle, materialName, null);
        }

        public Vec3 velocityAt(Vec3 worldPoint) {
            return linearVelocityMc.add(angularVelocityRad.cross(worldPoint.subtract(centerMc)));
        }

        public RigidBodySample {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(centerMc, "centerMc");
            Objects.requireNonNull(linearVelocityMc, "linearVelocityMc");
            Objects.requireNonNull(angularVelocityRad, "angularVelocityRad");
            Objects.requireNonNull(boundsMc, "boundsMc");
            Objects.requireNonNull(materialName, "materialName");
        }
    }

    /** World-space collision impact in Minecraft meters (Y-up) and m/s. */
    public record ImpactSample(
            Vec3 locationMc,
            Vec3 impulseMc,
            Vec3 normalMc,
            Vec3 velocityFirstMc,
            Vec3 velocitySecondMc,
            float massFirstKg,
            float massSecondKg,
            String materialName
    ) {
        public ImpactSample {
            Objects.requireNonNull(locationMc);
            Objects.requireNonNull(impulseMc);
            Objects.requireNonNull(normalMc);
            Objects.requireNonNull(velocityFirstMc);
            Objects.requireNonNull(velocitySecondMc);
            Objects.requireNonNull(materialName);
        }
    }

    /** World-space break/fracture event in Minecraft meters (Y-up) and m/s. */
    public record BreakSample(
            Vec3 locationMc,
            Vec3 velocityMc,
            Vec3 angularVelocityRad,
            float massKg,
            AABB boundsMc,
            String materialName
    ) {
        public BreakSample {
            Objects.requireNonNull(locationMc);
            Objects.requireNonNull(velocityMc);
            Objects.requireNonNull(angularVelocityRad);
            Objects.requireNonNull(boundsMc);
            Objects.requireNonNull(materialName);
        }
    }

    /** External localized force/velocity contribution in Minecraft meters (Y-up). */
    public record ExternalForceSample(
            Vec3 centerMc,
            float radiusMeters,
            Vec3 vectorMc,
            boolean radialImpulse
    ) {
        public ExternalForceSample {
            Objects.requireNonNull(centerMc);
            Objects.requireNonNull(vectorMc);
        }
    }

    /** Snapshot collected once per client tick from all active physics providers. */
    public record FrameData(
            List<RigidBodySample> rigidBodies,
            List<ImpactSample> impacts,
            List<BreakSample> breaks,
            List<ExternalForceSample> forces
    ) {
        public static final FrameData EMPTY = new FrameData(List.of(), List.of(), List.of(), List.of());

        public boolean isEmpty() {
            return rigidBodies.isEmpty() && impacts.isEmpty() && breaks.isEmpty() && forces.isEmpty();
        }
    }

    /** SPI implemented by built-in reflection adapters or external physics mods. */
    public interface PhysicsWorldProvider {
        String id();

        boolean isAvailable();

        default void collect(ClientLevel level, Vec3 focusMc, double radiusMeters,
                             List<RigidBodySample> rigidBodies,
                             List<ImpactSample> impacts,
                             List<BreakSample> breaks,
                             List<ExternalForceSample> forces) { }

        default void onLevelUnload(ClientLevel level) { }
    }

    private static final CopyOnWriteArrayList<PhysicsWorldProvider> PROVIDERS = new CopyOnWriteArrayList<>();
    private static volatile boolean builtinsRegistered;

    public static void ensureInitialized() {
        if (builtinsRegistered) return;
        synchronized (PhysicsModInterop.class) {
            if (builtinsRegistered) return;
            builtinsRegistered = true;
            PROVIDERS.add(new ValkyrienSkiesAdapter());
            PROVIDERS.add(new MachineMaxAdapter());
            PROVIDERS.add(new CreateStructures());
        }
    }

    public static void registerProvider(PhysicsWorldProvider provider) {
        ensureInitialized();
        Objects.requireNonNull(provider, "provider");
        PROVIDERS.removeIf(existing -> existing.id().equals(provider.id()));
        PROVIDERS.add(provider);
    }

    public static void unregisterProvider(String providerId) {
        PROVIDERS.removeIf(existing -> existing.id().equals(providerId));
    }

    public static List<String> activeProviderIds() {
        ensureInitialized();
        List<String> active = new ArrayList<>();
        for (PhysicsWorldProvider p : PROVIDERS) {
            if (p.isAvailable()) active.add(p.id());
        }
        return List.copyOf(active);
    }

    public static FrameData collectFrame(ClientLevel level, Vec3 focusMc, double radiusMeters) {
        ensureInitialized();
        List<RigidBodySample> bodies = null;
        List<ImpactSample> impacts = null;
        List<BreakSample> breaks = null;
        List<ExternalForceSample> forces = null;

        for (PhysicsWorldProvider provider : PROVIDERS) {
            if (!provider.isAvailable()) continue;
            if (bodies == null) {
                bodies = new ArrayList<>();
                impacts = new ArrayList<>();
                breaks = new ArrayList<>();
                forces = new ArrayList<>();
            }
            try {
                provider.collect(level, focusMc, radiusMeters, bodies, impacts, breaks, forces);
            } catch (Throwable ignored) {
                // Soft interop must never break vanilla client tick or Niagara simulation.
            }
        }
        if (bodies == null || (bodies.isEmpty() && impacts.isEmpty() && breaks.isEmpty() && forces.isEmpty())) {
            return FrameData.EMPTY;
        }
        return new FrameData(List.copyOf(bodies), List.copyOf(impacts), List.copyOf(breaks), List.copyOf(forces));
    }

    public static void onLevelUnload(ClientLevel level) {
        for (PhysicsWorldProvider provider : PROVIDERS) {
            try {
                provider.onLevelUnload(level);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * Exact slab-intersection raycast against external physics rigid body AABBs (used by
     * {@code MinecraftNiagaraCollisionWorld} for {@code PHYSICS_BODY} and {@code VEHICLE} channels).
     */
    public static NiagaraCollisionWorld.@Nullable Hit raycastRigidBodies(
            List<RigidBodySample> bodies, Vec3 start, Vec3 end, boolean vehiclesOnly) {
        if (bodies.isEmpty()) return null;
        Vec3 dir = end.subtract(start);
        double bestT = 1.0 + 1.0e-6;
        NiagaraCollisionWorld.Hit bestHit = null;

        for (RigidBodySample body : bodies) {
            if (vehiclesOnly && !body.vehicle()) continue;
            AABB box = body.boundsMc();
            if (body.colliders() != null) {
                if (!box.contains(start) && intersectAabb(start, dir, box) == null) continue;
                SlabResult hit = body.colliders().raycast(start, dir, bestT);
                if (hit != null && hit.t() < bestT) {
                    bestT = hit.t();
                    bestHit = new NiagaraCollisionWorld.Hit(start.add(dir.scale(bestT)), hit.normal(),
                            bestT == 0.0, 0.5f, 0.2f, 0);
                }
                continue;
            }
            if (box.contains(start)) {
                return new NiagaraCollisionWorld.Hit(start, safeNegDir(dir), true, 0.5f, 0.2f, 0);
            }
            SlabResult slab = intersectAabb(start, dir, box);
            if (slab != null && slab.t() >= 0.0 && slab.t() < bestT) {
                bestT = slab.t();
                Vec3 pos = start.add(dir.scale(slab.t()));
                bestHit = new NiagaraCollisionWorld.Hit(pos, slab.normal(), false, 0.5f, 0.2f, 0);
            }
        }
        return bestHit;
    }

    record SlabResult(double t, Vec3 normal) { }

    static @Nullable SlabResult intersectAabb(Vec3 origin, Vec3 dir, AABB box) {
        double tMin = 0.0;
        double tMax = 1.0;
        double nx = 0.0, ny = 0.0, nz = 0.0;

        // X slab
        if (Math.abs(dir.x) < 1.0e-9) {
            if (origin.x < box.minX || origin.x > box.maxX) return null;
        } else {
            double invD = 1.0 / dir.x;
            double t1 = (box.minX - origin.x) * invD;
            double t2 = (box.maxX - origin.x) * invD;
            double sign = -1.0;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; sign = 1.0; }
            if (t1 > tMin) { tMin = t1; nx = sign; ny = 0.0; nz = 0.0; }
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return null;
        }

        // Y slab
        if (Math.abs(dir.y) < 1.0e-9) {
            if (origin.y < box.minY || origin.y > box.maxY) return null;
        } else {
            double invD = 1.0 / dir.y;
            double t1 = (box.minY - origin.y) * invD;
            double t2 = (box.maxY - origin.y) * invD;
            double sign = -1.0;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; sign = 1.0; }
            if (t1 > tMin) { tMin = t1; nx = 0.0; ny = sign; nz = 0.0; }
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return null;
        }

        // Z slab
        if (Math.abs(dir.z) < 1.0e-9) {
            if (origin.z < box.minZ || origin.z > box.maxZ) return null;
        } else {
            double invD = 1.0 / dir.z;
            double t1 = (box.minZ - origin.z) * invD;
            double t2 = (box.maxZ - origin.z) * invD;
            double sign = -1.0;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; sign = 1.0; }
            if (t1 > tMin) { tMin = t1; nx = 0.0; ny = 0.0; nz = sign; }
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return null;
        }

        if (nx == 0.0 && ny == 0.0 && nz == 0.0) {
            Vec3 fallback = safeNegDir(dir);
            return new SlabResult(tMin, fallback);
        }
        return new SlabResult(tMin, new Vec3(nx, ny, nz));
    }

    private static Vec3 safeNegDir(Vec3 dir) {
        double lenSq = dir.lengthSqr();
        if (lenSq < 1.0e-9) return new Vec3(0.0, 1.0, 0.0);
        return dir.scale(-1.0 / Math.sqrt(lenSq));
    }
}
