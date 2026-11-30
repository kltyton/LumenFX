package com.kltyton.lumenfx.client.compat.vibrant;

import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackCompat;

/**
 * Runtime capability probe and shaderpack/OIT coordination contract for Minecraft Vibrant Visuals
 * PBR lighting and deferred/linear color workflows.
 */
public final class VibrantVisualsCompat {
    public static final int SURFACE_FLAG_MER = 1;
    public static final int SURFACE_FLAG_MERS_SUBSURFACE = 1 << 1;
    public static final int SURFACE_FLAG_NORMAL = 1 << 2;
    public static final int SURFACE_FLAG_HEIGHTMAP = 1 << 3;
    public static final int SURFACE_FLAG_HDR_EMISSIVE = 1 << 4;

    private static volatile boolean hostVibrantModeDetected;

    private VibrantVisualsCompat() { }

    public static void setHostVibrantModeDetected(boolean detected) {
        hostVibrantModeDetected = detected;
    }

    public static boolean isHostVibrantModeDetected() {
        return hostVibrantModeDetected;
    }

    /** Returns the recommended particle colour encoding when operating alongside Vibrant Visuals or a shaderpack. */
    public static ColourEncoding effectiveColourEncoding() {
        if (hostVibrantModeDetected || ShaderpackCompat.isShaderPackInUse()) {
            return ColourEncoding.LINEAR;
        }
        return ColourEncoding.SRGB;
    }

    /** Computes a bitmask of PBR surface features declared by a {@link VibrantTextureSet}. */
    public static int surfaceFeatureFlags(VibrantTextureSet set) {
        if (set == null) return 0;
        int flags = 0;
        if (set.effectiveMerChannel() != null) flags |= SURFACE_FLAG_MER;
        if (set.hasSubsurface()) flags |= SURFACE_FLAG_MERS_SUBSURFACE;
        if (set.normalTexture() != null && !set.normalTexture().isBlank()) flags |= SURFACE_FLAG_NORMAL;
        if (set.heightmapTexture() != null && !set.heightmapTexture().isBlank()) flags |= SURFACE_FLAG_HEIGHTMAP;
        if (set.hasEmissive()) flags |= SURFACE_FLAG_HDR_EMISSIVE;
        return flags;
    }
}
