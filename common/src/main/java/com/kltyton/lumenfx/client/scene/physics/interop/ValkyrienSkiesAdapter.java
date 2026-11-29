package com.kltyton.lumenfx.client.scene.physics.interop;

import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.ExternalForceSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.ImpactSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.PhysicsWorldProvider;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.RigidBodySample;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Zero-dependency reflection adapter for Valkyrien Skies 2 client ship physics.
 * When VS2 is installed, extracts live ship world bounds, linear/angular velocity, mass,
 * wake fields, and collision impulse spikes into LumenFX's unified physics interop pipeline.
 */
final class ValkyrienSkiesAdapter implements PhysicsWorldProvider {
    private static final double WAKE_MIN_SPEED = 2.0; // m/s
    private static final double IMPACT_DELTA_V = 4.5; // m/s per tick

    private volatile boolean probed;
    private volatile boolean available;
    private @Nullable Method getShipObjectWorld;
    private @Nullable Method getLoadedShips;

    private final Map<Long, Vec3> lastShipVelocity = new HashMap<>();

    @Override
    public String id() {
        return "valkyrienskies";
    }

    @Override
    public boolean isAvailable() {
        if (!probed) probe();
        return available;
    }

    private synchronized void probe() {
        if (probed) return;
        probed = true;
        try {
            Class<?> vsUtils = Class.forName("org.valkyrienskies.mod.common.VSGameUtilsKt");
            getShipObjectWorld = vsUtils.getMethod("getShipObjectWorld", Level.class);
            Class<?> shipWorldCls = Class.forName("org.valkyrienskies.core.api.ships.ClientShipWorld");
            getLoadedShips = shipWorldCls.getMethod("getLoadedShips");
            available = true;
        } catch (Throwable ignored) {
            available = false;
        }
    }

    @Override
    public void collect(ClientLevel level, Vec3 focusMc, double radiusMeters,
                        List<RigidBodySample> rigidBodies,
                        List<ImpactSample> impacts,
                        List<PhysicsModInterop.BreakSample> breaks,
                        List<ExternalForceSample> forces) {
        if (!isAvailable() || getShipObjectWorld == null || getLoadedShips == null) return;
        try {
            Object shipWorld = getShipObjectWorld.invoke(null, level);
            if (shipWorld == null) return;
            Object shipsObj = getLoadedShips.invoke(shipWorld);
            if (!(shipsObj instanceof Iterable<?> ships)) return;

            double maxDistSq = radiusMeters * radiusMeters;
            for (Object ship : ships) {
                if (ship == null) continue;
                long shipId = invokeLong(ship, "getId", 0L);
                AABB worldAabb = extractWorldAabb(ship);
                if (worldAabb == null) continue;
                Vec3 center = worldAabb.getCenter();
                if (center.distanceToSqr(focusMc) > maxDistSq) continue;

                Vec3 velocity = extractVec3(invokeObject(ship, "getVelocity"));
                Vec3 omega = extractVec3(invokeObject(ship, "getOmega"));
                float mass = extractMass(ship);

                rigidBodies.add(new RigidBodySample(
                        "vs_ship_" + shipId,
                        center,
                        velocity,
                        omega,
                        mass,
                        worldAabb,
                        true,
                        "valkyrienskies:ship"
                ));

                double speed = velocity.length();
                if (speed >= WAKE_MIN_SPEED) {
                    float wakeRadius = (float) Math.max(3.0, Math.min(24.0,
                            Math.max(worldAabb.getXsize(), Math.max(worldAabb.getYsize(), worldAabb.getZsize())) * 0.75));
                    forces.add(new ExternalForceSample(center, wakeRadius, velocity.scale(0.65), false));
                }

                Vec3 prevVel = lastShipVelocity.put(shipId, velocity);
                if (prevVel != null) {
                    Vec3 deltaV = velocity.subtract(prevVel);
                    double dvLen = deltaV.length();
                    if (dvLen >= IMPACT_DELTA_V) {
                        Vec3 normal = deltaV.scale(1.0 / dvLen);
                        impacts.add(new ImpactSample(
                                center,
                                deltaV.scale(mass),
                                normal,
                                prevVel,
                                Vec3.ZERO,
                                mass,
                                0.0f,
                                "valkyrienskies:ship"
                        ));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onLevelUnload(ClientLevel level) {
        lastShipVelocity.clear();
    }

    private static @Nullable AABB extractWorldAabb(Object ship) {
        Object aabb = invokeObject(ship, "getWorldAABB");
        if (aabb == null) return null;
        try {
            double minX = invokeDouble(aabb, "minX", 0.0);
            double minY = invokeDouble(aabb, "minY", 0.0);
            double minZ = invokeDouble(aabb, "minZ", 0.0);
            double maxX = invokeDouble(aabb, "maxX", 0.0);
            double maxY = invokeDouble(aabb, "maxY", 0.0);
            double maxZ = invokeDouble(aabb, "maxZ", 0.0);
            if (!Double.isFinite(minX) || !Double.isFinite(maxX) || maxX <= minX) return null;
            return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static float extractMass(Object ship) {
        Object inertia = invokeObject(ship, "getInertiaData");
        if (inertia != null) {
            double mass = invokeDouble(inertia, "getMass", 1000.0);
            if (Double.isFinite(mass) && mass > 0.0) return (float) mass;
        }
        return 1000.0f;
    }

    private static Vec3 extractVec3(@Nullable Object v) {
        if (v == null) return Vec3.ZERO;
        double x = invokeDouble(v, "x", 0.0);
        double y = invokeDouble(v, "y", 0.0);
        double z = invokeDouble(v, "z", 0.0);
        return new Vec3(x, y, z);
    }

    private static @Nullable Object invokeObject(Object target, String method) {
        try {
            return target.getClass().getMethod(method).invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static double invokeDouble(Object target, String method, double fallback) {
        try {
            Object res = target.getClass().getMethod(method).invoke(target);
            if (res instanceof Number n) return n.doubleValue();
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static long invokeLong(Object target, String method, long fallback) {
        try {
            Object res = target.getClass().getMethod(method).invoke(target);
            if (res instanceof Number n) return n.longValue();
        } catch (Throwable ignored) {
        }
        return fallback;
    }
}
