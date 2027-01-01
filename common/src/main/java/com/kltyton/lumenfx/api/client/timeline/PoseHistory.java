package com.kltyton.lumenfx.api.client.timeline;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import org.joml.Quaternionf;

/**
 * Client-thread ring buffer for scrubbing an attachment in either direction without reversing
 * a live simulation. Samples clamp to the retained interval. A changed dimension, teleport,
 * excessive recording gap or backwards write starts a new continuous segment.
 */
public final class PoseHistory {
    private final double[] times;
    private final Pose[] poses;
    private final double maxDistance, maxGap;
    private int first, size;
    private String dimension = "";

    public PoseHistory(int capacity, double maxDistance, double maxGap) {
        if (capacity < 2 || capacity > 65536 || !(maxDistance > 0 && Double.isFinite(maxDistance))
                || !(maxGap > 0 && Double.isFinite(maxGap))) throw new IllegalArgumentException("Invalid history limits");
        times = new double[capacity];
        poses = new Pose[capacity];
        this.maxDistance = maxDistance;
        this.maxGap = maxGap;
    }

    public int size() { return size; }
    public void clear() {
        Arrays.fill(poses, null);
        first = size = 0;
    }

    public void record(String dimension, double time, Pose pose) {
        Objects.requireNonNull(pose);
        if (!Double.isFinite(time) || dimension.isBlank()) throw new IllegalArgumentException("Invalid sample");
        if (size > 0) {
            int last = index(size - 1);
            double gap = time - times[last];
            if (!dimension.equals(this.dimension) || gap < 0 || gap > maxGap
                    || pose.position().distanceTo(poses[last].position()) > maxDistance) clear();
            else if (gap == 0) { poses[last] = pose; return; }
        }
        this.dimension = dimension;
        if (size == poses.length) { first = index(1); size--; }
        int slot = index(size++);
        times[slot] = time;
        poses[slot] = pose;
    }

    public Optional<Pose> sample(double time) {
        if (!Double.isFinite(time)) throw new IllegalArgumentException("Invalid sample time");
        if (size == 0) return Optional.empty();
        int low = 0, high = size - 1;
        if (time <= times[first]) return Optional.of(poses[first]);
        if (time >= times[index(high)]) return Optional.of(poses[index(high)]);
        while (high - low > 1) {
            int mid = (low + high) >>> 1;
            if (times[index(mid)] <= time) low = mid;
            else high = mid;
        }
        int i = index(low), j = index(high);
        Pose a = poses[i], b = poses[j];
        double t = (time - times[i]) / (times[j] - times[i]);
        var rotation = new Quaternionf(a.x(), a.y(), a.z(), a.w())
                .slerp(new Quaternionf(b.x(), b.y(), b.z(), b.w()), (float) t);
        return Optional.of(new Pose(a.position().lerp(b.position(), t), rotation.x, rotation.y, rotation.z, rotation.w,
                mix(a.scale(), b.scale(), t), mix(a.scaleY(), b.scaleY(), t), mix(a.scaleZ(), b.scaleZ(), t)));
    }

    /** Like EffectHandle.setPose, this exits blade-segment mode. */
    public void apply(EffectHandle handle, double time) { sample(time).ifPresent(handle::setPose); }

    private int index(int offset) { return (first + offset) % poses.length; }
    private static float mix(float a, float b, double t) { return (float) ((1 - t) * a + t * b); }
}
