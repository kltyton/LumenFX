package com.kltyton.lumenfx.client.surface.merge;

import java.util.LinkedHashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Maps a particular bone's original UV materials to authored surface groups at bake time. */
final class SurfaceMaterialZones {
    private final byte[] pixels;
    private final int width, height;
    private final int @Nullable [] surfaceIds;

    SurfaceMaterialZones(byte[] pixels, int width, int height, int @Nullable [] surfaceIds) {
        this.pixels = pixels;
        this.width = width;
        this.height = height;
        this.surfaceIds = surfaceIds;
    }

    private int at(int x, int y) {
        int material = pixels[(y * width + x) * 4 + 3] & 255;
        return surfaceIds != null && surfaceIds[material] != 0 ? surfaceIds[material] : material;
    }

    int at(float u, float v) {
        return at(clamp((int)Math.floor(u * width), width), clamp((int)Math.floor(v * height), height));
    }

    // A single authored quad may contain both nylon and exposed skin. Keep a separate
    // geometric contribution for every material actually covered by its UV rectangle.
    Set<Integer> onFace(float[][] uv) {
        float minU = Math.min(uv[0][0], uv[2][0]), maxU = Math.max(uv[0][0], uv[2][0]);
        float minV = Math.min(uv[0][1], uv[2][1]), maxV = Math.max(uv[0][1], uv[2][1]);
        int x0 = clamp((int)Math.floor(minU * width), width);
        int x1 = clamp((int)Math.ceil(maxU * width) - 1, width);
        int y0 = clamp((int)Math.floor(minV * height), height);
        int y1 = clamp((int)Math.ceil(maxV * height) - 1, height);
        Set<Integer> ids = new LinkedHashSet<>();
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) ids.add(at(x, y));
        }
        return ids;
    }

    private static int clamp(int value, int size) {
        return Math.min(size - 1, Math.max(0, value));
    }
}
