package com.kltyton.lumenfx.client.render.geometry;

import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Constructs an orthonormal basis for velocity-stretched billboards facing a view vector.
 */
public final class BillboardBasis {
    private static final float EPS_SQ = 1e-10f;

    private BillboardBasis() { }

    public static void computeStretched(Vector3fc velocity, Vector3fc viewDir,
                                        Vector3f outRight, Vector3f outUp, Vector3f outNormal) {
        float vx = velocity.x(), vy = velocity.y(), vz = velocity.z();
        float vLenSq = vx * vx + vy * vy + vz * vz;
        float nx = viewDir.x(), ny = viewDir.y(), nz = viewDir.z();
        float nLenSq = nx * nx + ny * ny + nz * nz;
        if (nLenSq > EPS_SQ) {
            float invN = (float) (1.0 / Math.sqrt(nLenSq));
            nx *= invN; ny *= invN; nz *= invN;
        } else {
            nx = 0.0f; ny = 0.0f; nz = 1.0f;
        }

        if (vLenSq > EPS_SQ) {
            float invV = (float) (1.0 / Math.sqrt(vLenSq));
            outRight.set(vx * invV, vy * invV, vz * invV);
        } else {
            // Fallback horizontal axis perpendicular to view normal
            float rx = nz, ry = 0.0f, rz = -nx;
            float rLenSq = rx * rx + rz * rz;
            if (rLenSq > EPS_SQ) {
                float invR = (float) (1.0 / Math.sqrt(rLenSq));
                outRight.set(rx * invR, 0.0f, rz * invR);
            } else {
                outRight.set(1.0f, 0.0f, 0.0f);
            }
        }

        // outUp = normalize(viewNormal x outRight); fallback if velocity nearly parallel to view
        outUp.set(
                ny * outRight.z - nz * outRight.y,
                nz * outRight.x - nx * outRight.z,
                nx * outRight.y - ny * outRight.x);
        float upLenSq = outUp.lengthSquared();
        if (upLenSq <= EPS_SQ) {
            // Pick arbitrary axis orthogonal to outRight
            if (Math.abs(outRight.y) < 0.9f) {
                outUp.set(outRight.z, 0.0f, -outRight.x);
            } else {
                outUp.set(0.0f, -outRight.z, outRight.y);
            }
            upLenSq = outUp.lengthSquared();
        }
        outUp.mul((float) (1.0 / Math.sqrt(Math.max(EPS_SQ, upLenSq))));

        // outNormal = normalize(outRight x outUp) so (outRight, outUp, outNormal) is right-handed and faces viewer
        outNormal.set(
                outRight.y * outUp.z - outRight.z * outUp.y,
                outRight.z * outUp.x - outRight.x * outUp.z,
                outRight.x * outUp.y - outRight.y * outUp.x);
        float normLenSq = outNormal.lengthSquared();
        if (normLenSq > EPS_SQ) {
            outNormal.mul((float) (1.0 / Math.sqrt(normLenSq)));
        } else {
            outNormal.set(nx, ny, nz);
        }
    }
}
