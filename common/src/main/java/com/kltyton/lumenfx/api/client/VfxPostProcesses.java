package com.kltyton.lumenfx.api.client;

import com.kltyton.lumenfx.client.component.postprocess.LumenPostProcessManager;

/** Public client-side readout and control surface for active Unreal-style post-process components. */
public final class VfxPostProcesses {
    /** Blended post-process settings snapshot evaluated across all active enabled post-process components. */
    public record Sample(
            float maxBlendWeight,
            float highestPriority,
            float colorGammaR,
            float colorGammaG,
            float colorGammaB,
            float colorGammaA,
            float sceneFringeIntensity,
            float vignetteIntensity,
            float filmGrainIntensity,
            float filmGrainTexelSize,
            boolean hasColorGammaOverride,
            boolean hasSceneFringeOverride,
            boolean hasVignetteOverride,
            int activeCount) {
        public static final Sample IDENTITY = new Sample(
                0.0f,
                0.0f,
                1.0f,
                1.0f,
                1.0f,
                1.0f,
                0.0f,
                0.4f,
                0.0f,
                1.0f,
                false,
                false,
                false,
                0);
    }

    private VfxPostProcesses() { }

    public static Sample currentSample() {
        return LumenPostProcessManager.INSTANCE.currentSample();
    }

    public static int activeCount() {
        return LumenPostProcessManager.INSTANCE.activeCount();
    }

    public static void clearAll() {
        LumenPostProcessManager.INSTANCE.clearAll();
    }
}
