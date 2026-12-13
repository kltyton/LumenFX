package com.kltyton.lumenfx.api.client.surface;

import java.util.Locale;

/**
 * LabPBR fallback material categories used only when no native or authored specular map exists.
 * Values use perceptual smoothness and exact LabPBR 1.3 F0/metal IDs.
 */
public enum SurfaceMaterialPreset {
    NATIVE_LABPBR(0, 0.0f, 10, 0),
    FORGED_METAL(1, 0.52f, 230, 0),
    PAINTED_METAL(2, 0.58f, 10, 0),
    SLIME(3, 0.76f, 10, 0),
    RUBBER(4, 0.22f, 10, 4),
    STONE(5, 0.18f, 10, 10),
    WOOD(6, 0.28f, 10, 12),
    CLOTH(7, 0.12f, 10, 38),
    LEATHER(8, 0.32f, 10, 6),
    SKIN(9, 0.30f, 10, 3),
    GLASS(10, 0.94f, 10, 0),
    IRON(11, 0.52f, 230, 0),
    COPPER(12, 0.60f, 234, 0),
    GOLD(13, 0.68f, 231, 0),
    ALUMINUM(14, 0.66f, 232, 0),
    CHROME(15, 0.82f, 233, 0),
    FUR(16, 0.10f, 10, 48),
    SCALES(17, 0.60f, 10, 2),
    BONE(18, 0.24f, 10, 6),
    OXIDIZED_COPPER(19, 0.16f, 10, 24),
    FOLIAGE(20, 0.10f, 10, 48),
    VELVET(21, 0.08f, 10, 42),
    WAXED_CANVAS(22, 0.34f, 10, 20),
    GLAZED_CERAMIC(23, 0.86f, 10, 2);

    private final int shaderId;
    private final float perceptualSmoothness;
    private final int labPbrF0;
    private final int porosity;

    SurfaceMaterialPreset(int shaderId, float perceptualSmoothness, int labPbrF0, int porosity) {
        this.shaderId = shaderId;
        this.perceptualSmoothness = perceptualSmoothness;
        this.labPbrF0 = labPbrF0;
        this.porosity = porosity;
    }

    public int shaderId() { return shaderId; }
    public float perceptualSmoothness() { return perceptualSmoothness; }
    public int labPbrF0() { return labPbrF0; }
    public int porosity() { return porosity; }
    public float labPbrF0Normalized() { return labPbrF0 / 255.0f; }
    public float porosityNormalized() { return porosity / 255.0f; }

    /** Material used for recognizable color regions when native/authored specular data is absent. */
    public SurfaceMaterialPreset albedoAccent() {
        return switch (this) {
            case IRON -> FOLIAGE;
            case COPPER -> OXIDIZED_COPPER;
            default -> this;
        };
    }

    public static SurfaceMaterialPreset parse(String raw) {
        if (raw == null || raw.isBlank()) return NATIVE_LABPBR;
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
        return switch (normalized) {
            case "METAL", "IRON_METAL", "FORGED_IRON" -> FORGED_METAL;
            case "COPPER_OXIDE", "PATINA", "VERDIGRIS" -> OXIDIZED_COPPER;
            case "NATIVE", "LABPBR", "AUTO" -> NATIVE_LABPBR;
            default -> {
                try {
                    yield valueOf(normalized);
                } catch (IllegalArgumentException ignored) {
                    yield NATIVE_LABPBR;
                }
            }
        };
    }
}
