package com.kltyton.lumenfx.client.simulation.niagara.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxCameraShakes;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentOwner;
import com.kltyton.lumenfx.api.client.component.EffectComponent;
import com.kltyton.lumenfx.client.component.camera.CameraShakeSourceEffectComponent;
import com.kltyton.lumenfx.client.component.camera.LumenCameraShakeManager;
import com.kltyton.lumenfx.client.component.camera.PerlinNoiseCameraShake;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class PerlinNoiseCameraShakeTest {
    private static final ComponentOwner NOOP_OWNER = new ComponentOwner() {
        @Override public boolean alive() { return true; }
        @Override public double time() { return 0.0; }
        @Override public void attach(EffectComponent component) { }
        @Override public void setLifeSpan(EffectComponent component, float seconds, Runnable expired) { }
        @Override public void destroy() { }
    };

    @AfterEach
    void tearDown() {
        VfxCameraShakes.clearAll();
    }

    @Test
    void perlinNoise1DMatchesUe59DeterminismPeriodicityAndRange() {
        // Exact analytical value at x = 0.5: P[0]=151 (scale -1/8), P[1]=160 (scale -8/8), u=0.5 -> 0.4375.
        assertEquals(0.4375f, PerlinNoiseCameraShake.perlinNoise1D(0.5f), 1.0e-6f);

        // Integer lattice points evaluate to exact zero.
        for (int i = -16; i <= 16; i++) {
            assertEquals(0.0f, PerlinNoiseCameraShake.perlinNoise1D(i), 1.0e-6f);
        }

        // Exact 256-unit periodicity and strict [-1, 1] bounds with non-trivial variance.
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        for (int i = -1000; i <= 1000; i++) {
            float x = i * 0.137f;
            float value = PerlinNoiseCameraShake.perlinNoise1D(x);
            assertTrue(value >= -1.0f && value <= 1.0f, "Out of [-1, 1] range at x=" + x + ": " + value);
            assertEquals(value, PerlinNoiseCameraShake.perlinNoise1D(x), 0.0f);
            assertEquals(value, PerlinNoiseCameraShake.perlinNoise1D(x + 256.0f), 1.0e-4f);
            min = Math.min(min, value);
            max = Math.max(max, value);
        }
        assertTrue(min < -0.5f && max > 0.5f, "Expected substantial Perlin signal span, got [" + min + ", " + max + "]");
    }

    @Test
    void patternJsonSupportsBothPascalCaseAndSnakeCaseWithUeDefaults() {
        var defaults = PerlinNoiseCameraShake.Pattern.fromJson(JsonParser.parseString("{}").getAsJsonObject());
        assertEquals(1.0f, defaults.locationAmplitudeMultiplier(), 1.0e-6f);
        assertEquals(1.0f, defaults.locationFrequencyMultiplier(), 1.0e-6f);
        assertEquals(0.0f, defaults.rotationAmplitudeMultiplier(), 1.0e-6f);
        assertEquals(1.0f, defaults.rotationFrequencyMultiplier(), 1.0e-6f);
        assertEquals(1.0f, defaults.x().amplitude(), 1.0e-6f);
        assertEquals(1.0f, defaults.x().frequency(), 1.0e-6f);
        assertEquals(0.0f, defaults.fov().amplitude(), 1.0e-6f);
        assertEquals(1.0f, defaults.fov().frequency(), 1.0e-6f);
        assertEquals(1.0f, defaults.duration(), 1.0e-6f);
        assertEquals(0.2f, defaults.blendInTime(), 1.0e-6f);
        assertEquals(0.2f, defaults.blendOutTime(), 1.0e-6f);

        var pascal = PerlinNoiseCameraShake.Pattern.fromJson(JsonParser.parseString("""
                {
                  "LocationAmplitudeMultiplier": 2.5,
                  "LocationFrequencyMultiplier": 3.0,
                  "X": { "Amplitude": 4.0, "Frequency": 12.0 },
                  "Y": { "Amplitude": 5.0, "Frequency": 14.0 },
                  "Z": { "Amplitude": 6.0, "Frequency": 16.0 },
                  "RotationAmplitudeMultiplier": 1.5,
                  "RotationFrequencyMultiplier": 2.0,
                  "Pitch": { "Amplitude": 0.8, "Frequency": 10.0 },
                  "Yaw": { "Amplitude": 0.9, "Frequency": 11.0 },
                  "Roll": { "Amplitude": 1.2, "Frequency": 13.0 },
                  "FOV": { "Amplitude": 2.0, "Frequency": 8.0 },
                  "Duration": 0.125,
                  "BlendInTime": 0.05,
                  "BlendOutTime": 0.05
                }
                """).getAsJsonObject());

        var snake = PerlinNoiseCameraShake.Pattern.fromJson(JsonParser.parseString("""
                {
                  "location_amplitude_multiplier": 2.5,
                  "location_frequency_multiplier": 3.0,
                  "x": { "amplitude": 4.0, "frequency": 12.0 },
                  "y": { "amplitude": 5.0, "frequency": 14.0 },
                  "z": { "amplitude": 6.0, "frequency": 16.0 },
                  "rotation_amplitude_multiplier": 1.5,
                  "rotation_frequency_multiplier": 2.0,
                  "pitch": { "amplitude": 0.8, "frequency": 10.0 },
                  "yaw": { "amplitude": 0.9, "frequency": 11.0 },
                  "roll": { "amplitude": 1.2, "frequency": 13.0 },
                  "fov": { "amplitude": 2.0, "frequency": 8.0 },
                  "duration": 0.125,
                  "blend_in_time": 0.05,
                  "blend_out_time": 0.05
                }
                """).getAsJsonObject());

        assertEquals(pascal, snake);
    }

    @Test
    void envelopeFollowsBlendInHoldBlendOutAndInfiniteStop() {
        var pattern = new PerlinNoiseCameraShake.Pattern(
                1.0f, 1.0f,
                new PerlinNoiseCameraShake.Shaker(10.0f, 20.0f),
                new PerlinNoiseCameraShake.Shaker(10.0f, 20.0f),
                new PerlinNoiseCameraShake.Shaker(10.0f, 20.0f),
                1.0f, 1.0f,
                new PerlinNoiseCameraShake.Shaker(2.0f, 20.0f),
                new PerlinNoiseCameraShake.Shaker(2.0f, 20.0f),
                new PerlinNoiseCameraShake.Shaker(2.0f, 20.0f),
                new PerlinNoiseCameraShake.Shaker(1.5f, 15.0f),
                0.125f, 0.05f, 0.05f);

        var shake = new PerlinNoiseCameraShake(pattern, 42L);

        // t = 0.000 -> blendIn = 0.0
        var atStart = shake.update(0.0f);
        assertEquals(0.0f, atStart.envelopeWeight(), 1.0e-5f);
        assertEquals(0.0f, atStart.localForwardCm(), 1.0e-5f);

        // t = 0.025 -> blendIn = 0.5
        var atHalfIn = shake.update(0.025f);
        assertEquals(0.5f, atHalfIn.envelopeWeight(), 1.0e-5f);

        // t = 0.050 -> hold start = 1.0
        var atHoldStart = shake.update(0.025f);
        assertEquals(1.0f, atHoldStart.envelopeWeight(), 1.0e-5f);

        // t = 0.0625 -> hold mid = 1.0
        var atHoldMid = shake.update(0.0125f);
        assertEquals(1.0f, atHoldMid.envelopeWeight(), 1.0e-5f);

        // t = 0.075 -> hold end = 1.0
        var atHoldEnd = shake.update(0.0125f);
        assertEquals(1.0f, atHoldEnd.envelopeWeight(), 1.0e-5f);

        // t = 0.100 -> blendOut = 0.5
        var atHalfOut = shake.update(0.025f);
        assertEquals(0.5f, atHalfOut.envelopeWeight(), 1.0e-5f);

        // t = 0.125 -> finished and exact zero
        var atEnd = shake.update(0.025f);
        assertTrue(shake.isFinished());
        assertEquals(PerlinNoiseCameraShake.Offset.ZERO, atEnd);

        // Infinite shake (duration <= 0) persists until stopped, then blends out over blendOutTime.
        var loopingPattern = new PerlinNoiseCameraShake.Pattern(
                1.0f, 1.0f,
                PerlinNoiseCameraShake.Shaker.DEFAULT_AXIS,
                PerlinNoiseCameraShake.Shaker.DEFAULT_AXIS,
                PerlinNoiseCameraShake.Shaker.DEFAULT_AXIS,
                0.0f, 1.0f,
                PerlinNoiseCameraShake.Shaker.DEFAULT_AXIS,
                PerlinNoiseCameraShake.Shaker.DEFAULT_AXIS,
                PerlinNoiseCameraShake.Shaker.DEFAULT_AXIS,
                PerlinNoiseCameraShake.Shaker.DEFAULT_FOV,
                0.0f, 0.05f, 0.10f);
        var looping = new PerlinNoiseCameraShake(loopingPattern, 99L);
        assertTrue(looping.isInfinite());
        assertEquals(1.0f, looping.update(0.5f).envelopeWeight(), 1.0e-5f);
        assertFalse(looping.isFinished());
        looping.stop(false);
        assertEquals(0.5f, looping.update(0.05f).envelopeWeight(), 1.0e-5f);
        assertFalse(looping.isFinished());
        assertEquals(PerlinNoiseCameraShake.Offset.ZERO, looping.update(0.05f));
        assertTrue(looping.isFinished());
    }

    @Test
    void attenuationMatchesLinearQuadraticAndStepBoundaryRules() {
        // Linear falloff: inner=100, outer=1000
        assertEquals(1.0f, LumenCameraShakeManager.attenuationFactor(0.0, 100.0f, 1000.0f, "Linear"), 1.0e-6f);
        assertEquals(1.0f, LumenCameraShakeManager.attenuationFactor(100.0, 100.0f, 1000.0f, "Linear"), 1.0e-6f);
        assertEquals(0.5f, LumenCameraShakeManager.attenuationFactor(550.0, 100.0f, 1000.0f, "Linear"), 1.0e-6f);
        assertEquals(0.0f, LumenCameraShakeManager.attenuationFactor(1000.0, 100.0f, 1000.0f, "Linear"), 1.0e-6f);
        assertEquals(0.0f, LumenCameraShakeManager.attenuationFactor(1500.0, 100.0f, 1000.0f, "Linear"), 1.0e-6f);

        // Quadratic falloff: (1 - t)^2
        assertEquals(1.0f, LumenCameraShakeManager.attenuationFactor(100.0, 100.0f, 1000.0f, "Quadratic"), 1.0e-6f);
        assertEquals(0.25f, LumenCameraShakeManager.attenuationFactor(550.0, 100.0f, 1000.0f, "Quadratic"), 1.0e-6f);
        assertEquals(0.25f, LumenCameraShakeManager.attenuationFactor(550.0, 100.0f, 1000.0f, "ECameraShakeAttenuation::Quadratic"), 1.0e-6f);
        assertEquals(0.0f, LumenCameraShakeManager.attenuationFactor(1000.0, 100.0f, 1000.0f, "Quadratic"), 1.0e-6f);

        // Step behavior when inner == outer > 0
        assertEquals(1.0f, LumenCameraShakeManager.attenuationFactor(499.9, 500.0f, 500.0f, "Linear"), 1.0e-6f);
        assertEquals(0.0f, LumenCameraShakeManager.attenuationFactor(500.0, 500.0f, 500.0f, "Linear"), 1.0e-6f);
        assertEquals(0.0f, LumenCameraShakeManager.attenuationFactor(750.0, 500.0f, 500.0f, "Quadratic"), 1.0e-6f);

        // Unattenuated when outer <= 0 and inner >= outer
        assertEquals(1.0f, LumenCameraShakeManager.attenuationFactor(99999.0, 0.0f, 0.0f, "Quadratic"), 1.0e-6f);
    }

    @Test
    void managerLifecycleAppliesWorldTranslationRotationFovExpiresAndCleansUp() {
        var manager = LumenCameraShakeManager.INSTANCE;
        Vec3 basePos = new Vec3(10.0, 64.0, -4.0);
        float baseYaw = 30.0f;
        float basePitch = -10.0f;
        float baseRoll = 0.0f;
        Vector3f forwards = new Vector3f(0.0f, 0.0f, 1.0f);
        Vector3f up = new Vector3f(0.0f, 1.0f, 0.0f);
        Vector3f left = new Vector3f(1.0f, 0.0f, 0.0f);

        AtomicReference<Vec3> camPos = new AtomicReference<>(basePos);
        float[] camRot = { baseYaw, basePitch, baseRoll };

        // Baseline pose is recorded even before any shake starts.
        var baseline = manager.applyToCamera(
                basePos, baseYaw, basePitch, baseRoll, forwards, up, left,
                camPos::set, (y, p, r) -> { camRot[0] = y; camRot[1] = p; camRot[2] = r; },
                0.016f, 0.0);
        assertEquals(0, baseline.activeCount());
        assertEquals(Vec3.ZERO, baseline.deltaPositionBlocks());
        assertEquals(basePos, baseline.appliedPosition());
        assertEquals(baseline, VfxCameraShakes.lastAppliedPose());

        // Create a CameraShakeSourceEffectComponent at basePos with finite 0.125s Perlin shake.
        var shakeComp = createComponent(basePos, "/Test/CS_GenericImpulse.CS_GenericImpulse_C",
                "Linear", 1000.0f, 2000.0f, true, false, 0.125f, 0.05f, 0.05f);
        shakeComp.activate(false);
        assertEquals(1, VfxCameraShakes.activeCount());

        // Deactivating a finite one-shot component lets the shake finish its natural Duration.
        shakeComp.deactivate();
        assertEquals(1, VfxCameraShakes.activeCount());

        // Step into the hold window (t = 0.06s) -> non-zero translation, rotation, and FOV.
        camPos.set(basePos);
        camRot[0] = baseYaw;
        camRot[1] = basePitch;
        camRot[2] = baseRoll;
        var activePose = manager.applyToCamera(
                basePos, baseYaw, basePitch, baseRoll, forwards, up, left,
                camPos::set, (y, p, r) -> { camRot[0] = y; camRot[1] = p; camRot[2] = r; },
                0.06f, 0.06);
        var sample = VfxCameraShakes.currentSample();
        assertEquals(1, activePose.activeCount());
        assertEquals(1.0f, activePose.maxEnvelopeWeight(), 1.0e-5f);
        assertEquals(1.0f, activePose.maxAttenuation(), 1.0e-5f);
        assertTrue(activePose.deltaPositionBlocks().lengthSqr() > 0.0, "Expected non-zero world translation");
        assertTrue(Math.abs(activePose.deltaPitch()) + Math.abs(activePose.deltaYaw()) + Math.abs(activePose.deltaRoll()) > 0.0f,
                "Expected non-zero rotation delta");
        assertEquals(-sample.pitchDeg(), activePose.deltaPitch(), 1.0e-5f);
        assertEquals(sample.yawDeg(), activePose.deltaYaw(), 1.0e-5f);
        assertEquals(sample.rollDeg(), activePose.deltaRoll(), 1.0e-5f);
        assertEquals(sample.fovDeg(), activePose.deltaFovDeg(), 1.0e-5f);
        assertEquals(basePos.add(activePose.deltaPositionBlocks()), camPos.get());
        assertEquals(activePose.appliedYaw(), camRot[0], 1.0e-5f);
        assertEquals(activePose.appliedPitch(), camRot[1], 1.0e-5f);
        assertEquals(activePose.appliedRoll(), camRot[2], 1.0e-5f);

        // Verify clearLastPose does not clear active shakes.
        manager.clearLastPose();
        assertNull(VfxCameraShakes.lastAppliedPose());
        assertEquals(1, VfxCameraShakes.activeCount());

        // Advance past duration (0.06 + 0.08 = 0.14s > 0.125s) -> expires cleanly back to exact zero.
        camPos.set(basePos);
        camRot[0] = baseYaw;
        camRot[1] = basePitch;
        camRot[2] = baseRoll;
        var postPose = manager.applyToCamera(
                basePos, baseYaw, basePitch, baseRoll, forwards, up, left,
                camPos::set, (y, p, r) -> { camRot[0] = y; camRot[1] = p; camRot[2] = r; },
                0.08f, 0.14);
        assertEquals(0, postPose.activeCount());
        assertEquals(0, VfxCameraShakes.activeCount());
        assertEquals(VfxCameraShakes.Sample.ZERO, VfxCameraShakes.currentSample());
        assertEquals(Vec3.ZERO, postPose.deltaPositionBlocks());
        assertEquals(basePos, camPos.get());
        assertEquals(baseYaw, camRot[0], 1.0e-6f);
        assertEquals(basePitch, camRot[1], 1.0e-6f);
        assertEquals(baseRoll, camRot[2], 1.0e-6f);
        shakeComp.close();

        // Single-instance replacement and immediate close() cleanup.
        var singleA = createComponent(basePos, "/Test/CS_Single.CS_Single_C",
                "Quadratic", 100.0f, 1000.0f, true, true, 0.0f, 0.02f, 0.05f);
        var singleB = createComponent(basePos, "/Test/CS_Single.CS_Single_C",
                "Quadratic", 100.0f, 1000.0f, true, true, 0.0f, 0.02f, 0.05f);
        singleA.activate(false);
        assertEquals(1, VfxCameraShakes.activeCount());
        singleB.activate(false);
        assertEquals(1, VfxCameraShakes.activeCount());

        // Step so singleB produces non-zero currentSample, then close() immediately clears it.
        var running = manager.stepAndSample(basePos, 0.05f);
        assertEquals(1, running.activeCount());
        singleB.close();
        assertEquals(0, VfxCameraShakes.activeCount());
        assertEquals(VfxCameraShakes.Sample.ZERO, VfxCameraShakes.currentSample());
        singleA.close();
        assertNotNull(VfxCameraShakes.lastAppliedPose());
    }

    private static CameraShakeSourceEffectComponent createComponent(
            Vec3 originBlocks, String shakeClass, String attenuation,
            float innerRadiusCm, float outerRadiusCm,
            boolean autoStart, boolean singleInstance,
            float duration, float blendIn, float blendOut) {
        var json = JsonParser.parseString("""
                {
                  "Attenuation": "ECameraShakeAttenuation::%s",
                  "InnerAttenuationRadius": %s,
                  "OuterAttenuationRadius": %s,
                  "CameraShake": "%s",
                  "bAutoStart": %s,
                  "bSingleInstance": %s,
                  "camera_shake_source": {
                    "camera_shake_class": "%s",
                    "attenuation": "%s",
                    "inner_attenuation_radius": %s,
                    "outer_attenuation_radius": %s,
                    "auto_start": %s,
                    "single_instance": %s,
                    "root_shake_pattern": {
                      "pattern_class": "/Script/GameplayCameras.PerlinNoiseCameraShakePattern",
                      "LocationAmplitudeMultiplier": 5.0,
                      "LocationFrequencyMultiplier": 12.0,
                      "X": { "Amplitude": 3.0, "Frequency": 2.0 },
                      "Y": { "Amplitude": 4.0, "Frequency": 2.5 },
                      "Z": { "Amplitude": 3.5, "Frequency": 3.0 },
                      "RotationAmplitudeMultiplier": 2.0,
                      "RotationFrequencyMultiplier": 10.0,
                      "Pitch": { "Amplitude": 1.5, "Frequency": 2.0 },
                      "Yaw": { "Amplitude": 1.2, "Frequency": 2.2 },
                      "Roll": { "Amplitude": 2.0, "Frequency": 1.8 },
                      "FOV": { "Amplitude": 1.5, "Frequency": 6.0 },
                      "Duration": %s,
                      "BlendInTime": %s,
                      "BlendOutTime": %s
                    }
                  }
                }
                """.formatted(
                attenuation, innerRadiusCm, outerRadiusCm, shakeClass, autoStart, singleInstance,
                shakeClass, attenuation, innerRadiusCm, outerRadiusCm, autoStart, singleInstance,
                duration, blendIn, blendOut)).getAsJsonObject();
        var handle = new EffectHandle(originBlocks);
        return new CameraShakeSourceEffectComponent(
                new ComponentFactory.Context(null, handle.input(), true, originBlocks, NOOP_OWNER, handle),
                json);
    }
}
