package com.kltyton.lumenfx.common.collision;

import org.jspecify.annotations.Nullable;

/**
 * Functional source of static world collision boxes within a queried AABB.
 */
@FunctionalInterface
public interface WorldBoxQuery {
    int BLOCKS = 1;

    boolean collect(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                    int mask, @Nullable BlockSelectorFilter filter, AabbList out);

    /**
     * Wraps a world-space query into a local floating-origin frame shifted by {@code (ox, oy, oz)}
     * in double precision to avoid precision collapse at large coordinates.
     */
    static WorldBoxQuery shifted(WorldBoxQuery raw, double ox, double oy, double oz) {
        return (minX, minY, minZ, maxX, maxY, maxZ, mask, filter, out) -> {
            int start = out.size();
            boolean any = raw.collect(minX + ox, minY + oy, minZ + oz, maxX + ox, maxY + oy, maxZ + oz,
                    mask, filter, out);
            if (out.size() > start) {
                out.shiftRange(start, -ox, -oy, -oz);
            }
            return any;
        };
    }
}
