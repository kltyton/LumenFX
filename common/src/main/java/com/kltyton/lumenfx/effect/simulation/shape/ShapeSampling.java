package com.kltyton.lumenfx.effect.simulation.shape;

/**
 * Area- and volume-preserving inverse-CDF sampling utilities for geometric emission shapes.
 */
public final class ShapeSampling {
    private ShapeSampling() { }

    /** Uniform volume sample inside a spherical shell {@code [inner, outer]}. */
    public static double shellRadius(double inner, double outer, double u) {
        double i3 = inner * inner * inner;
        double o3 = outer * outer * outer;
        return Math.cbrt(i3 + u * (o3 - i3));
    }

    /** Uniform area sample inside a circular annulus {@code [inner, outer]}. */
    public static double annulusRadius(double inner, double outer, double u) {
        double i2 = inner * inner;
        double o2 = outer * outer;
        return Math.sqrt(Math.max(0.0, i2 + u * (o2 - i2)));
    }

    /** Picks a box edge axis {@code 0 (X), 1 (Y), 2 (Z)} proportional to edge lengths. */
    public static int boxEdgeAxis(double sx, double sy, double sz, double u) {
        double ax = Math.max(0.0, Math.abs(sx));
        double ay = Math.max(0.0, Math.abs(sy));
        double az = Math.max(0.0, Math.abs(sz));
        double sum = ax + ay + az;
        if (!(sum > 0.0)) return 0;
        double pick = u * sum;
        if (pick < ax) return 0;
        if (pick < ax + ay) return 1;
        return 2;
    }

    /** Inverse-CDF first barycentric coordinate weight for uniform triangle sampling. */
    public static double triangleEdgeWeight(double u) {
        return 1.0 - Math.sqrt(Math.max(0.0, 1.0 - u));
    }
}
