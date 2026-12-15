package com.kltyton.lumenfx.client.compat.iris.surface;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Replace only a shader pack's geometric support normal. Keep its detailed normal for surface lighting. */
final class IrisSurfaceNormalFrame {
    private static final String FACE = "tbnMat\\s*\\[\\s*2\\s*\\]";
    private static final Pattern NORMAL_PAIR = Pattern.compile(
            "\\bvec4\\s*\\(\\s*EncodeNormal\\s*\\(\\s*worldNormal\\s*\\)\\s*,\\s*EncodeNormal\\s*\\(\\s*" + FACE);
    private static final Pattern SUPPORT_READ = Pattern.compile(
            "(?:\\bEncodeNormal\\s*\\(\\s*(" + FACE + ")"
            + "|\\bdot\\s*\\(\\s*(" + FACE + ")\\s*,\\s*shadowVector\\b"
            + "|\\+\\s*(" + FACE + ")\\s*\\*\\s*inversesqrt\\s*\\()");
    private static final Pattern PHOTON_SHADERPACK_SUPPORT = Pattern.compile(
            "\\bgbuffer_data_0\\s*\\.\\s*z\\s*=\\s*pack_unorm_2x8\\s*\\(\\s*encode_unit_vector\\s*\\(\\s*"
            + "(flat_normal|tbn\\s*\\[\\s*2\\s*\\])\\s*\\)");
    private static final Pattern COMPLEMENTARY_GEOMETRY = Pattern.compile("\\bvec3\\s+geoNormal\\s*=\\s*normalM\\s*;");
    private static final Pattern COMPLEMENTARY_BASIS = Pattern.compile("\\bmat3\\s+tbnMatrix\\s*=");
    private static final Pattern CONDITIONAL_BASIS = Pattern.compile(
            "#\\s*(?:if|ifdef)\\b[^\\n]*(?:CUSTOM_PBR|GENERATED_NORMALS)[^\\n]*\\R\\s*mat3\\s+tbnMatrix\\b");

    static boolean recognizes(String stripped) {
        return (stripped.contains("v_texCoord") && NORMAL_PAIR.matcher(stripped).find())
                || (stripped.contains("tbn") && PHOTON_SHADERPACK_SUPPORT.matcher(stripped).find())
                || (stripped.contains("gl_FrontFacing") && stripped.contains("worldGeoNormal") && stripped.contains("texCoord")
                        && COMPLEMENTARY_BASIS.matcher(stripped).find() && COMPLEMENTARY_GEOMETRY.matcher(stripped).find());
    }

    static String apply(String source, String stripped) {
        Matcher shaderpackSupport = PHOTON_SHADERPACK_SUPPORT.matcher(stripped);
        if (shaderpackSupport.find()) {
            return source.substring(0, shaderpackSupport.start(1)) + "lfxSurf_supportNormal(tbn, uv)" + source.substring(shaderpackSupport.end(1));
        }

        Matcher complementary = COMPLEMENTARY_GEOMETRY.matcher(stripped);
        if (complementary.find() && COMPLEMENTARY_BASIS.matcher(stripped).find()) {
            String support = "\nif (lfxSurf_Active != 0 && (int(lfxSurf_ModeParams.w + 0.5) & 16) != 0) {\n"
                    + "    vec3 lfxSurf_support = lfxSurf_supportNormal(transpose(tbnMatrix), texCoord);\n"
                    + "    geoNormal = gl_FrontFacing ? lfxSurf_support : -lfxSurf_support;\n}\n";
            if (CONDITIONAL_BASIS.matcher(stripped).find()) {
                support = "\n#if defined(CUSTOM_PBR) || defined(GENERATED_NORMALS)\n" + support + "#endif\n";
            }
            return source.substring(0, complementary.end()) + support + source.substring(complementary.end());
        }

        Matcher reads = SUPPORT_READ.matcher(stripped);
        StringBuilder result = new StringBuilder(source.length() + 80);
        int last = 0;
        while (reads.find()) {
            int group = reads.start(1) >= 0 ? 1 : reads.start(2) >= 0 ? 2 : 3;
            result.append(source, last, reads.start(group)).append("lfxSurf_supportNormal(tbnMat, v_texCoord)");
            last = reads.end(group);
        }
        return result.append(source, last, source.length()).toString();
    }
}
