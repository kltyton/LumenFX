package com.kltyton.lumenfx.effect.simulation.force;

import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Analytical force-field velocity integrators (directional, radial gravity, and aerodynamic drag).
 */
public final class ForceFieldIntegrator {
    private static final float EPS = 1e-6f;

    private ForceFieldIntegrator() { }

    public static void direction(Matrix4fc basis, Vector3fc localDir, Vector3f velocity, float step) {
        if (step == 0.0f) return;
        if (localDir.x() == 0.0f && localDir.y() == 0.0f && localDir.z() == 0.0f) return;
        float bx = basis.m00() * localDir.x() + basis.m10() * localDir.y() + basis.m20() * localDir.z();
        float by = basis.m01() * localDir.x() + basis.m11() * localDir.y() + basis.m21() * localDir.z();
        float bz = basis.m02() * localDir.x() + basis.m12() * localDir.y() + basis.m22() * localDir.z();
        velocity.add(bx * step, by * step, bz * step);
    }

    public static void gravity(Matrix4fc basis, Vector3fc localOffset, Vector3f velocity, Vector3f scratch,
                               float gravity, float focusRadius, float attractionScale, int mode, float step) {
        if (gravity == 0.0f || step == 0.0f) return;
        float distSq = localOffset.lengthSquared();
        if (distSq <= EPS * EPS) return;
        float dist = (float) Math.sqrt(distSq);
        float invDist = 1.0f / dist;
        // Direction pointing radially inward toward field center
        scratch.set(-localOffset.x() * invDist, -localOffset.y() * invDist, -localOffset.z() * invDist);
        basis.transformDirection(scratch);
        float lenSq = scratch.lengthSquared();
        if (lenSq <= EPS * EPS) return;
        scratch.mul((float) (1.0 / Math.sqrt(lenSq)));

        if (focusRadius > EPS) {
            float signedDist = dist - focusRadius;
            float factor = Math.max(-1.0f, Math.min(1.0f, signedDist / focusRadius));
            velocity.fma(gravity * factor * step, scratch);
        } else {
            velocity.fma(gravity * step, scratch);
        }
    }

    public static void drag(Vector3f velocity, float size, float drag, float area, float step,
                            boolean bySize, boolean dragBySpeed) {
        if (drag <= 0.0f || step <= 0.0f) return;
        float speed = velocity.length();
        if (speed <= EPS) return;
        float coeff = drag * area;
        if (bySize && size > 0.0f) {
            coeff *= size;
        }
        float decel = dragBySpeed ? coeff * speed * step : coeff * step;
        if (decel >= speed) {
            velocity.zero();
        } else {
            velocity.mul((speed - decel) / speed);
        }
    }
}
