package com.kltyton.lumenfx.client.keyframe;

import org.joml.Matrix3f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Converts posed axes into the same world basis as the position callback. */
public final class LocatorOrientation {
    private LocatorOrientation() {}

    /** GeckoLib 5 positions use inverse(preRender) * current, not inverse(model) * current.
     * Translation cannot affect the axes. Neither input belongs to us. */
    public static Quaternionf relativeToRoot(Matrix4fc preRender, Matrix4fc current) {
        Matrix3f axes = new Matrix3f(preRender);
        float determinant = axes.determinant();
        if (!Float.isFinite(determinant) || determinant == 0) return new Quaternionf();
        return orientation(axes.invert().mul(new Matrix3f(current)));
    }

    /** GeckoLib 4 has already removed the render root in its world-space callback. */
    public static Quaternionf world(Matrix4fc current) {
        return orientation(new Matrix3f(current));
    }

    private static Quaternionf orientation(Matrix3f axes) {
        // A quaternion cannot carry shear or reflections. Preserve the rendered
        // forward direction and projected up, including a mirrored forward axis.
        Vector3f forward = axes.getColumn(2, new Vector3f());
        Vector3f up = axes.getColumn(1, new Vector3f());
        if (!unit(forward) || !unit(up)) return new Quaternionf();
        Vector3f right = up.cross(forward, new Vector3f());
        if (!unit(right)) return new Quaternionf();
        forward.cross(right, up);
        axes.setColumn(0, right).setColumn(1, up).setColumn(2, forward);
        return axes.getNormalizedRotation(new Quaternionf()).normalize();
    }

    private static boolean unit(Vector3f v) {
        float squared = v.lengthSquared();
        if (!Float.isFinite(squared) || squared < 1.0e-16f) return false;
        v.normalize();
        return true;
    }
}
