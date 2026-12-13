package com.kltyton.lumenfx.common.collision;

import org.jspecify.annotations.Nullable;

/**
 * Moving axis-aligned entity collider snapshot for a single collision integration step.
 */
public record EntityCollider(@Nullable Object payload, int id,
                             double minX, double minY, double minZ,
                             double maxX, double maxY, double maxZ,
                             double vx, double vy, double vz,
                             boolean trigger) {
}
