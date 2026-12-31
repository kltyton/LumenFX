package com.kltyton.lumenfx.client.render.shader;

import com.kltyton.lumenfx.LumenFx;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Wraps legacy LumenFX fragment shader snippets (both external {@code .fsh} files without
 * {@code #version}/interface declarations and inline material {@code custom_glsl} bodies)
 * into full {@code #version 330} fragment shaders compatible with DirectGL 3.2–4.6, MC 26.2
 * Blaze3D (OpenGL/Vulkan), and MC 26.3 RenderPearl (OpenGL/Vulkan).
 *
 * <p>Full GLSL shaders that already declare {@code #version}, {@code #moj_import}, or explicit
 * {@code out vec4} / {@code layout(} outputs need no wrapper. Imported Niagara shaders can
 * still require integer decoding of an interpolated channel mask.</p>
 */
public final class LumenLegacyFragmentShaders {
    private static final String CUSTOM_PREFIX = "legacy_custom/";
    private static final Pattern VERSION_DECL = Pattern.compile("(?m)^\\s*#\\s*version\\b");
    private static final Pattern FULL_SHADER_DECL = Pattern.compile(
            "(?m)^\\s*(?:#\\s*moj_import\\b|layout\\s*\\(|out\\s+vec[234]\\b|in\\s+vec[234]\\s+effect)");
    private static final Pattern MAIN_DECL = Pattern.compile("\\bvoid\\s+main\\s*\\(");
    private static final Pattern FLOAT_MASK_INPUT = Pattern.compile(
            "(?m)^\\h*(?:layout\\h*\\([^\\r\\n)]*\\)\\h*)?in\\h+float\\h+effectDynamicValid\\h*;");
    private static final Pattern MASK_CAST = Pattern.compile("\\bint\\(effectDynamicValid\\)(?=\\s*&(?!&))");
    private static final Pattern LEGACY_SYMBOLS = Pattern.compile(
            "\\b(vUv|vColor|uTime|vWorldPos|uTex|fragColor|lfx_soft_particle_alpha)\\b");

    private static final Map<Identifier, String> CUSTOM_SHADERS = new ConcurrentHashMap<>();

    /** Registers an inline {@code custom_glsl} fragment body or snippet and returns its virtual shader ID. */
    public static Identifier registerCustomGlsl(String body) {
        String trimmed = body == null ? "" : body.trim();
        Identifier id = LumenFx.id(CUSTOM_PREFIX + shortHash(trimmed));
        CUSTOM_SHADERS.computeIfAbsent(id, key -> wrapInlineBody(trimmed));
        return id;
    }

    public static boolean isCustomShader(@Nullable Identifier id) {
        return id != null && LumenFx.MOD_ID.equals(id.getNamespace()) && id.getPath().startsWith(CUSTOM_PREFIX);
    }

    public static @Nullable String getCustomShader(@Nullable Identifier id) {
        return id == null ? null : CUSTOM_SHADERS.get(id);
    }

    /**
     * Wraps a loaded fragment shader source if it is a legacy LumenFX snippet lacking a
     * {@code #version} header and explicit interface declarations. Complete shaders only need
     * the legacy Niagara mask correction when they decode a floating-point fragment input.
     */
    public static String wrapIfLegacySnippet(@Nullable Identifier id, String source) {
        if (source == null || source.isEmpty()) return source;
        if (VERSION_DECL.matcher(source).find() || FULL_SHADER_DECL.matcher(source).find()) {
            // Perspective interpolation can turn a constant 16-bit mask of 15 into 14.999999.
            // Truncating that value clears a valid material channel.
            if (source.contains("int(effectDynamicValid)") && FLOAT_MASK_INPUT.matcher(source).find()) {
                return MASK_CAST.matcher(source).replaceAll("int(round(effectDynamicValid))");
            }
            return source;
        }
        if (!LEGACY_SYMBOLS.matcher(source).find()) {
            return source;
        }
        if (MAIN_DECL.matcher(source).find()) {
            return buildHeader() + source + "\n";
        }
        return wrapInlineBody(source);
    }

    private static String wrapInlineBody(String body) {
        if (VERSION_DECL.matcher(body).find() || FULL_SHADER_DECL.matcher(body).find()) {
            return body;
        }
        if (MAIN_DECL.matcher(body).find()) {
            return buildHeader() + body + "\n";
        }
        return buildHeader()
                + "void main() {\n"
                + "    fragColor = effectColor;\n"
                + "    " + body + "\n"
                + "    if (MaterialParameters.y > 0.0001) {\n"
                + "        fragColor.rgb *= MaterialParameters.y;\n"
                + "    }\n"
                + "    fragColor = lfx_apply_material_fog(fragColor);\n"
                + "}\n";
    }

    private static String buildHeader() {
        return """
                #version 330
                #if LFX_HAS_SAMPLER0
                uniform sampler2D Sampler0;
                #endif
                layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
                #if LFX_DEPTH_PROJECTION
                layout(std140) uniform EffectView {
                    vec4 CameraRight;
                    vec4 CameraUp;
                    vec4 Geometry;
                #if LFX_MACRO_UV
                    vec4 MacroUV;
                #endif
                    vec4 DepthTransform;
                };
                float lfx_linear_depth(float depth) {
                    return depth * DepthTransform.x + DepthTransform.y + 1.0 / (depth * DepthTransform.z - DepthTransform.w);
                }
                #endif
                #if LFX_SCENE_DEPTH
                uniform sampler2D SceneDepthSampler;
                #endif
                in vec2 effectUV;
                in vec2 effectUV1;
                in vec4 effectColor;
                in vec4 effectParticle;
                in vec4 effectCustom;
                in vec3 effectPosition;
                #if LFX_APPLY_FOG && !LFX_PIXEL_FOG
                in vec4 effectFog;
                #endif
                out vec4 fragColor;
                #define vUv effectUV
                #define vColor effectColor
                #define uTime EffectClock.x
                #define vWorldPos effectPosition
                #if LFX_HAS_SAMPLER0
                #define uTex Sampler0
                #endif
                vec4 lfx_apply_material_fog(vec4 color) {
                #if LFX_APPLY_FOG && !LFX_PIXEL_FOG
                #if LFX_FOG_BLEND == 1
                    color.rgb *= effectFog.a;
                #elif LFX_FOG_BLEND == 2
                    color.rgb = color.rgb * effectFog.a + effectFog.rgb * color.a;
                #else
                    color.rgb = color.rgb * effectFog.a + effectFog.rgb;
                #endif
                #endif
                    return color;
                }
                float lfx_soft_particle_alpha() {
                #if LFX_SCENE_DEPTH && LFX_DEPTH_PROJECTION
                    float fadeDistance = MaterialParameters.x > 0.0001 ? MaterialParameters.x : 0.5;
                    float sceneZ = lfx_linear_depth(texelFetch(SceneDepthSampler, ivec2(gl_FragCoord.xy), 0).r) * 0.01;
                    float partZ = lfx_linear_depth(gl_FragCoord.z) * 0.01;
                    return clamp((sceneZ - partZ) / fadeDistance, 0.0, 1.0);
                #else
                    return 1.0;
                #endif
                }
                """;
    }

    private static String shortHash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(Character.forDigit((digest[i] >>> 4) & 0xf, 16));
                hex.append(Character.forDigit(digest[i] & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            return Integer.toHexString(text.hashCode());
        }
    }
}
