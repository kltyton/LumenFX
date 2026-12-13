package com.kltyton.lumenfx.client.render.geometry;

import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3fc;

/**
 * Quaternion alignment helpers mapping local +Z forward and +Y up onto target world directions.
 */
public final class OrientationAligner {
    private static final float EPS_SQ = 1e-10f;

    private OrientationAligner() { }

    public static void alignForward(Vector3fc forward, Vector3fc up, Quaternionf out) {
        float fx = forward.x(), fy = forward.y(), fz = forward.z();
        float fLenSq = fx * fx + fy * fy + fz * fz;
        if (fLenSq <= EPS_SQ) {
            out.identity();
            return;
        }
        float invF = (float) (1.0 / Math.sqrt(fLenSq));
        fx *= invF; fy *= invF; fz *= invF;

        float ux = up.x(), uy = up.y(), uz = up.z();
        // right = normalize(up x forward)
        float rx = uy * fz - uz * fy;
        float ry = uz * fx - ux * fz;
        float rz = ux * fy - uy * fx;
        float rLenSq = rx * rx + ry * ry + rz * rz;
        if (rLenSq <= EPS_SQ) {
            // Up is nearly parallel to forward: choose a stable orthogonal fallback
            if (Math.abs(fy) < 0.9f) {
                rx = fz; ry = 0.0f; rz = -fx;
            } else {
                rx = 1.0f; ry = 0.0f; rz = 0.0f;
                // orthogonalize against forward
                float d = fx;
                rx -= d * fx; ry -= d * fy; rz -= d * fz;
            }
            rLenSq = rx * rx + ry * ry + rz * rz;
        }
        float invR = (float) (1.0 / Math.sqrt(Math.max(EPS_SQ, rLenSq)));
        rx *= invR; ry *= invR; rz *= invR;

        // orthoUp = forward x right
        float ox = fy * rz - fz * ry;
        float oy = fz * rx - fx * rz;
        float oz = fx * ry - fy * rx;

        Matrix3f basis = new Matrix3f(
                rx, ry, rz,
                ox, oy, oz,
                fx, fy, fz);
        out.setFromNormalized(basis).normalize();
    }
}
