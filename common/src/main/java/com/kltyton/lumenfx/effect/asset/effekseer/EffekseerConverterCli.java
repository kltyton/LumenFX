package com.kltyton.lumenfx.effect.asset.effekseer;

import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * Zero-dependency offline CLI converter turning Effekseer {@code .efkefc} and {@code .efk}
 * binaries (with sibling {@code .efkmodel}, {@code .efkcurve}, and {@code .efkmat} files) into
 * standard LumenFX {@code format_version = 1} JSON effect files.
 *
 * <p>Usage:
 * {@code java -cp <lumenfx.jar> com.kltyton.lumenfx.effect.asset.effekseer.EffekseerConverterCli <input.efkefc|dir> <output.json|dir>}</p>
 */
public final class EffekseerConverterCli {
    private EffekseerConverterCli() { }

    public record ConversionResult(Path sourceFile, Path outputJson, int emitterCount, List<String> warnings) { }

    public static void main(String[] args) throws IOException {
        if (args.length < 2) {
            System.err.println("Usage: EffekseerConverterCli <input.efkefc|.efk | inputDir> <output.json | outputDir>");
            System.exit(2);
            return;
        }
        Path input = Path.of(args[0]);
        Path output = Path.of(args[1]);
        List<ConversionResult> results = convertPath(input, output);
        for (ConversionResult r : results) {
            System.out.println("Converted " + r.sourceFile() + " -> " + r.outputJson()
                    + " (" + r.emitterCount() + " emitter(s))");
            for (String w : r.warnings()) {
                System.out.println("  [WARN] " + w);
            }
        }
    }

    public static List<ConversionResult> convertPath(Path input, Path output) throws IOException {
        if (Files.isRegularFile(input)) {
            Path target = Files.isDirectory(output)
                    ? output.resolve(stripExtension(input.getFileName().toString()) + ".json")
                    : output;
            return List.of(convertFile(input, target));
        }
        if (!Files.isDirectory(input)) {
            throw new IOException("Input path does not exist: " + input);
        }
        List<ConversionResult> results = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(input)) {
            List<Path> files = walk.filter(Files::isRegularFile)
                    .filter(p -> {
                        String name = p.getFileName().toString().toLowerCase(Locale.ROOT);
                        return name.endsWith(".efkefc") || name.endsWith(".efk");
                    })
                    .toList();
            for (Path src : files) {
                Path rel = input.relativize(src);
                String relStr = rel.toString();
                String outRel = stripExtension(relStr) + ".json";
                Path target = output.resolve(outRel);
                results.add(convertFile(src, target));
            }
        }
        return results;
    }

    public static ConversionResult convertFile(Path sourcePath, Path outputJsonPath) throws IOException {
        byte[] bytes = Files.readAllBytes(sourcePath);
        EffekseerPackage pkg = EffekseerPackage.parse(bytes);
        String effectName = stripExtension(sourcePath.getFileName().toString());
        Path baseDir = sourcePath.toAbsolutePath().getParent();

        EffekseerEffectMapper.AssetResolver fsResolver = new EffekseerEffectMapper.AssetResolver() {
            @Override
            public @Nullable StaticMeshAsset resolveModel(String relativePath) {
                Path candidate = resolveSibling(baseDir, relativePath);
                if (candidate == null) return null;
                try {
                    return EffekseerModelLoader.loadAsset(Files.readAllBytes(candidate));
                } catch (IOException | RuntimeException e) {
                    return null;
                }
            }

            @Override
            public EffekseerCurveLoader.@Nullable ParsedCurve resolveCurve(String relativePath) {
                Path candidate = resolveSibling(baseDir, relativePath);
                if (candidate == null) return null;
                try {
                    return EffekseerCurveLoader.parse(Files.readAllBytes(candidate));
                } catch (IOException | RuntimeException e) {
                    return null;
                }
            }

            @Override
            public EffekseerMaterialInspector.@Nullable MaterialInfo resolveMaterial(String relativePath) {
                Path candidate = resolveSibling(baseDir, relativePath);
                if (candidate == null) return null;
                try {
                    return EffekseerMaterialInspector.inspect(Files.readAllBytes(candidate));
                } catch (IOException | RuntimeException e) {
                    return null;
                }
            }
        };

        EffekseerEffectMapper.MappedEffect mapped = EffekseerEffectMapper.map(pkg, effectName, fsResolver);
        Path parent = outputJsonPath.getParent();
        if (parent != null) Files.createDirectories(parent);
        Files.writeString(outputJsonPath, mapped.toPrettyJson(), StandardCharsets.UTF_8);
        return new ConversionResult(sourcePath, outputJsonPath, mapped.mappedEmitterCount(), mapped.warnings());
    }

    private static @Nullable Path resolveSibling(@Nullable Path baseDir, String relativePath) {
        if (baseDir == null || relativePath == null || relativePath.isBlank()) return null;
        String norm = EffekseerBinaryReader.normalizeRelativePath("", relativePath);
        if (norm.isEmpty()) return null;
        Path p = baseDir.resolve(norm).normalize();
        return Files.isRegularFile(p) ? p : null;
    }

    private static String stripExtension(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }
}
