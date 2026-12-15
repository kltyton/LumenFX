package com.kltyton.lumenfx.effect.unity;

import com.kltyton.lumenfx.effect.curve.ScalarFunction;
import java.util.Locale;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

public record UnityShapeSettings(Vec3 offset, float x, float y, float z, float w, double radiusThickness,
                                 double randomDirection, double sphericalDirection, double randomPosition,
                                 @Nullable Arc arc, @Nullable Traversal edge, @Nullable Donut donut,
                                 @Nullable Cone cone, @Nullable UnityMeshEmission mesh, Vec3 boxThickness, boolean alignToDirection,
                                 UnityShapeTexture.@Nullable Projection texture) {
    public enum ArcMode {
        RANDOM,
        LOOP,
        PING_PONG,
        BURST_SPREAD;

        public boolean advancesWithSpeed() {
            return this == LOOP || this == PING_PONG;
        }

        public static ArcMode parse(String raw) {
            return switch (raw.toLowerCase(Locale.ROOT).replace("_", "")) {
                case "random" -> RANDOM;
                case "loop" -> LOOP;
                case "pingpong" -> PING_PONG;
                case "burstspread" -> BURST_SPREAD;
                default -> throw new IllegalArgumentException("Unknown Unity arc mode: " + raw);
            };
        }
    }

    public UnityShapeSettings(Vec3 offset, float x, float y, float z, float w, double radiusThickness,
                              double randomDirection, double sphericalDirection, double randomPosition,
                              @Nullable Arc arc, @Nullable Traversal edge, @Nullable Donut donut, @Nullable Cone cone,
                              @Nullable UnityMeshEmission mesh, Vec3 boxThickness, boolean alignToDirection) {
        this(offset, x, y, z, w, radiusThickness, randomDirection, sphericalDirection, randomPosition,
                arc, edge, donut, cone, mesh, boxThickness, alignToDirection, null);
    }
    public record Traversal(ArcMode mode, float spread, ScalarFunction speed) {
        public Traversal {
            if (mode == null || speed == null || !fraction(spread))
                throw new IllegalArgumentException("Invalid Unity particle shape traversal");
        }

        public float sample(float phase, int batchIndex, int batchCount, double randomValue, boolean includeEndpoint) {
            if (mode == ArcMode.PING_PONG && spread > 0) {
                int leg = (int) Math.floor(phase);
                float travelled = quantizeSpread(phase - leg, spread);
                return (leg & 1) == 0 ? travelled : 1f - travelled;
            }
            if (includeEndpoint && mode == ArcMode.BURST_SPREAD && batchCount > 1) {
                return quantizeSpread((float) batchIndex / (batchCount - 1), spread);
            }
            float raw = switch (mode) {
                case RANDOM -> (float) randomValue;
                case LOOP -> wrapUnit(phase);
                case PING_PONG -> {
                    float tri = wrapUnit(phase * 0.5f) * 2.0f;
                    yield tri <= 1.0f ? tri : 2.0f - tri;
                }
                case BURST_SPREAD -> batchCount > 0 ? (float) batchIndex / batchCount : 0.0f;
            };
            return quantizeSpread(raw, spread);
        }

        private static float quantizeSpread(float value, float step) {
            if (!(step > 0.0f)) return value;
            float clamped = Math.max(0.0f, Math.min(1.0f, value));
            return (float) (Math.floor(clamped / step) * step);
        }

        private static float wrapUnit(float v) {
            float f = v - (float) Math.floor(v);
            return f < 0.0f ? f + 1.0f : f;
        }
    }

    public record Arc(double radians, Traversal traversal) {
        public Arc {
            if (!Double.isFinite(radians) || Math.abs(radians) > 2 * Math.PI + 1e-6 || traversal == null)
                throw new IllegalArgumentException("Invalid Unity particle shape arc");
        }
    }

    public record Donut(double ringRadius, double tubeRadius) {
        public Donut {
            if (!Double.isFinite(ringRadius) || ringRadius < 0 || !Double.isFinite(tubeRadius) || tubeRadius < 0)
                throw new IllegalArgumentException("Invalid Unity donut radii");
        }
    }

    public record Cone(double radius, double length) {
        public Cone {
            if (!Double.isFinite(radius) || radius < 0 || !Double.isFinite(length) || length < 0)
                throw new IllegalArgumentException("Invalid Unity cone dimensions");
        }
    }

    public UnityShapeSettings {
        double norm = (double)x * x + (double)y * y + (double)z * z + (double)w * w;
        if (!Double.isFinite(norm) || norm <= 0 || !Double.isFinite(offset.x) || !Double.isFinite(offset.y)
                || !Double.isFinite(offset.z) || !fraction(radiusThickness) || !fraction(randomDirection)
                || !fraction(sphericalDirection) || !Double.isFinite(randomPosition) || randomPosition < 0
                || !fraction(boxThickness.x) || !fraction(boxThickness.y) || !fraction(boxThickness.z))
            throw new IllegalArgumentException("Invalid Unity particle shape");
    }

    private static boolean fraction(double value) {
        return value >= 0 && value <= 1;
    }
}
