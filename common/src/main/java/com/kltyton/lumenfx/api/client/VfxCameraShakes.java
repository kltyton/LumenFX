package com.kltyton.lumenfx.api.client;

import com.kltyton.lumenfx.client.component.camera.LumenCameraShakeManager;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Public client-side readout and control surface for active Unreal-style camera shakes. */
public final class VfxCameraShakes {
    /** Summed camera-local translation (cm), rotation (deg), FOV (deg), and peak envelope/attenuation telemetry. */
    public record Sample(
            float localForwardCm,
            float localRightCm,
            float localUpCm,
            float pitchDeg,
            float yawDeg,
            float rollDeg,
            float fovDeg,
            float maxEnvelopeWeight,
            float maxAttenuation,
            int activeCount) {
        public static final Sample ZERO = new Sample(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0);
    }

    /** Per-frame camera pose recorded after camera alignment, including baseline and shaken deltas. */
    public record CameraPoseSnapshot(
            double timeSeconds,
            Vec3 basePosition,
            Vec3 appliedPosition,
            Vec3 deltaPositionBlocks,
            float baseYaw,
            float basePitch,
            float baseRoll,
            float appliedYaw,
            float appliedPitch,
            float appliedRoll,
            float deltaYaw,
            float deltaPitch,
            float deltaRoll,
            float deltaFovDeg,
            float maxEnvelopeWeight,
            float maxAttenuation,
            int activeCount) { }

    private VfxCameraShakes() { }

    public static Sample currentSample() {
        return LumenCameraShakeManager.INSTANCE.currentSample();
    }

    public static @Nullable CameraPoseSnapshot lastAppliedPose() {
        return LumenCameraShakeManager.INSTANCE.lastAppliedPose();
    }

    public static int activeCount() {
        return LumenCameraShakeManager.INSTANCE.activeCount();
    }

    public static void clearAll() {
        LumenCameraShakeManager.INSTANCE.clearAll();
    }
}
