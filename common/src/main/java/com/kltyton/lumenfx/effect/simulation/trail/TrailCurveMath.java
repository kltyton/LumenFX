package com.kltyton.lumenfx.effect.simulation.trail;

/**
 * Cubic spline evaluators for smooth ribbon and weapon-trail subdivision.
 */
public final class TrailCurveMath {
    private TrailCurveMath() { }

    public static double hermite(double p0, double p1, double m0, double m1, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        double h00 = 2.0 * t3 - 3.0 * t2 + 1.0;
        double h10 = t3 - 2.0 * t2 + t;
        double h01 = -2.0 * t3 + 3.0 * t2;
        double h11 = t3 - t2;
        return h00 * p0 + h10 * m0 + h01 * p1 + h11 * m1;
    }

    public static double catmullRom(double p0, double p1, double p2, double p3, double t) {
        double m0 = 0.5 * (p2 - p0);
        double m1 = 0.5 * (p3 - p1);
        return hermite(p1, p2, m0, m1, t);
    }
}
