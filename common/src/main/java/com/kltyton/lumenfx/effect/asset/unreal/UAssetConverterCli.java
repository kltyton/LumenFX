package com.kltyton.lumenfx.effect.asset.unreal;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Offline CLI converter turning Unreal Engine 4–5.9 {@code .uasset} (with optional paired
 * {@code .uexp}) packages into standard LumenFX {@code format_version = 1} JSON effect files.
 *
 * <p>Usage:
 * {@code java -cp "lumenfx.jar;gson.jar" com.kltyton.lumenfx.effect.asset.unreal.UAssetConverterCli <input.uasset|dir> <output.json|dir> [mesh-map.json|-] [material-map.json]}</p>
 */
public final class UAssetConverterCli {

    public record ConversionResult(Path sourceUasset, Path outputJson, int emitterCount, List<String> warnings) { }

    public static void main(String[] args) throws IOException {
        if (args.length < 2 || args.length > 4) {
            System.err.println("Usage: UAssetConverterCli <input.uasset | inputDir> <output.json | outputDir> [mesh-map.json|-] [material-map.json]");
            System.exit(2);
            return;
        }
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        Map<String, String> meshes = new LinkedHashMap<>();
        if (args.length >= 3 && !"-".equals(args[2])) {
            var entries = JsonParser.parseString(Files.readString(Path.of(args[2]))).getAsJsonObject().entrySet();
            for (var entry : entries) meshes.put(entry.getKey(), entry.getValue().getAsString());
        }
        Map<String, JsonObject> materials = new LinkedHashMap<>();
        if (args.length == 4) {
            var entries = JsonParser.parseString(Files.readString(Path.of(args[3]))).getAsJsonObject().entrySet();
            for (var entry : entries) materials.put(entry.getKey(), entry.getValue().getAsJsonObject());
        }
        List<ConversionResult> results = convertPath(input, output, meshes, materials);
        for (ConversionResult r : results) {
            System.out.println("Converted " + r.sourceUasset() + " -> " + r.outputJson()
                    + " (" + r.emitterCount() + " emitter(s))");
            for (String w : r.warnings()) {
                System.out.println("  [WARN] " + w);
            }
        }
    }

    public static List<ConversionResult> convertPath(Path input, Path output) throws IOException {
        return convertPath(input, output, Map.of(), Map.of());
    }

    private static List<ConversionResult> convertPath(Path input, Path output, Map<String, String> meshes,
                                                        Map<String, JsonObject> materials) throws IOException {
        if (Files.isRegularFile(input)) {
            Path target = Files.isDirectory(output)
                    ? output.resolve(stripExtension(input.getFileName().toString()) + ".json")
                    : output;
            return List.of(convertFile(input, target, meshes, materials));
        }
        if (!Files.isDirectory(input)) {
            throw new IOException("Input path does not exist: " + input);
        }
        List<ConversionResult> results = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(input)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".uasset"))
                    .toList();
            for (Path uasset : files) {
                Path rel = input.relativize(uasset);
                String relStr = rel.toString();
                String outRel = relStr.substring(0, relStr.length() - ".uasset".length()) + ".json";
                Path target = output.resolve(outRel);
                try {
                    results.add(convertFile(uasset, target, meshes, materials));
                } catch (NoRendererException skipped) {
                    // Content folders mix effects, textures and materials. Report each skip explicitly.
                    System.err.println("[SKIP] " + skipped.getMessage());
                }
            }
        }
        if (results.isEmpty()) throw new IOException("No convertible Niagara or Cascade renderers in " + input);
        return results;
    }

    public static ConversionResult convertFile(Path uassetPath, Path outputJsonPath) throws IOException {
        return convertFile(uassetPath, outputJsonPath, Map.of(), Map.of());
    }

    private static ConversionResult convertFile(Path uassetPath, Path outputJsonPath, Map<String, String> meshes,
                                                        Map<String, JsonObject> materials) throws IOException {
        byte[] uassetBytes = Files.readAllBytes(uassetPath);
        Path pairedUexp = findPairedUexp(uassetPath);
        byte[] uexpBytes = pairedUexp != null ? Files.readAllBytes(pairedUexp) : null;

        UAssetPackage pkg = UAssetPackage.parse(uassetBytes, uexpBytes);
        String effectName = stripExtension(uassetPath.getFileName().toString());
        UAssetNiagaraMapper.MappedEffect mapped = UAssetNiagaraMapper.map(pkg, effectName, meshes, materials);

        if (mapped.mappedEmitterCount() == 0) {
            throw new NoRendererException(uassetPath + " — " + String.join(" / ", mapped.warnings()));
        }
        Path parent = outputJsonPath.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(outputJsonPath, mapped.toPrettyJson(), StandardCharsets.UTF_8);
        return new ConversionResult(uassetPath, outputJsonPath, mapped.mappedEmitterCount(), mapped.warnings());
    }

    private static final class NoRendererException extends IOException {
        NoRendererException(String message) { super(message); }
    }

    private static Path findPairedUexp(Path uassetPath) {
        String name = uassetPath.getFileName().toString();
        if (!name.endsWith(".uasset")) return null;
        Path uexp = uassetPath.resolveSibling(name.substring(0, name.length() - ".uasset".length()) + ".uexp");
        return Files.isRegularFile(uexp) ? uexp : null;
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }
}
