package com.kltyton.lumenfx.client.simulation.clock;

import com.kltyton.lumenfx.host.LumenServerCompat;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Unified Minecraft tick-rate & interpolation clock (C05).
 *
 * <p>Honors {@code /tick rate}, {@code /tick freeze}, {@code /tick step}, and host {@code partialTick}
 * across simulation, frame extraction, and actor velocity conversion without hardcoding 20 TPS.</p>
 */
public final class VfxGameClock {
    public static final float DEFAULT_TPS = 20.0f;
    private static final float MIN_TPS = 1.0f;
    private static final float MAX_TPS = 10_000.0f;

    private static final class LevelClockState {
        long lastGameTime = Long.MIN_VALUE;
        float lastPartialTick = 0.0f;
        double accumulatedSeconds = 0.0;
    }

    private static final Map<Level, LevelClockState> LEVEL_CLOCKS = new WeakHashMap<>();

    private VfxGameClock() { }

    /** Returns the active tick rate in ticks per second, or {@code 0} while frozen and not stepping. */
    public static float effectiveTickRate(@Nullable Level level) {
        if (level == null) return DEFAULT_TPS;
        if (LumenServerCompat.isTickFrozen(level) && !LumenServerCompat.isTickStepping(level)) {
            return 0.0f;
        }
        return clampTickRate(LumenServerCompat.tickRate(level));
    }

    /** Returns the configured nominal tick rate (clamped to valid positive bounds). */
    public static float nominalTickRate(@Nullable Level level) {
        if (level == null) return DEFAULT_TPS;
        return clampTickRate(LumenServerCompat.tickRate(level));
    }

    public static boolean isFrozen(@Nullable Level level) {
        return level != null && LumenServerCompat.isTickFrozen(level) && !LumenServerCompat.isTickStepping(level);
    }

    /** Returns clamped partial tick respecting host freeze state (0 when frozen and not stepping). */
    public static float effectivePartialTick(@Nullable Level level, float rawPartialTick) {
        if (isFrozen(level)) {
            return 0.0f;
        }
        return Float.isFinite(rawPartialTick) ? Math.max(0.0f, Math.min(1.0f, rawPartialTick)) : 0.0f;
    }

    /**
     * Samples continuous, monotonic simulation time in seconds for {@code level} honoring
     * {@code /tick rate}, {@code /tick freeze}, {@code /tick step}, and {@code partialTick}.
     */
    public static synchronized double sampleGameTimeSeconds(@Nullable Level level, long gameTime, float rawPartialTick) {
        if (level == null) {
            float pt = Float.isFinite(rawPartialTick) ? Math.max(0.0f, Math.min(1.0f, rawPartialTick)) : 0.0f;
            return (gameTime + pt) / DEFAULT_TPS;
        }
        boolean frozen = isFrozen(level);
        float tps = nominalTickRate(level);
        float partial = frozen ? 0.0f : effectivePartialTick(level, rawPartialTick);
        LevelClockState state = LEVEL_CLOCKS.computeIfAbsent(level, ignored -> new LevelClockState());
        return advanceState(state, gameTime, partial, tps, frozen);
    }

    public static double sampleGameTimeSeconds(@Nullable Level level, float rawPartialTick) {
        long gameTime = level != null ? level.getGameTime() : 0L;
        return sampleGameTimeSeconds(level, gameTime, rawPartialTick);
    }

    /** Pure deterministic clock step helper (also used by unit tests for /tick rate, freeze, and step). */
    public static double advanceSeconds(
            double previousSeconds,
            long previousTick,
            float previousPartial,
            long currentTick,
            float currentPartial,
            float nominalTps,
            boolean frozen
    ) {
        float clampedTps = clampTickRate(nominalTps);
        float clampedCur = frozen ? 0.0f : (Float.isFinite(currentPartial) ? Math.max(0.0f, Math.min(1.0f, currentPartial)) : 0.0f);
        if (previousTick == Long.MIN_VALUE) {
            return (currentTick + clampedCur) / clampedTps;
        }
        if (frozen && currentTick == previousTick) {
            return previousSeconds;
        }
        double deltaTicks = (currentTick - previousTick) + (clampedCur - previousPartial);
        if (deltaTicks <= 0.0) {
            return previousSeconds;
        }
        return previousSeconds + (deltaTicks / clampedTps);
    }

    private static double advanceState(LevelClockState state, long gameTime, float partial, float tps, boolean frozen) {
        double next = advanceSeconds(
                state.accumulatedSeconds,
                state.lastGameTime,
                state.lastPartialTick,
                gameTime,
                partial,
                tps,
                frozen);
        state.accumulatedSeconds = next;
        state.lastGameTime = gameTime;
        state.lastPartialTick = frozen ? 0.0f : partial;
        return next;
    }

    /** Converts an entity's per-tick delta movement into Niagara cm/s using the level's active tick rate. */
    public static @Nullable double[] actorVelocityCmPerSec(@Nullable Entity entity) {
        if (entity == null) return null;
        float tps = effectiveTickRate(entity.level());
        if (tps <= 0.0f) {
            return new double[] { 0.0, 0.0, 0.0 };
        }
        Vec3 move = entity.getDeltaMovement();
        double cmPerSecond = tps * 100.0;
        return new double[] { move.x * cmPerSecond, move.z * cmPerSecond, move.y * cmPerSecond };
    }

    public static synchronized void clearLevel(@Nullable Level level) {
        if (level != null) {
            LEVEL_CLOCKS.remove(level);
        }
    }

    private static float clampTickRate(float tps) {
        if (!Float.isFinite(tps) || tps <= 0.0f) return DEFAULT_TPS;
        return Math.max(MIN_TPS, Math.min(MAX_TPS, tps));
    }
}
