package com.kltyton.lumenfx.client.component.postprocess;

import com.kltyton.lumenfx.api.client.VfxPostProcesses.Sample;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Thread-safe manager that tracks active enabled {@link PostProcessEffectComponent} instances and
 * blends their overridden Unreal-style post-process settings in ascending priority order.
 */
public final class LumenPostProcessManager {
    public static final LumenPostProcessManager INSTANCE = new LumenPostProcessManager();

    private static final Comparator<ActiveVolume> PRIORITY_ORDER = Comparator
            .comparingDouble((ActiveVolume volume) -> volume.priority)
            .thenComparingLong(volume -> volume.order);

    private static final class ActiveVolume {
        final long order;
        float priority;
        float blendWeight;
        PostProcessEffectComponent.Settings settings;

        ActiveVolume(long order, float priority, float blendWeight,
                     PostProcessEffectComponent.Settings settings) {
            this.order = order;
            this.priority = priority;
            this.blendWeight = blendWeight;
            this.settings = settings;
        }
    }

    private final Object lock = new Object();
    private final Map<PostProcessEffectComponent, ActiveVolume> activeVolumes = new IdentityHashMap<>();
    private long nextOrder = 1L;
    private volatile Sample currentSample = Sample.IDENTITY;

    private LumenPostProcessManager() { }

    /** Registers or updates an active post-process component and refreshes the blended sample. */
    public void upsert(PostProcessEffectComponent component) {
        Objects.requireNonNull(component, "component");
        synchronized (lock) {
            if (!component.alive() || !component.active() || !component.enabled()) {
                if (activeVolumes.remove(component) != null) {
                    currentSample = evaluateLocked();
                }
                return;
            }
            float priority = finiteOrZero(component.priority());
            float blendWeight = clamp01(component.blendWeight());
            PostProcessEffectComponent.Settings settings = component.settings();
            ActiveVolume existing = activeVolumes.get(component);
            if (existing == null) {
                activeVolumes.put(component, new ActiveVolume(nextOrder++, priority, blendWeight, settings));
            } else {
                existing.priority = priority;
                existing.blendWeight = blendWeight;
                existing.settings = settings;
            }
            currentSample = evaluateLocked();
        }
    }

    /** Removes a component from active blending and refreshes the blended sample. */
    public void remove(@Nullable PostProcessEffectComponent component) {
        if (component == null) {
            return;
        }
        synchronized (lock) {
            if (activeVolumes.remove(component) != null) {
                currentSample = evaluateLocked();
            }
        }
    }

    /** Removes all active post-process entries and resets the sample to identity. */
    public void clearAll() {
        synchronized (lock) {
            activeVolumes.clear();
            currentSample = Sample.IDENTITY;
        }
    }

    public Sample currentSample() {
        return currentSample;
    }

    public int activeCount() {
        synchronized (lock) {
            return activeVolumes.size();
        }
    }

    private Sample evaluateLocked() {
        if (activeVolumes.isEmpty()) {
            return Sample.IDENTITY;
        }
        List<ActiveVolume> ordered = new ArrayList<>(activeVolumes.values());
        ordered.sort(PRIORITY_ORDER);

        float maxBlendWeight = 0.0f;
        float highestPriority = Float.NEGATIVE_INFINITY;
        float gammaR = Sample.IDENTITY.colorGammaR();
        float gammaG = Sample.IDENTITY.colorGammaG();
        float gammaB = Sample.IDENTITY.colorGammaB();
        float gammaA = Sample.IDENTITY.colorGammaA();
        float sceneFringe = Sample.IDENTITY.sceneFringeIntensity();
        float vignette = Sample.IDENTITY.vignetteIntensity();
        float filmGrain = Sample.IDENTITY.filmGrainIntensity();
        float filmGrainTexel = Sample.IDENTITY.filmGrainTexelSize();
        boolean hasColorGammaOverride = false;
        boolean hasSceneFringeOverride = false;
        boolean hasVignetteOverride = false;
        int count = 0;

        for (ActiveVolume volume : ordered) {
            float w = clamp01(volume.blendWeight);
            count++;
            if (w > maxBlendWeight) {
                maxBlendWeight = w;
            }
            if (volume.priority > highestPriority) {
                highestPriority = volume.priority;
            }
            if (w <= 0.0f) {
                continue;
            }
            PostProcessEffectComponent.Settings s = volume.settings;
            if (s.overrideColorGamma()) {
                gammaR = lerp(gammaR, s.colorGammaR(), w);
                gammaG = lerp(gammaG, s.colorGammaG(), w);
                gammaB = lerp(gammaB, s.colorGammaB(), w);
                gammaA = lerp(gammaA, s.colorGammaA(), w);
                hasColorGammaOverride = true;
            }
            if (s.overrideSceneFringeIntensity()) {
                sceneFringe = lerp(sceneFringe, s.sceneFringeIntensity(), w);
                hasSceneFringeOverride = true;
            }
            if (s.overrideVignetteIntensity()) {
                vignette = lerp(vignette, s.vignetteIntensity(), w);
                hasVignetteOverride = true;
            }
            if (s.overrideFilmGrainIntensity()) {
                filmGrain = lerp(filmGrain, s.filmGrainIntensity(), w);
            }
            if (s.overrideFilmGrainTexelSize()) {
                filmGrainTexel = lerp(filmGrainTexel, s.filmGrainTexelSize(), w);
            }
        }

        if (count == 0) {
            return Sample.IDENTITY;
        }
        return new Sample(
                maxBlendWeight,
                highestPriority,
                gammaR,
                gammaG,
                gammaB,
                gammaA,
                sceneFringe,
                vignette,
                filmGrain,
                filmGrainTexel,
                hasColorGammaOverride,
                hasSceneFringeOverride,
                hasVignetteOverride,
                count);
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value) || value <= 0.0f) {
            return 0.0f;
        }
        return Math.min(value, 1.0f);
    }

    private static float finiteOrZero(float value) {
        return Float.isFinite(value) ? value : 0.0f;
    }

    private static float lerp(float current, float target, float weight) {
        if (weight <= 0.0f) {
            return current;
        }
        if (weight >= 1.0f) {
            return target;
        }
        return current + (target - current) * weight;
    }
}
