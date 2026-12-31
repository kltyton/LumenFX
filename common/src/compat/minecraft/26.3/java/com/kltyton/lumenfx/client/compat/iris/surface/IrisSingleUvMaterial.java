package com.kltyton.lumenfx.client.compat.iris.surface;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Share one material evaluation across a shader's consecutive, explicit-LOD material reads.
 * A runtime UV cache alone does not prevent the SPIR-V optimizer from inlining the entire
 * evaluator at three call sites. Require direct helpers, immutable UVs and an unchanged LOD.
 */
public final class IrisSingleUvMaterial {
    private static final Pattern HELPER = Pattern.compile(
            "\\bvec4\\s+(\\w+)\\s*\\(\\s*(?:in\\s+)?vec2\\s+(\\w+)\\s*,\\s*(?:in\\s+)?float\\s+(\\w+)\\s*\\)"
            + "\\s*\\{\\s*return\\s+lfxSurf_texLod([NS])\\s*\\(\\s*(\\w+)\\s*,\\s*\\2\\s*,\\s*\\3\\s*\\)\\s*;\\s*}");
    private static final Pattern READS = Pattern.compile(
            "\\bvec4\\s+(\\w+)\\s*=\\s*lfxSurf_texLodA\\s*\\(\\s*(\\w+)\\s*,\\s*(\\w+)\\s*,\\s*(\\w+)\\s*\\)\\s*;"
            + "(\\s*(?:if\\s*\\([^;{}]+\\)\\s*(?:discard\\s*;|\\{\\s*discard\\s*;\\s*})\\s*)?vec3\\s+\\w+\\s*=\\s*\\w+\\s*\\(\\s*)"
            + "(\\w+)\\s*\\(\\s*\\3\\s*,\\s*\\4\\s*\\)"
            + "(\\s*\\.\\s*rgb\\s*\\)\\s*;\\s*vec4\\s+\\w+\\s*=\\s*)"
            + "(\\w+)\\s*\\(\\s*\\3\\s*,\\s*(\\4|0\\.0+[fF]?)\\s*\\)\\s*;");
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void)?\\s*\\)\\s*\\{");

    private IrisSingleUvMaterial() {}

    public static String apply(String source) {
        Matcher main = MAIN.matcher(source);
        if (!main.find()) return source;
        Matcher reads = READS.matcher(source).region(main.end(), source.length());
        if (!reads.find()) return source;
        String before = source.substring(main.end(), reads.start());
        if (before.indexOf('{') >= 0 || before.contains("lfxSurf_tex") || before.contains("lfxSurf_cache")
                || reads.group(5).contains("++") || reads.group(5).contains("--")
                || reads.group(5).contains("lfxSurf_")
                || !Pattern.compile("\\bin\\s+vec2\\s+" + reads.group(3) + "\\s*;").matcher(source).find()) {
            return source;
        }
        String normal = null, specular = null;
        Matcher helper = HELPER.matcher(source).region(0, main.start());
        while (helper.find()) {
            if (helper.group(1).equals(reads.group(6)) && helper.group(4).equals("N")) normal = helper.group(5);
            if (helper.group(1).equals(reads.group(8)) && helper.group(4).equals("S")) specular = helper.group(5);
        }
        if (normal == null || specular == null) return source;
        String fused = MATERIAL.formatted(reads.group(1), reads.group(2), reads.group(3), reads.group(4),
                normal, specular, reads.group(9));
        return source.substring(0, reads.start()) + fused + reads.group(5) + "lfxSurf_sharedNormal"
                + reads.group(7) + "lfxSurf_sharedSpec;" + source.substring(reads.end());
    }

    // Below the albedo coverage cutoff the old code passes the original color through and
    // evaluates normal (neutral spec) and specular (pack spec) separately. Keep both evaluations
    // in that case, at the same static call site. Covered fragments only need one iteration.
    private static final String MATERIAL = """
            vec4 %1$s = textureLod(%2$s, %3$s, %4$s);
            vec4 lfxSurf_sharedNormal = textureLod(%5$s, %3$s, %4$s);
            vec4 lfxSurf_sharedSpec = textureLod(%6$s, %3$s, %7$s);
            if (lfxSurf_Active != 0) {
                bool covered = %1$s.a >= 0.01;
                vec2 localUv = lfxSurf_localUv(%3$s);
                int evaluations = covered ? 1 : 2;
                for (int passIndex = 0; passIndex < evaluations; ++passIndex) {
                    LfxSurfResult material = lfxSurf_evaluate(localUv, covered ? %1$s : vec4(1.0),
                            passIndex == 0 ? LFXS_NEUTRAL_SPEC : lfxSurf_sharedSpec, covered);
                    if (passIndex == 0) lfxSurf_sharedNormal = lfxSurf_normalOutput(material, lfxSurf_sharedNormal);
                    if (passIndex == evaluations - 1 && material.applied) lfxSurf_sharedSpec = material.specOut;
                    if (covered) {
                        lfxSurf_cache = material;
                        lfxSurf_cacheUv = localUv;
                        lfxSurf_cacheValid = true;
                    }
                }
                if (covered) {
                    if (dot(lfxSurf_cache.refractUvOffset, lfxSurf_cache.refractUvOffset) > 1e-11) {
                        vec4 refr = textureLod(%2$s, lfxSurf_refractedUv(%2$s, %3$s), %4$s);
                        %1$s.rgb = lfxSurf_refractedColor(%1$s, refr);
                    }
                    %1$s = lfxSurf_applyAlbedo(%1$s);
                }
            }
            """;
}
