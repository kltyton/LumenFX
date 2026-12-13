package com.kltyton.lumenfx.common.collision;

import org.jspecify.annotations.Nullable;

/**
 * Analytical collider primitive representing either an oriented bounding box (OBB) or a plane.
 */
public final class OrientedCollider {
    private static final double EPS = 1e-12;

    final int key;
    final @Nullable Object payload;
    final boolean trigger;
    final boolean isPlane;
    final boolean oneSided;

    // Plane: (px, py, pz) + unit normal (nx, ny, nz)
    // OBB: center (px, py, pz), orthonormal axes (ax0..2, ay0..2, az0..2), half-extents (hx, hy, hz)
    final double px, py, pz;
    final double nx, ny, nz;
    final double ax0, ax1, ax2;
    final double ay0, ay1, ay2;
    final double az0, az1, az2;
    final double hx, hy, hz;

    private OrientedCollider(int key, @Nullable Object payload, boolean trigger, boolean isPlane, boolean oneSided,
                             double px, double py, double pz, double nx, double ny, double nz,
                             double ax0, double ax1, double ax2, double ay0, double ay1, double ay2,
                             double az0, double az1, double az2, double hx, double hy, double hz) {
        this.key = key;
        this.payload = payload;
        this.trigger = trigger;
        this.isPlane = isPlane;
        this.oneSided = oneSided;
        this.px = px; this.py = py; this.pz = pz;
        this.nx = nx; this.ny = ny; this.nz = nz;
        this.ax0 = ax0; this.ax1 = ax1; this.ax2 = ax2;
        this.ay0 = ay0; this.ay1 = ay1; this.ay2 = ay2;
        this.az0 = az0; this.az1 = az1; this.az2 = az2;
        this.hx = hx; this.hy = hy; this.hz = hz;
    }

    public static @Nullable OrientedCollider box(int key, @Nullable Object payload, boolean trigger,
                                                 double cx, double cy, double cz,
                                                 double[] axes3x3, double hx, double hy, double hz) {
        if (axes3x3 == null || axes3x3.length < 9) return null;
        if (!(hx > 0.0) || !(hy > 0.0) || !(hz > 0.0)) return null;
        double lx = Math.sqrt(axes3x3[0] * axes3x3[0] + axes3x3[1] * axes3x3[1] + axes3x3[2] * axes3x3[2]);
        double ly = Math.sqrt(axes3x3[3] * axes3x3[3] + axes3x3[4] * axes3x3[4] + axes3x3[5] * axes3x3[5]);
        double lz = Math.sqrt(axes3x3[6] * axes3x3[6] + axes3x3[7] * axes3x3[7] + axes3x3[8] * axes3x3[8]);
        if (!(lx > EPS) || !(ly > EPS) || !(lz > EPS)) return null;
        return new OrientedCollider(key, payload, trigger, false, false,
                cx, cy, cz, 0.0, 0.0, 0.0,
                axes3x3[0] / lx, axes3x3[1] / lx, axes3x3[2] / lx,
                axes3x3[3] / ly, axes3x3[4] / ly, axes3x3[5] / ly,
                axes3x3[6] / lz, axes3x3[7] / lz, axes3x3[8] / lz,
                hx, hy, hz);
    }

    public static OrientedCollider plane(int key, @Nullable Object payload, boolean oneSided,
                                         double px, double py, double pz,
                                         double nx, double ny, double nz) {
        double len = Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (len > EPS) {
            nx /= len; ny /= len; nz /= len;
        } else {
            nx = 0.0; ny = 1.0; nz = 0.0;
        }
        return new OrientedCollider(key, payload, false, true, oneSided,
                px, py, pz, nx, ny, nz,
                1, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0);
    }

    public boolean overlapsSphere(double x, double y, double z, double radius) {
        double r = Math.max(0.0, radius);
        double dx = x - px, dy = y - py, dz = z - pz;
        if (isPlane) {
            double signed = dx * nx + dy * ny + dz * nz;
            return oneSided ? signed <= r : Math.abs(signed) <= r;
        }
        double lx = dx * ax0 + dy * ax1 + dz * ax2;
        double ly = dx * ay0 + dy * ay1 + dz * ay2;
        double lz = dx * az0 + dy * az1 + dz * az2;
        double ex = Math.max(0.0, Math.abs(lx) - hx);
        double ey = Math.max(0.0, Math.abs(ly) - hy);
        double ez = Math.max(0.0, Math.abs(lz) - hz);
        return ex * ex + ey * ey + ez * ez <= r * r;
    }
}
