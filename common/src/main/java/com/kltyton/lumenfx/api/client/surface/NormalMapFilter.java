package com.kltyton.lumenfx.api.client.surface;

import java.util.Locale;

/** How to sample the authored or generated surface normal, independently of albedo and rainfall. */
public enum NormalMapFilter {
    /** Interpolate neighbouring normal vectors for continuous moving highlights. */
    LINEAR,
    /** Preserve the direction of each texel for pixel art. */
    NEAREST;

    public static NormalMapFilter parse(String name) {
        return switch (name.trim().toLowerCase(Locale.ROOT)) {
            case "linear" -> LINEAR;
            case "nearest" -> NEAREST;
            default -> throw new IllegalArgumentException("Expected linear or nearest for material.normal_filter, got " + name);
        };
    }
}
