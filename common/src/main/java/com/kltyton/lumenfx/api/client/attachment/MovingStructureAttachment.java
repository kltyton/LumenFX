package com.kltyton.lumenfx.api.client.attachment;

import com.kltyton.lumenfx.api.client.EffectHandle;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Stateful attachment helper binding an {@link EffectHandle} to a moving structure's
 * {@link MovingReferenceFrame} (L44). Tracks previous transform samples to derive linear and
 * angular velocity automatically and cleanly stops the effect when detached.
 */
public final class MovingStructureAttachment implements AutoCloseable {
    private final EffectHandle handle;
    private final Vec3 localOffset;
    private final Quaternionf localRotation;
    private final float localScale;

    private @Nullable Vec3 previousPosition;
    private @Nullable Quaternionf previousRotation;
    private double previousTimeSeconds = Double.NaN;
    private @Nullable MovingReferenceFrame lastFrame;
    private boolean closed;

    public MovingStructureAttachment(EffectHandle handle, Vec3 localOffset, Quaternionf localRotation, float localScale) {
        this.handle = Objects.requireNonNull(handle, "handle");
        this.localOffset = Objects.requireNonNull(localOffset, "localOffset");
        this.localRotation = new Quaternionf(Objects.requireNonNull(localRotation, "localRotation")).normalize();
        if (!Float.isFinite(localScale) || localScale <= 0f) {
            throw new IllegalArgumentException("localScale must be positive and finite");
        }
        this.localScale = localScale;
    }

    public MovingStructureAttachment(EffectHandle handle, Vec3 localOffset) {
        this(handle, localOffset, new Quaternionf(), 1.0f);
    }

    /** Updates the attached effect directly from a pre-computed {@link MovingReferenceFrame}. */
    public void update(MovingReferenceFrame frame) {
        Objects.requireNonNull(frame, "frame");
        if (closed || !handle.isAlive()) return;
        this.lastFrame = frame;
        var worldPose = frame.transformLocalPose(localOffset, localRotation, localScale);
        var velocity = frame.toActorVelocity(localOffset);
        handle.setPoseAndActorPosition(worldPose, frame.position(), velocity);
    }

    /** Updates the attached effect from raw structure transform + monotonic timestamp (seconds). */
    public MovingReferenceFrame updateTransform(
            Vec3 structurePosition,
            Quaternionf structureRotation,
            float scaleX,
            float scaleY,
            float scaleZ,
            double timeSeconds
    ) {
        double dt = Double.isNaN(previousTimeSeconds) ? 0.0 : Math.max(0.0, timeSeconds - previousTimeSeconds);
        MovingReferenceFrame frame = previousPosition == null || previousRotation == null
                ? new MovingReferenceFrame(structurePosition, structureRotation, scaleX, scaleY, scaleZ, Vec3.ZERO, Vec3.ZERO)
                : MovingReferenceFrame.fromStep(previousPosition, previousRotation,
                        structurePosition, structureRotation, scaleX, scaleY, scaleZ, dt);
        previousPosition = structurePosition;
        previousRotation = frame.rotationCopy();
        previousTimeSeconds = timeSeconds;
        update(frame);
        return frame;
    }

    public @Nullable MovingReferenceFrame lastFrame() { return lastFrame; }
    public EffectHandle handle() { return handle; }
    public boolean isClosed() { return closed; }

    /** Stops emission gracefully (allowing existing particles to fade out) and detaches. */
    public void detach() {
        close();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        handle.close();
    }
}
