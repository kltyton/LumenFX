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
 * <p>Strictly separates confirmed integer tick progress ({@code confirmedTick} / {@code confirmedSeconds})
 * from ephemeral sub-tick render interpolation ({@code partialTick / tps}) so {@code /tick rate},
 * {@code /tick freeze}, {@code /tick step}, and transient client tick prediction/rollback never
 * double-count or permanently over-accumulate simulation time.</p>
 */
public final class VfxGameClock {
    public static final float DEFAULT_TPS = 20.0f;
    private static final float MIN_TPS = 1.0f;
    private static final float MAX_TPS = 10_000.0f;

    /** Immutable step state for deterministic testing and per-level tick tracking. */
    public record ClockState(long confirmedTick, double confirmedSeconds, double sampledSeconds) {
        public static final ClockState INITIAL = new ClockState(Long.MIN_VALUE, 0.0, 0.0);
    }

    private static final class LevelClockState {
        ClockState state = ClockState.INITIAL;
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
     * Samples simulation time in seconds for {@code level} honoring {@code /tick rate},
     * {@code /tick freeze}, {@code /tick step}, client tick reconciliation, and {@code partialTick}.
     */
    public static synchronized double sampleGameTimeSeconds(@Nullable Level level, long gameTime, float rawPartialTick) {
        if (level == null) {
            float pt = Float.isFinite(rawPartialTick) ? Math.max(0.0f, Math.min(1.0f, rawPartialTick)) : 0.0f;
            return (gameTime + pt) / DEFAULT_TPS;
        }
        boolean frozen = isFrozen(level);
        float tps = nominalTickRate(level);
        float partial = frozen ? 0.0f : effectivePartialTick(level, rawPartialTick);
        LevelClockState holder = LEVEL_CLOCKS.computeIfAbsent(level, ignored -> new LevelClockState());
        holder.state = stepClock(holder.state, gameTime, partial, tps, frozen);
        return holder.state.sampledSeconds();
    }

    public static double sampleGameTimeSeconds(@Nullable Level level, float rawPartialTick) {
        long gameTime = level != null ? level.getGameTime() : 0L;
        return sampleGameTimeSeconds(level, gameTime, rawPartialTick);
    }

    /**
     * Pure deterministic clock advancement separating confirmed tick seconds from ephemeral
     * sub-tick interpolation. Client tick overshoot followed by server rollback reconciles cleanly
     * so frozen endpoints before and after {@code /tick step N} at rate {@code R} advance by
     * exactly {@code N / R} seconds.
     */
    public static ClockState stepClock(
            ClockState previous,
            long currentTick,
            float currentPartial,
            float nominalTps,
            boolean frozen
    ) {
        float clampedTps = clampTickRate(nominalTps);
        float clampedPartial = frozen
                ? 0.0f
                : (Float.isFinite(currentPartial) ? Math.max(0.0f, Math.min(1.0f, currentPartial)) : 0.0f);
        if (previous == null || previous.confirmedTick() == Long.MIN_VALUE) {
            double confirmed = currentTick / (double) clampedTps;
            double sampled = confirmed + (clampedPartial / (double) clampedTps);
            return new ClockState(currentTick, confirmed, sampled);
        }
        long tickDelta = currentTick - previous.confirmedTick();
        double confirmed = previous.confirmedSeconds() + (tickDelta / (double) clampedTps);
        if (confirmed < 0.0) {
            confirmed = 0.0;
        }
        double sampled = confirmed + (clampedPartial / (double) clampedTps);
        return new ClockState(currentTick, confirmed, sampled);
    }

    /** Convenience stateless helper preserved for compatibility. */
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
        ClockState prev = previousTick == Long.MIN_VALUE
                ? ClockState.INITIAL
                : new ClockState(previousTick, Math.max(0.0, previousSeconds - (previousPartial / (double) clampedTps)), previousSeconds);
        return stepClock(prev, currentTick, currentPartial, clampedTps, frozen).sampledSeconds();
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
