package com.kltyton.lumenfx.client.resource.effekseer;

import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerCurveLoader;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerEffectMapper;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerMaterialInspector;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerModelLoader;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;

/**
 * Resolves relative Effekseer dependencies ({@code .png}, {@code .efkmodel}, {@code .efkcurve},
 * {@code .efkmat}) inside Minecraft resource packs using AAA-Particles-compatible lookup order
 * (parent directory, {@code effeks/<effectId>/}, {@code lumenfx/effects/<effectId>/}, lowercase
 * MC-safe path normalization, and lazy case-insensitive index fallback) without requiring any
 * invasive {@code ResourceLocation} mixins.
 */
public final class EffekseerResourceResolver {
    private final ResourceManager resources;
    private final Map<String, Map<String, Identifier>> lowerIndexByNamespace = new HashMap<>();

    public EffekseerResourceResolver(ResourceManager resources) {
        this.resources = resources;
    }

    public EffekseerEffectMapper.AssetResolver forEffect(Identifier sourceFile, Identifier effectId) {
        String ns = sourceFile.getNamespace();
        String filePath = sourceFile.getPath();
        int slash = filePath.lastIndexOf('/');
        String parentDir = slash >= 0 ? filePath.substring(0, slash) : "";
        String effekDir = "effeks/" + effectId.getPath();
        String lumenDir = "lumenfx/effects/" + effectId.getPath();

        return new EffekseerEffectMapper.AssetResolver() {
            @Override
            public @Nullable Identifier resolveTexture(String relativePath) {
                return resolveResourceId(ns, parentDir, effekDir, lumenDir, relativePath);
            }

            @Override
            public @Nullable StaticMeshAsset resolveModel(String relativePath) {
                byte[] bytes = readBytes(resolveResourceId(ns, parentDir, effekDir, lumenDir, relativePath));
                if (bytes == null) return null;
                try {
                    return EffekseerModelLoader.loadAsset(bytes);
                } catch (RuntimeException e) {
                    return null;
                }
            }

            @Override
            public EffekseerCurveLoader.@Nullable ParsedCurve resolveCurve(String relativePath) {
                byte[] bytes = readBytes(resolveResourceId(ns, parentDir, effekDir, lumenDir, relativePath));
                if (bytes == null) return null;
                try {
                    return EffekseerCurveLoader.parse(bytes);
                } catch (RuntimeException e) {
                    return null;
                }
            }

            @Override
            public EffekseerMaterialInspector.@Nullable MaterialInfo resolveMaterial(String relativePath) {
                byte[] bytes = readBytes(resolveResourceId(ns, parentDir, effekDir, lumenDir, relativePath));
                if (bytes == null) return null;
                try {
                    return EffekseerMaterialInspector.inspect(bytes);
                } catch (RuntimeException e) {
                    return null;
                }
            }
        };
    }

    private byte @Nullable [] readBytes(@Nullable Identifier id) {
        if (id == null) return null;
        Optional<Resource> res = resources.getResource(id);
        if (res.isEmpty()) return null;
        try (var in = res.get().open()) {
            return in.readAllBytes();
        } catch (IOException e) {
            return null;
        }
    }

    private @Nullable Identifier resolveResourceId(
            String namespace,
            String parentDir,
            String effekDir,
            String lumenDir,
            String relativePath
    ) {
        if (relativePath == null || relativePath.isBlank()) return null;
        List<String> candidates = new ArrayList<>(8);
        addCandidate(candidates, EffekseerBinaryReader.normalizeRelativePath(parentDir, relativePath));
        addCandidate(candidates, EffekseerBinaryReader.normalizeRelativePath(effekDir, relativePath));
        addCandidate(candidates, EffekseerBinaryReader.normalizeRelativePath(lumenDir, relativePath));
        addCandidate(candidates, EffekseerBinaryReader.normalizeRelativePath("", relativePath));
        addCandidate(candidates, EffekseerBinaryReader.normalizeRelativePath("textures", relativePath));

        for (String path : candidates) {
            Identifier direct = tryValidId(namespace, path);
            if (direct != null && resources.getResource(direct).isPresent()) return direct;
            String safe = EffekseerBinaryReader.toMinecraftSafePath(path);
            if (!safe.equals(path)) {
                Identifier lowered = tryValidId(namespace, safe);
                if (lowered != null && resources.getResource(lowered).isPresent()) return lowered;
            }
        }

        // Case-insensitive & basename fallback within the same namespace
        Map<String, Identifier> index = indexNamespace(namespace);
        for (String path : candidates) {
            Identifier match = index.get(path.toLowerCase(Locale.ROOT));
            if (match != null) return match;
        }
        String normRel = EffekseerBinaryReader.normalizeRelativePath("", relativePath).toLowerCase(Locale.ROOT);
        int lastSlash = normRel.lastIndexOf('/');
        String fileName = lastSlash >= 0 ? normRel.substring(lastSlash + 1) : normRel;
        if (!fileName.isEmpty()) {
            for (var entry : index.entrySet()) {
                if (entry.getKey().endsWith("/" + fileName) || entry.getKey().equals(fileName)) {
                    return entry.getValue();
                }
            }
        }
        return null;
    }

    private Map<String, Identifier> indexNamespace(String namespace) {
        return lowerIndexByNamespace.computeIfAbsent(namespace, ns -> {
            Map<String, Identifier> map = new HashMap<>();
            scanRoot(ns, "effeks", map);
            scanRoot(ns, "lumenfx", map);
            scanRoot(ns, "textures", map);
            return map;
        });
    }

    private void scanRoot(String namespace, String root, Map<String, Identifier> out) {
        for (Identifier id : resources.listResources(root, id -> id.getNamespace().equals(namespace)).keySet()) {
            out.putIfAbsent(id.getPath().toLowerCase(Locale.ROOT), id);
        }
    }

    private static void addCandidate(List<String> list, String candidate) {
        if (candidate != null && !candidate.isEmpty() && !list.contains(candidate)) {
            list.add(candidate);
        }
    }

    private static @Nullable Identifier tryValidId(String namespace, String path) {
        try {
            return Identifier.fromNamespaceAndPath(namespace, path);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
