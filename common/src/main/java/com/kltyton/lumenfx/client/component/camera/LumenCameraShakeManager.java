package com.kltyton.lumenfx.client.component.camera;

import com.kltyton.lumenfx.api.client.VfxCameraShakes.CameraPoseSnapshot;
import com.kltyton.lumenfx.api.client.VfxCameraShakes.Sample;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Manages active Unreal-style camera shakes, evaluates distance attenuation, and applies summed
 * camera-local translation, rotation, and FOV offsets to the client camera.
 */
public final class LumenCameraShakeManager {
    public static final LumenCameraShakeManager INSTANCE = new LumenCameraShakeManager();

    private static final float MAX_FRAME_DT_SECONDS = 0.1f;
    private static final float FIRST_FRAME_MAX_DT_SECONDS = 1.0f / 60.0f;
    private static final double CM_PER_BLOCK = 100.0;
    private static final double BLOCKS_PER_CM = 0.01;

    @FunctionalInterface
    public interface RotationSetter {
        void set(float yRot, float xRot, float roll);
    }

    private static final class ActiveShake {
        final CameraShakeSourceEffectComponent component;
        final String shakeClass;
        final PerlinNoiseCameraShake shake;
        Vec3 lastKnownPosition;
        boolean evaluatedOnce;

        ActiveShake(CameraShakeSourceEffectComponent component, PerlinNoiseCameraShake shake) {
            this.component = component;
            this.shakeClass = component.shakeClass();
            this.shake = shake;
            this.lastKnownPosition = component.alive() ? component.position() : Vec3.ZERO;
        }
    }

    private final Object lock = new Object();
    private final Map<CameraShakeSourceEffectComponent, ActiveShake> activeShakes = new IdentityHashMap<>();
    private final long clockOriginNanos = System.nanoTime();
    private long lastWallTimeNanos;
    private volatile Sample currentSample = Sample.ZERO;
    private volatile @Nullable CameraPoseSnapshot lastAppliedPose;

    private LumenCameraShakeManager() { }

    /** Starts or restarts a camera shake owned by {@code component}, honoring {@code singleInstance}. */
    public void start(CameraShakeSourceEffectComponent component, PerlinNoiseCameraShake.Pattern pattern, long seed) {
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(pattern, "pattern");
        synchronized (lock) {
            if (component.singleInstance()) {
                String targetClass = component.shakeClass();
                if (!targetClass.isEmpty()) {
                    activeShakes.entrySet().removeIf(entry ->
                            entry.getKey() != component && targetClass.equals(entry.getValue().shakeClass));
                }
            }
            activeShakes.put(component, new ActiveShake(component, new PerlinNoiseCameraShake(pattern, seed)));
        }
    }

    /**
     * Stops infinite/looping shakes gracefully with blend-out while allowing finite one-shot shakes
     * to complete their natural {@code Duration}.
     */
    public void stopGracefully(CameraShakeSourceEffectComponent component) {
        if (component == null) {
            return;
        }
        synchronized (lock) {
            ActiveShake active = activeShakes.get(component);
            if (active != null && active.shake.isInfinite()) {
                active.shake.stop(false);
                if (active.shake.isFinished()) {
                    activeShakes.remove(component);
                    if (activeShakes.isEmpty()) {
                        currentSample = Sample.ZERO;
                    }
                }
            }
        }
    }

    /** Immediately terminates and removes any active shake owned by {@code component}. */
    public void stopImmediately(CameraShakeSourceEffectComponent component) {
        if (component == null) {
            return;
        }
        synchronized (lock) {
            ActiveShake removed = activeShakes.remove(component);
            if (removed != null) {
                removed.shake.stop(true);
            }
            if (activeShakes.isEmpty()) {
                currentSample = Sample.ZERO;
            }
        }
    }

    /** Clears the last recorded camera pose without cancelling active shakes (used on camera reset). */
    public void clearLastPose() {
        lastAppliedPose = null;
    }

    /** Stops and removes all active shakes and resets telemetry (used on level unload or test cleanup). */
    public void clearAll() {
        synchronized (lock) {
            for (ActiveShake active : activeShakes.values()) {
                active.shake.stop(true);
            }
            activeShakes.clear();
            lastWallTimeNanos = 0L;
            currentSample = Sample.ZERO;
            lastAppliedPose = null;
        }
    }

    public Sample currentSample() {
        return currentSample;
    }

    public @Nullable CameraPoseSnapshot lastAppliedPose() {
        return lastAppliedPose;
    }

    public int activeCount() {
        synchronized (lock) {
            return activeShakes.size();
        }
    }

    /**
     * Exact UE5 {@code UCameraShakeSourceComponent::GetAttenuationFactor} calculation in centimeters.
     */
    public static float attenuationFactor(double distanceCm, float innerRadiusCm, float outerRadiusCm,
                                          @Nullable String attenuation) {
        if (!Double.isFinite(distanceCm)) {
            return 0.0f;
        }
        if (innerRadiusCm < outerRadiusCm) {
            double t = (distanceCm - innerRadiusCm) / (outerRadiusCm - innerRadiusCm);
            t = Math.max(0.0, Math.min(1.0, t));
            float factor = (float) (1.0 - t);
            String mode = normalizeAttenuationMode(attenuation);
            if ("Quadratic".equalsIgnoreCase(mode)) {
                factor *= factor;
            }
            return factor;
        }
        if (outerRadiusCm > 0.0f) {
            return distanceCm < outerRadiusCm ? 1.0f : 0.0f;
        }
        return 1.0f;
    }

    /**
     * Advances active shakes using monotonic wall-clock frame time, computes the resulting camera pose,
     * and records a {@link CameraPoseSnapshot} on every invocation.
     */
    public CameraPoseSnapshot evaluateCameraPose(
            Vec3 basePosition,
            float baseYaw,
            float basePitch,
            float baseRoll,
            Vector3fc forwards,
            Vector3fc up,
            Vector3fc left) {
        long nowNanos = System.nanoTime();
        float frameDt;
        synchronized (lock) {
            if (lastWallTimeNanos == 0L) {
                frameDt = FIRST_FRAME_MAX_DT_SECONDS;
            } else {
                float rawDt = (nowNanos - lastWallTimeNanos) * 1.0e-9f;
                frameDt = clampFrameDt(rawDt);
            }
            lastWallTimeNanos = nowNanos;
        }
        double timeSeconds = (nowNanos - clockOriginNanos) * 1.0e-9;
        return computePoseInternal(
                basePosition, baseYaw, basePitch, baseRoll,
                forwards, up, left,
                frameDt, true, timeSeconds);
    }

    /**
     * Advances active shakes using monotonic wall-clock frame time, applies any non-zero translation
     * and rotation via the supplied setters, and records a {@link CameraPoseSnapshot} on every invocation.
     */
    public CameraPoseSnapshot applyToCamera(
            Vec3 basePosition,
            float baseYaw,
            float basePitch,
            float baseRoll,
            Vector3fc forwards,
            Vector3fc up,
            Vector3fc left,
            Consumer<Vec3> positionSetter,
            RotationSetter rotationSetter) {
        CameraPoseSnapshot snapshot = evaluateCameraPose(
                basePosition, baseYaw, basePitch, baseRoll, forwards, up, left);
        applySnapshot(snapshot, positionSetter, rotationSetter);
        return snapshot;
    }

    /**
     * Deterministic explicit-delta overload for unit testing and offline simulation.
     * Advances active shakes by {@code dtSeconds} (clamped to {@code [0, 0.1]}), applies offsets, and
     * records a {@link CameraPoseSnapshot}.
     */
    public CameraPoseSnapshot applyToCamera(
            Vec3 basePosition,
            float baseYaw,
            float basePitch,
            float baseRoll,
            Vector3fc forwards,
            Vector3fc up,
            Vector3fc left,
            Consumer<Vec3> positionSetter,
            RotationSetter rotationSetter,
            float dtSeconds,
            double timeSeconds) {
        CameraPoseSnapshot snapshot = computePoseInternal(
                basePosition, baseYaw, basePitch, baseRoll,
                forwards, up, left,
                clampFrameDt(dtSeconds), false, timeSeconds);
        applySnapshot(snapshot, positionSetter, rotationSetter);
        return snapshot;
    }

    /** Advances active shakes by explicit {@code dtSeconds} and returns the summed sample. */
    public Sample stepAndSample(Vec3 cameraPosBlocks, float dtSeconds) {
        return evaluateShakes(cameraPosBlocks, clampFrameDt(dtSeconds), false);
    }

    private static void applySnapshot(
            CameraPoseSnapshot snapshot,
            Consumer<Vec3> positionSetter,
            RotationSetter rotationSetter) {
        if (!snapshot.deltaPositionBlocks().equals(Vec3.ZERO)) {
            positionSetter.accept(snapshot.appliedPosition());
        }
        if (snapshot.deltaYaw() != 0.0f || snapshot.deltaPitch() != 0.0f || snapshot.deltaRoll() != 0.0f) {
            rotationSetter.set(snapshot.appliedYaw(), snapshot.appliedPitch(), snapshot.appliedRoll());
        }
    }

    private CameraPoseSnapshot computePoseInternal(
            Vec3 basePosition,
            float baseYaw,
            float basePitch,
            float baseRoll,
            Vector3fc forwards,
            Vector3fc up,
            Vector3fc left,
            float frameDt,
            boolean capFirstFrame,
            double timeSeconds) {
        Sample sample = evaluateShakes(basePosition, frameDt, capFirstFrame);

        Vec3 deltaPositionBlocks = Vec3.ZERO;
        Vec3 appliedPosition = basePosition;
        float deltaYaw = 0.0f;
        float deltaPitch = 0.0f;
        float deltaRoll = 0.0f;
        float appliedYaw = baseYaw;
        float appliedPitch = basePitch;
        float appliedRoll = baseRoll;

        if (sample.activeCount() > 0) {
            double forwardBlocks = sample.localForwardCm() * BLOCKS_PER_CM;
            double rightBlocks = sample.localRightCm() * BLOCKS_PER_CM;
            double upBlocks = sample.localUpCm() * BLOCKS_PER_CM;

            double dx = forwards.x() * forwardBlocks + (-left.x()) * rightBlocks + up.x() * upBlocks;
            double dy = forwards.y() * forwardBlocks + (-left.y()) * rightBlocks + up.y() * upBlocks;
            double dz = forwards.z() * forwardBlocks + (-left.z()) * rightBlocks + up.z() * upBlocks;

            if (dx != 0.0 || dy != 0.0 || dz != 0.0) {
                deltaPositionBlocks = new Vec3(dx, dy, dz);
                appliedPosition = basePosition.add(deltaPositionBlocks);
            }

            // UE +Pitch looks upward while Minecraft +xRot looks downward; negate pitch while keeping exact magnitude.
            deltaPitch = -sample.pitchDeg();
            deltaYaw = sample.yawDeg();
            deltaRoll = sample.rollDeg();

            if (deltaYaw != 0.0f || deltaPitch != 0.0f || deltaRoll != 0.0f) {
                appliedYaw = baseYaw + deltaYaw;
                appliedPitch = basePitch + deltaPitch;
                appliedRoll = baseRoll + deltaRoll;
            }
        }

        CameraPoseSnapshot snapshot = new CameraPoseSnapshot(
                timeSeconds,
                basePosition,
                appliedPosition,
                deltaPositionBlocks,
                baseYaw,
                basePitch,
                baseRoll,
                appliedYaw,
                appliedPitch,
                appliedRoll,
                deltaYaw,
                deltaPitch,
                deltaRoll,
                sample.fovDeg(),
                sample.maxEnvelopeWeight(),
                sample.maxAttenuation(),
                sample.activeCount());
        lastAppliedPose = snapshot;
        return snapshot;
    }

    private Sample evaluateShakes(Vec3 cameraPosBlocks, float frameDt, boolean capFirstFrame) {
        synchronized (lock) {
            if (activeShakes.isEmpty()) {
                currentSample = Sample.ZERO;
                return Sample.ZERO;
            }

            float totalForwardCm = 0.0f;
            float totalRightCm = 0.0f;
            float totalUpCm = 0.0f;
            float totalPitchDeg = 0.0f;
            float totalYawDeg = 0.0f;
            float totalRollDeg = 0.0f;
            float totalFovDeg = 0.0f;
            float maxEnvelope = 0.0f;
            float maxAttenuation = 0.0f;
            int count = 0;

            Iterator<Map.Entry<CameraShakeSourceEffectComponent, ActiveShake>> it = activeShakes.entrySet().iterator();
            while (it.hasNext()) {
                ActiveShake active = it.next().getValue();
                float stepDt = (capFirstFrame && !active.evaluatedOnce)
                        ? Math.min(frameDt, FIRST_FRAME_MAX_DT_SECONDS)
                        : frameDt;
                active.evaluatedOnce = true;

                PerlinNoiseCameraShake.Offset offset = active.shake.update(stepDt);
                if (active.shake.isFinished()) {
                    it.remove();
                    continue;
                }

                Vec3 sourcePos = active.component.alive() ? active.component.position() : active.lastKnownPosition;
                active.lastKnownPosition = sourcePos;
                double distanceCm = cameraPosBlocks.distanceTo(sourcePos) * CM_PER_BLOCK;
                float atten = attenuationFactor(
                        distanceCm,
                        active.component.innerAttenuationRadius(),
                        active.component.outerAttenuationRadius(),
                        active.component.attenuation());

                totalForwardCm += offset.localForwardCm() * atten;
                totalRightCm += offset.localRightCm() * atten;
                totalUpCm += offset.localUpCm() * atten;
                totalPitchDeg += offset.pitchDeg() * atten;
                totalYawDeg += offset.yawDeg() * atten;
                totalRollDeg += offset.rollDeg() * atten;
                totalFovDeg += offset.fovDeg() * atten;
                if (offset.envelopeWeight() > maxEnvelope) {
                    maxEnvelope = offset.envelopeWeight();
                }
                if (atten > maxAttenuation) {
                    maxAttenuation = atten;
                }
                count++;
            }

            Sample sample = count == 0
                    ? Sample.ZERO
                    : new Sample(
                            totalForwardCm,
                            totalRightCm,
                            totalUpCm,
                            totalPitchDeg,
                            totalYawDeg,
                            totalRollDeg,
                            totalFovDeg,
                            maxEnvelope,
                            maxAttenuation,
                            count);
            currentSample = sample;
            return sample;
        }
    }

    private static float clampFrameDt(float dt) {
        if (!Float.isFinite(dt) || dt <= 0.0f) {
            return 0.0f;
        }
        return Math.min(dt, MAX_FRAME_DT_SECONDS);
    }

    private static String normalizeAttenuationMode(@Nullable String attenuation) {
        if (attenuation == null || attenuation.isEmpty()) {
            return "Quadratic";
        }
        int sep = attenuation.lastIndexOf("::");
        return sep >= 0 ? attenuation.substring(sep + 2) : attenuation;
    }
}
