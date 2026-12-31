package com.kltyton.lumenfx.client.graphics.shader;

import com.kltyton.lumenfx.client.graphics.LumenShaderSource;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceException;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;

/** Specializes the 26.3 opaque color branch before the affine material response is extracted. */
public final class RenderPearlSurfaceSource {
    private static final Pattern BRANCH = Pattern.compile(
            "(?ms)^\\h*#(ifdef|ifndef)\\h+(OIT_ALPHA_ONLY|OIT_ADDITIVE|OIT_ACCUMULATE|GLINT)\\h*\\R"
                    + "((?:(?!^\\h*#(?:if|else|elif|endif)).)*)"
                    + "(?:^\\h*#else\\h*\\R((?:(?!^\\h*#(?:if|else|elif|endif)).)*))?^\\h*#endif\\h*$");
    private static final Pattern COLOR_CALL = Pattern.compile("fragColor\\s*=\\s*calculateFinalColor\\s*\\(\\s*color\\s*\\)\\s*;");
    private static final Pattern LIGHTING_INCLUDE = Pattern.compile(
            "(?m)^\\h*#include\\h+<((?:minecraft|sodium):(?:light|fog)\\.glsl)>\\h*$");

    private RenderPearlSurfaceSource() {}

    public static String fragment(String source, LumenShaderDefines defines, boolean capture, boolean response) {
        if (!source.contains("OIT_ALPHA_ONLY")) return source;
        // Leave the native defines, includes and actual OIT operations in place for other passes.
        String specialized = BRANCH.matcher(source).replaceAll(branch -> {
            String name = branch.group(2);
            if (!capture && !name.equals("OIT_ALPHA_ONLY")) return Matcher.quoteReplacement(branch.group());
            boolean enabled = defines.flags().contains(name) || defines.values().containsKey(name);
            boolean takeFirst = enabled == branch.group(1).equals("ifdef");
            String selected = branch.group(takeFirst ? 3 : 4);
            return selected == null ? "" : Matcher.quoteReplacement(selected);
        });
        if (!capture || !COLOR_CALL.matcher(specialized).find()) return specialized;

        // Inline the host's own color equation. Keep its overlay, lightmap, glint and fog order.
        var helpers = GlslSourceScanner.functions(specialized, "calculateFinalColor");
        if (helpers.size() != 1) throw new GlslSourceException("Expected one RenderPearl final color function");
        var helper = helpers.getFirst();
        int opening = specialized.indexOf('{', helper.start());
        int closing = specialized.lastIndexOf('}', helper.end() - 1);
        String body = specialized.substring(opening + 1, closing);
        var fog = Pattern.compile("\\bvec4\\s+fogColor\\s*=\\s*((?:u_)?FogColor)\\s*;").matcher(body);
        if (!fog.find()) throw new GlslSourceException("RenderPearl opaque fog color changed");
        String fogColor = fog.group(1);
        body = fog.replaceFirst("").replaceAll("\\bfogColor\\b", fogColor);
        if (fogColor.equals("u_FogColor")) {
            body = body.replaceFirst("\\bfloat\\s+factor\\s*=\\s*v_fadeFactor\\s*;", "")
                    .replaceAll("\\bfactor\\b", "v_fadeFactor");
        }
        body = body.replaceFirst("\\breturn\\s+(?=apply_fog\\s*\\(|_linearFog\\s*\\()", "fragColor = ");
        specialized = COLOR_CALL.matcher(specialized).replaceFirst(Matcher.quoteReplacement(body));
        if (specialized.contains("in float chunkVisibility;")) {
            // 26.3 interpolates the range-adjusted visibility; the old uniform is no longer the fade.
            specialized = specialized.replace(", chunkVisibility);", ", ChunkVisibility);")
                    .replace("void main() {", "#define ChunkVisibility chunkVisibility\nvoid main() {");
        }
        return response ? expandLighting(specialized) : specialized;
    }

    public static String expandLighting(String source) {
        var includes = LIGHTING_INCLUDE.matcher(source);
        if (!includes.find()) return source;
        LumenShaderSource active = (id, type) -> null;
        return includes.reset().replaceAll(include -> {
            Identifier id = Identifier.parse(include.group(1));
            String resolved = RenderPearlShaderStages.expandImports("#moj_import <" + id + ">", id, active);
            return Matcher.quoteReplacement(resolved);
        });
    }
}
