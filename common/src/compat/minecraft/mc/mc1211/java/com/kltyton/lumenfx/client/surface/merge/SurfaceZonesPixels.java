package com.kltyton.lumenfx.client.surface.merge;

import com.mojang.blaze3d.platform.NativeImage;

/** NativeImage pixel accessor for Minecraft 1.21.1 mappings. */
public final class SurfaceZonesPixels {
    private SurfaceZonesPixels() { }
    public static int alpha(NativeImage image, int x, int y) { return image.getPixelRGBA(x, y) >>> 24; }
}
