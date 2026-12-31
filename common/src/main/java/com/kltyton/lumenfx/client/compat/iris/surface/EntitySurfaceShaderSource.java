package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.client.surface.flow.RainRunoffShader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Patches shader-pack sampling once, when Iris or Oculus builds an entity program. */
public final class EntitySurfaceShaderSource {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/SurfaceShader");
    private static final String SHADER_RESOURCE = "/assets/lumenfx/shaders/surface/entity_endfield_fragment.glsl";
    private static volatile @Nullable String cachedGlslSource;

    private static final Pattern UNIFORM_SAMPLER_DECL = Pattern.compile(
            "\\buniform\\s+(?:(?:lowp|mediump|highp)\\s+)?sampler2D\\s+([^;]+);");
    private static final Pattern SAMPLER_DECLARATOR = Pattern.compile("^\\s*([A-Za-z_][A-Za-z0-9_]*)");
    private static final Pattern FUNCTION_MACRO_DEFINE = Pattern.compile(
            "(?m)^[\\t ]*#[\\t ]*define[\\t ]+([A-Za-z_][A-Za-z0-9_]*)\\(([^\\r\\n)]*)\\)[\\t ]*");
    private static final Pattern MACRO_UNDEF = Pattern.compile(
            "(?m)^[\\t ]*#[\\t ]*undef[\\t ]+([A-Za-z_][A-Za-z0-9_]*)\\b");
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private record Argument(int start, int end) { }
    private record MacroDefinition(String name, List<String> parameters, int start, int bodyStart,
            int bodyEnd, @Nullable String operation, @Nullable String operationToken, int samplerParameter,
            List<Argument> arguments, int functionStart, int functionEnd, int openParen, int closeParen) { }
    private record MacroCall(int start, int openParen, int closeParen, List<Argument> arguments) { }
    private record MacroRewrite(String body, boolean changed) { }
    private record SourceReplacement(int start, int end, String text) { }
    public record SurfaceShaders(String vertex, String fragment) { }

    public static final String UBO_BLOCK_NAME = "LumenFxEntitySurface";
    public static final int UBO_BYTE_SIZE = 704;
    private static final String UBO_DECLARATION = """
            layout(std140) uniform LumenFxEntitySurface {
                int lfxSurf_Active;
                int lfxSurf_MaterialPreset;
                int lfxSurf_Pad0;
                int lfxSurf_Pad1;
                vec4 lfxSurf_State0;
                vec4 lfxSurf_State1;
                vec4 lfxSurf_WetParams;
                vec4 lfxSurf_DropParams0;
                vec4 lfxSurf_DropParams1;
                vec4 lfxSurf_ModeParams;
                vec4 lfxSurf_MaterialPresetParams;
                vec4 lfxSurf_MaterialPresetAccentParams;
                vec2 lfxSurf_AtlasParams;
                vec4 lfxSurf_Ue5Params;
                vec4 lfxSurf_Ue5Tint;
                vec4 lfxSurf_Ue5Surface;
                vec4 lfxSurf_Ue5Coat;
                vec4 lfxSurf_ViewParams;
                vec4 lfxSurf_ViewUp;
                vec4 lfxSurf_ViewSun;
                mat4 lfxSurf_ProjInv;
                mat3 lfxSurf_ViewToWorld;
                vec4 lfxSurf_EntityBounds;
                vec4 lfxSurf_SoakState;
                vec4 lfxSurf_MergeParams;
                vec4 lfxSurf_SpriteRect;
                vec4 lfxSurf_Contacts[16];
            };
            """;
    // Iris 1.12 parses the injected library after preprocessing on both backends.
    // A conditional left in the library would emit both declarations into the same scope.
    private static final Pattern VIEW_POSITION_BRANCH = Pattern.compile(
            "(?s)#ifdef LFX_SURFACE_VIEW_POSITION\\R(.*?)#else\\R(.*?)#endif");
    private static final Pattern LOOSE_SURF_UNIFORM = Pattern.compile(
            "(?m)^[ \\t]*uniform\\s+(?:int|float|vec2|vec3|vec4|mat3|mat4)\\s+lfxSurf_[A-Za-z0-9_\\[\\]]+\\s*;\\s*$");
    private static volatile @Nullable String cachedUboGlslSource;

    private static final Pattern VERTEX_MAIN = Pattern.compile("\\bvoid\\s+(main)\\s*\\(\\s*(?:void)?\\s*\\)\\s*\\{");
    private static final Set<String> ALBEDO_SAMPLER_NAMES = Set.of(
            "tex", "gtexture", "texture", "gcolor", "colortex0", "iris_Sampler0", "Sampler0", "u_MainSampler");

    public static String augmentFragment(String programName, String fragment) {
        SurfaceShaders result = prepareShaders(programName, "", fragment, true, false);
        return result == null ? fragment : result.fragment();
    }

    /**
     * Patches an Iris entity/hand shader pair using a single std140 UBO block ({@value #UBO_BLOCK_NAME})
     * instead of loose uniforms so Iris 1.12+ lowers it cleanly on both OpenGL and Vulkan.
     */
    public static @Nullable SurfaceShaders prepareUboShaders(String name, String vertex,
            @Nullable String fragment, boolean intermediateStages, boolean isFallback) {
        return prepareShadersInternal(name, vertex, fragment, intermediateStages, isFallback, true);
    }

    /**
     * Patches an Iris entity/hand fragment shader at link time so {@code texture*} calls on the
     * shaderpack's albedo, normal, and specular samplers pass through LumenFX's infinite-resolution
     * Endfield per-fragment evaluator whenever {@code lfxSurf_Active != 0}.
     */
    public static @Nullable SurfaceShaders prepareShaders(String name, String vertex,
            @Nullable String fragment, boolean intermediateStages, boolean isFallback) {
        return prepareShadersInternal(name, vertex, fragment, intermediateStages, isFallback, false);
    }

    private static @Nullable SurfaceShaders prepareShadersInternal(String name, String vertex,
            @Nullable String fragment, boolean intermediateStages, boolean isFallback, boolean useUbo) {
        if (isFallback || fragment == null || name == null || fragment.contains("lfxSurf_Active")) {
            return null;
        }
        if (!isEntityOrHandProgram(name)) {
            return null;
        }
        String library = useUbo ? loadUboGlslLibrary() : loadGlslLibrary();
        if (library == null) {
            return null;
        }

        // Scan declared sampler2D uniforms (ignoring comments)
        String stripped = stripCommentsKeepLength(fragment);
        Map<String, String> samplerKinds = new LinkedHashMap<>();
        Matcher m = UNIFORM_SAMPLER_DECL.matcher(stripped);
        while (m.find()) {
            for (Argument declarator : splitTopLevel(stripped, m.start(1), m.end(1), ',')) {
                Matcher sampler = SAMPLER_DECLARATOR.matcher(stripped.substring(declarator.start(), declarator.end()));
                if (sampler.find()) {
                    String sym = sampler.group(1);
                    String suffix = samplerSuffix(sym);
                    samplerKinds.put(sym, suffix);
                }
            }
        }
        Set<String> albedoSamplers = samplerKinds.entrySet().stream()
                .filter(entry -> "A".equals(entry.getValue())).map(Map.Entry::getKey)
                .collect(Collectors.toCollection(HashSet::new));
        boolean hasNormals = samplerKinds.containsValue("N");
        boolean hasSpecular = samplerKinds.containsValue("S");
        if (albedoSamplers.isEmpty()) {
            return null;
        }

        int headerInsert = GlslSourceScanner.header(fragment).insertionIndex();
        String head = fragment.substring(0, headerInsert);
        String body = fragment.substring(headerInsert);
        String bodyStripped = stripped.substring(headerInsert);

        MacroRewrite macroRewrite = rewriteSamplerMacros(body, bodyStripped, samplerKinds);
        String macroBody = macroRewrite.body();
        String macroStripped = stripCommentsKeepLength(macroBody);
        String rewrittenBody = rewriteSamplerCalls(macroBody, macroStripped, samplerKinds);
        if (rewrittenBody == null) {
            if (!macroRewrite.changed()) {
                return null;
            }
            rewrittenBody = macroBody;
        }
        if (hasNormals) {
            rewrittenBody = IrisSurfaceHeightProbes.apply(rewrittenBody, stripCommentsKeepLength(rewrittenBody));
        }
        boolean supportFrame = hasNormals && IrisSurfaceNormalFrame.recognizes(macroStripped);
        if (supportFrame) {
            rewrittenBody = IrisSurfaceNormalFrame.apply(rewrittenBody, stripCommentsKeepLength(rewrittenBody));
        }
        LOGGER.info("Patched Iris entity fragment shader '{}' (albedo={}, normals={}, specular={}, supportFrame={}, ubo={})",
                name, albedoSamplers, hasNormals, hasSpecular, supportFrame, useUbo);
        String vertexOut = vertex;
        String prefix = "";
        // Iris has already transformed both stages here. Interpolate physical coordinates before
        // pack jitter, render scaling and reverse-Z reach the framebuffer.
        if (!intermediateStages && vertex != null && vertex.contains("iris_Position")
                && vertex.contains("iris_transforms") && vertex.contains("ModelViewMat")) {
            Matcher main = VERTEX_MAIN.matcher(stripCommentsKeepLength(vertex));
            if (main.find()) {
                String activeDecl = useUbo ? UBO_DECLARATION : "uniform int lfxSurf_Active;\n";
                vertexOut = vertex.substring(0, main.start(1)) + "lfxSurf_packVertex"
                        + vertex.substring(main.end(1))
                        + "\nout vec3 lfxSurf_ViewPosition;\n" + activeDecl
                        + "void main() { lfxSurf_packVertex(); lfxSurf_ViewPosition = lfxSurf_Active != 0"
                        + " ? (iris_transforms.ModelViewMat * vec4(iris_Position, 1.0)).xyz : vec3(0.0); }\n";
                prefix = (useUbo ? "" : "#define LFX_SURFACE_VIEW_POSITION 1\n")
                        + "in vec3 lfxSurf_ViewPosition;\n";
            }
        }
        if (useUbo) {
            library = VIEW_POSITION_BRANCH.matcher(library).replaceFirst(prefix.isEmpty() ? "$2" : "$1");
        }
        return new SurfaceShaders(vertexOut, head + "\n" + prefix + library + "\n" + rewrittenBody);
    }

    private static @Nullable String loadUboGlslLibrary() {
        if (cachedUboGlslSource != null) {
            return cachedUboGlslSource;
        }
        String base = loadGlslLibrary();
        if (base == null) {
            return null;
        }
        String stripped = LOOSE_SURF_UNIFORM.matcher(base).replaceAll("");
        cachedUboGlslSource = UBO_DECLARATION + "\n" + stripped;
        return cachedUboGlslSource;
    }

    private static boolean isEntityOrHandProgram(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("shadow") || lower.contains("sky") || lower.contains("terrain")
                || lower.contains("water") || lower.contains("cloud") || lower.contains("particle")
                || lower.contains("text") || lower.contains("beacon") || lower.contains("line")
                || lower.contains("block_entity") || lower.contains("eyes") || lower.contains("glint")) {
            return false;
        }
        return lower.contains("entit") || lower.startsWith("hand");
    }

    private static @Nullable String loadGlslLibrary() {
        if (cachedGlslSource != null) {
            return cachedGlslSource;
        }
        try (InputStream in = EntitySurfaceShaderSource.class.getResourceAsStream(SHADER_RESOURCE)) {
            if (in == null) {
                LOGGER.error("Missing Endfield per-fragment GLSL library: {}", SHADER_RESOURCE);
                return null;
            }
            cachedGlslSource = RainRunoffShader.expand(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            return cachedGlslSource;
        } catch (IOException ex) {
            LOGGER.error("Failed reading Endfield per-fragment GLSL library: {}", ex.getMessage());
            return null;
        }
    }

    /** Rewrites direct modern or legacy texture calls on declared entity material samplers. */
    private static @Nullable String rewriteSamplerCalls(
            String body,
            String stripped,
            Map<String, String> samplerKinds) {
        StringBuilder out = new StringBuilder(body.length() + 256);
        int len = body.length();
        int i = 0;
        int replacements = 0;

        while (i < len) {
            char ch = stripped.charAt(i);
            if (ch == '#' && isPreprocessorDirectiveStart(stripped, i)) {
                int end = preprocessorDirectiveEnd(stripped, i);
                out.append(body, i, end);
                i = end;
                continue;
            }
            if (ch == 't' && (i == 0 || !isIdentChar(stripped.charAt(i - 1)))) {
                String matchedFn = null;
                if (stripped.startsWith("texture2DGrad", i) && i + 13 < len && !isIdentChar(stripped.charAt(i + 13))) {
                    matchedFn = "texture2DGrad";
                } else if (stripped.startsWith("texture2DLod", i) && i + 12 < len && !isIdentChar(stripped.charAt(i + 12))) {
                    matchedFn = "texture2DLod";
                } else if (stripped.startsWith("texture2D", i) && i + 9 < len && !isIdentChar(stripped.charAt(i + 9))) {
                    matchedFn = "texture2D";
                } else if (stripped.startsWith("textureGrad", i) && i + 11 < len && !isIdentChar(stripped.charAt(i + 11))) {
                    matchedFn = "textureGrad";
                } else if (stripped.startsWith("textureLod", i) && i + 10 < len && !isIdentChar(stripped.charAt(i + 10))) {
                    matchedFn = "textureLod";
                } else if (stripped.startsWith("texture", i) && i + 7 < len && !isIdentChar(stripped.charAt(i + 7))) {
                    matchedFn = "texture";
                }

                if (matchedFn != null) {
                    int p = skipWhitespace(stripped, i + matchedFn.length());
                    if (p < len && stripped.charAt(p) == '(') {
                        int argStart = skipWhitespace(stripped, p + 1);
                        int argEnd = argStart;
                        while (argEnd < len && isIdentChar(stripped.charAt(argEnd))) {
                            argEnd++;
                        }
                        int afterArg = skipWhitespace(stripped, argEnd);
                        if (argEnd > argStart && afterArg < len && stripped.charAt(afterArg) == ',') {
                            String samplerName = stripped.substring(argStart, argEnd);
                            String suffix = samplerKinds.get(samplerName);
                            if (suffix != null) {
                                String replacement = switch (matchedFn) {
                                    case "texture", "texture2D" -> "lfxSurf_tex" + suffix;
                                    case "textureLod", "texture2DLod" -> "lfxSurf_texLod" + suffix;
                                    case "textureGrad", "texture2DGrad" -> "lfxSurf_texGrad" + suffix;
                                    default -> matchedFn;
                                };
                                out.append(replacement);
                                i += matchedFn.length();
                                replacements++;
                                continue;
                            }
                        }
                    }
                }
            }
            out.append(body.charAt(i));
            i++;
        }
        return replacements > 0 ? out.toString() : null;
    }

    /**
     * Adapts simple function-like macros whose complete replacement is one GLSL sampler call.
     * The sampler token is dispatched at expansion time, so one wrapper can safely serve albedo,
     * normal, and specular textures while conditional macro variants retain their own coordinates.
     */
    private static MacroRewrite rewriteSamplerMacros(String body, String stripped,
            Map<String, String> samplerKinds) {
        if (stripped.contains("LFXSURF_SAMPLE_")) {
            return new MacroRewrite(body, false);
        }
        List<MacroDefinition> definitions = parseMacroDefinitions(stripped);
        if (definitions.isEmpty()) {
            return new MacroRewrite(body, false);
        }
        Map<String, List<MacroDefinition>> byName = new LinkedHashMap<>();
        for (MacroDefinition definition : definitions) {
            byName.computeIfAbsent(definition.name(), ignored -> new ArrayList<>()).add(definition);
        }

        Map<String, List<MacroCall>> callsByName = findMacroCalls(stripped, byName.keySet());
        Set<MacroDefinition> selected = new HashSet<>();
        Set<String> operations = new HashSet<>();
        Set<String> rejectedNames = new HashSet<>();
        for (Map.Entry<String, List<MacroCall>> entry : callsByName.entrySet()) {
            String name = entry.getKey();
            List<MacroDefinition> macroDefinitions = byName.get(name);
            boolean foundTargetCall = false;
            boolean valid = true;
            for (MacroCall call : entry.getValue()) {
                List<MacroDefinition> active = definitionsBeforeCall(stripped, macroDefinitions, call.start());
                if (active.isEmpty()) {
                    continue;
                }
                foundTargetCall = true;
                for (MacroDefinition definition : active) {
                    if (definition.operation() == null || call.arguments().size() != definition.parameters().size()
                            || definition.samplerParameter() < 0
                            || definition.samplerParameter() >= call.arguments().size()) {
                        continue;
                    }
                    Argument samplerArgument = call.arguments().get(definition.samplerParameter());
                    String samplerName = exactIdentifier(stripped, samplerArgument);
                    if (samplerName == null || !samplerKinds.containsKey(samplerName)) {
                        valid = false;
                        break;
                    }
                    selected.add(definition);
                    operations.add(definition.operationToken());
                }
                if (!valid) {
                    break;
                }
            }
            if (!valid || !foundTargetCall) {
                rejectedNames.add(name);
            }
        }
        selected.removeIf(definition -> rejectedNames.contains(definition.name()));
        if (selected.isEmpty()) {
            return new MacroRewrite(body, false);
        }

        List<SourceReplacement> replacements = new ArrayList<>();
        for (MacroDefinition definition : selected) {
            String sampler = definition.parameters().get(definition.samplerParameter());
            String remainingArguments = body.substring(definition.arguments().get(1).start(), definition.closeParen());
            String replacement = body.substring(definition.bodyStart(), definition.functionStart())
                    + "LFXSURF_SAMPLE_" + (definition.arguments().size() - 1)
                    + body.substring(definition.functionEnd(), definition.openParen() + 1)
                    + sampler + ", " + definition.operationToken() + "," + remainingArguments
                    + body.substring(definition.closeParen(), definition.bodyEnd());
            replacements.add(new SourceReplacement(definition.bodyStart(), definition.bodyEnd(), replacement));
        }
        if (replacements.isEmpty()) {
            return new MacroRewrite(body, false);
        }

        replacements.sort((left, right) -> Integer.compare(right.start(), left.start()));
        StringBuilder rewritten = new StringBuilder(body);
        for (SourceReplacement replacement : replacements) {
            rewritten.replace(replacement.start(), replacement.end(), replacement.text());
        }
        String helpers = samplerDispatchMacros(samplerKinds, operations);
        return new MacroRewrite(helpers + rewritten, true);
    }

    private static List<MacroDefinition> parseMacroDefinitions(String stripped) {
        List<MacroDefinition> result = new ArrayList<>();
        Matcher matcher = FUNCTION_MACRO_DEFINE.matcher(stripped);
        while (matcher.find()) {
            int lineEnd = lineEnd(stripped, matcher.end());
            int logicalEnd = lineEnd;
            boolean continued = false;
            int tail = lineEnd - 1;
            while (tail >= matcher.end() && Character.isWhitespace(stripped.charAt(tail))) {
                tail--;
            }
            if (tail >= matcher.end() && stripped.charAt(tail) == '\\') {
                continued = true;
            }
            List<String> parameters = macroParameters(stripped, matcher.start(2), matcher.end(2));
            int bodyStart = matcher.end();
            if (continued || parameters == null) {
                result.add(new MacroDefinition(matcher.group(1), parameters == null ? List.of() : parameters,
                        matcher.start(), bodyStart, logicalEnd, null, null, -1, List.of(), -1, -1, -1, -1));
                continue;
            }
            MacroDefinition parsed = parseSimpleMacro(stripped, matcher.group(1), parameters, matcher.start(),
                    bodyStart, logicalEnd);
            result.add(parsed);
        }
        return result;
    }

    private static @Nullable MacroDefinition parseSimpleMacro(String stripped, String name, List<String> parameters,
            int start, int bodyStart, int bodyEnd) {
        int expressionStart = skipWhitespace(stripped, bodyStart);
        int fnEnd = expressionStart;
        while (fnEnd < bodyEnd && isIdentChar(stripped.charAt(fnEnd))) {
            fnEnd++;
        }
        if (fnEnd == expressionStart) {
            return invalidMacro(name, parameters, start, bodyStart, bodyEnd);
        }
        String function = stripped.substring(expressionStart, fnEnd);
        int open = skipWhitespace(stripped, fnEnd);
        if (open >= bodyEnd || stripped.charAt(open) != '(') {
            return invalidMacro(name, parameters, start, bodyStart, bodyEnd);
        }
        int close = matchingParen(stripped, open, bodyEnd);
        if (close < 0 || !stripped.substring(close + 1, bodyEnd).isBlank()) {
            return invalidMacro(name, parameters, start, bodyStart, bodyEnd);
        }
        List<Argument> arguments = splitTopLevel(stripped, open + 1, close, ',');
        String operation = operationToken(function, arguments.size());
        if (operation == null || arguments.size() < 2) {
            return invalidMacro(name, parameters, start, bodyStart, bodyEnd);
        }
        String samplerFormal = exactIdentifier(stripped, arguments.get(0));
        int samplerIndex = samplerFormal == null ? -1 : parameters.indexOf(samplerFormal);
        if (samplerIndex < 0) {
            return invalidMacro(name, parameters, start, bodyStart, bodyEnd);
        }
        return new MacroDefinition(name, parameters, start, bodyStart, bodyEnd, function, operation,
                samplerIndex, arguments, expressionStart, fnEnd, open, close);
    }

    private static MacroDefinition invalidMacro(String name, List<String> parameters, int start,
            int bodyStart, int bodyEnd) {
        return new MacroDefinition(name, parameters, start, bodyStart, bodyEnd, null, null, -1,
                List.of(), -1, -1, -1, -1);
    }

    private static @Nullable String operationToken(String function, int argumentCount) {
        return switch (function) {
            case "texture" -> argumentCount == 2 ? "texture"
                    : argumentCount == 3 ? "textureBias" : null;
            case "texture2D" -> argumentCount == 2 ? "texture2D"
                    : argumentCount == 3 ? "texture2DBias" : null;
            case "textureLod", "texture2DLod", "textureGrad", "texture2DGrad" -> {
                boolean validArity = function.endsWith("Lod") ? argumentCount == 3 : argumentCount == 4;
                yield validArity ? function : null;
            }
            default -> null;
        };
    }

    private static List<String> macroParameters(String source, int start, int end) {
        if (skipWhitespace(source, start) == end) {
            return List.of();
        }
        List<String> parameters = new ArrayList<>();
        for (Argument argument : splitTopLevel(source, start, end, ',')) {
            int first = skipWhitespace(source, argument.start());
            int last = argument.end();
            while (last > first && Character.isWhitespace(source.charAt(last - 1))) {
                last--;
            }
            Matcher id = IDENTIFIER.matcher(source.substring(first, last));
            if (!id.matches()) {
                return null;
            }
            parameters.add(id.group());
        }
        return parameters;
    }

    private static Map<String, List<MacroCall>> findMacroCalls(String source, Set<String> macroNames) {
        Map<String, List<MacroCall>> calls = new LinkedHashMap<>();
        int i = 0;
        while (i < source.length()) {
            if (source.charAt(i) == '#' && isPreprocessorDirectiveStart(source, i)) {
                i = preprocessorDirectiveEnd(source, i);
                continue;
            }
            char ch = source.charAt(i);
            if (!isIdentStart(ch) || (i > 0 && isIdentChar(source.charAt(i - 1)))) {
                i++;
                continue;
            }
            int endName = i + 1;
            while (endName < source.length() && isIdentChar(source.charAt(endName))) {
                endName++;
            }
            String name = source.substring(i, endName);
            if (!macroNames.contains(name)) {
                i = endName;
                continue;
            }
            int open = skipWhitespace(source, endName);
            if (open >= source.length() || source.charAt(open) != '(') {
                i = endName;
                continue;
            }
            int close = matchingParen(source, open, source.length());
            if (close < 0) {
                i = endName;
                continue;
            }
            List<Argument> arguments = splitTopLevel(source, open + 1, close, ',');
            calls.computeIfAbsent(name, ignored -> new ArrayList<>())
                    .add(new MacroCall(i, open, close, arguments));
            i = close + 1;
        }
        return calls;
    }

    private static List<MacroDefinition> definitionsBeforeCall(String source,
            List<MacroDefinition> definitions, int callStart) {
        int lastUndef = -1;
        Matcher undef = MACRO_UNDEF.matcher(source);
        while (undef.find() && undef.start() < callStart) {
            String name = undef.group(1);
            if (!definitions.isEmpty() && definitions.get(0).name().equals(name)) {
                lastUndef = undef.start();
            }
        }
        List<MacroDefinition> active = new ArrayList<>();
        for (MacroDefinition definition : definitions) {
            if (definition.start() > lastUndef && definition.start() < callStart) {
                active.add(definition);
            }
        }
        return active;
    }

    private static String samplerDispatchMacros(Map<String, String> samplerKinds, Set<String> operations) {
        StringBuilder out = new StringBuilder(512);
        out.append("#define LFXSURF_SAMPLE_1(s, op, a) LFXSURF_SAMPLE_1_I(s, op, a)\n")
                .append("#define LFXSURF_SAMPLE_1_I(s, op, a) LFXSURF_SAMPLE_##s##_##op(s, a)\n")
                .append("#define LFXSURF_SAMPLE_2(s, op, a, b) LFXSURF_SAMPLE_2_I(s, op, a, b)\n")
                .append("#define LFXSURF_SAMPLE_2_I(s, op, a, b) LFXSURF_SAMPLE_##s##_##op(s, a, b)\n")
                .append("#define LFXSURF_SAMPLE_3(s, op, a, b, c) LFXSURF_SAMPLE_3_I(s, op, a, b, c)\n")
                .append("#define LFXSURF_SAMPLE_3_I(s, op, a, b, c) LFXSURF_SAMPLE_##s##_##op(s, a, b, c)\n");
        for (Map.Entry<String, String> sampler : samplerKinds.entrySet()) {
            for (String operation : operations) {
                int restArgs = switch (operation) {
                    case "texture", "texture2D" -> 1;
                    case "textureBias", "texture2DBias", "textureLod", "texture2DLod" -> 2;
                    case "textureGrad", "texture2DGrad" -> 3;
                    default -> -1;
                };
                if (restArgs < 1) {
                    continue;
                }
                out.append("#define LFXSURF_SAMPLE_").append(sampler.getKey()).append('_')
                        .append(operation).append("(s");
                for (int i = 0; i < restArgs; i++) {
                    out.append(", a").append(i);
                }
                out.append(") ");
                if (sampler.getValue() == null) {
                    out.append(passthroughOperation(operation));
                } else {
                    out.append("lfxSurf_");
                    if (isLodOperation(operation)) {
                        out.append("texLod").append(sampler.getValue());
                    } else if (isGradOperation(operation)) {
                        out.append("texGrad").append(sampler.getValue());
                    } else {
                        out.append("tex").append(sampler.getValue());
                    }
                }
                out.append("(s");
                for (int i = 0; i < restArgs; i++) {
                    out.append(", a").append(i);
                }
                out.append(")\n");
            }
        }
        return out.toString();
    }

    private static String passthroughOperation(String operation) {
        if ("textureBias".equals(operation)) {
            return "texture";
        }
        if ("texture2DBias".equals(operation)) {
            return "texture2D";
        }
        return operation;
    }

    private static boolean isLodOperation(String operation) {
        return "textureLod".equals(operation) || "texture2DLod".equals(operation);
    }

    private static boolean isGradOperation(String operation) {
        return "textureGrad".equals(operation) || "texture2DGrad".equals(operation);
    }

    private static @Nullable String samplerSuffix(String sampler) {
        if (ALBEDO_SAMPLER_NAMES.contains(sampler)) {
            return "A";
        }
        if ("normals".equals(sampler)) {
            return "N";
        }
        if ("specular".equals(sampler)) {
            return "S";
        }
        return null;
    }

    private static @Nullable String exactIdentifier(String source, Argument argument) {
        int start = skipWhitespace(source, argument.start());
        int end = argument.end();
        while (end > start && Character.isWhitespace(source.charAt(end - 1))) {
            end--;
        }
        Matcher id = IDENTIFIER.matcher(source.substring(start, end));
        return id.matches() ? id.group() : null;
    }

    private static List<Argument> splitTopLevel(String source, int start, int end, char delimiter) {
        List<Argument> result = new ArrayList<>();
        int segmentStart = start;
        int parens = 0;
        int brackets = 0;
        int braces = 0;
        for (int i = start; i < end; i++) {
            switch (source.charAt(i)) {
                case '(' -> parens++;
                case ')' -> parens--;
                case '[' -> brackets++;
                case ']' -> brackets--;
                case '{' -> braces++;
                case '}' -> braces--;
                default -> { }
            }
            if (source.charAt(i) == delimiter && parens == 0 && brackets == 0 && braces == 0) {
                result.add(new Argument(segmentStart, i));
                segmentStart = i + 1;
            }
        }
        result.add(new Argument(segmentStart, end));
        return result;
    }

    static int matchingParen(String source, int open, int limit) {
        int depth = 0;
        for (int i = open; i < limit; i++) {
            if (source.charAt(i) == '(') {
                depth++;
            } else if (source.charAt(i) == ')' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static int lineEnd(String source, int from) {
        int end = source.indexOf('\n', from);
        return end < 0 ? source.length() : end;
    }

    private static boolean isPreprocessorDirectiveStart(String source, int index) {
        int lineStart = source.lastIndexOf('\n', Math.max(0, index - 1)) + 1;
        for (int i = lineStart; i < index; i++) {
            if (!Character.isWhitespace(source.charAt(i))) {
                return false;
            }
        }
        return source.charAt(index) == '#';
    }

    private static int preprocessorDirectiveEnd(String source, int index) {
        int end = lineEnd(source, index);
        while (end < source.length()) {
            int last = end - 1;
            if (last >= index && source.charAt(last) == '\r') {
                last--;
            }
            if (last < index || source.charAt(last) != '\\') {
                return end + 1;
            }
            end = lineEnd(source, end + 1);
        }
        return source.length();
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
    }

    private static int skipWhitespace(String s, int idx) {
        int len = s.length();
        while (idx < len && Character.isWhitespace(s.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private static boolean isIdentChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    /** Strips GLSL line & block comments while preserving exact character indices. */
    private static String stripCommentsKeepLength(String src) {
        char[] arr = src.toCharArray();
        int n = arr.length;
        int i = 0;
        while (i < n) {
            if (arr[i] == '/' && i + 1 < n && arr[i + 1] == '/') {
                arr[i] = ' ';
                arr[i + 1] = ' ';
                i += 2;
                while (i < n && arr[i] != '\n') {
                    arr[i++] = ' ';
                }
            } else if (arr[i] == '/' && i + 1 < n && arr[i + 1] == '*') {
                arr[i] = ' ';
                arr[i + 1] = ' ';
                i += 2;
                while (i < n) {
                    if (arr[i] == '*' && i + 1 < n && arr[i + 1] == '/') {
                        arr[i] = ' ';
                        arr[i + 1] = ' ';
                        i += 2;
                        break;
                    }
                    if (arr[i] != '\n') {
                        arr[i] = ' ';
                    }
                    i++;
                }
            } else {
                i++;
            }
        }
        return new String(arr);
    }
}
