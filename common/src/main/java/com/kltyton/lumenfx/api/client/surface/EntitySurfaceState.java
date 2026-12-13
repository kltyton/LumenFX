package com.kltyton.lumenfx.api.client.surface;

/**
 * Immutable evaluated surface state snapshot for a single entity on the current frame.
 *
 * <p>Built-in environmental tracking populates {@code wetness}, {@code rainExposure},
 * {@code submersion}, and {@code dropletActivity}. External mods may override or extend these
 * values via {@link EntitySurfaceStateProvider} or {@code MaterialSlotParameters}.</p>
 */
public record EntitySurfaceState(
        float wetness,
        float rainExposure,
        float submersion,
        float dropletActivity,
        float sheenBoost,
        float frostLevel,
        float timeSeconds,
        float entitySeed,
        double distanceToCameraSq,
        float soakedHeight,
        float rainWetness
) {
    public static final float ACTIVE_EPSILON = 0.002f;

    /** Backwards-compatible 9-argument constructor (defaults {@code soakedHeight} to {@code 0}). */
    public EntitySurfaceState(
            float wetness,
            float rainExposure,
            float submersion,
            float dropletActivity,
            float sheenBoost,
            float frostLevel,
            float timeSeconds,
            float entitySeed,
            double distanceToCameraSq) {
        this(wetness, rainExposure, submersion, dropletActivity, sheenBoost, frostLevel,
                timeSeconds, entitySeed, distanceToCameraSq, 0.0f);
    }

    /** Existing providers may specify a total wetness and a local waterline. */
    public EntitySurfaceState(float wetness, float rainExposure, float submersion, float dropletActivity,
            float sheenBoost, float frostLevel, float timeSeconds, float entitySeed, double distanceToCameraSq,
            float soakedHeight) {
        this(wetness, rainExposure, submersion, dropletActivity, sheenBoost, frostLevel, timeSeconds,
                entitySeed, distanceToCameraSq, soakedHeight, soakedHeight > 0.0f ? wetness * rainExposure : wetness);
    }

    public EntitySurfaceState {
        wetness = clamp01(wetness);
        rainExposure = clamp01(rainExposure);
        submersion = clamp01(submersion);
        dropletActivity = clamp01(dropletActivity);
        sheenBoost = clamp01(sheenBoost);
        frostLevel = clamp01(frostLevel);
        timeSeconds = Float.isFinite(timeSeconds) ? timeSeconds : 0.0f;
        entitySeed = Float.isFinite(entitySeed) ? entitySeed : 0.0f;
        distanceToCameraSq = Double.isFinite(distanceToCameraSq) && distanceToCameraSq >= 0.0
                ? distanceToCameraSq
                : 0.0;
        soakedHeight = clamp01(soakedHeight);
        rainWetness = clamp01(rainWetness);
    }

    public static EntitySurfaceState dry(float timeSeconds, float entitySeed, double distanceToCameraSq) {
        return new EntitySurfaceState(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, timeSeconds, entitySeed, distanceToCameraSq, 0.0f);
    }

    /** Returns true if any time-varying or dynamic surface effect is currently active. */
    public boolean isDynamicActive() {
        return wetness > ACTIVE_EPSILON
                || dropletActivity > ACTIVE_EPSILON
                || soakedHeight > ACTIVE_EPSILON
                || sheenBoost > ACTIVE_EPSILON
                || frostLevel > ACTIVE_EPSILON;
    }

    /** Returns true if animated droplets require continuous frame updates rather than static caching. */
    public boolean requiresContinuousAnimation() {
        return (dropletActivity > ACTIVE_EPSILON || (wetness > 0.04f && submersion < 0.85f));
    }

    public EntitySurfaceState withDistance(double newDistanceSq) {
        return new EntitySurfaceState(
                wetness, rainExposure, submersion, dropletActivity,
                sheenBoost, frostLevel, timeSeconds, entitySeed, newDistanceSq, soakedHeight, rainWetness);
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
