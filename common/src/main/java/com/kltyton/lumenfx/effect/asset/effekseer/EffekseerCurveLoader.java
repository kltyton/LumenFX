package com.kltyton.lumenfx.effect.asset.effekseer;

import java.util.ArrayList;
import java.util.List;

/**
 * Pure-Java parser and Cox-de Boor evaluator for Effekseer {@code .efkcurve} (version 1) NURBS curves.
 */
public final class EffekseerCurveLoader {
    public static final int CURVE_VERSION = 1;

    public record ControlPoint(double x, double y, double z, double w) { }

    public record ParsedCurve(
            int version,
            List<ControlPoint> controlPoints,
            double[] knots,
            int order,
            int step,
            int type,
            int dimension,
            double length
    ) {
        /** Evaluates the rational B-spline (NURBS) at normalized parameter {@code uNorm} in {@code [0, 1]}. */
        public EffekseerBinaryReader.Vec3 sample(double uNorm) {
            int n = controlPoints.size();
            if (n == 0) return EffekseerBinaryReader.Vec3.ZERO;
            if (n == 1 || order <= 1) {
                ControlPoint p = controlPoints.get(0);
                return new EffekseerBinaryReader.Vec3((float) p.x, (float) p.y, (float) p.z);
            }
            int degree = Math.min(order - 1, n - 1);
            double uMin = knots[degree];
            double uMax = knots[n];
            double t = Math.max(0.0, Math.min(1.0, uNorm));
            double u = uMin + t * (uMax - uMin);
            if (t >= 1.0) {
                ControlPoint last = controlPoints.get(n - 1);
                return new EffekseerBinaryReader.Vec3((float) last.x, (float) last.y, (float) last.z);
            }
            double sumX = 0.0, sumY = 0.0, sumZ = 0.0, sumW = 0.0;
            for (int i = 0; i < n; i++) {
                double basis = basisFunction(i, degree, u, knots);
                if (basis == 0.0) continue;
                ControlPoint cp = controlPoints.get(i);
                double w = (Double.isFinite(cp.w) && cp.w > 0.0) ? cp.w : 1.0;
                double bw = basis * w;
                sumX += cp.x * bw;
                sumY += cp.y * bw;
                sumZ += cp.z * bw;
                sumW += bw;
            }
            if (sumW <= 1e-12) {
                ControlPoint p = controlPoints.get(Math.min(n - 1, (int) Math.round(t * (n - 1))));
                return new EffekseerBinaryReader.Vec3((float) p.x, (float) p.y, (float) p.z);
            }
            return new EffekseerBinaryReader.Vec3((float) (sumX / sumW), (float) (sumY / sumW), (float) (sumZ / sumW));
        }

        private static double basisFunction(int i, int p, double u, double[] knots) {
            if (p == 0) {
                return (u >= knots[i] && u < knots[i + 1]) ? 1.0 : 0.0;
            }
            double left = 0.0;
            double d1 = knots[i + p] - knots[i];
            if (d1 > 1e-12) {
                left = ((u - knots[i]) / d1) * basisFunction(i, p - 1, u, knots);
            }
            double right = 0.0;
            double d2 = knots[i + p + 1] - knots[i + 1];
            if (d2 > 1e-12) {
                right = ((knots[i + p + 1] - u) / d2) * basisFunction(i + 1, p - 1, u, knots);
            }
            return left + right;
        }
    }

    private EffekseerCurveLoader() { }

    public static ParsedCurve parse(byte[] bytes) {
        EffekseerBinaryReader r = new EffekseerBinaryReader(bytes);
        int version = r.readInt32();
        if (version != CURVE_VERSION) {
            throw new IllegalArgumentException("Unsupported Effekseer .efkcurve version: " + version);
        }
        int cpCount = r.readInt32();
        if (cpCount < 1 || cpCount > 65536) {
            throw new IllegalArgumentException("Invalid Effekseer curve controlPointCount: " + cpCount);
        }
        List<ControlPoint> cps = new ArrayList<>(cpCount);
        for (int i = 0; i < cpCount; i++) {
            cps.add(new ControlPoint(r.readDouble(), r.readDouble(), r.readDouble(), r.readDouble()));
        }
        int knotCount = r.readInt32();
        if (knotCount < 0 || knotCount > cpCount + 32) {
            throw new IllegalArgumentException("Invalid Effekseer curve knotCount: " + knotCount);
        }
        double[] knots = new double[knotCount];
        for (int i = 0; i < knotCount; i++) {
            knots[i] = r.readDouble();
        }
        int order = r.readInt32();
        int step = r.readInt32();
        int type = r.readInt32();
        int dimension = r.readInt32();
        double length = r.remaining() >= 8 ? r.readDouble() : estimateLength(cps);
        if (order < 0 || order > 16 || order > cpCount) {
            throw new IllegalArgumentException("Invalid Effekseer curve order: " + order);
        }
        if (knotCount != cpCount + order) {
            throw new IllegalArgumentException("Effekseer curve knotCount (" + knotCount + ") != cpCount + order (" + (cpCount + order) + ")");
        }
        return new ParsedCurve(version, List.copyOf(cps), knots, order, Math.max(1, step), type, dimension, length);
    }

    private static double estimateLength(List<ControlPoint> cps) {
        double total = 0.0;
        for (int i = 1; i < cps.size(); i++) {
            ControlPoint a = cps.get(i - 1), b = cps.get(i);
            double dx = b.x - a.x, dy = b.y - a.y, dz = b.z - a.z;
            total += Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
        return total;
    }
}
