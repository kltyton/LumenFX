package com.kltyton.lumenfx.client.scene.physics;

import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField.Clipmap;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField.Command;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField.ScalarCommand;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField.ScalarTarget;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField.VectorCommand;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField.VectorTarget;
import com.kltyton.lumenfx.api.client.physics.ParticleFields;
import com.kltyton.lumenfx.api.client.physics.ParticleFields.Field;
import com.kltyton.lumenfx.api.client.physics.ParticleFields.Kind;
import com.kltyton.lumenfx.api.client.physics.PhysicsFieldGraph;
import com.kltyton.lumenfx.api.client.physics.PhysicsFieldNodes;
import com.kltyton.lumenfx.api.client.physics.PhysicsFieldOperators;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.host.LumenMcCompat;

/**
 * Automatically synthesizes a standard Chaos {@link NiagaraPhysicsField} (supporting both CPU VectorVM
 * and GPU compute shader sampling via {@link PhysicsFieldGraph#analytic}) from live Minecraft world weather,
 * explosions, fast moving entities/vehicles, and {@link PhysicsModInterop} external physics forces.
 */
public final class MinecraftPhysicsFieldBridge {
    private static final double ENTITY_SCAN_RADIUS = 36.0;
    private static final double MIN_ENTITY_WAKE_SPEED_MPS = 3.0;
    private static final int MAX_WAKE_FIELDS = 8;
    private static final float CLIPMAP_HALF_EXTENT_CM = 4800.0f; // 48 blocks
    private static final int CLIPMAP_RESOLUTION = 32;
    private static final float DEFAULT_EXPLOSION_TTL_SECONDS = 0.5f;
    private static final long DEMAND_IDLE_TICKS = 100L;

    public record TransientImpulse(Vec3 centerMc, float radiusMeters, float strengthMps,
                                   float createdAtSeconds, float ttlSeconds) { }

    private record WakeCandidate(Vec3 centerMc, float radiusMeters, Vec3 velocityMc, double speedSq) { }

    private static final class WorldState {
        volatile @Nullable NiagaraPhysicsField field;
        volatile @Nullable Environment environment;
        long particleDemand = Long.MIN_VALUE;
        final List<TransientImpulse> impulses = new ArrayList<>();
        long lastDemandTick = Long.MIN_VALUE;
        long lastBuildTick = Long.MIN_VALUE;
    }

    private static final Map<ClientLevel, WorldState> STATES = new ConcurrentHashMap<>();

    public static void markDemand(ClientLevel level) {
        WorldState state = STATES.computeIfAbsent(level, ignored -> new WorldState());
        long now = level.getGameTime();
        state.lastDemandTick = now;
        if (state.field == null) {
            rebuild(level, state, now, PhysicsModInterop.FrameData.EMPTY);
        }
    }

    public static void recordExplosion(ClientLevel level, Vec3 centerMc, float radiusMeters, float strengthMps) {
        WorldState state = STATES.computeIfAbsent(level, ignored -> new WorldState());
        float nowSec = level.getGameTime() * 0.05f;
        synchronized (state.impulses) {
            state.impulses.add(new TransientImpulse(centerMc, Math.max(1.5f, radiusMeters),
                    Math.max(1.0f, strengthMps), nowSec, DEFAULT_EXPLOSION_TTL_SECONDS));
            if (state.impulses.size() > 16) {
                state.impulses.remove(0);
            }
        }
    }

    public static void tick(ClientLevel level, PhysicsModInterop.FrameData interopFrame) {
        WorldState state = STATES.get(level);
        if (state == null) return;
        long now = level.getGameTime();
        if (state.lastDemandTick < now - DEMAND_IDLE_TICKS && state.particleDemand < now - DEMAND_IDLE_TICKS) {
            return;
        }
        rebuild(level, state, now, interopFrame);
    }

    /** Compact world-unit counterpart of the same tick snapshot, for native JSON particle solvers. */
    public record Environment(Vec3 wind, ParticleFields forces) {
        public static final Environment EMPTY = new Environment(Vec3.ZERO, ParticleFields.EMPTY);
    }

    public static Environment particles(ClientLevel level) {
        WorldState state = STATES.computeIfAbsent(level, ignored -> new WorldState());
        state.particleDemand = level.getGameTime();
        if (state.environment == null) rebuild(level, state, state.particleDemand, PhysicsModInterop.FrameData.EMPTY);
        Environment result = state.environment;
        return result == null ? Environment.EMPTY : result;
    }

    public static Environment buildEnvironment(float seconds, float rain, float thunder,
                                              List<TransientImpulse> impulses, List<PhysicsModInterop.ExternalForceSample> forces) {
        var wind = computeWindVectorUe(seconds, rain, thunder);
        var fields = new ArrayList<Field>();
        Vec3 up = new Vec3(0, 1, 0);
        for (var imp : impulses) {
            if (fields.size() >= 16) break;
            float age = Math.max(0, seconds - imp.createdAtSeconds());
            if (!(age < imp.ttlSeconds() && imp.radiusMeters() > 0)) continue;
            // Normalize the decaying acceleration so its integral equals the requested impulse.
            float gain = 2 * imp.strengthMps() * (1 - age / imp.ttlSeconds()) / imp.ttlSeconds();
            if (!Float.isFinite(gain) || !(imp.centerMc().lengthSqr() <= 1e18)) continue;
            fields.add(Field.sphere(Kind.RADIAL, imp.centerMc(), up,
                    Math.max(.001f, Math.min(4096, imp.radiusMeters())), Math.max(-4096, Math.min(4096, gain))));
        }
        int count = 0;
        for (var force : forces) {
            if (count >= MAX_WAKE_FIELDS) break;
            double speed = force.vectorMc().length();
            if (!(speed > 0.01 && Double.isFinite(speed) && force.radiusMeters() > 0.1
                    && force.centerMc().lengthSqr() <= 1e18)) continue;
            fields.add(Field.sphere(force.radialImpulse() ? Kind.RADIAL : Kind.DIRECTIONAL, force.centerMc(),
                    force.vectorMc().scale(1 / speed), (float) Math.min(4096, force.radiusMeters()), (float) Math.min(4096, speed)));
            count++;
        }
        return new Environment(new Vec3(wind.x, wind.z, wind.y).scale(.01), new ParticleFields(fields));
    }

    public static @Nullable NiagaraPhysicsField snapshot(ClientLevel level) {
        markDemand(level);
        WorldState state = STATES.get(level);
        return state == null ? null : state.field;
    }

    public static void remove(ClientLevel level) {
        STATES.remove(level);
    }

    public static void clear() {
        STATES.clear();
    }

    /**
     * Pure deterministic builder for MC weather wind, transient radial impulses, and localized wake/external forces.
     * Separated from {@link ClientLevel} so unit tests can verify CPU and GPU graph packing directly.
     */
    public static NiagaraPhysicsField buildField(float worldSeconds, Vec3 focusMc,
                                                 float rainStrength, float thunderStrength,
                                                 List<TransientImpulse> activeImpulses,
                                                 List<PhysicsModInterop.ExternalForceSample> externalForces) {
        List<Command> commands = new ArrayList<>();

        // 1. Ambient & storm atmospheric wind field
        Vec3 windUe = computeWindVectorUe(worldSeconds, rainStrength, thunderStrength);
        float windMag = (float) windUe.length();
        if (windMag > 1.0e-3f) {
            Vec3 windDir = windUe.scale(1.0 / windMag);
            var uniformWind = new PhysicsFieldNodes.UniformVector(windMag, windDir);
            commands.add(new VectorCommand(VectorTarget.LINEAR_FORCE, worldSeconds, uniformWind));
            commands.add(new VectorCommand(VectorTarget.LINEAR_VELOCITY, worldSeconds,
                    new PhysicsFieldNodes.UniformVector(windMag * 0.35f, windDir)));
        }

        // 2. Transient radial shockwaves / explosions (decayed linearly over TTL)
        for (TransientImpulse imp : activeImpulses) {
            float age = Math.max(0.0f, worldSeconds - imp.createdAtSeconds());
            if (age >= imp.ttlSeconds()) continue;
            float decay = 1.0f - (age / imp.ttlSeconds());
            Vec3 centerUe = toUe(imp.centerMc());
            float radiusCm = imp.radiusMeters() * 100.0f;
            float strengthCm = imp.strengthMps() * 100.0f * decay;

            var falloff = new PhysicsFieldNodes.RadialFalloff(
                    1.0f, 0.0f, 1.0f, 0.0f, radiusCm, centerUe, PhysicsFieldNodes.Falloff.LINEAR);
            var radial = new PhysicsFieldNodes.RadialVector(strengthCm, centerUe);
            var impulseNode = new PhysicsFieldOperators.SumVector(
                    1.0f, PhysicsFieldOperators.Operation.ADD, falloff, radial, null);
            commands.add(new VectorCommand(VectorTarget.LINEAR_IMPULSE, imp.createdAtSeconds(), impulseNode));

            var strainNode = new PhysicsFieldNodes.RadialFalloff(
                    strengthCm * 0.5f, 0.0f, 1.0f, 0.0f, radiusCm, centerUe, PhysicsFieldNodes.Falloff.SQUARED);
            commands.add(new ScalarCommand(ScalarTarget.EXTERNAL_CLUSTER_STRAIN, imp.createdAtSeconds(), strainNode));
        }

        // 3. Localized wakes & external physics mod forces
        int addedForces = 0;
        for (PhysicsModInterop.ExternalForceSample ext : externalForces) {
            if (addedForces >= MAX_WAKE_FIELDS) break;
            float magCm = (float) (ext.vectorMc().length() * 100.0);
            if (magCm < 1.0f || ext.radiusMeters() <= 0.1f) continue;
            Vec3 centerUe = toUe(ext.centerMc());
            float radiusCm = ext.radiusMeters() * 100.0f;
            var falloff = new PhysicsFieldNodes.RadialFalloff(
                    1.0f, 0.0f, 1.0f, 0.0f, radiusCm, centerUe, PhysicsFieldNodes.Falloff.SQUARED);
            NiagaraPhysicsField.VectorNode vecNode = ext.radialImpulse()
                    ? new PhysicsFieldNodes.RadialVector(magCm, centerUe)
                    : new PhysicsFieldNodes.UniformVector(magCm, toUe(ext.vectorMc()).normalize());
            var bounded = new PhysicsFieldOperators.SumVector(
                    1.0f, PhysicsFieldOperators.Operation.ADD, falloff, vecNode, null);
            commands.add(new VectorCommand(
                    ext.radialImpulse() ? VectorTarget.LINEAR_IMPULSE : VectorTarget.LINEAR_VELOCITY,
                    worldSeconds, bounded));
            addedForces++;
        }

        Clipmap clipmap = new Clipmap(toUe(focusMc), CLIPMAP_HALF_EXTENT_CM, CLIPMAP_RESOLUTION);
        return PhysicsFieldGraph.analytic(worldSeconds, clipmap, commands);
    }

    public static Vec3 computeWindVectorUe(float worldSeconds, float rainStrength, float thunderStrength) {
        double angle = 0.65 + 0.35 * Math.sin(worldSeconds * 0.07) + 0.15 * Math.cos(worldSeconds * 0.19);
        double gust = 1.0 + 0.25 * Math.sin(worldSeconds * 0.93) * (0.3 + 0.7 * Math.max(rainStrength, thunderStrength));
        double speedCm = (75.0 + rainStrength * 185.0 + thunderStrength * 340.0) * gust;
        double mcVx = Math.cos(angle) * speedCm;
        double mcVz = Math.sin(angle) * speedCm;
        double mcVy = thunderStrength * 35.0 * Math.sin(worldSeconds * 1.4);
        // UE axes: X = mcX, Y = mcZ, Z = mcY
        return new Vec3(mcVx, mcVz, mcVy);
    }

    private static void rebuild(ClientLevel level, WorldState state, long nowTick,
                                PhysicsModInterop.FrameData interopFrame) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level != level) return;
        var camEntity = LumenMcCompat.mainCameraEntity();
        Vec3 focus = mc.player != null ? mc.player.position()
                : (camEntity != null ? camEntity.position() : Vec3.ZERO);
        float worldSeconds = nowTick * 0.05f;

        List<TransientImpulse> liveImpulses;
        synchronized (state.impulses) {
            Iterator<TransientImpulse> it = state.impulses.iterator();
            while (it.hasNext()) {
                TransientImpulse imp = it.next();
                if (worldSeconds - imp.createdAtSeconds() >= imp.ttlSeconds()) {
                    it.remove();
                }
            }
            liveImpulses = List.copyOf(state.impulses);
        }

        List<PhysicsModInterop.ExternalForceSample> forces = new ArrayList<>(interopFrame.forces());

        // Scan fast-moving vanilla entities near the focus for aerodynamic wakes
        List<WakeCandidate> wakes = new ArrayList<>();
        double maxDistSq = ENTITY_SCAN_RADIUS * ENTITY_SCAN_RADIUS;
        double minSpeedSq = MIN_ENTITY_WAKE_SPEED_MPS * MIN_ENTITY_WAKE_SPEED_MPS;
        for (Entity entity : level.entitiesForRendering()) {
            if (entity == null || !entity.isAlive() || entity.isSpectator()) continue;
            Vec3 pos = entity.position();
            if (pos.distanceToSqr(focus) > maxDistSq) continue;
            Vec3 velMps = entity.getDeltaMovement().scale(20.0);
            double speedSq = velMps.lengthSqr();
            if (speedSq < minSpeedSq) continue;
            AABB box = entity.getBoundingBox();
            float r = (float) Math.max(1.8, Math.min(8.0,
                    Math.max(box.getXsize(), Math.max(box.getYsize(), box.getZsize())) * 1.4));
            wakes.add(new WakeCandidate(box.getCenter(), r, velMps.scale(0.45), speedSq));
        }
        wakes.sort(Comparator.comparingDouble(WakeCandidate::speedSq).reversed());
        int limit = Math.min(wakes.size(), Math.max(0, MAX_WAKE_FIELDS - forces.size()));
        for (int i = 0; i < limit; i++) {
            WakeCandidate w = wakes.get(i);
            forces.add(new PhysicsModInterop.ExternalForceSample(w.centerMc(), w.radiusMeters(), w.velocityMc(), false));
        }

        float rain = level.getRainLevel(1.0f), thunder = level.getThunderLevel(1.0f);
        state.field = state.lastDemandTick >= nowTick - DEMAND_IDLE_TICKS
                ? buildField(worldSeconds, focus, rain, thunder, liveImpulses, forces) : null;
        state.environment = state.particleDemand >= nowTick - DEMAND_IDLE_TICKS
                ? buildEnvironment(worldSeconds, rain, thunder, liveImpulses, forces) : null;
        state.lastBuildTick = nowTick;
    }

    static Vec3 toUe(Vec3 mc) {
        return new Vec3(mc.x * 100.0, mc.z * 100.0, mc.y * 100.0);
    }
}
