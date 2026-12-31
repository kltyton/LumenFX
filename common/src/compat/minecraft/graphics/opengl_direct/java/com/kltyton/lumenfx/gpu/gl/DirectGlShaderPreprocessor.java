package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import java.util.ArrayDeque;

/**
 * Pure Java 17 GLSL preprocessor handling Mojang {@code #moj_import <ns:path>} / {@code #moj_import "rel"}
 * directives and {@link LumenShaderDefines} macro injection right after {@code #version}.
 */
public final class DirectGlShaderPreprocessor {
    private static final Pattern MOJ_IMPORT = Pattern.compile("^\\s*#moj_import\\s+(?:<([^>]+)>|\"([^\"]+)\")\\s*$");
    private static final Pattern VERSION_LINE = Pattern.compile("^\\s*#version\\b.*$");

    static String resolveImports(String source, Identifier resource,
                                 Function<Identifier, @Nullable String> includeResolver) {
        return source.contains("#moj_import")
                ? expandImports(source, resource, new HashSet<>(), includeResolver) : source;
    }

    public static String preprocess(String rawSource, Identifier shaderId, LumenShaderDefines defines,
                                    Function<Identifier, @Nullable String> includeResolver) {
        String expanded = resolveImports(rawSource, shaderId, includeResolver);
        String directives = defines.asSourceDirectives();
        if (directives.isEmpty()) {
            return expanded;
        }
        String[] lines = expanded.split("\\r?\\n", -1);
        StringBuilder out = new StringBuilder(expanded.length() + directives.length() + 32);
        boolean injected = false;
        for (int i = 0; i < lines.length; i++) {
            out.append(lines[i]).append('\n');
            if (!injected && VERSION_LINE.matcher(lines[i]).matches()) {
                out.append(directives);
                injected = true;
            }
        }
        if (!injected) {
            return "#version 330 core\n" + directives + out;
        }
        return out.toString();
    }

    private static String expandImports(String source, Identifier currentId, Set<Identifier> included,
                                        Function<Identifier, @Nullable String> includeResolver) {
        String[] lines = source.split("\\r?\\n", -1);
        StringBuilder out = new StringBuilder(source.length());
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            Matcher m = MOJ_IMPORT.matcher(line);
            if (!m.matches()) {
                out.append(line).append('\n');
                continue;
            }
            String angle = m.group(1);
            String quoted = m.group(2);
            Identifier targetId;
            if (angle != null) {
                Identifier parsed = Identifier.parse(angle);
                String path = parsed.getPath().startsWith("shaders/include/")
                        ? parsed.getPath()
                        : "shaders/include/" + parsed.getPath();
                targetId = Identifier.fromNamespaceAndPath(parsed.getNamespace(), path);
            } else {
                String basePath = currentId.getPath();
                int slash = basePath.lastIndexOf('/');
                String dir = slash >= 0 ? basePath.substring(0, slash + 1) : "shaders/include/";
                targetId = Identifier.fromNamespaceAndPath(currentId.getNamespace(), normalizePath(dir + quoted));
            }
            if (!included.add(targetId)) {
                continue;
            }
            String incSource = builtinMinecraftInclude(targetId);
            if (incSource == null) {
                incSource = includeResolver.apply(targetId);
            }
            if (incSource == null && angle != null) {
                incSource = includeResolver.apply(Identifier.parse(angle));
            }
            if (incSource == null) {
                throw new IllegalStateException("Missing GLSL #moj_import include " + targetId + " referenced from " + currentId);
            }
            out.append("// begin import ").append(targetId).append('\n');
            out.append(expandImports(incSource, targetId, included, includeResolver));
            out.append("// end import ").append(targetId).append('\n');
        }
        return out.toString();
    }

    private static @Nullable String builtinMinecraftInclude(Identifier id) {
        if (!"minecraft".equals(id.getNamespace())) {
            return null;
        }
        return switch (id.getPath()) {
            case "shaders/include/projection.glsl" -> """
                    layout(std140) uniform Projection {
                        mat4 ProjMat;
                    };
                    """;
            case "shaders/include/dynamictransforms.glsl" -> """
                    layout(std140) uniform DynamicTransforms {
                        mat4 ModelViewMat;
                        vec4 ColorModulator;
                        vec3 ModelOffset;
                        mat4 TextureMat;
                    };
                    """;
            case "shaders/include/globals.glsl" -> """
                    layout(std140) uniform Globals {
                        ivec3 CameraBlockPos;
                        vec3 CameraOffset;
                        vec2 ScreenSize;
                        float GlintAlpha;
                        float GameTime;
                        int MenuBlurRadius;
                        int UseRgss;
                    };
                    """;
            case "shaders/include/fog.glsl" -> """
                    layout(std140) uniform Fog {
                        vec4 FogColor;
                        float FogEnvironmentalStart;
                        float FogEnvironmentalEnd;
                        float FogRenderDistanceStart;
                        float FogRenderDistanceEnd;
                        float FogSkyEnd;
                        float FogCloudsEnd;
                    };
                    float linear_fog_value(float vertexDistance, float fogStart, float fogEnd) {
                        if (vertexDistance <= fogStart) {
                            return 0.0;
                        } else if (vertexDistance >= fogEnd) {
                            return 1.0;
                        }
                        return smoothstep(fogStart, fogEnd, vertexDistance);
                    }
                    float total_fog_value(float sphericalVertexDistance, float cylindricalVertexDistance,
                                          float environmentalStart, float environmentalEnd,
                                          float renderDistanceStart, float renderDistanceEnd) {
                        return max(
                            linear_fog_value(sphericalVertexDistance, environmentalStart, environmentalEnd),
                            linear_fog_value(cylindricalVertexDistance, renderDistanceStart, renderDistanceEnd)
                        );
                    }
                    vec4 apply_fog(vec4 inColor, float sphericalVertexDistance, float cylindricalVertexDistance,
                                   float environmentalStart, float environmentalEnd,
                                   float renderDistanceStart, float renderDistanceEnd, vec4 fogColor) {
                        float fogValue = total_fog_value(
                            sphericalVertexDistance, cylindricalVertexDistance,
                            environmentalStart, environmentalEnd,
                            renderDistanceStart, renderDistanceEnd
                        );
                        return vec4(mix(inColor.rgb, fogColor.rgb, fogValue * fogColor.a), inColor.a);
                    }
                    float fog_spherical_distance(vec3 pos) {
                        return length(pos);
                    }
                    float fog_cylindrical_distance(vec3 pos) {
                        float distXZ = length(pos.xz);
                        float distY = abs(pos.y);
                        return max(distXZ, distY);
                    }
                    """;
            case "shaders/include/sample_lightmap.glsl" -> """
                    vec4 sample_lightmap(sampler2D lightMap, ivec2 uv) {
                        return texture(lightMap, clamp(vec2(uv) / 256.0, vec2(0.5 / 16.0), vec2(15.5 / 16.0)));
                    }
                    """;
            default -> null;
        };
    }

    private static String normalizePath(String path) {
        String[] parts = path.split("/");
        StringBuilder sb = new StringBuilder(path.length());
        ArrayDeque<String> stack = new ArrayDeque<>();
        for (String p : parts) {
            if (p.isEmpty() || ".".equals(p)) continue;
            if ("..".equals(p)) {
                if (!stack.isEmpty()) stack.removeLast();
            } else {
                stack.addLast(p);
            }
        }
        boolean first = true;
        for (String s : stack) {
            if (!first) sb.append('/');
            sb.append(s);
            first = false;
        }
        return sb.toString();
    }
}
