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
        this.slotBase = slotBase;
        this.defIndex = defIndex;
        this.catalogGeneration = generation;
        this.needsGpuReset = true;
        this.spawnCursor = 0;
    }

    void detachSlot() {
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

    public boolean isFinished(double now, boolean emitting) {
        if (Double.isNaN(started)) return !emitting;
        if (emitting) {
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
            timeCarry = 0.0;
            distanceCarry = 0.0;
            if (!hadEmissionInput) {
                prevPoseSnapshot = pose;
            }
        }

        int spawnCount = 0;
        if (active) {
            double activeStart = Math.max(before, 0.0);
            double activeEnd = definition.looping() ? elapsed : Math.min(elapsed, duration);
            double activeDt = Math.max(0.0, activeEnd - activeStart);
            double emNorm = normalizedEmitterAge(now);

            // Time-based rate emission
            double rate = Math.max(0.0, definition.rate().sample(emNorm, random.nextDouble()));
            if (rate > 0.0 && activeDt > 0.0) {
                double expected = timeCarry + rate * activeDt;
                int count = (int) Math.floor(expected);
                timeCarry = expected - count;
                spawnCount += count;
            }

            // Distance-based emission
            double spacing = definition.distanceSpacing();
            if (spacing > 0.0) {
                Vec3 a = prevPoseSnapshot.position();
                Vec3 b = pose.position();
                double dist = a.distanceTo(b);
                if (dist > 0.0 && dist <= definition.movementThreshold()) {
                    double totalDist = distanceCarry + dist;
                    int count = (int) Math.floor(totalDist / spacing);
                    distanceCarry = totalDist - count * spacing;
                    spawnCount += count;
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
                double cycleTime = definition.looping() ? (elapsed % duration) : elapsed;
                double prevCycleTime = definition.looping() ? (Math.max(0.0, before) % duration) : Math.max(0.0, before);
                if (definition.looping() && cycleTime < prevCycleTime) {
                    burstNextCycle[bi] = 0;
                }
                int cycle = burstNextCycle[bi];
                while (burst.cycles() == 0 || cycle < burst.cycles()) {
                    double trigger = burst.time() + cycle * burst.interval();
                    if (trigger > cycleTime) break;
                    if (trigger >= prevCycleTime || (cycle == 0 && prevCycleTime == 0.0 && trigger == 0.0)) {
                        if (burst.probability() >= 1.0 || random.nextDouble() <= burst.probability()) {
                            int bc;
                            if (burst.countCurve() != null) {
                                bc = Math.max(0, (int) Math.round(burst.countCurve().sample(emNorm, random.nextDouble())));
                            } else if (burst.maximum() > burst.minimum()) {
                                bc = burst.minimum() + random.nextInt(burst.maximum() - burst.minimum() + 1);
                            } else {
                                bc = burst.minimum();
                            }
                            spawnCount += bc;
                        }
                    }
                    cycle++;
                    if (burst.interval() <= 0.0) break;
                }
                burstNextCycle[bi] = cycle;
            }
        }

        // Cap per-frame spawns to maxParticles and apply adaptive global FX budget under pressure
        int maxP = definition.maximumParticles();
        if (spawnCount > maxP) spawnCount = maxP;
        if (spawnCount > 1) {
            var budget = LumenGlobalFxBudget.INSTANCE;
            if (budget.combinedPressure() > 0.85f) {
                spawnCount = budget.scaleSpawnCount(spawnCount,
                        LumenDynamicLodPolicy.Tier.FULL);
            }
        }

        int cursorBefore = spawnCursor;
        if (spawnCount > 0) {
            spawnCursor += spawnCount;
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
