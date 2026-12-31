package com.kltyton.lumenfx.effect;

import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Opt-in highlight color-preservation settings for native UNORM display composition.
 *
 * <p>Default is {@link #OFF}. Superwhite preserves every SDR pixel. Soft shoulder starts below
 * display white so that even achromatic flashes keep detail. Both are local to the selected
 * effect or material and leave untouched scene pixels bit-for-bit unchanged.</p>
 */
public record HighlightMapping(Mode mode, float softness, float maxDesaturation) {
    public static final float DEFAULT_SOFTNESS = 4.0f;
    public static final float MIN_SOFTNESS = 0.05f;
    public static final float MAX_SOFTNESS = 64.0f;
    public static final float DEFAULT_MAX_DESAT = 0.90f;

    public enum Mode {
        OFF(0, "off"),
        SUPERWHITE_HUE(1, "superwhite"),
        SOFT_SHOULDER(2, "soft_shoulder");

        private final int shaderCode;
        private final String canonicalName;

        Mode(int shaderCode, String canonicalName) {
            this.shaderCode = shaderCode;
            this.canonicalName = canonicalName;
        }

        public int shaderCode() {
            return shaderCode;
        }

        public String canonicalName() {
            return canonicalName;
        }
    }

    public static final HighlightMapping OFF = new HighlightMapping(Mode.OFF, DEFAULT_SOFTNESS, DEFAULT_MAX_DESAT);
    public static final HighlightMapping SUPERWHITE = new HighlightMapping(Mode.SUPERWHITE_HUE, DEFAULT_SOFTNESS, DEFAULT_MAX_DESAT);

    public HighlightMapping {
        Objects.requireNonNull(mode, "mode");
        softness = clampSoftness(softness);
        maxDesaturation = clampDesaturation(maxDesaturation);
        if (mode == Mode.OFF) {
            softness = DEFAULT_SOFTNESS;
            maxDesaturation = DEFAULT_MAX_DESAT;
        }
    }

    public boolean enabled() {
        return mode != Mode.OFF;
    }

    public String pipelineSuffix() {
        if (!enabled()) return "";
        return "/hl" + mode.shaderCode() + "_"
                + Integer.toHexString(Float.floatToIntBits(softness)) + "_"
                + Integer.toHexString(Float.floatToIntBits(maxDesaturation));
    }

    public static @Nullable Mode parseModeOrNull(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return Mode.OFF;
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "off", "none", "false", "0", "disabled" -> Mode.OFF;
            case "superwhite", "superwhite_hue", "hue", "on", "true", "1" -> Mode.SUPERWHITE_HUE;
            case "soft_shoulder" -> Mode.SOFT_SHOULDER;
            default -> null;
        };
    }

    public static float clampSoftness(float value) {
        if (!Float.isFinite(value)) return DEFAULT_SOFTNESS;
        return Math.max(MIN_SOFTNESS, Math.min(MAX_SOFTNESS, value));
    }

    public static float clampDesaturation(float value) {
        if (!Float.isFinite(value)) return DEFAULT_MAX_DESAT;
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    /**
     * CPU reference implementation matching {@code assets/lumenfx/shaders/include/native_highlight_map.glsl}.
     */
    public float[] mapLinear(float r, float g, float b) {
        if (!enabled()) {
            return new float[] { r, g, b };
        }
        float cr = Float.isFinite(r) ? Math.max(r, 0.0f) : 0.0f;
        float cg = Float.isFinite(g) ? Math.max(g, 0.0f) : 0.0f;
        float cb = Float.isFinite(b) ? Math.max(b, 0.0f) : 0.0f;
        float peak = Math.max(cr, Math.max(cg, cb));
        if (mode == Mode.SOFT_SHOULDER) {
            float width = softness / (1.0f + softness);
            float knee = 1.0f - width;
            if (peak <= knee) return new float[] { cr, cg, cb };
            float scale = shoulder(peak, knee, width) / peak;
            return new float[] {
                    shoulderChannel(cr, knee, width, scale),
                    shoulderChannel(cg, knee, width, scale),
                    shoulderChannel(cb, knee, width, scale)
            };
        }
        if (peak <= 1.0f) {
            return new float[] { cr, cg, cb };
        }
        float ur = cr / peak;
        float ug = cg / peak;
        float ub = cb / peak;
        float excess = peak - 1.0f;
        float desat = maxDesaturation * (excess / (excess + softness));
        return new float[] {
                ur + desat * (1.0f - ur),
                ug + desat * (1.0f - ug),
                ub + desat * (1.0f - ub)
        };
    }

    // Unit slope at the knee. The tail approaches display white without a hard clipping point.
    private static float shoulder(float value, float knee, float width) {
        return value <= knee ? value
                : 1.0f - width / (float) Math.sqrt(1.0f + 2.0f * (value - knee) / width);
    }

    private float shoulderChannel(float value, float knee, float width, float scale) {
        float hue = value * scale;
        return hue + maxDesaturation * (shoulder(value, knee, width) - hue);
    }

    /**
     * CPU reference implementation matching {@code assets/lumenfx/shaders/post/local_highlight_composite.fsh}.
     */
    public float[] compositeLocalLinear(float sceneR, float sceneG, float sceneB,
                                        float layerR, float layerG, float layerB, float layerTransmittance,
                                        float modR, float modG, float modB) {
        float modDelta = Math.max(Math.max(Math.abs(1.0f - modR), Math.abs(1.0f - modG)), Math.abs(1.0f - modB));
        float lr = Float.isFinite(layerR) ? Math.max(layerR, 0.0f) : 0.0f;
        float lg = Float.isFinite(layerG) ? Math.max(layerG, 0.0f) : 0.0f;
        float lb = Float.isFinite(layerB) ? Math.max(layerB, 0.0f) : 0.0f;
        float layerEnergy = Math.max(Math.max(lr, Math.max(lg, lb)), Math.max(1.0f - layerTransmittance, modDelta));
        if (layerEnergy <= 1.0e-6f) {
            return new float[] { sceneR, sceneG, sceneB };
        }
        float br = Float.isFinite(sceneR) ? Math.max(sceneR, 0.0f) : 0.0f;
        float bg = Float.isFinite(sceneG) ? Math.max(sceneG, 0.0f) : 0.0f;
        float bb = Float.isFinite(sceneB) ? Math.max(sceneB, 0.0f) : 0.0f;
        float compR = lr + br * modR * layerTransmittance;
        float compG = lg + bg * modG * layerTransmittance;
        float compB = lb + bb * modB * layerTransmittance;
        if (!enabled()) {
            return new float[] { compR, compG, compB };
        }
        if (mode == Mode.SOFT_SHOULDER) {
            float[] mapped = mapLinear(compR, compG, compB);
            // Protect the surviving background from dimming at a faint additive edge.
            mapped[0] = Math.max(mapped[0], Math.min(br, br * modR * layerTransmittance));
            mapped[1] = Math.max(mapped[1], Math.min(bg, bg * modG * layerTransmittance));
            mapped[2] = Math.max(mapped[2], Math.min(bb, bb * modB * layerTransmittance));
            return mapped;
        }
        float composedPeak = Math.max(compR, Math.max(compG, compB));
        if (composedPeak <= 1.0f) {
            return new float[] { compR, compG, compB };
        }
        float[] mapped = mapLinear(compR, compG, compB);
        float scenePeak = Math.max(br, Math.max(bg, bb));
        float sceneExcess = Math.max(scenePeak - 1.0f, 0.0f);
        float weight = layerEnergy / Math.max(layerEnergy + sceneExcess, 1.0e-6f);
        return new float[] {
                compR + weight * (mapped[0] - compR),
                compG + weight * (mapped[1] - compG),
                compB + weight * (mapped[2] - compB)
        };
    }

    @Override
    public String toString() {
        return enabled()
                ? String.format(Locale.ROOT, "mode=%s softness=%.4f maxDesat=%.4f",
                        mode.canonicalName(), softness, maxDesaturation)
                : "mode=off";
    }
}
