package com.kltyton.lumenfx.client.graphics.shader;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.ShadercIncludeResult;
import com.kltyton.lumenfx.client.graphics.RenderPearlCompat;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderPipelineCache;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;

/** Links LumenFX GLSL stage interfaces before RenderPearl compiles the pair to SPIR-V. */
public final class RenderPearlShaderStages implements ShaderSource {
    private static final Pattern IMPORT = Pattern.compile(
            "(?m)^\\h*#\\h*moj_import\\h+(?:<([^>]+)>|\"([^\"]+)\")\\h*");
    private static final Pattern VERSION = Pattern.compile("(?m)^\\h*#\\h*version[^\\r\\n]*");
    private static final Pattern EXPLICIT_LOCATION =
            Pattern.compile("(?m)^\\h*layout\\h*\\([^)]*\\blocation\\h*=\\h*(\\d+)[^)]*\\)\\h*");
    private static final Pattern INTERFACE = Pattern.compile(
            "(?m)(?:^|(?<=;))\\h*(?:(layout\\h*\\([^)]*\\))\\h*)?"
            + "(?:(?:flat|smooth|noperspective|centroid|sample|invariant|precise)\\h+)*"
            + "(in|out)\\h+(?:highp\\h+|mediump\\h+|lowp\\h+)?(\\w+)\\h+(\\w+)"
            + "(?:\\h*\\[\\h*(\\d+)\\h*\\])?\\h*;");
    private static final Pattern MATRIX = Pattern.compile("(?:d?mat)([234])(?:x[234])?");
    private static final Pattern OLD_BUILTINS = Pattern.compile("\\bgl_(Vertex|Instance)ID\\b");

    private final ShaderSource original;
    private final Map<ShaderType, Identifier> ids;
    private final Map<ShaderType, String> sources;

    private RenderPearlShaderStages(ShaderSource original, Map<ShaderType, Identifier> ids,
                                    Map<ShaderType, String> sources) {
        this.original = original;
        this.ids = ids;
        this.sources = sources;
    }

    public static ShaderSource adapt(RenderPipeline pipeline, ShaderSource source) {
        var ids = pipeline.getShaders();
        var sources = new EnumMap<ShaderType, String>(ShaderType.class);
        boolean needsAdaptation = false;
        boolean fragmentChanged = false;
        for (var stage : ids.entrySet()) {
            String text = resolveStageShader(source, stage.getValue(), stage.getKey());
            if (text == null) return source; // RenderPearl reports a missing stage.
            if (stage.getKey() == ShaderType.FRAGMENT) {
                String original = text;
                text = LumenLegacyFragmentShaders.wrapIfLegacySnippet(stage.getValue(), text);
                fragmentChanged = !text.equals(original);
            }
            sources.put(stage.getKey(), text);
            needsAdaptation |= IMPORT.matcher(text).find() || OLD_BUILTINS.matcher(text).find()
                    || INTERFACE.matcher(text).results().anyMatch(decl -> decl.group(1) == null);
        }
        if (!needsAdaptation) {
            // Explicit locations can skip linking, but keep any corrected fragment source.
            return fragmentChanged ? new RenderPearlShaderStages(source, ids, sources) : source;
        }

        var boundAttributes = new LinkedHashMap<String, Integer>();
        for (var binding : pipeline.getVertexFormatBindings()) {
            if (binding == null) continue;
            for (var element : binding.getElements()) boundAttributes.merge(element.name(), 1, Integer::sum);
        }
        StringBuilder cacheSignature = new StringBuilder(256);
        boundAttributes.forEach((name, count) -> cacheSignature.append(name).append('=').append(count).append(';'));
        String attrSignature = cacheSignature.toString();

        sources.replaceAll((stage, text) -> expandImports(text, ids.get(stage), source));
        StringBuilder pairSource = new StringBuilder(4096);
        var defines = Blaze3dConversions.fromNative(pipeline.getShaderDefines());
        pairSource.append(attrSignature).append('\n').append(defines.asSourceDirectives());
        for (var entry : sources.entrySet()) {
            pairSource.append("/*STAGE:").append(entry.getKey().name()).append("*/\n").append(entry.getValue()).append('\n');
        }
        String combinedKey = pipeline.getLocation().toString();
        String packedResult = LumenShaderPipelineCache.INSTANCE.getOrTransformText(
                "renderpearl_stages_v4", combinedKey, pairSource.toString(), () -> {
                    var attributes = new Locations();
                    var varyings = new Locations();
                    var outputs = new Locations();
                    var active = new EnumMap<ShaderType, List<MatchResult>>(ShaderType.class);
                    sources.forEach((stage, text) -> active.put(stage, activeInterfaces(text, defines)));
                    active.forEach((stage, declarations) -> declarations.forEach(decl -> {
                        var explicit = EXPLICIT_LOCATION.matcher(decl.group());
                        if (explicit.find()) {
                            locations(stage, decl, attributes, varyings, outputs)
                                    .reserve(decl.group(4), Integer.parseInt(explicit.group(1)), slots(decl));
                        }
                    }));
                    // The legacy source declares mutually exclusive vertex layouts through #ifdef.
                    // Assign the pipeline's actual bindings first so inactive attributes consume no hardware slots.
                    boundAttributes.forEach(attributes::allocate);
                    // Shared lighting includes contain vertex-only outputs in the fragment source.
                    // Allocate live inter-stage varyings and framebuffer attachments before those
                    // inactive declarations, keeping the original preprocessor branches intact.
                    for (var stage : List.of(ShaderType.VERTEX, ShaderType.FRAGMENT)) {
                        for (var decl : active.getOrDefault(stage, List.of())) {
                            locations(stage, decl, attributes, varyings, outputs).allocate(decl.group(4), slots(decl));
                        }
                    }
                    StringBuilder out = new StringBuilder(4096);
                    for (var entry : sources.entrySet()) {
                        ShaderType stage = entry.getKey();
                        String text = entry.getValue();
                        String linked = INTERFACE.matcher(text).replaceAll(decl -> {
                            String declaration = decl.group();
                            if (decl.group(1) != null) return Matcher.quoteReplacement(declaration);
                            int location = locations(stage, decl, attributes, varyings, outputs)
                                    .allocate(decl.group(4), slots(decl));
                            return Matcher.quoteReplacement("layout(location = " + location + ") " + declaration);
                        });
                        linked = OLD_BUILTINS.matcher(linked).replaceAll("gl_$1Index");
                        if (!linked.contains("GL_ARB_separate_shader_objects")) {
                            // GLSL 330 requires this extension for locations on inter-stage varyings.
                            linked = VERSION.matcher(linked).replaceFirst("$0\n#extension GL_ARB_separate_shader_objects : require");
                        }
                        out.append("\0LFX_STAGE:").append(stage.name()).append('\0').append(linked);
                    }
                    return out.toString();
                });

        var linkedSources = new EnumMap<ShaderType, String>(ShaderType.class);
        int cursor = 0;
        while (cursor < packedResult.length()) {
            int headerStart = packedResult.indexOf("\0LFX_STAGE:", cursor);
            if (headerStart < 0) break;
            int nameStart = headerStart + "\0LFX_STAGE:".length();
            int nameEnd = packedResult.indexOf('\0', nameStart);
            if (nameEnd < 0) break;
            ShaderType stage = ShaderType.valueOf(packedResult.substring(nameStart, nameEnd));
            int nextHeader = packedResult.indexOf("\0LFX_STAGE:", nameEnd + 1);
            String body = nextHeader < 0 ? packedResult.substring(nameEnd + 1) : packedResult.substring(nameEnd + 1, nextHeader);
            linkedSources.put(stage, body);
            cursor = nextHeader < 0 ? packedResult.length() : nextHeader;
        }
        return new RenderPearlShaderStages(source, ids, linkedSources.isEmpty() ? sources : linkedSources);
    }

    private static List<MatchResult> activeInterfaces(String source, LumenShaderDefines defines) {
        var declarations = INTERFACE.matcher(source).results().toList();
        if (declarations.isEmpty()) return declarations;
        // The scanner reports output declarations. Treat inputs as outputs for this scan only,
        // matching each declaration by its semicolon so mutually exclusive declarations of the
        // same name can have different explicit locations, types and array sizes.
        var scan = new StringBuilder(source.length());
        var byEnd = new HashMap<Integer, MatchResult>();
        int cursor = 0;
        for (var declaration : declarations) {
            scan.append(source, cursor, declaration.start(2)).append("out")
                    .append(source, declaration.end(2), declaration.end());
            byEnd.put(scan.length(), declaration);
            cursor = declaration.end();
        }
        scan.append(source, cursor, source.length());
        return GlslSourceScanner.scan(scan.toString(), defines).outputs().stream()
                .map(output -> byEnd.get(output.end())).filter(java.util.Objects::nonNull).toList();
    }

    private static Locations locations(ShaderType stage, MatchResult decl, Locations attributes,
                                       Locations varyings, Locations outputs) {
        boolean input = decl.group(2).equals("in");
        return stage == ShaderType.VERTEX ? (input ? attributes : varyings) : (input ? varyings : outputs);
    }

    private static int slots(MatchResult decl) {
        var matrix = MATRIX.matcher(decl.group(3));
        int columns = matrix.matches() ? Integer.parseInt(matrix.group(1)) : 1;
        int elements = decl.group(5) == null ? 1 : Integer.parseInt(decl.group(5));
        return columns * elements;
    }

    /** Material modules must see the same include graph before their declarations are scanned and linked. */
    public static String expandImports(String text, Identifier owner, ShaderSource source) {
        return text.contains("moj_import") ? expandImports(text, owner, source, new HashSet<>()) : text;
    }

    private static String expandImports(String text, Identifier owner, ShaderSource source, Set<Identifier> seen) {
        return IMPORT.matcher(text).replaceAll(directive -> {
            String rooted = directive.group(1);
            Identifier id = rooted != null ? Identifier.parse(rooted)
                    : owner.withPath(path -> path.substring(0, path.lastIndexOf('/') + 1) + directive.group(2));
            if (!seen.add(id)) return "";
            var include = resolveInclude(source, id);
            if (include != null) {
                // RenderPearl stores length-delimited UTF-8; shaderc's contentString() expects a NUL terminator.
                var result = ShadercIncludeResult.create(include.includeResultPtr());
                long address = MemoryUtil.memGetAddress(result.address() + ShadercIncludeResult.CONTENT);
                String contents = MemoryUtil.memUTF8(address, Math.toIntExact(result.content_length()));
                return Matcher.quoteReplacement(expandImports(contents, id, source, seen));
            }
            String classpathInclude = loadIncludeFromClasspath(id);
            if (classpathInclude != null) {
                return Matcher.quoteReplacement(expandImports(classpathInclude, id, source, seen));
            }
            return Matcher.quoteReplacement("#include <" + id + ">");
        });
    }

    private static @Nullable String resolveStageShader(ShaderSource source, Identifier id, ShaderType type) {
        if (type == ShaderType.FRAGMENT
                && LumenLegacyFragmentShaders.isCustomShader(id)) {
            String custom = LumenLegacyFragmentShaders.getCustomShader(id);
            if (custom != null) return custom;
        }
        try {
            String primary = source.getShader(id, type);
            if (primary != null) return primary;
        } catch (RuntimeException ignored) {
            // Vanilla preload sources (e.g. GameRenderer$1) throw on mod-provided shaders.
        }
        ShaderSource active = RenderPearlCompat.activeShaderSource();
        if (active != null && active != source) {
            try {
                String fallback = active.getShader(id, type);
                if (fallback != null) return fallback;
            } catch (RuntimeException ignored) { }
        }
        return loadShaderFromClasspath(id, type);
    }

    private static ShaderSource.@Nullable CachedIncludeSource resolveInclude(ShaderSource source, Identifier id) {
        try {
            var inc = source.getInclude(id);
            if (inc != null) return inc;
        } catch (RuntimeException ignored) { }
        ShaderSource active = RenderPearlCompat.activeShaderSource();
        if (active != null && active != source) {
            try {
                return active.getInclude(id);
            } catch (RuntimeException ignored) { }
        }
        return null;
    }

    private static @Nullable String loadShaderFromClasspath(Identifier id, ShaderType type) {
        String ext = type == ShaderType.VERTEX ? ".vsh" : ".fsh";
        String path = id.getPath().startsWith("shaders/") ? id.getPath() : "shaders/" + id.getPath();
        if (!path.endsWith(ext)) path = path + ext;
        return readClasspathResource("/assets/" + id.getNamespace() + "/" + path);
    }

    private static @Nullable String loadIncludeFromClasspath(Identifier id) {
        String path = id.getPath().startsWith("shaders/include/") ? id.getPath() : "shaders/include/" + id.getPath();
        return readClasspathResource("/assets/" + id.getNamespace() + "/" + path);
    }

    private static @Nullable String readClasspathResource(String resourcePath) {
        try (var in = RenderPearlShaderStages.class.getResourceAsStream(resourcePath)) {
            if (in == null) return null;
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return null;
        }
    }

    @Override
    public @Nullable String getShader(Identifier id, ShaderType type) {
        return id.equals(ids.get(type)) ? sources.get(type) : original.getShader(id, type);
    }

    @Override
    public @Nullable CachedIncludeSource getInclude(Identifier id) {
        return original.getInclude(id);
    }

    @Override
    public void close() {
        // The compilation borrows the original source and its includes.
    }

    private static final class Locations {
        private final Map<String, Integer> byName = new HashMap<>();
        private final BitSet reserved = new BitSet();

        void reserve(String name, int base, int slots) {
            byName.putIfAbsent(name, base);
            reserved.set(base, base + slots);
        }

        int allocate(String name, int slots) {
            Integer previous = byName.get(name);
            if (previous != null) return previous;
            int base = reserved.nextClearBit(0);
            while (reserved.nextSetBit(base) >= base && reserved.nextSetBit(base) < base + slots) {
                base = reserved.nextClearBit(reserved.nextSetBit(base));
            }
            reserve(name, base, slots);
            return base;
        }
    }
}
