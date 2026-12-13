package com.kltyton.lumenfx.client.surface.state;

import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceState;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceStateProvider;
import com.kltyton.lumenfx.client.surface.SurfaceApiRuntime;
import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * Evaluates per-entity dynamic surface state by layering debug overrides, material-slot scalar
 * overrides, and external {@link EntitySurfaceStateProvider} plugins over an optional
 * {@link com.kltyton.lumenfx.api.client.surface.WorldSurfaceOverlay} baseline.
 */
public final class EntitySurfaceStateEvaluator {
    private static final long TIME_ORIGIN_NANOS = System.nanoTime();

    private EntitySurfaceStateEvaluator() { }

    public static float currentTimeSeconds() {
        return (float) (((System.nanoTime() - TIME_ORIGIN_NANOS) * 1.0e-9) % 36000.0);
    }

    public static float hashSeed(UUID uuid) {
        long bits = uuid.getMostSignificantBits() ^ uuid.getLeastSignificantBits();
        int mixed = (int) (bits ^ (bits >>> 32));
        return ((mixed & 0xFFFF) / 65535.0f) * 37.0f;
    }

    public static EntitySurfaceState evaluate(Entity entity, float partialTick, double distanceToCameraSq) {
        EntitySurfaceState base = WorldSurfaceOverlayRuntime.sampleBaseEntityState(entity, partialTick, distanceToCameraSq);
        float seed = base != null ? base.entitySeed() : hashSeed(entity.getUUID());
        float wetness = base != null ? base.wetness() : 0.0f;
        float rainExposure = base != null ? base.rainExposure() : 0.0f;
        float submersion = base != null ? base.submersion() : 0.0f;
        float dropletActivity = base != null ? base.dropletActivity() : 0.0f;
        float sheenBoost = base != null ? base.sheenBoost() : 0.0f;
        float frostLevel = base != null ? base.frostLevel() : 0.0f;
        float timeSeconds = base != null ? base.timeSeconds() : 0.0f;
        float soakedHeight = base != null ? base.soakedHeight() : 0.0f;
        float rainWetness = base != null ? base.rainWetness() : 0.0f;

        Float dbgWet = SurfaceApiRuntime.debugWetnessOverride();
        Float dbgRain = SurfaceApiRuntime.debugRainExposureOverride();
        boolean authored = dbgWet != null;
        if (dbgWet != null) {
            wetness = dbgWet;
            rainExposure = dbgRain != null ? dbgRain : (dbgWet > 0.01f ? 0.65f * dbgWet : 0.0f);
            submersion = 0.0f;
            dropletActivity = clamp01(Math.max(wetness * 0.85f, rainExposure));
            soakedHeight = 0.0f;
            rainWetness = wetness;
        }

        if (MaterialSlotParameters.hasScalarOverrides()) {
            EntitySurfaceParameterOverrides overrides = new EntitySurfaceParameterOverrides(entity);
            overrides.read(entity);
            authored |= overrides.rain != null;
            if (overrides.wetness != null) {
                wetness = overrides.wetness;
                rainWetness = wetness;
            }
            if (overrides.rain != null) rainExposure = overrides.rain;
            if (overrides.activity != null) dropletActivity = clamp01(overrides.activity);
            if (overrides.sheen != null) sheenBoost = overrides.sheen;
            if (overrides.frost != null) frostLevel = overrides.frost;
        }

        if (authored && base == null) {
            timeSeconds = rainExposure > 0.0f ? currentTimeSeconds() : 0.0f;
        }
        float preProviderRain = rainExposure;
        EntitySurfaceState state = new EntitySurfaceState(
                wetness, rainExposure, submersion, dropletActivity,
                sheenBoost, frostLevel, timeSeconds, seed, distanceToCameraSq, soakedHeight, rainWetness);

        for (EntitySurfaceStateProvider provider : SurfaceApiRuntime.providers()) {
            try {
                EntitySurfaceState updated = provider.sample(entity, partialTick, state);
                if (updated != null) {
                    state = updated;
                }
            } catch (Throwable ignored) {
            }
        }
        boolean authoredExposure = authored || state.rainExposure() != preProviderRain;
        return WorldSurfaceOverlayRuntime.finalizeEntityState(entity, partialTick, state, authoredExposure);
    }

    public static @Nullable Float debugWetnessOverride() {
        return SurfaceApiRuntime.debugWetnessOverride();
    }

    public static @Nullable Float debugRainOverride() {
        return SurfaceApiRuntime.debugRainExposureOverride();
    }

    public static float clamp01(float value) {
        if (!Float.isFinite(value)) return 0.0f;
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
