package com.kltyton.lumenfx.client.surface.merge;

import com.mojang.blaze3d.platform.NativeImage;

/** NativeImage pixel accessor for Minecraft 26.1.2 mappings. */
public final class SurfaceZonesPixels {
    private SurfaceZonesPixels() { }

    public static int alpha(NativeImage image, int x, int y) {
        return image.getPixel(x, y) >>> 24;
    }
}
