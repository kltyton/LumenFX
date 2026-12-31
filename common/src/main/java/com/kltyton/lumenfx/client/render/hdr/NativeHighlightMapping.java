package com.kltyton.lumenfx.client.render.hdr;

import com.kltyton.lumenfx.effect.HighlightMapping;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.mojang.logging.LogUtils;
import java.util.Locale;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/**
 * Default-off diagnostic highlight mapping applied strictly at the native linear-HDR to UNORM display
 * encoding boundary for super-white pixels ({@code max(r, g, b) > 1.0}).
 *
 * <p>Preserves exact bit-for-bit identity on every SDR pixel ({@code max(r, g, b) <= 1.0}) and never
 * runs during linear pass-through, floating-point target writes, or external shaderpack/deferred handoff.</p>
 */
public final class NativeHighlightMapping {
    private static final Logger LOGGER = LogUtils.getLogger();

    public static final String MODE_PROPERTY = "lumenfx.hdr.nativeHighlightMap";
    public static final String SOFTNESS_PROPERTY = "lumenfx.hdr.nativeHighlightSoftness";
    public static final String MAX_DESAT_PROPERTY = "lumenfx.hdr.nativeHighlightMaxDesat";

    public static final float DEFAULT_SOFTNESS = 4.0f;
    public static final float MIN_SOFTNESS = 0.05f;
    public static final float MAX_SOFTNESS = 64.0f;
    public static final float DEFAULT_MAX_DESAT = 0.90f;

    public enum Mode {
        OFF(0, "off"),
        SUPERWHITE_HUE(1, "superwhite");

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

    public record Settings(Mode mode, float softness, float maxDesaturation) {
        public static final Settings OFF = new Settings(Mode.OFF, DEFAULT_SOFTNESS, DEFAULT_MAX_DESAT);

        public Settings {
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

        @Override
        public String toString() {
            return enabled()
                    ? String.format(Locale.ROOT, "mode=%s softness=%.4f maxDesat=%.4f",
                            mode.canonicalName(), softness, maxDesaturation)
                    : "mode=off";
        }
    }

    private static volatile Settings active = loadFromSystemProperties();

    public static Settings current() {
        return active;
    }

    static Settings reloadFromSystemProperties() {
        Settings loaded = loadFromSystemProperties();
        active = loaded;
        return loaded;
    }

    static void setForTesting(Settings settings) {
        active = Objects.requireNonNull(settings, "settings");
    }

    public static Settings loadFromSystemProperties() {
        return parse(
                System.getProperty(MODE_PROPERTY),
                System.getProperty(SOFTNESS_PROPERTY),
                System.getProperty(MAX_DESAT_PROPERTY));
    }

    public static Settings parse(@Nullable String modeRaw, @Nullable String softnessRaw, @Nullable String maxDesatRaw) {
        Mode mode = parseMode(modeRaw);
        if (mode == Mode.OFF) {
            return Settings.OFF;
        }
        float softness = parseFloat(softnessRaw, DEFAULT_SOFTNESS, SOFTNESS_PROPERTY);
        float maxDesat = parseFloat(maxDesatRaw, DEFAULT_MAX_DESAT, MAX_DESAT_PROPERTY);
        return new Settings(mode, softness, maxDesat);
    }

    /** Returns true when the current native render pass can apply display-boundary highlight mapping. */
    public static boolean canApplyToNativePass(boolean lumenOwnsNativeTonemap, int encodeMode,
                                               boolean floatingPointDestination) {
        return lumenOwnsNativeTonemap && !floatingPointDestination && (encodeMode == 1 || encodeMode == 2);
    }

    /**
     * Resolves the effective highlight-mapping settings for an encoding pass.
     *
     * <p>Returns {@link Settings#OFF} whenever the diagnostic toggle is off, an external post-processor
     * owns tone reproduction, the pass is linear pass-through ({@code encodeMode == 0}), or the destination
     * texture is floating-point (HDR).</p>
     */
    public static Settings resolveForPass(boolean lumenOwnsNativeTonemap, int encodeMode,
                                          boolean floatingPointDestination, Settings configured) {
        if (configured == null || !configured.enabled()
                || !canApplyToNativePass(lumenOwnsNativeTonemap, encodeMode, floatingPointDestination)) {
            return Settings.OFF;
        }
        return configured;
    }

    public static Settings resolveForPass(boolean lumenOwnsNativeTonemap, int encodeMode,
                                          boolean floatingPointDestination) {
        return resolveForPass(lumenOwnsNativeTonemap, encodeMode, floatingPointDestination, active);
    }

    public static void applyDefines(LumenRenderPipeline.Builder builder, Settings settings) {
        if (settings != null && settings.enabled()) {
            builder.withShaderDefine("LFX_NATIVE_HIGHLIGHT_MAP", settings.mode().shaderCode())
                    .withShaderDefine("LFX_NATIVE_HIGHLIGHT_SOFTNESS", settings.softness())
                    .withShaderDefine("LFX_NATIVE_HIGHLIGHT_MAX_DESAT", settings.maxDesaturation());
        } else {
            builder.withShaderDefine("LFX_NATIVE_HIGHLIGHT_MAP", 0);
        }
    }

    public static void applyDefines(LumenRenderPipeline.Builder builder, HighlightMapping mapping) {
        if (mapping != null && mapping.enabled()) {
            builder.withShaderDefine("LFX_NATIVE_HIGHLIGHT_MAP", mapping.mode().shaderCode())
                    .withShaderDefine("LFX_NATIVE_HIGHLIGHT_SOFTNESS", mapping.softness())
                    .withShaderDefine("LFX_NATIVE_HIGHLIGHT_MAX_DESAT", mapping.maxDesaturation());
        } else {
            builder.withShaderDefine("LFX_NATIVE_HIGHLIGHT_MAP", 0);
        }
    }

    /**
     * CPU reference implementation matching {@code assets/lumenfx/shaders/include/native_highlight_map.glsl}.
     */
    public static float[] mapLinear(float r, float g, float b, Settings settings) {
        if (settings == null || !settings.enabled()) {
            return new float[] { r, g, b };
        }
        float cr = Float.isFinite(r) ? Math.max(r, 0.0f) : 0.0f;
        float cg = Float.isFinite(g) ? Math.max(g, 0.0f) : 0.0f;
        float cb = Float.isFinite(b) ? Math.max(b, 0.0f) : 0.0f;
        float peak = Math.max(cr, Math.max(cg, cb));
        if (peak <= 1.0f) {
            return new float[] { cr, cg, cb };
        }
        float ur = cr / peak;
        float ug = cg / peak;
        float ub = cb / peak;
        float excess = peak - 1.0f;
        float desat = settings.maxDesaturation() * (excess / (excess + settings.softness()));
        return new float[] {
                ur + desat * (1.0f - ur),
                ug + desat * (1.0f - ug),
                ub + desat * (1.0f - ub)
        };
    }

    private static Mode parseMode(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Mode.OFF;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "off", "false", "0", "none", "disabled" -> Mode.OFF;
            case "superwhite", "superwhite_hue", "hue", "on", "true", "1" -> Mode.SUPERWHITE_HUE;
            default -> {
                LOGGER.warn("Ignoring unknown {}='{}'; keeping native highlight mapping disabled (off)",
                        MODE_PROPERTY, raw);
                yield Mode.OFF;
            }
        };
    }

    private static float parseFloat(@Nullable String raw, float fallback, String propertyName) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            float parsed = Float.parseFloat(raw.trim());
            if (Float.isFinite(parsed)) return parsed;
        } catch (NumberFormatException ignored) {
            // Logged below.
        }
        LOGGER.warn("Ignoring invalid {}='{}'; using default {}", propertyName, raw, fallback);
        return fallback;
    }

    private static float clampSoftness(float value) {
        if (!Float.isFinite(value)) return DEFAULT_SOFTNESS;
        return Math.max(MIN_SOFTNESS, Math.min(MAX_SOFTNESS, value));
    }

    private static float clampDesaturation(float value) {
        if (!Float.isFinite(value)) return DEFAULT_MAX_DESAT;
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
