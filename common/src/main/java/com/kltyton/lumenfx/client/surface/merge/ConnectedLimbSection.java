package com.kltyton.lumenfx.client.surface.merge;

import java.util.Arrays;
import java.util.List;

/** Cross sections of the bind-pose cube envelope, in a common frame along the garment. */
final class ConnectedLimbSection {
    private static final int[][] EDGES = {
            {0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6}, {6, 7}, {7, 4},
            {0, 4}, {1, 5}, {2, 6}, {3, 7}
    };

    private final float[] axis, across, forward;
    private final float[][] rings;
    private final float start, stepsPerUnit, strength;

    ConnectedLimbSection(List<float[][]> cubes, int longest, float curvature) {
        // An orientation taken from the actual boxes follows tilted sleeves as well as upright legs.
        axis = new float[3];
        for (float[][] cube : cubes) {
            float[] best = null;
            float bestAlignment = -1.0f;
            for (int end : new int[]{1, 3, 4}) {
                float[] edge = difference(cube[end], cube[0]);
                float length = length(edge);
                if (length < 1e-5f) continue;
                float alignment = Math.abs(edge[longest]) / length;
                if (alignment > bestAlignment) {
                    best = edge;
                    bestAlignment = alignment;
                }
            }
            if (best != null) {
                float sign = Math.copySign(1.0f, best[longest]);
                for (int k = 0; k < 3; k++) axis[k] += best[k] * sign;
            }
        }
        if (length(axis) < 1e-5f) axis[longest] = 1.0f;
        unit(axis);
        float[] reference = Math.abs(axis[0]) < 0.8f ? new float[]{1, 0, 0} : new float[]{0, 0, 1};
        forward = cross(axis, reference);
        unit(forward);
        across = cross(forward, axis);
        float lo = Float.POSITIVE_INFINITY, hi = Float.NEGATIVE_INFINITY;
        for (float[][] cube : cubes) {
            for (float[] p : cube) {
                float t = dot(p, axis);
                lo = Math.min(lo, t);
                hi = Math.max(hi, t);
            }
        }
        start = lo;
        float span = Math.max(hi - lo, 1e-4f);
        int count = clamp((int)Math.ceil(span) + 1, 3, 32);
        stepsPerUnit = (count - 1) / span;
        strength = curvature / 0.7071068f;
        rings = new float[count][4]; // midpoint and radius along each transverse axis
        for (int i = 0; i < count; i++) {
            // Stay inside the end plane so a single tip vertex cannot collapse the last section.
            float plane = lo + clamp((float)i / (count - 1), 0.002f, 0.998f) * span;
            float u0 = Float.POSITIVE_INFINITY, u1 = Float.NEGATIVE_INFINITY;
            float v0 = Float.POSITIVE_INFINITY, v1 = Float.NEGATIVE_INFINITY;
            for (float[][] cube : cubes) {
                for (int[] edge : EDGES) {
                    float[] a = cube[edge[0]], b = cube[edge[1]];
                    float da = dot(a, axis), db = dot(b, axis);
                    if (plane < Math.min(da, db) || plane > Math.max(da, db) || Math.abs(db - da) < 1e-6f) continue;
                    float t = (plane - da) / (db - da);
                    float u = dot(a, across) * (1 - t) + dot(b, across) * t;
                    float v = dot(a, forward) * (1 - t) + dot(b, forward) * t;
                    u0 = Math.min(u0, u); u1 = Math.max(u1, u);
                    v0 = Math.min(v0, v); v1 = Math.max(v1, v);
                }
            }
            if (u1 >= u0) {
                rings[i] = new float[]{(u0 + u1) * 0.5f, (v0 + v1) * 0.5f,
                        Math.max((u1 - u0) * 0.5f, 0.05f), Math.max((v1 - v0) * 0.5f, 0.05f)};
            } else {
                Arrays.fill(rings[i], Float.NaN);
            }
        }
        // The weld tolerance permits small real gaps between otherwise connected boxes.
        for (int i = 0; i < count; i++) {
            if (Float.isFinite(rings[i][0])) continue;
            int before = i - 1, after = i + 1;
            while (after < count && !Float.isFinite(rings[after][0])) after++;
            if (before < 0 && after >= count) { rings[i] = new float[]{0, 0, 1, 1}; continue; }
            if (before < 0 || after >= count) { rings[i] = rings[before < 0 ? after : before].clone(); continue; }
            float t = (float)(i - before) / (after - before);
            for (int k = 0; k < 4; k++) rings[i][k] = rings[before][k] * (1-t) + rings[after][k] * t;
        }
        // A cuff, button or intersecting bevel can cover exactly one slice. Filter the
        // sampled envelope along its axis before differentiating it into coat normals.
        float[][] measured = rings.clone();
        for (int i = 0; i < count; i++) {
            float[] filtered = new float[4];
            for (int k = 0; k < filtered.length; k++) {
                filtered[k] = (measured[Math.max(0, i-2)][k] + 4 * measured[Math.max(0, i-1)][k]
                        + 6 * measured[i][k] + 4 * measured[Math.min(count-1, i+1)][k]
                        + measured[Math.min(count-1, i+2)][k]) / 16.0f;
            }
            rings[i] = filtered;
        }
    }

    boolean isSide(float[] face) {
        return Math.abs(dot(axis, face)) < 0.78f;
    }

    void shape(float x, float y, float z, float[] face, float[] normal) {
        float t = clamp((axis[0]*x + axis[1]*y + axis[2]*z - start) * stepsPerUnit, 0.0f, rings.length - 1.0f);
        int i = Math.min((int)t, rings.length - 2);
        float f = t - i;
        float ru = Math.max(0.05f, sample(i, f, 2)), rv = Math.max(0.05f, sample(i, f, 3));
        float u = (across[0]*x + across[1]*y + across[2]*z - sample(i, f, 0)) / ru;
        float v = (forward[0]*x + forward[1]*y + forward[2]*z - sample(i, f, 1)) / rv;
        float radius = (float)Math.sqrt(u*u + v*v);
        if (radius < 1e-5f) return;
        u /= radius;
        v /= radius;
        // Gradient of the swept elliptical section. A bent centreline or flared sleeve
        // contributes an axial component even when every individual face is nearly vertical.
        float du = u / ru, dv = v / rv;
        float axial = -du * (slope(i, f, 0) + u * slope(i, f, 2))
                - dv * (slope(i, f, 1) + v * slope(i, f, 3));
        float side = (float)Math.hypot(du, dv);
        axial = clamp(axial, -0.30f * side, 0.30f * side);
        float inverseLength = 1.0f / (float)Math.sqrt(du*du + dv*dv + axial*axial);
        float nx = (across[0]*du + forward[0]*dv + axis[0]*axial) * inverseLength;
        float ny = (across[1]*du + forward[1]*dv + axis[1]*axial) * inverseLength;
        float nz = (across[2]*du + forward[2]*dv + axis[2]*axial) * inverseLength;
        if (nx*face[0] + ny*face[1] + nz*face[2] <= 0.05f) return;
        normal[0] += strength * (nx - normal[0]);
        normal[1] += strength * (ny - normal[1]);
        normal[2] += strength * (nz - normal[2]);
        unit(normal);
    }

    // Catmull-Rom interpolation uses the same first derivative on either side of each slice.
    private float sample(int i, float f, int k) {
        float a = rings[Math.max(0, i - 1)][k], b = rings[i][k];
        float c = rings[i + 1][k], d = rings[Math.min(rings.length - 1, i + 2)][k];
        return b + 0.5f * f * (c - a + f * (2*a - 5*b + 4*c - d + f * (3*b - 3*c + d - a)));
    }

    private float slope(int i, float f, int k) {
        float a = rings[Math.max(0, i - 1)][k], b = rings[i][k];
        float c = rings[i + 1][k], d = rings[Math.min(rings.length - 1, i + 2)][k];
        return 0.5f * stepsPerUnit * (c - a + f * (2.0f * (2*a - 5*b + 4*c - d)
                + 3.0f * f * (3*b - 3*c + d - a)));
    }

    private static float[] difference(float[] a, float[] b) {
        return new float[]{a[0]-b[0], a[1]-b[1], a[2]-b[2]};
    }

    private static float[] cross(float[] a, float[] b) {
        return new float[]{a[1]*b[2] - a[2]*b[1], a[2]*b[0] - a[0]*b[2], a[0]*b[1] - a[1]*b[0]};
    }

    private static float dot(float[] a, float[] b) {
        return a[0]*b[0] + a[1]*b[1] + a[2]*b[2];
    }

    private static int clamp(int v, int min, int max) { return Math.max(min, Math.min(max, v)); }
    private static float clamp(float v, float min, float max) { return Math.max(min, Math.min(max, v)); }

    private static float length(float[] a) { return (float)Math.sqrt(dot(a, a)); }

    private static void unit(float[] a) {
        float length = length(a);
        if (length > 1e-7f) for (int i = 0; i < 3; i++) a[i] /= length;
    }
}
