package com.kltyton.lumenfx.client.surface.merge;

import com.kltyton.lumenfx.api.client.surface.SurfaceBlockMergeConfig;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.IOException;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;

/** Decodes a resource pack's material IDs for both reload-time and API-requested bakes. */
public final class BedrockSurfaceNormalMaps {
    private BedrockSurfaceNormalMaps() { }

    public static @Nullable BakedNormalMap bake(ResourceManager resources, String geometry,
            SurfaceBlockMergeConfig config, @Nullable Identifier zones, int maxDimension) throws IOException {
        if (zones == null || !config.respectMaterialZones()) {
            return EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geometry, config.toSpec(), maxDimension);
        }
        try (var stream = resources.open(zones); var image = NativeImage.read(stream)) {
            int w = image.getWidth(), h = image.getHeight();
            byte[] rgba = new byte[Math.multiplyExact(4, Math.multiplyExact(w, h))];
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    rgba[(y * w + x) * 4 + 3] = (byte) SurfaceZonesPixels.alpha(image, x, y);
                }
            }
            return EntityConnectedSurfaceBaker.bakeBedrockMergedNormals(geometry, config.toSpec(), rgba, w, h, maxDimension);
        }
    }
}
