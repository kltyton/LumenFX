package com.kltyton.lumenfx.client.surface.nativepbr;

import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Small material stage inserted before host fog/output. No replacement of the world's light or post-processing. */
public final class NativePbrShader {
    private static final Set<String> HOSTS = Set.of("core/entity", "core/item", "core/terrain", "core/block");
    private static final Pattern POSITION = Pattern.compile("gl_Position\\s*=\\s*(?:ProjMat|u_ProjectionMatrix)\\s*\\*\\s*((ModelViewMat|u_ModelViewMatrix)\\s*\\*\\s*vec4\\((?:pos|Position|position),\\s*1\\.0\\));");
    private static final Pattern OUTPUT = Pattern.compile("fragColor\\s*=\\s*(?:linear_fog|_linearFog|apply_fog|calculateFinalColor)\\((color|diffuseColor)[,)]");
    private static final String MAIN = "void main() {";

    private NativePbrShader() {}

    public static boolean supports(String namespace, String path) {
        return ("minecraft".equals(namespace) && HOSTS.contains(path))
                || ("sodium".equals(namespace) && "blocks/block_layer_opaque".equals(path));
    }

    public static boolean legacy(String name) {
        return switch (name) {
            case "rendertype_solid", "rendertype_cutout", "rendertype_cutout_mipped",
                 "rendertype_translucent", "rendertype_tripwire", "rendertype_item_entity_translucent_cull",
                 "rendertype_entity_solid", "rendertype_entity_cutout", "rendertype_entity_cutout_no_cull",
                 "rendertype_entity_cutout_no_cull_z_offset", "rendertype_entity_translucent",
                 "rendertype_entity_translucent_cull", "rendertype_armor_cutout_no_cull" -> true;
            default -> false;
        };
    }

    private static String location(String source, int location) {
        return (source.contains("GL_ARB_separate_shader_objects") || source.contains("layout(location")) ? "layout(location=" + location + ") " : "";
    }

    public static String vertex(String source) {
        if (source == null || !source.contains(MAIN)) return source;
        Matcher match = POSITION.matcher(source);
        if (!match.find()) return source;
        String light = source.contains("Light0_Direction")
                ? "\n#if defined(PER_FACE_LIGHTING) || !defined(NO_CARDINAL_LIGHTING)\n"
                        + "Light0_Direction\n#else\nvec3(0.0, 1.0, 0.0)\n#endif\n"
                : "vec3(0.0, 1.0, 0.0)";
        String assignment = "\n    lfxPbrPosition = (" + match.group(1) + ").xyz;"
                + "\n    lfxPbrLight.xyz = mat3(" + match.group(2) + ") * " + light + ";"
                + directLight(source);
        return (source.substring(0, match.end()) + assignment + source.substring(match.end()))
                .replace(MAIN, location(source, 12) + "out vec3 lfxPbrPosition;\n"
                        + location(source, 13) + "out vec4 lfxPbrLight;\n" + MAIN);
    }

    // A sky coordinate of 15 means access to the sky, even at midnight. Compare the host's
    // sky-only and unlit lightmap texels to exclude ambient light and the brightness floor.
    // Keep the two fetches at vertex frequency and reuse the fourth component of location 13.
    private static String directLight(String source) {
        boolean sodium = source.contains("u_LightTex") && source.contains("_vert_tex_light_coord");
        if (!sodium && !(source.contains("Sampler2") && source.contains("UV2")))
            return "\n    lfxPbrLight.w = 0.0;\n";
        String sampler = sodium ? "u_LightTex" : "Sampler2";
        String levels = sodium ? "(_vert_tex_light_coord * 256.0 - 8.0)" : "vec2(UV2)";
        return """

                #if !defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)
                    vec2 lfxLevels = clamp(%s / 240.0, 0.0, 1.0);
                    vec2 lfxBrightness = lfxLevels / (4.0 - 3.0 * lfxLevels);
                    float lfxSky = texelFetch(%s, ivec2(0, 15), 0).r;
                    float lfxAmbient = texelFetch(%s, ivec2(0, 0), 0).r;
                    float lfxDay = smoothstep(0.45, 0.90, lfxSky - lfxAmbient);
                    lfxPbrLight.w = max(lfxBrightness.x, lfxBrightness.y * lfxDay);
                #else
                    lfxPbrLight.w = 0.0;
                #endif
                """.formatted(levels, sampler, sampler);
    }

    public static String fragment(String source, boolean legacy) {
        return fragment(source, legacy, !legacy && source != null && source.contains("sampler2D u_BlockTex"));
    }

    public static String sodiumOpenGlFragment(String source) {
        return fragment(source, true, true);
    }

    static String captureFragment(String source, String original) {
        return fragment(source, false, original.contains("sampler2D u_BlockTex"), true, original);
    }

    private static String fragment(String source, boolean legacy, boolean sodium) {
        return fragment(source, legacy, sodium, false, source);
    }

    private static String fragment(String source, boolean legacy, boolean sodium, boolean capture, String varyingLayout) {
        if (source == null || !source.contains(MAIN)) return source;
        String samplerName = sodium ? "u_BlockTex" : "Sampler0";
        String coords = sodium ? "v_TexCoord" : "texCoord0";
        if (!source.contains(coords) || !source.contains("sampler2D " + samplerName)) return source;
        Matcher output = OUTPUT.matcher(source);
        if (!output.find()) return source;
        String guard = legacy ? "LfxPbrActive != 0" : "textureSize(LfxPbrNormal, 0).x > 1 || textureSize(LfxPbrSpecular, 0).x > 1";
        String rgb = output.group(1) + ".rgb";
        String body = "if (" + guard + ") " + rgb + " = lfxPbr(" + rgb + ", " + coords + ");\n    ";
        String sampler = source.contains("sampleNearest(")
                ? "vec4 lfxSample(sampler2D s, vec2 uv) { return sampleNearest(s, uv, 1.0 / vec2(textureSize(s, 0))); }\n"
                : "vec4 lfxSample(sampler2D s, vec2 uv) { return textureLod(s, uv, 0.0); }\n";
        return (source.substring(0, output.start()) + body + source.substring(output.start()))
                .replace(MAIN, location(varyingLayout, 12) + "in vec3 lfxPbrPosition;\n"
                        + location(varyingLayout, 13) + "in vec4 lfxPbrLight;\n"
                        + (legacy ? "uniform int LfxPbrActive;\n" : "") + sampler
                        + (capture ? CAPTURE_GLOBALS : "") + MATERIAL
                        + (capture ? CAPTURE_SAMPLE : "") + FINISH.replace("Sampler0", samplerName) + MAIN);
    }

    // Keep the geometry normal and scene AO when a surface has no bound normal map.
    private static final String CAPTURE_GLOBALS = """
            vec3 lfxPbrViewNormal = vec3(0.0);
            float lfxPbrOcclusion = 1.0;
            """;
    private static final String CAPTURE_SAMPLE = """
                if (hasNormal) {
                    lfxPbrViewNormal = n;
                    lfxPbrOcclusion = ao;
                }
            """;

    // LabPBR: RG tangent normal, B occlusion, perceptual smoothness, F0/metal code, emissive A.
    // The incoming color already contains the host lightmap, tint, overlay and diffuse response.
    private static final String MATERIAL = """
            uniform sampler2D LfxPbrNormal;
            uniform sampler2D LfxPbrSpecular;

            vec3 lfxUnit(vec3 v) { return v * inversesqrt(max(dot(v,v), 1e-16)); }

            vec3 lfxPbr(vec3 lit, vec2 uv) {
                vec3 dx = dFdx(lfxPbrPosition), dy = dFdy(lfxPbrPosition);
                vec2 du = dFdx(uv), dv = dFdy(uv);
                vec4 nm = lfxSample(LfxPbrNormal, uv);
                vec4 sp = lfxSample(LfxPbrSpecular, uv);
                bool hasNormal = any(greaterThan(nm, vec4(0.0)));
                if (!hasNormal && !any(greaterThan(sp, vec4(0.0)))) return lit;
                vec3 v = lfxUnit(-lfxPbrPosition), l = lfxUnit(lfxPbrLight.xyz);
                vec3 face = lfxUnit(cross(dx, dy));
                if (dot(face, v) < 0.0) face = -face;
                float orientation = sign(du.x * dv.y - du.y * dv.x);
                vec3 t = lfxUnit(dx * dv.y - dy * du.y) * orientation;
                vec3 b = lfxUnit(dy * du.x - dx * dv.x) * orientation;
                vec2 xy = hasNormal ? (nm.rg * 255.0 - 128.0) / 127.0 : vec2(0.0);
                vec3 n = lfxUnit(t * xy.x - b * xy.y + face * sqrt(max(0.001, 1.0-dot(xy,xy))));
                vec3 h = lfxUnit(v + l);
                float nl = max(dot(n,l),0.0), nv = max(dot(n,v),0.001);
                float nh = max(dot(n,h),0.0), vh = clamp(dot(v,h),0.0,1.0);
                float ao = hasNormal ? nm.b : 1.0;
            """;
    private static final String FINISH = """
                float direct = clamp(lfxPbrLight.w, 0.0, 1.0);
                float diffuse = (0.55+0.45*nl)/(0.55+0.45*max(dot(face,l),0.0));
                float metal = step(229.5/255.0, sp.g);
                vec3 shaded = lit * ao * mix(1.0, diffuse * (1.0-0.21*metal), direct);
                float emission = sp.a < 0.999 ? sp.a : 0.0;
                bool reflective = sp.r + sp.g > 0.0 && nl > 0.0 && direct > 0.0;
                if (!reflective && emission == 0.0) return shaded;
                vec3 base = lfxSample(Sampler0, uv).rgb;
                if (!reflective) return mix(shaded,max(base,shaded),emission);
                float a = max(0.035, (1.0-sp.r)*(1.0-sp.r));
                float den = max(nh*nh*(a*a-1.0)+1.0, a*a);
                float D = a*a / (3.14159265*den*den);
                float Vis = 0.5 / max(nl*mix(nv,1.0,a)+nv*mix(nl,1.0,a),0.001);
                vec3 f0 = mix(vec3(sp.g),base,metal);
                vec3 F = f0 + (1.0-f0)*pow(1.0-vh,5.0);
                vec3 spec = F * (D*Vis*nl);
                // Bound the lobe before scaling by incident light. A polished material
                // cannot amplify a tiny amount of ambient light into a white highlight.
                vec3 result = shaded + (1.0-clamp(shaded,0.0,1.0)) * (spec/(1.0+spec)) * (direct*ao);
                return mix(result,max(base,result),emission);
            }
            """;
}
