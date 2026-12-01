package com.kltyton.lumenfx.api.client.attachment;

import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.api.client.parameter.ActorComponentInputs.Velocity;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Immutable rigid-body moving reference frame for contraptions, vehicles, ships, elevators, and
 * moving block structures (L44, C04/C05).
 *
 * <p>Uses Minecraft right-handed world meters (Y-up) and unit quaternions, automatically deriving
 * both linear and angular velocities ({@code v_point = v_linear + omega x (R * localOffset)}) so
 * particles attached to rotating or translating structures inherit physically accurate motion.</p>
 */
public record MovingReferenceFrame(
        Vec3 position,
        Quaternionf rotation,
        float scaleX,
        float scaleY,
        float scaleZ,
        Vec3 linearVelocity,
        Vec3 angularVelocity
) {
    public MovingReferenceFrame {
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(rotation, "rotation");
        Objects.requireNonNull(linearVelocity, "linearVelocity");
        Objects.requireNonNull(angularVelocity, "angularVelocity");
        if (!Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z)
                || !Float.isFinite(scaleX) || !Float.isFinite(scaleY) || !Float.isFinite(scaleZ)) {
            throw new IllegalArgumentException("MovingReferenceFrame transform must be finite");
        }
        rotation = new Quaternionf(rotation).normalize();
    }

    public static MovingReferenceFrame stationary(Vec3 position, Quaternionf rotation) {
        return new MovingReferenceFrame(position, rotation, 1f, 1f, 1f, Vec3.ZERO, Vec3.ZERO);
    }

    /** Derives linear and angular velocity (rad/s) between two consecutive frame poses separated by {@code deltaSeconds}. */
    public static MovingReferenceFrame fromStep(
            Vec3 prevPosition,
            Quaternionf prevRotation,
            Vec3 currentPosition,
            Quaternionf currentRotation,
            float scaleX,
            float scaleY,
            float scaleZ,
            double deltaSeconds
    ) {
        Quaternionf qPrev = new Quaternionf(prevRotation).normalize();
        Quaternionf qCur = new Quaternionf(currentRotation).normalize();
        if (!(deltaSeconds > 1e-6) || !Double.isFinite(deltaSeconds)) {
            return new MovingReferenceFrame(currentPosition, qCur, scaleX, scaleY, scaleZ, Vec3.ZERO, Vec3.ZERO);
        }
        double invDt = 1.0 / deltaSeconds;
        Vec3 linearVel = currentPosition.subtract(prevPosition).scale(invDt);

        // qDelta = qCur * conjugate(qPrev), taking shortest arc (w >= 0)
        Quaternionf qDelta = new Quaternionf(qCur).mul(new Quaternionf(qPrev).conjugate());
        if (qDelta.w < 0f) {
            qDelta.x = -qDelta.x; qDelta.y = -qDelta.y; qDelta.z = -qDelta.z; qDelta.w = -qDelta.w;
        }
        double sinHalf = Math.sqrt((double) qDelta.x * qDelta.x + (double) qDelta.y * qDelta.y + (double) qDelta.z * qDelta.z);
        Vec3 angularVel;
        if (sinHalf > 1e-7) {
            double angle = 2.0 * Math.atan2(sinHalf, Math.min(1.0, Math.max(-1.0, qDelta.w)));
            double omegaMag = angle * invDt;
            double factor = omegaMag / sinHalf;
            angularVel = new Vec3(qDelta.x * factor, qDelta.y * factor, qDelta.z * factor);
        } else {
            angularVel = Vec3.ZERO;
        }
        return new MovingReferenceFrame(currentPosition, qCur, scaleX, scaleY, scaleZ, linearVel, angularVel);
    }

    /** Transforms a local-space anchor offset and rotation into a world-space {@link Pose}. */
    public Pose transformLocalPose(Vec3 localOffset, Quaternionf localRotation, float localScale) {
        Vector3f scaled = new Vector3f(
                (float) (localOffset.x * scaleX),
                (float) (localOffset.y * scaleY),
                (float) (localOffset.z * scaleZ));
        rotation.transform(scaled);
        Vec3 worldPos = new Vec3(position.x + scaled.x, position.y + scaled.y, position.z + scaled.z);
        Quaternionf worldRot = new Quaternionf(rotation).mul(localRotation).normalize();
        return new Pose(worldPos, worldRot.x, worldRot.y, worldRot.z, worldRot.w,
                scaleX * localScale, scaleY * localScale, scaleZ * localScale);
    }

    /** Computes world-space instantaneous velocity (m/s) of a point at {@code localOffset} on the rigid structure. */
    public Vec3 pointVelocityMetersPerSecond(Vec3 localOffset) {
        Vector3f r = new Vector3f(
                (float) (localOffset.x * scaleX),
                (float) (localOffset.y * scaleY),
                (float) (localOffset.z * scaleZ));
        rotation.transform(r);
        // v = v_linear + omega x r
        double vx = linearVelocity.x + (angularVelocity.y * r.z - angularVelocity.z * r.y);
        double vy = linearVelocity.y + (angularVelocity.z * r.x - angularVelocity.x * r.z);
        double vz = linearVelocity.z + (angularVelocity.x * r.y - angularVelocity.y * r.x);
        return new Vec3(vx, vy, vz);
    }

    /** Converts point velocity into LumenFX/Niagara source axes (XZY cm/s) for {@code setPoseAndActorPosition}. */
    public Velocity toActorVelocity(Vec3 localOffset) {
        Vec3 v = pointVelocityMetersPerSecond(localOffset);
        return new Velocity(v.x * 100.0, v.z * 100.0, v.y * 100.0);
    }

    public Quaternionf rotationCopy() {
        return new Quaternionf(rotation);
    }
}
