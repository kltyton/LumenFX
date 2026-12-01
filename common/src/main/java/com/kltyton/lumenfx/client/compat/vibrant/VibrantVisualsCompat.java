package com.kltyton.lumenfx.client.compat.vibrant;

import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackCompat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import org.jspecify.annotations.Nullable;

/**
 * Abstract modern lighting & PBR material capability interface for Minecraft Vibrant Visuals (L45).
 *
 * <p>Intentionally avoids binding to unstable or internal Minecraft Vibrant APIs; external adapters
 * or future official hooks can register a {@link Probe} to report active linear/deferred lighting
 * state without altering LumenFX's core renderer.</p>
 */
public final class VibrantVisualsCompat {
    public static final int SURFACE_FLAG_MER = 1;
    public static final int SURFACE_FLAG_MERS_SUBSURFACE = 1 << 1;
    public static final int SURFACE_FLAG_NORMAL = 1 << 2;
    public static final int SURFACE_FLAG_HEIGHTMAP = 1 << 3;
    public static final int SURFACE_FLAG_HDR_EMISSIVE = 1 << 4;

    /** Abstract modern lighting environment descriptor decoupled from any concrete host implementation. */
    public record LightingEnvironment(
            boolean vibrantActive,
            ColourEncoding encoding,
            boolean deferredLighting,
            float emissiveScale
    ) {
        public static final LightingEnvironment VANILLA_SRGB =
                new LightingEnvironment(false, ColourEncoding.SRGB, false, 1.0f);
        public static final LightingEnvironment LINEAR_DEFERRED =
                new LightingEnvironment(true, ColourEncoding.LINEAR, true, 1.0f);
    }

    /** Optional SPI probe that reports host Vibrant/modern lighting state once stable host APIs exist. */
    @FunctionalInterface
    public interface Probe {
        @Nullable LightingEnvironment probe();
    }

    private static volatile boolean hostVibrantModeDetected;
    private static final List<Probe> PROBES = new CopyOnWriteArrayList<>();

    private VibrantVisualsCompat() { }

    public static void registerProbe(Probe probe) {
        PROBES.add(Objects.requireNonNull(probe, "probe"));
    }

    public static void clearProbes() {
        PROBES.clear();
    }

    public static void setHostVibrantModeDetected(boolean detected) {
        hostVibrantModeDetected = detected;
    }

    public static boolean isHostVibrantModeDetected() {
        if (hostVibrantModeDetected) return true;
        for (Probe p : PROBES) {
            try {
                LightingEnvironment env = p.probe();
                if (env != null && env.vibrantActive()) return true;
            } catch (Throwable ignored) { }
        }
        return false;
    }

    /** Queries the active abstract modern lighting environment from registered probes or host state. */
    public static LightingEnvironment queryEnvironment() {
        for (Probe p : PROBES) {
            try {
                LightingEnvironment env = p.probe();
                if (env != null) return env;
            } catch (Throwable ignored) { }
        }
        if (hostVibrantModeDetected) {
            return LightingEnvironment.LINEAR_DEFERRED;
        }
        if (ShaderpackCompat.isShaderPackInUse()) {
            return new LightingEnvironment(false, ColourEncoding.LINEAR, true, 1.0f);
        }
        return LightingEnvironment.VANILLA_SRGB;
    }

    /** Returns the recommended particle colour encoding when operating alongside Vibrant Visuals or a shaderpack. */
    public static ColourEncoding effectiveColourEncoding() {
        return queryEnvironment().encoding();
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
