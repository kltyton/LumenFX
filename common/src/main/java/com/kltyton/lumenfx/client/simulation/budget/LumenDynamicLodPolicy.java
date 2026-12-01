package com.kltyton.lumenfx.client.simulation.budget;

import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;

/**
 * Unified 4-tier distance and pressure-aware dynamic LOD policy shared across all LumenFX
 * particle pipelines (Sprite, Ribbon, Mesh, Photon, Effekseer, GPU JSON, and Niagara).
 */
public final class LumenDynamicLodPolicy {
    public enum Tier {
        FULL(1.0f, 1),
        REDUCED(0.55f, 1),
        MINIMAL(0.25f, 2),
        CULLED(0.0f, 0);

        private final float spawnScale;
        private final int simulationStride;

        Tier(float spawnScale, int simulationStride) {
            this.spawnScale = spawnScale;
            this.simulationStride = simulationStride;
        }

        public float spawnScale() { return spawnScale; }
        /** Simulation tick interval (1 = every frame, 2 = every 2nd frame, 0 = culled). */
        public int simulationStride() { return simulationStride; }
        public boolean isVisible() { return this != CULLED; }
    }

    /** Three ascending distance thresholds (blocks): FULL <= near, REDUCED <= mid, MINIMAL <= far, else CULLED. */
    public record LodDistances(float nearDistance, float midDistance, float farDistance) {
        public static final LodDistances DEFAULT = new LodDistances(32.0f, 64.0f, 128.0f);

        public LodDistances {
            float n = Float.isFinite(nearDistance) && nearDistance > 0f ? nearDistance : 32.0f;
            float m = Float.isFinite(midDistance) && midDistance >= n ? midDistance : Math.max(n * 2.0f, 64.0f);
            float f = Float.isFinite(farDistance) && farDistance >= m ? farDistance : Math.max(m * 2.0f, 128.0f);
            nearDistance = n;
            midDistance = m;
            farDistance = f;
        }

        public static LodDistances fromEffekseer(float d1, float d2, float d3) {
            if (d1 <= 0f && d2 <= 0f && d3 <= 0f) return DEFAULT;
            float n = d1 > 0f ? d1 : 32.0f;
            float m = d2 > n ? d2 : Math.max(n * 1.75f, 64.0f);
            float f = d3 > m ? d3 : Math.max(m * 1.75f, 128.0f);
            return new LodDistances(n, m, f);
        }
    }

    private LumenDynamicLodPolicy() { }

    /** Semantic priority of an effect when evaluating LOD and overdraw budgets (L34/L35). */
    public enum Importance {
        CRITICAL(2.0f),
        HIGH(1.35f),
        NORMAL(1.0f),
        LOW(0.65f);

        private final float distanceMultiplier;
        Importance(float distanceMultiplier) { this.distanceMultiplier = distanceMultiplier; }
        public float distanceMultiplier() { return distanceMultiplier; }
    }

    /**
     * Evaluates the effective LOD tier using distance, projected screen coverage (0..1),
     * semantic importance, and frame/VRAM budget pressure (L34).
     */
    public static Tier evaluate(
            double distanceSq,
            float projectedScreenCoverage,
            Importance importance,
            LodDistances distances,
            float frameBudgetPressure,
            LumenGpuMemoryTracker.Pressure vramPressure
    ) {
        Importance imp = importance != null ? importance : Importance.NORMAL;
        if (imp == Importance.CRITICAL) {
            return Tier.FULL;
        }
        double effectiveDistSq = distanceSq / (imp.distanceMultiplier() * imp.distanceMultiplier());
        Tier base = evaluate(effectiveDistSq, distances, frameBudgetPressure, vramPressure);
        // Tiny sub-pixel effects (< 0.02% screen coverage) degrade one tier under load to save fillrate.
        if (Float.isFinite(projectedScreenCoverage) && projectedScreenCoverage >= 0f && projectedScreenCoverage < 0.0002f
                && frameBudgetPressure > 0.75f && base != Tier.CULLED) {
            return switch (base) {
                case FULL -> Tier.REDUCED;
                case REDUCED -> Tier.MINIMAL;
                case MINIMAL, CULLED -> Tier.CULLED;
            };
        }
        return base;
    }

    /**
     * Translucent overdraw limiter (L35). Estimates frame translucent fill units and sheds low-priority
     * distant translucent batches only when budget pressure is elevated and overdraw exceeds ceiling.
     */
    public static final class OverdrawGuard {
        public static final float DEFAULT_MAX_OVERDRAW_UNITS = 12.0f;
        private final float maxUnits;
        private float accumulatedUnits;
        private int shedCount;

        public OverdrawGuard(float maxUnits) {
            this.maxUnits = Math.max(1.0f, maxUnits);
        }

        public boolean accept(float estimatedCoverage, boolean firstPerson, float budgetPressure) {
            if (firstPerson) return true;
            float coverage = Float.isFinite(estimatedCoverage) ? Math.max(0.01f, Math.min(2.0f, estimatedCoverage)) : 0.1f;
            float effectiveCeiling = budgetPressure <= 0.85f ? maxUnits * 2.0f
                    : Math.max(2.0f, maxUnits / Math.max(1.0f, budgetPressure));
            if (budgetPressure > 0.85f && accumulatedUnits + coverage > effectiveCeiling) {
                shedCount++;
                return false;
            }
            accumulatedUnits += coverage;
            return true;
        }

        public float accumulatedUnits() { return accumulatedUnits; }
        public int shedCount() { return shedCount; }
    }

    /**
     * Evaluates the effective LOD tier for an effect at squared distance {@code distanceSq} from
     * the active camera, tightening thresholds smoothly under CPU/GPU frame budget pressure and
     * VRAM pressure.
     */
    public static Tier evaluate(
            double distanceSq,
            LodDistances distances,
            float frameBudgetPressure,
            LumenGpuMemoryTracker.Pressure vramPressure
    ) {
        if (!Double.isFinite(distanceSq) || distanceSq < 0.0) return Tier.FULL;
        LodDistances d = distances != null ? distances : LodDistances.DEFAULT;
        float clampedBudget = Float.isFinite(frameBudgetPressure) ? Math.max(0.0f, Math.min(2.0f, frameBudgetPressure)) : 0.0f;
        float budgetScale = clampedBudget <= 0.75f ? 1.0f : Math.max(0.35f, 1.0f - (clampedBudget - 0.75f) * 0.55f);
        float vramScale = vramPressure != null ? vramPressure.budgetMultiplier() : 1.0f;
        float distFactor = Math.max(0.25f, Math.min(budgetScale, vramScale));

        double near = d.nearDistance() * distFactor;
        double mid = d.midDistance() * distFactor;
        double far = d.farDistance() * distFactor;

        if (distanceSq <= near * near) {
            return (vramPressure == LumenGpuMemoryTracker.Pressure.CRITICAL || clampedBudget >= 1.6f)
                    ? Tier.REDUCED : Tier.FULL;
        }
        if (distanceSq <= mid * mid) return Tier.REDUCED;
        if (distanceSq <= far * far) return Tier.MINIMAL;
        return Tier.CULLED;
    }
}
