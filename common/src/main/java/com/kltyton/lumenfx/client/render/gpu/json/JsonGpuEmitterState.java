package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import java.util.SplittableRandom;
import net.minecraft.world.phys.Vec3;
import com.kltyton.lumenfx.client.simulation.budget.LumenDynamicLodPolicy;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget;

/**
 * Lightweight CPU-side emission clock and GPU slot lease for a single GPU-simulated JSON emitter.
 *
 * <p>Per-frame emission timing ({@code rate}, {@code distance_spacing}, {@code movement_threshold},
 * {@code bursts}, {@code delay}, {@code duration}, {@code loop}) runs in O(1) primitives on CPU so
 * emitter lifecycle, ribbon continuity, and {@code isFinished()} remain exact without any GPU readback,
 * while all per-particle birth/physics/ribbon-subdivision executes on the GPU.</p>
 */
public final class JsonGpuEmitterState {
    private final EmitterDefinition definition;
    private final int seedHash;
    private final SplittableRandom random;
    private final double maxLifetimeBound;
    private final int[] burstNextCycle;

    private double started = Double.NaN;
    private double previousTime = Double.NaN;
    private Pose previousPose;
    private boolean wasEmitting;
    private boolean hadEmissionInput;
    private boolean pendingInitialBurst;
    private double timeCarry;
    private double distanceCarry;
    private int ribbonGen;
    private int spawnCursor;
    private double lastAliveUntil = Double.NEGATIVE_INFINITY;

    private int slotBase = -1;
    private int defIndex = -1;
    private long catalogGeneration = Long.MIN_VALUE;
    private boolean needsGpuReset = true;
    private long lastActiveFrame = -1L;
    long volumeFrame = -1, volumeSignature;
    int volumeOffset, volumeEpoch;
    float volumeX, volumeY, volumeZ;

    // Zero-allocation cached material pool lookup
    Object cachedPool;
    long cachedPoolGeneration = Long.MIN_VALUE;
    Object cachedPoolMaterial;
    Object cachedPoolMaterialParameters;
    boolean cachedPoolReceivesDecals;

    // Zero-allocation step output fields (populated by stepEmissionInPlace)
    Pose stepPrevPose;
    double stepPrevTime;
    int stepSpawnCount;
    int stepSpawnStartCursor;
    int stepRibbonGen;
    double stepNormAge;
    double stepElapsedAge;
    boolean stepEmitting;

    public JsonGpuEmitterState(EmitterDefinition definition, long seed) {
        this.definition = definition;
        this.seedHash = (int) (seed ^ (seed >>> 32));
        this.random = new SplittableRandom(seed ^ 0x2545f4914f6cdd1dL);
        this.maxLifetimeBound = Math.max(0.01, definition.lifetime().magnitudeBound());
        this.burstNextCycle = new int[definition.bursts().size()];
    }

    public EmitterDefinition definition() { return definition; }
    public int seedHash() { return seedHash; }
    public int slotBase() { return slotBase; }
    public int defIndex() { return defIndex; }
    public long catalogGeneration() { return catalogGeneration; }
    public int spawnCursor() { return spawnCursor; }
    public int ribbonGen() { return ribbonGen; }
    public Pose previousPose() { return previousPose; }
    public double previousTime() { return previousTime; }
    public long lastActiveFrame() { return lastActiveFrame; }

    void assignSlot(int slotBase, int defIndex, long generation) {
        volumeFrame = -1;
        this.slotBase = slotBase;
        this.defIndex = defIndex;
        this.catalogGeneration = generation;
        this.needsGpuReset = true;
        this.spawnCursor = 0;
    }

    void markSubmitted(long frame) { lastActiveFrame = frame; }
    void relocateSlot(int base) { slotBase = base; }

    void detachSlot() {
        volumeFrame = -1;
        this.slotBase = -1;
        this.defIndex = -1;
        this.needsGpuReset = true;
        this.cachedPool = null;
        this.cachedPoolGeneration = Long.MIN_VALUE;
    }

    boolean consumeGpuReset() {
        boolean r = needsGpuReset;
        needsGpuReset = false;
        return r;
    }

    /** mayEmitAgain describes the owner lifetime, independent of this frame's pose availability. */
    public boolean isFinished(double now, boolean mayEmitAgain) {
        if (Double.isNaN(started)) return !mayEmitAgain;
        if (mayEmitAgain) {
            double elapsed = now - started - definition.delay();
            if (definition.looping() || elapsed < definition.duration()) return false;
        }
        return now >= lastAliveUntil;
    }

    /**
     * Advances the CPU emission schedule by one frame and returns the number of particles to spawn
     * on the GPU starting at {@code spawnCursorBefore}.
     */
    public StepResult stepEmission(double now, Pose pose, boolean emitting, boolean paused, long frameIndex) {
        stepEmissionInPlace(now, pose, emitting, paused, frameIndex);
        return new StepResult(stepPrevPose, stepPrevTime, stepSpawnCount, stepSpawnStartCursor,
                stepRibbonGen, stepNormAge, stepElapsedAge, stepEmitting);
    }

    /** Zero-allocation hot-path version writing outputs directly into this state's step fields. */
    void stepEmissionInPlace(double now, Pose pose, boolean emitting, boolean paused, long frameIndex) {
        this.lastActiveFrame = frameIndex;
        if (Double.isNaN(started)) {
            started = now;
            pendingInitialBurst = emitting && definition.delay() == 0 && !definition.bursts().isEmpty();
            previousTime = now;
            previousPose = pose;
        }
        Pose prevPoseSnapshot = previousPose == null ? pose : previousPose;
        double prevTimeSnapshot = previousTime;
        if (paused || now <= previousTime) {
            previousPose = pose;
            hadEmissionInput = emitting;
            stepPrevPose = prevPoseSnapshot;
            stepPrevTime = prevTimeSnapshot;
            stepSpawnCount = 0;
            stepSpawnStartCursor = spawnCursor;
            stepRibbonGen = ribbonGen;
            stepNormAge = normalizedEmitterAge(now);
            stepElapsedAge = Math.max(0.0, now - started - definition.delay());
            stepEmitting = wasEmitting;
            return;
        }

        double delay = definition.delay();
        double duration = definition.duration();
        double before = previousTime - started - delay;
        double elapsed = now - started - delay;
        boolean active = emitting && elapsed >= 0.0 && (definition.looping() || before < duration);
        if (active && !wasEmitting) {
            ribbonGen++;
            // Keep the fractional time-rate debt across sample gaps, but never
            // interpolate distance across a missing pose or connect a stale ribbon.
            distanceCarry = 0.0;
            if (!hadEmissionInput) {
                prevPoseSnapshot = pose;
            }
        }

        long requested = 0;
        if (active) {
            double activeStart = Math.max(before, 0.0);
            double activeEnd = definition.looping() ? elapsed : Math.min(elapsed, duration);
            double activeDt = Math.max(0.0, activeEnd - activeStart);
            double emNorm = normalizedEmitterAge(now);

            // Time-based rate emission
            double rate = Math.max(0.0, definition.rate().sample(emNorm, random.nextDouble()));
            if (rate > 0.0 && activeDt > 0.0) {
                double expected = timeCarry + rate * activeDt;
                double count = Math.floor(expected);
                timeCarry = Double.isFinite(count) ? expected - count : 0;
                requested += (int) count;
            }

            // Distance-based emission
            double spacing = definition.distanceSpacing();
            if (spacing > 0.0) {
                Vec3 a = prevPoseSnapshot.position();
                Vec3 b = pose.position();
                double dist = a.distanceTo(b);
                if (dist > 0.0 && dist <= definition.movementThreshold()) {
                    double totalDist = distanceCarry + dist;
                    double count = Math.floor(totalDist / spacing);
                    distanceCarry = Double.isFinite(count) ? totalDist - count * spacing : 0;
                    requested += (int) count;
                } else if (dist > definition.movementThreshold()) {
                    // Teleport / large jump breaks ribbon continuity cleanly
                    ribbonGen++;
                    distanceCarry = 0.0;
                }
            }

            // Bursts
            var bursts = definition.bursts();
            for (int bi = 0, bn = bursts.size(); bi < bn; bi++) {
                var burst = bursts.get(bi);
                // Initial pose capture is a zero step. If the next advancing frame
                // has no sample, defer just the scheduled t=0 birth to the first fresh
                // pose. Do not replay intervening interval bursts or previous loops.
                if (pendingInitialBurst && burst.time() == 0 && activeStart > 0 && elapsed < duration) {
                    requested += burstsIn(bi, burst, 0, 0, emNorm);
                }
                double cycleTime = definition.looping() ? elapsed % duration : Math.min(elapsed, duration);
                double prevCycleTime = definition.looping() ? activeStart % duration : activeStart;
                double wraps = definition.looping() ? Math.floor(elapsed / duration) - Math.floor(activeStart / duration) : 0;
                if (wraps > 0) {
                    // Finish the tail of the old loop before advancing to the next one.
                    requested += burstsIn(bi, burst, prevCycleTime, duration, emNorm);
                    if (wraps > 1) {
                        burstNextCycle[bi] = 0;
                        requested += Math.min(definition.maximumParticles(),
                                (wraps - 1) * burstsIn(bi, burst, 0, duration, emNorm));
                    }
                    prevCycleTime = 0;
                    burstNextCycle[bi] = 0;
                }
                requested += burstsIn(bi, burst, prevCycleTime, cycleTime, emNorm);
            }
            pendingInitialBurst = false;
        }

        // Cap per-frame spawns to maxParticles and apply adaptive global FX budget under pressure
        int maxP = definition.maximumParticles();
        int spawnCount = (int) Math.min(requested, maxP);
        // A constraint lattice/grid is an indivisible allocation. Partial LOD changes its topology.
        if (spawnCount > 1 && (definition.gpuPhysics() == null || definition.gpuPhysics().solver().code < 5)) {
            var budget = LumenGlobalFxBudget.INSTANCE;
            int requestedSpawn = spawnCount;
            if (budget.combinedPressure() > 0.85f) {
                spawnCount = budget.scaleSpawnCount(spawnCount,
                        LumenDynamicLodPolicy.Tier.FULL);
            }
            if (definition.gpuPhysics() != null && budget.physicsBirthScale() < 1.0f) {
                // Both controls impose ceilings. Multiplying them would penalize the same load twice.
                spawnCount = Math.min(spawnCount, Math.max(1, Math.round(requestedSpawn * budget.physicsBirthScale())));
            }
        }

        if (spawnCursor > Integer.MAX_VALUE - spawnCount) {
            spawnCursor = maxP + spawnCursor % maxP;
        }
        int cursorBefore = spawnCursor;
        if (spawnCount > 0) {
            spawnCursor += spawnCount;
            lastAliveUntil = Math.max(lastAliveUntil, now + maxLifetimeBound + 0.05);
        }

        // A dormant vapor slot may return without advancing the host emission ring.
        if (active && spawnCursor > 0 && definition.gpuPhysics() != null) {
            var vapor = definition.gpuPhysics().dynamics().vapor();
            if (vapor != null && vapor.condense() != null)
                lastAliveUntil = Math.max(lastAliveUntil, now + maxLifetimeBound + 0.05);
        }
        // Event births never leave the device. Reserve the validated child pool and keep it
        // alive through the last possible tail without synchronously reading a counter.
        if (active && definition.gpuPhysics() != null && definition.gpuPhysics().onEvent() != null) {
            spawnCursor = maxP;
            lastAliveUntil = Math.max(lastAliveUntil, now + maxLifetimeBound + 0.05);
        }
        wasEmitting = active;
        hadEmissionInput = emitting;
        previousTime = now;
        previousPose = pose;

        stepPrevPose = prevPoseSnapshot;
        stepPrevTime = prevTimeSnapshot;
        stepSpawnCount = spawnCount;
        stepSpawnStartCursor = cursorBefore;
        stepRibbonGen = ribbonGen;
        stepNormAge = normalizedEmitterAge(now);
        stepElapsedAge = Math.max(0.0, elapsed);
        stepEmitting = active;
    }

    private long burstsIn(int bi, EmitterDefinition.Burst burst, double from, double to, double emNorm) {
        if (to < burst.time()) return 0;
        double interval = burst.interval();
        int limit = burst.cycles() == 0 ? Integer.MAX_VALUE : burst.cycles();
        int end = interval == 0 ? 1 : Math.min(limit, (int) (1 + Math.floor((to - burst.time()) / interval)));
        int next = burstNextCycle[bi];
        if (interval > 0 && from > burst.time()) {
            next = Math.max(next, (int) Math.ceil((from - burst.time()) / interval));
        }
        if (next >= end) return 0;
        burstNextCycle[bi] = end;
        if (burst.probability() == 0 || (interval == 0 && from > burst.time())) return 0;
        var curve = burst.countCurve();
        // Collapse dense deterministic schedules without discarding a finite burst's last cycle.
        if (burst.probability() == 1 && end - next > 4096) {
            if (curve == null && burst.minimum() == burst.maximum()) return (long) (end - next) * burst.minimum();
            if (curve != null && curve.sample(emNorm, 0) == curve.sample(emNorm, 1)) {
                return (long) (end - next) * Math.max(0, Math.min(Integer.MAX_VALUE, Math.round(curve.sample(emNorm, 0))));
            }
        }
        long total = 0;
        for (int cycle = Math.max(next, end - 4096); cycle < end; cycle++) {
            if (burst.probability() < 1 && random.nextDouble() >= burst.probability()) continue;
            if (curve != null) {
                total += Math.max(0, Math.min(Integer.MAX_VALUE, Math.round(curve.sample(emNorm, random.nextDouble()))));
            } else if (burst.maximum() > burst.minimum()) {
                long bound = 1L + burst.maximum() - burst.minimum();
                total += burst.minimum() + (bound <= Integer.MAX_VALUE ? random.nextInt((int) bound) : random.nextLong(bound));
            } else total += burst.minimum();
        }
        return total;
    }

    private double normalizedEmitterAge(double now) {
        double elapsed = Math.max(0.0, now - started - definition.delay());
        double dur = definition.duration();
        if (definition.looping()) {
            return (elapsed % dur) / dur;
        }
        return Math.min(1.0, elapsed / dur);
    }

    public record StepResult(
            Pose previousPose,
            double previousTime,
            int spawnCount,
            int spawnStartCursor,
            int ribbonGen,
            double normalizedEmitterAge,
            double elapsedAge,
            boolean emitting
    ) { }
}
