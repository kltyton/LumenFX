package com.kltyton.lumenfx.effect.simulation;

import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;

/**
 * Continuous time- and travel-based particle spawn scheduler for LumenFX emitters.
 * Evaluates exact constant-rate streams and arbitrary non-negative piecewise rate integrals
 * over normalized cycle age {@code [0, 1]}.
 */
public final class SpawnSchedule {
    @FunctionalInterface
    public interface SpawnRateEvaluator {
        double areaBetween(double u0, double u1);
    }

    private static final double TIME_EPS = 1e-12;
    private static final int ROOT_STEPS = 44;

    private final double cycleDuration;
    private final boolean repeating;
    private final SpawnRateEvaluator rateOverTime;
    private final double fixedRate;
    private final boolean coupleTimeAndTravelCarry;

    private double timeCarry;
    private double travelCarry;
    private boolean steadyClockArmed;
    private double steadyAnchorSec;
    private double steadyLastEndSec;
    private long steadySpawnCount;

    public SpawnSchedule(double cycleDuration, boolean repeating, SpawnRateEvaluator rateOverTime) {
        this(cycleDuration, repeating, rateOverTime, Double.NaN, false);
    }

    public SpawnSchedule(double cycleDuration, boolean repeating, SpawnRateEvaluator rateOverTime,
                         double fixedRate, boolean coupleTimeAndTravelCarry) {
        this.cycleDuration = cycleDuration;
        this.repeating = repeating;
        this.rateOverTime = rateOverTime;
        this.fixedRate = fixedRate;
        this.coupleTimeAndTravelCarry = coupleTimeAndTravelCarry;
    }

    public void clearState() {
        timeCarry = 0.0;
        travelCarry = 0.0;
        steadyClockArmed = false;
        steadyAnchorSec = 0.0;
        steadyLastEndSec = 0.0;
        steadySpawnCount = 0L;
    }

    public void clearTravelCarry() {
        if (!coupleTimeAndTravelCarry) {
            travelCarry = 0.0;
        }
    }

    public void stepTimeWindow(double phaseBaseSec, double fromSec, double toSec,
                               BooleanSupplier canSpawn, DoubleConsumer emitAtSec) {
        if (!(cycleDuration > 0.0) || !(toSec > fromSec)) return;
        double start = Math.max(0.0, fromSec);
        double end = repeating ? toSec : Math.min(toSec, cycleDuration);
        if (!(end > start)) return;

        if (Double.isFinite(fixedRate)) {
            stepSteadyTime(phaseBaseSec, start, end, canSpawn, emitAtSec);
            return;
        }

        double cursor = start;
        while (cursor < end - TIME_EPS) {
            long cycleIndex = Math.max(0L, (long) Math.floor(cursor / cycleDuration));
            double cycleOrigin = cycleIndex * cycleDuration;
            double segEnd = repeating ? Math.min(end, (cycleIndex + 1L) * cycleDuration) : Math.min(end, cycleDuration);
            if (!(segEnd > cursor)) {
                cursor = (cycleIndex + 1L) * cycleDuration;
                continue;
            }
            double u0 = clampUnit((cursor - cycleOrigin) / cycleDuration);
            double u1 = clampUnit((segEnd - cycleOrigin) / cycleDuration);
            double expected = Math.max(0.0, rateOverTime.areaBetween(u0, u1)) * cycleDuration;
            if (expected > 0.0) {
                double accum = timeCarry + expected;
                if (accum >= 1.0 - TIME_EPS) {
                    int count = (int) Math.floor(accum + TIME_EPS);
                    double startCarry = timeCarry;
                    for (int k = 1; k <= count; k++) {
                        double targetArea = (k - startCarry) / cycleDuration;
                        double uBirth = solveAreaRoot(rateOverTime, u0, u1, targetArea);
                        if (canSpawn.getAsBoolean()) {
                            emitAtSec.accept(phaseBaseSec + cycleOrigin + uBirth * cycleDuration);
                        }
                    }
                    timeCarry = Math.max(0.0, accum - count);
                } else {
                    timeCarry = accum;
                }
            }
            cursor = segEnd;
        }
    }

    private void stepSteadyTime(double phaseBaseSec, double start, double end,
                                BooleanSupplier canSpawn, DoubleConsumer emitAtSec) {
        if (!(fixedRate > 0.0)) return;
        if (!coupleTimeAndTravelCarry) {
            if (!steadyClockArmed) {
                steadyAnchorSec = start;
                steadyLastEndSec = start;
                steadySpawnCount = 0L;
                steadyClockArmed = true;
            } else if (start > steadyLastEndSec + TIME_EPS) {
                steadyAnchorSec += (start - steadyLastEndSec);
            }
            long next = steadySpawnCount + 1L;
            double nextStamp = steadyAnchorSec + next / fixedRate;
            while (nextStamp <= end) {
                if (nextStamp >= start && canSpawn.getAsBoolean()) {
                    emitAtSec.accept(phaseBaseSec + nextStamp);
                }
                steadySpawnCount = next;
                next++;
                nextStamp = steadyAnchorSec + next / fixedRate;
            }
            steadyLastEndSec = end;
            timeCarry = clampUnit((end - steadyAnchorSec) * fixedRate - steadySpawnCount);
            return;
        }
        double produced = fixedRate * (end - start);
        double total = timeCarry + produced;
        if (total < 1.0) {
            timeCarry = total;
            return;
        }
        double deficit = 1.0 - timeCarry;
        int emitted = 0;
        while (deficit <= produced) {
            double localOffset = Math.min(end - start, Math.max(0.0, deficit / fixedRate));
            if (canSpawn.getAsBoolean()) {
                emitAtSec.accept(phaseBaseSec + start + localOffset);
            }
            emitted++;
            deficit += 1.0;
        }
        timeCarry = Math.max(0.0, total - emitted);
    }

    public void stepTravelWindow(double movedUnits, double fromSec, double toSec,
                                 SpawnRateEvaluator rateOverTravel,
                                 BooleanSupplier canSpawn, DoubleConsumer emitAtFraction) {
        if (!(movedUnits > 0.0) || !(cycleDuration > 0.0)) return;
        double start = Math.max(0.0, fromSec);
        double end = repeating ? Math.max(start, toSec) : Math.min(Math.max(start, toSec), cycleDuration);
        double span = end - start;
        double carry = coupleTimeAndTravelCarry ? timeCarry : travelCarry;

        if (!(span > TIME_EPS)) {
            double u = clampUnit((start % cycleDuration) / cycleDuration);
            double uProbe = Math.min(1.0, u + 1e-4);
            double instantRate = Math.max(0.0, rateOverTravel.areaBetween(u, uProbe) / Math.max(1e-4, uProbe - u));
            carry = drainUniformTravel(movedUnits, instantRate, carry, canSpawn, emitAtFraction);
            writeTravelCarry(carry);
            return;
        }

        double cursor = start;
        while (cursor < end - TIME_EPS) {
            long cycleIndex = Math.max(0L, (long) Math.floor(cursor / cycleDuration));
            double cycleOrigin = cycleIndex * cycleDuration;
            double segEnd = repeating ? Math.min(end, (cycleIndex + 1L) * cycleDuration) : Math.min(end, cycleDuration);
            if (!(segEnd > cursor)) {
                cursor = (cycleIndex + 1L) * cycleDuration;
                continue;
            }
            double u0 = clampUnit((cursor - cycleOrigin) / cycleDuration);
            double u1 = clampUnit((segEnd - cycleOrigin) / cycleDuration);
            double uSpan = u1 - u0;
            if (uSpan > TIME_EPS) {
                double segMoved = movedUnits * ((segEnd - cursor) / span);
                double avgRate = Math.max(0.0, rateOverTravel.areaBetween(u0, u1)) / uSpan;
                double expected = segMoved * avgRate;
                if (expected > 0.0) {
                    double total = carry + expected;
                    if (total >= 1.0 - TIME_EPS) {
                        int count = (int) Math.floor(total + TIME_EPS);
                        double baseCarry = carry;
                        for (int k = 1; k <= count; k++) {
                            double targetArea = (k - baseCarry) * (uSpan / segMoved);
                            double uHit = solveAreaRoot(rateOverTravel, u0, u1, targetArea);
                            double frac = clampUnit((cycleOrigin + uHit * cycleDuration - start) / span);
                            if (canSpawn.getAsBoolean()) {
                                emitAtFraction.accept(frac);
                            }
                        }
                        carry = Math.max(0.0, total - count);
                    } else {
                        carry = total;
                    }
                }
            }
            cursor = segEnd;
        }
        writeTravelCarry(carry);
    }

    public void stepFixedSpacing(double movedUnits, double intervalUnits,
                                 BooleanSupplier canSpawn, DoubleConsumer emitAtFraction) {
        if (!(movedUnits > 0.0) || !(intervalUnits > 0.0)) return;
        double carry = coupleTimeAndTravelCarry ? timeCarry : travelCarry;
        carry = drainUniformTravel(movedUnits, 1.0 / intervalUnits, carry, canSpawn, emitAtFraction);
        writeTravelCarry(carry);
    }

    private double drainUniformTravel(double movedUnits, double density, double carry,
                                      BooleanSupplier canSpawn, DoubleConsumer emitAtFraction) {
        if (!(density > 0.0)) return carry;
        double generated = movedUnits * density;
        double total = carry + generated;
        if (total < 1.0 - TIME_EPS) return total;
        double needed = 1.0 - carry;
        while (needed <= generated + TIME_EPS) {
            if (canSpawn.getAsBoolean()) {
                emitAtFraction.accept(clampUnit(needed / generated));
            }
            needed += 1.0;
        }
        return Math.max(0.0, total - Math.floor(total + TIME_EPS));
    }

    private void writeTravelCarry(double value) {
        if (coupleTimeAndTravelCarry) {
            timeCarry = value;
        } else {
            travelCarry = value;
        }
    }

    private static double solveAreaRoot(SpawnRateEvaluator fn, double lo, double hi, double target) {
        if (target <= 0.0) return lo;
        if (target >= fn.areaBetween(lo, hi)) return hi;
        double low = lo, high = hi;
        for (int i = 0; i < ROOT_STEPS; i++) {
            double mid = 0.5 * (low + high);
            if (fn.areaBetween(lo, mid) < target) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return 0.5 * (low + high);
    }

    private static double clampUnit(double value) {
        return value <= 0.0 ? 0.0 : Math.min(1.0, value);
    }

    public static long firstScheduledBurst(double offsetSec, double repeatInterval, long maxRepeats,
                                           double windowStart, boolean inclusive) {
        if (maxRepeats <= 0L) return 0L;
        if (inclusive ? windowStart <= offsetSec : windowStart < offsetSec) return 0L;
        if (!(repeatInterval > 0.0)) return inclusive ? 0L : maxRepeats;
        double steps = (windowStart - offsetSec) / repeatInterval;
        long idx = inclusive ? (long) Math.ceil(steps) : (long) Math.floor(steps) + 1L;
        return Math.max(0L, Math.min(maxRepeats, idx));
    }

    public static double ageFraction(double ageSec, double maxLifeSec) {
        if (!(maxLifeSec > 0.0)) return 1.0;
        double ratio = ageSec / maxLifeSec;
        return ratio <= 0.0 ? 0.0 : Math.min(1.0, ratio);
    }
}
