package com.kltyton.lumenfx.api.client.surface;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Visual style for procedural raindrop and streak synthesis in the dynamic PBR surface compositor.
 */
public enum DropletStyle {
    /**
     * High-resolution smooth spherical beads and sinuous sliding trails decoupled from low-res
     * pixel-art albedo resolution.
     */
    HIGH_RES_SMOOTH,

    /**
     * Quantized droplet grid and stepped normal relief aligned to a pixel-art grid.
     */
    PIXEL_ALIGNED;

    public static DropletStyle parse(@Nullable String raw, DropletStyle fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT).replace('-', '_')) {
            case "high_res_smooth", "high_res", "smooth", "hd" -> HIGH_RES_SMOOTH;
            case "pixel_aligned", "pixel", "pixelated", "retro" -> PIXEL_ALIGNED;
            default -> fallback;
        };
    }
}
