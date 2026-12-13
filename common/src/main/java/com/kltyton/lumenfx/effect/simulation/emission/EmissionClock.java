package com.kltyton.lumenfx.effect.simulation.emission;

import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;

/**
 * Analytic emission accumulator and burst/lifetime timing helpers for particle emitters.
 * Supports arbitrary non-negative continuous rate integrals over normalized emitter age {@code [0, 1]},
 * exact constant-rate fast paths, and Unity-compatible shared time/distance fractional remainders.
 */
public final class EmissionClock {
    @FunctionalInterface
    public interface RateIntegral {
        double integral(double from, double to);
    }

    private static final double EPS = 1e-12;
    private static final int BISECT_STEPS = 44;

    private final double duration;
    private final boolean looping;
    private final RateIntegral rateIntegral;
    private final double constantRate;
    private final boolean sharedDistanceRemainder;

    private double timeRemainder;
    private double distanceRemainder;
    private boolean hasConstantPhase;
    private double constantOrigin;
    private double lastConstantEnd;
    private long constantEmitted;

    public EmissionClock(double duration, boolean looping, RateIntegral rateIntegral) {
        this(duration, looping, rateIntegral, Double.NaN, false);
    }

    public EmissionClock(double duration, boolean looping, RateIntegral rateIntegral,
                         double constantRate, boolean sharedDistanceRemainder) {
        this.duration = duration;
        this.looping = looping;
        this.rateIntegral = rateIntegral;
        this.constantRate = constantRate;
        this.sharedDistanceRemainder = sharedDistanceRemainder;
    }

    public void reset() {
        timeRemainder = 0.0;
        distanceRemainder = 0.0;
        hasConstantPhase = false;
        constantOrigin = 0.0;
        lastConstantEnd = 0.0;
        constantEmitted = 0L;
    }

    public void resetDistance() {
        if (!sharedDistanceRemainder) {
            distanceRemainder = 0.0;
        }
    }

    public void emitTime(double originOffset, double startElapsed, double endElapsed,
                         BooleanSupplier hasCapacity, DoubleConsumer onBorn) {
        if (!(duration > 0.0) || !(endElapsed > startElapsed)) return;
        double start = Math.max(0.0, startElapsed);
        double end = looping ? endElapsed : Math.min(endElapsed, duration);
        if (!(end > start)) return;

        if (Double.isFinite(constantRate)) {
            if (!(constantRate > 0.0)) return;
            if (!sharedDistanceRemainder) {
                if (!hasConstantPhase) {
                    constantOrigin = start;
                    lastConstantEnd = start;
                    constantEmitted = 0L;
                    hasConstantPhase = true;
                } else if (start > lastConstantEnd + EPS) {
                    constantOrigin += (start - lastConstantEnd);
                }
                long nextIndex = constantEmitted + 1L;
                double nextElapsed = constantOrigin + nextIndex / constantRate;
                while (nextElapsed <= end) {
                    if (nextElapsed >= start && hasCapacity.getAsBoolean()) {
                        onBorn.accept(originOffset + nextElapsed);
                    }
                    constantEmitted = nextIndex;
                    nextIndex++;
                    nextElapsed = constantOrigin + nextIndex / constantRate;
                }
                lastConstantEnd = end;
                timeRemainder = Math.max(0.0, Math.min(1.0, (end - constantOrigin) * constantRate - constantEmitted));
                return;
            }
            double produced = constantRate * (end - start);
            double cursor = timeRemainder;
            double total = cursor + produced;
            if (total < 1.0) {
                timeRemainder = total;
                return;
            }
            double needed = 1.0 - cursor;
            int spawns = 0;
            while (needed <= produced) {
                double born = originOffset + start + Math.min(end - start, Math.max(0.0, needed / constantRate));
                if (hasCapacity.getAsBoolean()) {
                    onBorn.accept(born);
                }
                spawns++;
                needed += 1.0;
            }
            timeRemainder = Math.max(0.0, total - spawns);
            return;
        }

        double cursorTime = start;
        while (cursorTime < end - EPS) {
            long cycle = Math.max(0L, (long) Math.floor(cursorTime / duration));
            double cycleStart = cycle * duration;
            double segEnd = looping ? Math.min(end, (cycle + 1L) * duration) : Math.min(end, duration);
            if (!(segEnd > cursorTime)) {
                cursorTime = (cycle + 1L) * duration;
                continue;
            }
            double u0 = clamp01((cursorTime - cycleStart) / duration);
            double u1 = clamp01((segEnd - cycleStart) / duration);
            double area = Math.max(0.0, rateIntegral.integral(u0, u1)) * duration;
            if (area > 0.0) {
                double total = timeRemainder + area;
                if (total >= 1.0 - EPS) {
                    int spawns = (int) Math.floor(total + EPS);
                    double remainingBase = timeRemainder;
                    for (int i = 1; i <= spawns; i++) {
                        double targetNorm = (i - remainingBase) / duration;
                        double uBorn = invertIntegral(rateIntegral, u0, u1, targetNorm);
                        if (hasCapacity.getAsBoolean()) {
                            onBorn.accept(originOffset + cycleStart + uBorn * duration);
                        }
                    }
                    timeRemainder = Math.max(0.0, total - spawns);
                } else {
                    timeRemainder = total;
                }
            }
            cursorTime = segEnd;
        }
    }

    public void emitDistance(double distance, double elapsedStart, double elapsedEnd,
                             RateIntegral distanceRateIntegral, BooleanSupplier hasCapacity, DoubleConsumer onFraction) {
        if (!(distance > 0.0) || !(duration > 0.0)) return;
        double start = Math.max(0.0, elapsedStart);
        double end = looping ? Math.max(start, elapsedEnd) : Math.min(Math.max(start, elapsedEnd), duration);
        double span = end - start;

        double acc = sharedDistanceRemainder ? timeRemainder : distanceRemainder;
        if (!(span > EPS)) {
            double u = clamp01((start % duration) / duration);
            double rate = Math.max(0.0, distanceRateIntegral.integral(u, Math.min(1.0, u + 1e-4)) / Math.max(1e-4, Math.min(1.0, u + 1e-4) - u));
            acc = emitConstantDistance(distance, rate, acc, hasCapacity, onFraction);
            storeDistanceRemainder(acc);
            return;
        }

        double cursorTime = start;
        while (cursorTime < end - EPS) {
            long cycle = Math.max(0L, (long) Math.floor(cursorTime / duration));
            double cycleStart = cycle * duration;
            double segEnd = looping ? Math.min(end, (cycle + 1L) * duration) : Math.min(end, duration);
            if (!(segEnd > cursorTime)) {
                cursorTime = (cycle + 1L) * duration;
                continue;
            }
            double u0 = clamp01((cursorTime - cycleStart) / duration);
            double u1 = clamp01((segEnd - cycleStart) / duration);
            double uSpan = u1 - u0;
            if (uSpan > EPS) {
                double segDist = distance * ((segEnd - cursorTime) / span);
                double segIntegral = Math.max(0.0, distanceRateIntegral.integral(u0, u1));
                double expected = segDist * (segIntegral / uSpan);
                if (expected > 0.0) {
                    double total = acc + expected;
                    if (total >= 1.0 - EPS) {
                        int spawns = (int) Math.floor(total + EPS);
                        double baseAcc = acc;
                        for (int i = 1; i <= spawns; i++) {
                            double targetInt = (i - baseAcc) * (uSpan / segDist);
                            double uHit = invertIntegral(distanceRateIntegral, u0, u1, targetInt);
                            double tHit = cycleStart + uHit * duration;
                            double frac = clamp01((tHit - start) / span);
                            if (hasCapacity.getAsBoolean()) {
                                onFraction.accept(frac);
                            }
                        }
                        acc = Math.max(0.0, total - spawns);
                    } else {
                        acc = total;
                    }
                }
            }
            cursorTime = segEnd;
        }
        storeDistanceRemainder(acc);
    }

    public void emitDistance(double distance, double spacing, BooleanSupplier hasCapacity, DoubleConsumer onFraction) {
        if (!(distance > 0.0) || !(spacing > 0.0)) return;
        double acc = sharedDistanceRemainder ? timeRemainder : distanceRemainder;
        acc = emitConstantDistance(distance, 1.0 / spacing, acc, hasCapacity, onFraction);
        storeDistanceRemainder(acc);
    }

    private double emitConstantDistance(double distance, double ratePerUnit, double acc,
                                        BooleanSupplier hasCapacity, DoubleConsumer onFraction) {
        if (!(ratePerUnit > 0.0)) return acc;
        double produced = distance * ratePerUnit;
        double total = acc + produced;
        if (total < 1.0 - EPS) {
            return total;
        }
        double needed = 1.0 - acc;
        while (needed <= produced + EPS) {
            double frac = clamp01(needed / produced);
            if (hasCapacity.getAsBoolean()) {
                onFraction.accept(frac);
            }
            needed += 1.0;
        }
        return Math.max(0.0, total - Math.floor(total + EPS));
    }

    private void storeDistanceRemainder(double value) {
        if (sharedDistanceRemainder) {
            timeRemainder = value;
        } else {
            distanceRemainder = value;
        }
    }

    private static double invertIntegral(RateIntegral fn, double lo, double hi, double target) {
        if (target <= 0.0) return lo;
        double full = fn.integral(lo, hi);
        if (target >= full) return hi;
        double a = lo;
        double b = hi;
        for (int i = 0; i < BISECT_STEPS; i++) {
            double mid = 0.5 * (a + b);
            if (fn.integral(lo, mid) < target) {
                a = mid;
            } else {
                b = mid;
            }
        }
        return 0.5 * (a + b);
    }

    private static double clamp01(double v) {
        return v <= 0.0 ? 0.0 : Math.min(1.0, v);
    }

    public static long firstBurstRepeat(double start, double interval, long repeats, double before, boolean includeStart) {
        if (repeats <= 0L) return 0L;
        if (includeStart ? before <= start : before < start) return 0L;
        if (!(interval > 0.0)) return includeStart ? 0L : repeats;
        double delta = (before - start) / interval;
        long idx = includeStart ? (long) Math.ceil(delta) : (long) Math.floor(delta) + 1L;
        return Math.max(0L, Math.min(repeats, idx));
    }

    public static double burstTime(double start, double interval, long repeat) {
        return start + interval * repeat;
    }

    public static double normalizedLifetime(double elapsed, double lifetime) {
        if (!(lifetime > 0.0)) return 1.0;
        double ratio = elapsed / lifetime;
        if (!(ratio > 0.0)) return 0.0;
        return Math.min(1.0, ratio);
    }
}
