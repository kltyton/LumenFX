package com.kltyton.lumenfx.client.scene.physics.interop;

import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.BreakSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.ExternalForceSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.ImpactSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.PhysicsWorldProvider;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.RigidBodySample;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Zero-dependency reflection adapter for Machine-Max (and Spark-Core / Jolt / Bullet vehicle rigid bodies).
 * Detects installed Machine-Max / Jolt physics vehicle entities on the client and feeds their rigid body
 * bounds, velocities, wake fields, and impact spikes into LumenFX without a compile-time dependency.
 */
final class MachineMaxAdapter implements PhysicsWorldProvider {
    private static final double WAKE_MIN_SPEED = 2.5; // m/s
    private static final double IMPACT_DELTA_V = 5.0; // m/s per tick

    private static final String[] PROBE_CLASSES = {
            "io.github.sweetzonzi.machinemax.MachineMax",
            "org.sweetzonzi.machinemax.MachineMax",
            "com.sweetzonzi.machinemax.MachineMax",
            "cn.solarmoon.spark_core.SparkCore"
    };

    private volatile boolean probed;
    private volatile boolean available;
    private final Map<Integer, Vec3> lastVelocityByEntityId = new HashMap<>();

    @Override
    public String id() {
        return "machinemax";
    }

    @Override
    public boolean isAvailable() {
        if (!probed) probe();
        return available;
    }

    private synchronized void probe() {
        if (probed) return;
        probed = true;
        for (String cls : PROBE_CLASSES) {
            try {
                Class.forName(cls, false, MachineMaxAdapter.class.getClassLoader());
                available = true;
                return;
            } catch (Throwable ignored) {
            }
        }
        available = false;
    }

    @Override
    public void collect(ClientLevel level, Vec3 focusMc, double radiusMeters,
                        List<RigidBodySample> rigidBodies,
                        List<ImpactSample> impacts,
                        List<BreakSample> breaks,
                        List<ExternalForceSample> forces) {
        if (!isAvailable()) return;
        double maxDistSq = radiusMeters * radiusMeters;

        for (Entity entity : level.entitiesForRendering()) {
            if (entity == null || !entity.isAlive()) continue;
            String className = entity.getClass().getName();
            if (!isPhysicsVehicleEntity(className)) continue;

            AABB box = entity.getBoundingBox();
            Vec3 center = box.getCenter();
            if (center.distanceToSqr(focusMc) > maxDistSq) continue;

            // Convert MC per-tick delta movement (blocks/tick) to m/s (* 20), or read exact physics velocity if exposed.
            Vec3 vel = readPhysicsVelocity(entity);
            Vec3 omega = readPhysicsAngularVelocity(entity);
            float mass = readPhysicsMass(entity, box);

            rigidBodies.add(new RigidBodySample(
                    "machinemax_" + entity.getId(),
                    center,
                    vel,
                    omega,
                    mass,
                    box,
                    true,
                    "machinemax:vehicle"
            ));

            double speed = vel.length();
            if (speed >= WAKE_MIN_SPEED) {
                float radius = (float) Math.max(2.5, Math.min(14.0,
                        Math.max(box.getXsize(), Math.max(box.getYsize(), box.getZsize())) * 1.1));
                forces.add(new ExternalForceSample(center, radius, vel.scale(0.6), false));
            }

            Vec3 prev = lastVelocityByEntityId.put(entity.getId(), vel);
            if (prev != null) {
                Vec3 dv = vel.subtract(prev);
                double dvLen = dv.length();
                if (dvLen >= IMPACT_DELTA_V) {
                    Vec3 normal = dv.scale(1.0 / dvLen);
                    impacts.add(new ImpactSample(
                            center,
                            dv.scale(mass),
                            normal,
                            prev,
                            Vec3.ZERO,
                            mass,
                            0.0f,
                            "machinemax:vehicle"
                    ));
                }
            }
        }
    }

    @Override
    public void onLevelUnload(ClientLevel level) {
        lastVelocityByEntityId.clear();
    }

    private static boolean isPhysicsVehicleEntity(String className) {
        return className.contains("machinemax")
                || className.contains("MachineMax")
                || className.contains("spark_core.physics");
    }

    private static Vec3 readPhysicsVelocity(Entity entity) {
        Vec3 reflected = invokeVecMethod(entity, "getLinearVelocity");
        if (reflected != null) return reflected;
        // Fallback: MC entity delta movement is in blocks/tick -> multiply by 20 for m/s.
        return entity.getDeltaMovement().scale(20.0);
    }

    private static Vec3 readPhysicsAngularVelocity(Entity entity) {
        Vec3 reflected = invokeVecMethod(entity, "getAngularVelocity");
        return reflected != null ? reflected : Vec3.ZERO;
    }

    private static float readPhysicsMass(Entity entity, AABB box) {
        try {
            Method m = entity.getClass().getMethod("getMass");
            Object res = m.invoke(entity);
            if (res instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() > 0.0) {
                return n.floatValue();
            }
        } catch (Throwable ignored) {
        }
        double volume = Math.max(0.25, box.getXsize() * box.getYsize() * box.getZsize());
        return (float) (volume * 350.0);
    }

    private static @Nullable Vec3 invokeVecMethod(Entity entity, String name) {
        try {
            Method m = entity.getClass().getMethod(name);
            Object v = m.invoke(entity);
            if (v instanceof Vec3 mcVec) return mcVec;
            if (v != null) {
                double x = ((Number) v.getClass().getMethod("x").invoke(v)).doubleValue();
                double y = ((Number) v.getClass().getMethod("y").invoke(v)).doubleValue();
                double z = ((Number) v.getClass().getMethod("z").invoke(v)).doubleValue();
                if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)) {
                    return new Vec3(x, y, z);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }
}
