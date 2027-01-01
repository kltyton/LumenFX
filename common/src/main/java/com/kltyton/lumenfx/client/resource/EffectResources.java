package com.kltyton.lumenfx.client.resource;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.kltyton.lumenfx.api.client.groom.NiagaraGroomAsset;
import com.kltyton.lumenfx.api.client.material.MaterialSlotOverlayProfile;
import com.kltyton.lumenfx.api.client.parameter.NiagaraRuntimeVirtualTexture.Material;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTextureDefinition;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePlacement;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePrimitive.Settings;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantMaterialBridge;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantTextureSetLoader;
import com.kltyton.lumenfx.client.playback.EffectTeardown;
import com.kltyton.lumenfx.client.render.compute.RenderUploadBatch;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.render.diagnostic.MaterialTrace;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuMeshSorting;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteSorting;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.kltyton.lumenfx.client.render.texture.target.TextureMipPrograms;
import com.kltyton.lumenfx.client.resource.effekseer.EffekseerResourceResolver;
import com.kltyton.lumenfx.client.resource.light.DirectionalShadowResources;
import com.kltyton.lumenfx.client.resource.light.SceneIndirectLightingJson;
import com.kltyton.lumenfx.client.resource.light.SkyLightReflectionResources;
import com.kltyton.lumenfx.client.resource.light.VolumetricLightmapResources;
import com.kltyton.lumenfx.client.resource.mesh.SkeletalMeshAssetLoader;
import com.kltyton.lumenfx.client.resource.mesh.SkeletalMeshStreaming;
import com.kltyton.lumenfx.client.resource.niagara.cache.NiagaraSimCacheLoader;
import com.kltyton.lumenfx.client.resource.niagara.groom.NiagaraGroomAssetLoader;
import com.kltyton.lumenfx.client.resource.niagara.splat.NiagaraGaussianSplatLoader;
import com.kltyton.lumenfx.client.resource.niagara.texture.NiagaraTextureResources;
import com.kltyton.lumenfx.client.resource.niagara.volume.NiagaraVolumeCacheLoader;
import com.kltyton.lumenfx.client.resource.shader.NiagaraShaderResources;
import com.kltyton.lumenfx.client.resource.shader.PreparedFogIntegration;
import com.kltyton.lumenfx.client.resource.shader.PreparedNaniteMaterials;
import com.kltyton.lumenfx.client.resource.shader.PreparedNaniteVertexMaterial;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraDrawShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraGaussianSplatShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraIdShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraMeshSceneShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraNaniteShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraSortShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraStatelessShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedRuntimeVirtualTextureShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedShadingEnergyShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedTextureMipShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedVolumeMaterial;
import com.kltyton.lumenfx.client.resource.shader.ShaderResourceFiles;
import com.kltyton.lumenfx.client.resource.texture.EffectTexture;
import com.kltyton.lumenfx.client.resource.texture.EffectTextureLoader;
import com.kltyton.lumenfx.client.resource.texture.EffectTextures;
import com.kltyton.lumenfx.client.resource.texture.PreparedTexture;
import com.kltyton.lumenfx.client.resource.texture.TextureMetadata;
import com.kltyton.lumenfx.client.resource.texture.TextureSourceBatch;
import com.kltyton.lumenfx.client.resource.texture.VanillaTextureWarmup;
import com.kltyton.lumenfx.client.resource.texture.energy.ShadingEnergyTable;
import com.kltyton.lumenfx.client.resource.texture.energy.SimpleVolumeLookup;
import com.kltyton.lumenfx.client.resource.texture.lighting.BlueNoiseTextures;
import com.kltyton.lumenfx.client.resource.texture.lighting.PerlinNoiseTextures;
import com.kltyton.lumenfx.client.resource.texture.specular.SpecularProfiles;
import com.kltyton.lumenfx.client.resource.texture.splat.GaussianSplatLutTextures;
import com.kltyton.lumenfx.client.resource.texture.subsurface.SubsurfaceProfiles;
import com.kltyton.lumenfx.client.resource.texture.target.RenderTargetTexture;
import com.kltyton.lumenfx.client.resource.texture.target.RenderTargetTextureDefinition;
import com.kltyton.lumenfx.client.resource.texture.toon.ToonProfiles;
import com.kltyton.lumenfx.client.resource.texture.virtual.VirtualTextureResources;
import com.kltyton.lumenfx.client.resource.texture.virtual.VirtualTextureTileSource;
import com.kltyton.lumenfx.client.resource.volume.SparseVolumeTextureLoader;
import com.kltyton.lumenfx.client.simulation.niagara.curve.NativeCurveSampler;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.asset.EffectJsonFields;
import com.kltyton.lumenfx.effect.asset.VectorFieldLoader;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerEffectMapper;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage;
import com.kltyton.lumenfx.effect.asset.fx.FxEffectMapper;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshStreaming;
import com.kltyton.lumenfx.effect.asset.unity.UnityShapeTextureLoader;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetNiagaraMapper;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetPackage;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.cache.NiagaraSimulationCache;
import com.kltyton.lumenfx.effect.niagara.interfaces.splat.NiagaraGaussianSplatAsset;
import com.kltyton.lumenfx.effect.niagara.interfaces.volume.NiagaraVolumeCacheAsset;
import com.kltyton.lumenfx.effect.noise.VectorFieldVolume;
import com.kltyton.lumenfx.effect.render.fog.VolumetricFog;
import com.kltyton.lumenfx.effect.render.mesh.MeshRendererSettings;
import com.kltyton.lumenfx.effect.render.mesh.SkeletalMeshAsset;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import com.kltyton.lumenfx.effect.render.volume.SparseVolumeTextureAsset;
import com.kltyton.lumenfx.effect.unity.UnityShapeTexture;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenVulkanBridge;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

public final class EffectResources extends RenderReloadListener<EffectResources.Prepared> {
    private static final Logger LOGGER = LoggerFactory.getLogger(EffectResources.class);
    // Repeated 128- and 256-pixel effect maps often have sub-MiB mip chains.
    // Keep tiny maps off the digest and comparison path.
    private static final long MIN_SHARED_NATIVE_MIP_BYTES = 64L << 10;
    private static final FileToIdConverter EFFECT_FILES = FileToIdConverter.json("lumenfx/effects");
    private static final FileToIdConverter UASSET_EFFECT_FILES = new FileToIdConverter("lumenfx/effects", ".uasset");
    private static final FileToIdConverter LUMEN_EFKEFC_FILES = new FileToIdConverter("lumenfx/effects", ".efkefc");
    private static final FileToIdConverter LUMEN_EFK_FILES = new FileToIdConverter("lumenfx/effects", ".efk");
    private static final FileToIdConverter AAA_EFKEFC_FILES = new FileToIdConverter("effeks", ".efkefc");
    private static final FileToIdConverter AAA_EFK_FILES = new FileToIdConverter("effeks", ".efk");
    private static final FileToIdConverter FX_ARCHIVE_FILES = new FileToIdConverter("fx", ".fx");
    private static final FileToIdConverter LUMEN_FX_ARCHIVE_FILES = new FileToIdConverter("lumenfx/effects", ".fx");

    private enum EffectSourceKind { JSON, UNREAL_UASSET, EFFEKSEER, FX_ARCHIVE }

    private record EffectEntry(Identifier file, Identifier effectId, Resource resource, EffectSourceKind kind) { }

    public static @Nullable JsonObject jsonObject(@Nullable JsonObject parent, String key) {
        return EffectJsonFields.jsonObject(parent, key);
    }

    public static @Nullable JsonArray jsonArray(@Nullable JsonObject parent, String key) {
        return EffectJsonFields.jsonArray(parent, key);
    }

    public static @Nullable String jsonString(@Nullable JsonObject parent, String key) {
        return EffectJsonFields.jsonString(parent, key);
    }

    protected record Prepared(Map<Identifier, EffectDefinition> definitions,
                            Map<Identifier, PreparedTexture> textures, Map<Identifier, ShadingEnergyTable> shadingEnergy,
                            PreparedFogIntegration fogIntegration,
                            Map<Identifier, PreparedNiagaraShaders> niagaraShaders, PreparedNiagaraDrawShaders niagaraDrawShaders,
                            PreparedNiagaraSortShaders niagaraSortShaders, PreparedNiagaraIdShaders niagaraIdShaders,
                            PreparedNiagaraMeshSceneShaders meshSceneShaders, PreparedNiagaraStatelessShaders statelessShaders,
                            PreparedNiagaraNaniteShaders naniteShaders,
                            @Nullable PreparedNiagaraGaussianSplatShaders gaussianSplatShaders,
                            PreparedNaniteMaterials naniteMaterials,
                            Map<Identifier, RenderTargetTextureDefinition> textureTargets,
                            Map<Identifier, EffectTextureLoader.PreparedArrayTarget> arrayTargets,
                            Map<Identifier, EffectTextureLoader.PreparedCubeTarget> cubeTargets,
                            Map<Identifier, EffectTextureLoader.PreparedVolumeTarget> volumeTargets, PreparedTextureMipShaders textureMips,
                            Map<Identifier, PreparedVolumeMaterial> volumeMaterials,
                            VirtualTextureResources virtualTextures, @Nullable PreparedShadingEnergyShaders shadingEnergyShaders,
                            SubsurfaceProfiles subsurfaceProfiles, SpecularProfiles specularProfiles, ToonProfiles toonProfiles,
                            StaticMeshStreaming meshStreaming, SkeletalMeshStreaming skeletalMeshStreaming,
                            PrewarmPriorityRegistry.ResourceDeclarations prewarmPriorities,
                            TexturePrepareTrace textureTrace,
                            List<EffectLoadFailureNotifier.Failure> failures) {
        protected Prepared {
            // The render-thread apply phase consumes each prepared image exactly once.
            // Keep this map mutable so uploaded CPU mip storage can be dereferenced per image.
            textures = new LinkedHashMap<>(textures);
        }
    }

    @Override
    protected Prepared prepare(ResourceManager resources, ProfilerFiller profiler) {
        Map<Identifier, EffectDefinition> result = new HashMap<>();
        List<EffectLoadFailureNotifier.Failure> failures = new ArrayList<>();
        Map<Identifier, DirectionalShadowResources.Asset> directionalShadows = new HashMap<>();
        Map<Identifier, VolumetricLightmapResources.Asset> volumetricLightmaps = new HashMap<>();
        Map<Identifier, SkyLightReflectionResources.Asset> skyReflections = new HashMap<>();
        Map<Identifier, PreparedTexture> reflectionCaptureArrays = new HashMap<>();
        Map<Identifier, VectorFieldVolume> fields = new HashMap<>();
        Map<Identifier, StaticMeshAsset> meshes = new HashMap<>();
        Map<Identifier, UnityShapeTexture.Pixels> shapeTextures = new HashMap<>();
        Map<Identifier, SkeletalMeshAsset> skeletal = new HashMap<>();
        Map<Identifier, NiagaraSimulationCache> caches = new HashMap<>();
        Map<Identifier, SparseVolumeTextureAsset> sparseVolumes = new HashMap<>();
        Map<Identifier, NiagaraVolumeCacheAsset> volumeCaches = new HashMap<>();
        Map<Identifier, NiagaraGroomAsset> grooms = new HashMap<>();
        Map<Identifier, NiagaraGaussianSplatAsset> gaussianSplats = new HashMap<>();
        Map<Identifier, PreparedVolumeMaterial> volumeMaterials = new HashMap<>();
        Map<Identifier, PreparedNaniteVertexMaterial> naniteVertexMaterials = new HashMap<>();
        Map<Identifier, ShaderProgram> naniteRasterMaterials = new HashMap<>();
        Map<Identifier, StaticMeshGeometry> meshGeometry = new HashMap<>();
        var meshStreaming = new StaticMeshStreaming();
        var skeletalMeshStreaming = new SkeletalMeshStreaming();
        Map<Identifier, VirtualTextureTileSource> sharedVirtualTextures = new HashMap<>();
        Map<Identifier, Map<String, VirtualTextureTileSource>> virtualTextures = new HashMap<>();
        Map<Identifier, Map<String, RuntimeVirtualTextureDefinition>> runtimeTextures = new HashMap<>();
        Map<Identifier, Map<String, RuntimeVirtualTexturePlacement>> runtimePlacements = new HashMap<>();
        Map<Identifier, Map<String, Settings>> runtimePrimitives = new HashMap<>();
        List<EffectEntry> effectEntries = new ArrayList<>();
        Set<Identifier> seenEffectIds = new LinkedHashSet<>();
        for (var entry : EFFECT_FILES.listMatchingResources(resources).entrySet()) {
            Identifier effectId = EFFECT_FILES.fileToId(entry.getKey());
            seenEffectIds.add(effectId);
            effectEntries.add(new EffectEntry(entry.getKey(), effectId, entry.getValue(), EffectSourceKind.JSON));
        }
        for (var entry : UASSET_EFFECT_FILES.listMatchingResources(resources).entrySet()) {
            Identifier effectId = UASSET_EFFECT_FILES.fileToId(entry.getKey());
            if (seenEffectIds.add(effectId)) {
                effectEntries.add(new EffectEntry(entry.getKey(), effectId, entry.getValue(), EffectSourceKind.UNREAL_UASSET));
            }
        }
        for (FileToIdConverter efkConverter : List.of(LUMEN_EFKEFC_FILES, AAA_EFKEFC_FILES, LUMEN_EFK_FILES, AAA_EFK_FILES)) {
            for (var entry : efkConverter.listMatchingResources(resources).entrySet()) {
                Identifier effectId = efkConverter.fileToId(entry.getKey());
                if (seenEffectIds.add(effectId)) {
                    effectEntries.add(new EffectEntry(entry.getKey(), effectId, entry.getValue(), EffectSourceKind.EFFEKSEER));
                }
            }
        }
        for (FileToIdConverter fxConverter : List.of(LUMEN_FX_ARCHIVE_FILES, FX_ARCHIVE_FILES)) {
            for (var entry : fxConverter.listMatchingResources(resources).entrySet()) {
                Identifier effectId = fxConverter.fileToId(entry.getKey());
                if (seenEffectIds.add(effectId)) {
                    effectEntries.add(new EffectEntry(entry.getKey(), effectId, entry.getValue(), EffectSourceKind.FX_ARCHIVE));
                }
            }
        }
        EffekseerResourceResolver effekseerResolver = null;
        for (EffectEntry entry : effectEntries) {
            Identifier file = entry.file();
            Identifier effect = entry.effectId();
            try {
                JsonObject json;
                if (entry.kind() == EffectSourceKind.UNREAL_UASSET) {
                    byte[] uassetBytes;
                    try (var in = entry.resource().open()) {
                        uassetBytes = in.readAllBytes();
                    }
                    byte[] uexpBytes = null;
                    String filePath = file.getPath();
                    if (filePath.endsWith(".uasset")) {
                        Identifier uexpId = Identifier.fromNamespaceAndPath(file.getNamespace(),
                                filePath.substring(0, filePath.length() - ".uasset".length()) + ".uexp");
                        var uexpRes = resources.getResource(uexpId);
                        if (uexpRes.isPresent()) {
                            try (var in = uexpRes.get().open()) {
                                uexpBytes = in.readAllBytes();
                            }
                        }
                    }
                    UAssetPackage pkg = UAssetPackage.parse(uassetBytes, uexpBytes);
                    UAssetNiagaraMapper.MappedEffect mapped = UAssetNiagaraMapper.map(pkg, effect.getPath());
                    for (String warning : mapped.warnings()) {
                        LOGGER.warn("LumenFX UAsset mapping notice for {} ({}): {}", effect, file, warning);
                    }
                    json = mapped.effectJson();
                } else if (entry.kind() == EffectSourceKind.EFFEKSEER) {
                    byte[] efkBytes;
                    try (var in = entry.resource().open()) {
                        efkBytes = in.readAllBytes();
                    }
                    if (effekseerResolver == null) {
                        effekseerResolver = new EffekseerResourceResolver(resources);
                    }
                    EffekseerPackage pkg = EffekseerPackage.parse(efkBytes);
                    EffekseerEffectMapper.MappedEffect mapped = EffekseerEffectMapper.map(
                            pkg, effect.getPath(), effekseerResolver.forEffect(file, effect));
                    for (String warning : mapped.warnings()) {
                        LOGGER.warn("LumenFX Effekseer mapping notice for {} ({}): {}", effect, file, warning);
                    }
                    meshes.putAll(mapped.inlineMeshes());
                    json = mapped.effectJson();
                } else if (entry.kind() == EffectSourceKind.FX_ARCHIVE) {
                    FxEffectMapper.MappedEffect mapped;
                    try (var in = entry.resource().open()) {
                        mapped = FxEffectMapper.mapStream(in, effect.getPath());
                    }
                    for (String warning : mapped.warnings()) {
                        LOGGER.warn("LumenFX .fx archive mapping notice for {} ({}): {}", effect, file, warning);
                    }
                    json = mapped.effectJson();
                } else {
                    try (var reader = entry.resource().openAsReader()) {
                        json = JsonParser.parseReader(reader).getAsJsonObject();
                    }
                }
                resolveVibrantTextureSets(resources, json);
                Map<Identifier, DirectionalShadowResources.Asset> effectDirectionalShadows = new HashMap<>();
                Map<Identifier, VolumetricLightmapResources.Asset> effectVolumetricLightmaps = new HashMap<>();
                Map<Identifier, SkyLightReflectionResources.Asset> effectSkyReflections = new HashMap<>();
                Map<Identifier, PreparedTexture> effectReflectionCaptureArrays = new HashMap<>();
                DirectionalShadowResources.prepare(resources, json, effectDirectionalShadows);
                SceneIndirectLightingJson.prepare(resources, json, effectVolumetricLightmaps, effectSkyReflections, effectReflectionCaptureArrays);
                var virtualAssets = VirtualTextureResources.prepare(resources, json, sharedVirtualTextures);
                var runtimeAssets = VirtualTextureResources.prepareRuntime(json);
                var placements = VirtualTextureResources.preparePlacements(json);
                var primitives = VirtualTextureResources.preparePrimitives(json);
                long definitionStart = MaterialTrace.start(effect);
                EffectDefinition definition = EffectJson.read(json,
                        id -> fields.computeIfAbsent(id, key -> VectorFieldLoader.load(resources, key)),
                        id -> meshes.computeIfAbsent(id, key -> StaticMeshAssetLoader.load(resources, key,
                                geometry -> meshGeometry.computeIfAbsent(geometry, value -> StaticMeshGeometryLoader.load(resources, value)),
                                meshStreaming)),
                        id -> skeletal.computeIfAbsent(id, key -> SkeletalMeshAssetLoader.load(resources, key, skeletalMeshStreaming)),
                        id -> caches.computeIfAbsent(id, key -> {
                            try { return NiagaraSimCacheLoader.load(resources, key); }
                            catch (IOException failure) { throw new UncheckedIOException(failure); }
                        }), id -> sparseVolumes.computeIfAbsent(id, key -> SparseVolumeTextureLoader.load(resources, key)),
                        id -> volumeCaches.computeIfAbsent(id, key -> NiagaraVolumeCacheLoader.load(resources, key)),
                        id -> grooms.computeIfAbsent(id, key -> NiagaraGroomAssetLoader.load(resources, key)),
                        id -> shapeTextures.computeIfAbsent(id, key -> UnityShapeTextureLoader.load(resources, key)),
                        id -> gaussianSplats.computeIfAbsent(id, key -> NiagaraGaussianSplatLoader.load(resources, key)));
                if (definition.niagara() != null) NativeCurveSampler.prepare(definition.niagara());
                MaterialTrace.finish("definition.prepare", effect, definitionStart);
                Map<Identifier, PreparedVolumeMaterial> effectVolumeMaterials = new HashMap<>();
                Map<Identifier, PreparedNaniteVertexMaterial> effectNaniteVertexMaterials = new HashMap<>();
                Map<Identifier, ShaderProgram> effectNaniteRasterMaterials = new HashMap<>();
                for (var material : definition.materials().values()) {
                    for (Identifier texture : material.textures().values()) {
                        if (!PerlinNoiseTextures.contains(texture) && resources.getResource(texture).isEmpty())
                            throw new IllegalArgumentException("Missing effect texture " + texture);
                    }
                    Identifier shader = Identifier.fromNamespaceAndPath(material.fragmentShader().getNamespace(),
                            "shaders/" + material.fragmentShader().getPath() + ".fsh");
                    var materialId = material.fragmentShader();
                    Identifier volumeShader = Identifier.fromNamespaceAndPath(materialId.getNamespace(),
                            "shaders/" + materialId.getPath() + ".volume.json");
                    if (ShaderResourceFiles.exists(resources, volumeShader)) {
                        if (!volumeMaterials.containsKey(materialId) && !effectVolumeMaterials.containsKey(materialId))
                            effectVolumeMaterials.put(materialId, PreparedVolumeMaterial.prepare(
                                    resources, materialId, key -> sparseVolumes.computeIfAbsent(key,
                                            id -> SparseVolumeTextureLoader.load(resources, id))));
                    } else if (!LumenLegacyFragmentShaders.isCustomShader(materialId)
                            && resources.getResource(shader).isEmpty())
                        throw new IllegalArgumentException("Missing effect fragment shader " + shader);
                    if (material.vertexMaterial() != null) {
                        Identifier vertex = material.vertexMaterial().shader();
                        Identifier source = Identifier.fromNamespaceAndPath(vertex.getNamespace(), "shaders/" + vertex.getPath() + ".vsh");
                        if (resources.getResource(source).isEmpty())
                            throw new IllegalArgumentException("Missing effect vertex material " + source);
                        var nanite = material.vertexMaterial().naniteShader();
                        if (nanite != null) {
                            var prepared = naniteVertexMaterials.get(nanite);
                            if (prepared == null) prepared = effectNaniteVertexMaterials.get(nanite);
                            if (prepared == null) {
                                prepared = PreparedNaniteVertexMaterial.prepare(resources, nanite);
                                effectNaniteVertexMaterials.put(nanite, prepared);
                            }
                            if (!prepared.interpolatorWidths().equals(material.vertexMaterial().naniteInterpolatorWidths()))
                                throw new IllegalArgumentException("Nanite material interpolation layout differs from its shader: " + nanite);
                        }
                    }
                    var raster = PreparedNaniteMaterials.prepareRaster(resources, material.fragmentShader());
                    if (raster != null) effectNaniteRasterMaterials.putIfAbsent(material.fragmentShader(), raster);
                }
                directionalShadows.putAll(effectDirectionalShadows);
                volumetricLightmaps.putAll(effectVolumetricLightmaps);
                skyReflections.putAll(effectSkyReflections);
                reflectionCaptureArrays.putAll(effectReflectionCaptureArrays);
                if (!virtualAssets.isEmpty()) virtualTextures.put(effect, virtualAssets);
                if (!runtimeAssets.isEmpty()) runtimeTextures.put(effect, runtimeAssets);
                if (!placements.isEmpty()) runtimePlacements.put(effect, placements);
                if (!primitives.isEmpty()) runtimePrimitives.put(effect, primitives);
                volumeMaterials.putAll(effectVolumeMaterials);
                naniteVertexMaterials.putAll(effectNaniteVertexMaterials);
                effectNaniteRasterMaterials.forEach(naniteRasterMaterials::putIfAbsent);
                result.put(effect, definition);
            } catch (IOException | RuntimeException error) {
                String reason = EffectLoadFailureNotifier.summarize(error);
                LOGGER.error("Rejected invalid LumenFX effect {} ({}): {}", effect, file, reason, error);
                failures.add(new EffectLoadFailureNotifier.Failure(effect, file, reason));
            }
        }
        if (!volumeMaterials.isEmpty()) {
            try {
                volumeMaterials.put(PreparedVolumeMaterial.PRESHADING_PROGRAM, PreparedVolumeMaterial.prepare(resources,
                        PreparedVolumeMaterial.PRESHADING_PROGRAM,
                        id -> sparseVolumes.computeIfAbsent(id, key -> SparseVolumeTextureLoader.load(resources, key))));
            } catch (IOException failure) {
                throw new UncheckedIOException("Cannot prepare the canonical Niagara volume shader", failure);
            }
        }

        Set<Identifier> textureIds = new LinkedHashSet<>();
        if (result.values().stream().flatMap(effect -> effect.materials().values().stream())
                .anyMatch(material -> (material.particleLightingFeatures() & MaterialDefinition.PREINTEGRATED_SKIN) != 0))
            textureIds.add(ShadingEnergyTable.PREINTEGRATED_SKIN);
        Set<Identifier> interfaceTextures = new LinkedHashSet<>();
        Set<Identifier> fontTextures = new LinkedHashSet<>();
        Set<String> profilePaths = new LinkedHashSet<>();
        Set<String> toonProfilePaths = new LinkedHashSet<>();
        Set<String> specularProfilePaths = new LinkedHashSet<>();
        for (EffectDefinition definition : result.values()) {
            for (var pages : definition.materialFonts().values()) fontTextures.addAll(pages.values());
            for (var material : definition.materials().values()) {
                textureIds.addAll(material.textures().values());
                fontTextures.addAll(material.instanceParameters().parentFontPages().values());
                if (material.subsurfaceProfile() != null) profilePaths.add(material.subsurfaceProfile());
                profilePaths.addAll(material.slabSubsurfaceProfiles());
                if ((material.particleLightingFeatures() & MaterialDefinition.SUBSTRATE_DIFFUSION) != 0) profilePaths.add("");
                specularProfilePaths.addAll(material.specularProfiles());
                toonProfilePaths.addAll(material.toonProfiles());
            }
        }
        for (EffectDefinition definition : result.values())
            interfaceTextures.addAll(NiagaraTextureResources.collect(definition));
        textureIds.addAll(interfaceTextures);
        textureIds.addAll(fontTextures);
        Map<Identifier, PreparedTexture> textures = new LinkedHashMap<>(reflectionCaptureArrays);
        skyReflections.values().forEach(value -> {
            textures.put(value.cube().id(), value.cube());
            var gf = value.preintegrated();
            if (gf != null) textures.put(gf.id(), gf);
        });
        directionalShadows.forEach((id, value) -> textures.put(id, value.texture()));
        volumetricLightmaps.values().forEach(value -> value.textures().forEach(texture -> textures.put(texture.id(), texture)));
        Map<Identifier, RenderTargetTextureDefinition> targets = new LinkedHashMap<>();
        Map<Identifier, EffectTextureLoader.PreparedArrayTarget> arrayTargets = new LinkedHashMap<>();
        Map<Identifier, EffectTextureLoader.PreparedCubeTarget> cubeTargets = new LinkedHashMap<>();
        Map<Identifier, EffectTextureLoader.PreparedVolumeTarget> volumeTargets = new LinkedHashMap<>();
        List<Identifier> ordinaryTextures = new ArrayList<>();
        for (Identifier texture : textureIds) {
            try {
                var noiseLookup = PerlinNoiseTextures.prepare(texture);
                if (noiseLookup != null) {
                    textures.put(texture, noiseLookup);
                    continue;
                }
                if (texture.equals(SimpleVolumeLookup.PUNCTUAL)) {
                    var lookup = SimpleVolumeLookup.prepare(texture, resources, 72);
                    if (lookup == null) throw new IllegalArgumentException("Substrate vertical layering requires the native punctual volume lookup: " + texture);
                    textures.put(texture, lookup);
                    continue;
                }
                if (texture.getPath().endsWith(".lfart.json")) {
                    arrayTargets.put(texture, EffectTextureLoader.prepareArrayTarget(texture, resources));
                    continue;
                }
                if (texture.getPath().endsWith(".lfcrt.json")) {
                    cubeTargets.put(texture, EffectTextureLoader.prepareCubeTarget(texture, resources));
                    continue;
                }
                if (texture.getPath().endsWith(".lfvrt.json")) {
                    volumeTargets.put(texture, EffectTextureLoader.prepareVolumeTarget(texture, resources));
                    continue;
                }
                if (texture.getPath().endsWith(".lfrt.json")) {
                    targets.put(texture, RenderTargetTextureDefinition.read(resources, texture));
                    continue;
                }
                ordinaryTextures.add(texture);
            } catch (RuntimeException error) {
                String reason = EffectLoadFailureNotifier.summarize(error);
                rejectEffectsUsingTexture(texture, reason, error, result, virtualTextures, runtimeTextures,
                        runtimePlacements, runtimePrimitives, failures);
            }
        }
        TexturePrepareTrace textureTrace = TexturePrepareTrace.begin();
        if (textureTrace != null) textureTrace.expected(ordinaryTextures.size());
        List<TexturePrepareResult> ordinaryPrepared = prepareOrdinaryTextures(ordinaryTextures, resources, textureTrace);
        for (int i = 0; i < ordinaryTextures.size(); i++) {
            Identifier texture = ordinaryTextures.get(i);
            try {
                TexturePrepareResult prepareResult = ordinaryPrepared.get(i);
                if (prepareResult.failure() != null) rethrowTexturePrepareFailure(prepareResult.failure());
                PreparedTexture prepared = prepareResult.texture();
                if (prepared == null && texture.equals(ShadingEnergyTable.PREINTEGRATED_SKIN))
                    throw new IllegalArgumentException("Preintegrated Skin requires its native BRDF texture: " + texture);
                if (prepared == null && fontTextures.contains(texture))
                    throw new IllegalArgumentException("Offline material font requires its source mip metadata: " + texture);
                if (prepared == null && interfaceTextures.contains(texture))
                    throw new IllegalArgumentException("Niagara texture requires its source mip metadata: " + texture);
                if (prepared != null) textures.put(texture, prepared);
            } catch (RuntimeException error) {
                String reason = EffectLoadFailureNotifier.summarize(error);
                rejectEffectsUsingTexture(texture, reason, error, result, virtualTextures, runtimeTextures,
                        runtimePlacements, runtimePrimitives, failures);
            }
        }
        BlueNoiseTextures.prepare(resources, textures);
        GaussianSplatLutTextures.prepare(resources, textures);
        Map<Identifier, ShadingEnergyTable> shadingEnergy = new LinkedHashMap<>();
        for (var entry : resources.listResources(ShadingEnergyTable.DIRECTORY, id -> id.getPath().endsWith(".lfea")).entrySet()) {
            try { shadingEnergy.put(entry.getKey(), ShadingEnergyTable.prepare(entry.getKey(), entry.getValue())); }
            catch (IOException failure) { throw new UncheckedIOException("Cannot read shading energy table " + entry.getKey(), failure); }
        }
        var profiles = result.values().stream().flatMap(effect -> Stream.concat(
                Stream.of(effect.renderSettings()),
                effect.materials().values().stream().map(MaterialDefinition::renderSettings))).toList();
        boolean needsVolume = profiles.stream().anyMatch(profile -> profile.fog() instanceof VolumetricFog);
        Map<Identifier, PreparedNiagaraShaders> niagaraShaders = new LinkedHashMap<>();
        boolean cpuRibbon = false, needsGpuRibbon = false, needsStateless = false, needsGpuStateless = false, needsNeighborQuery = false;
        var niagaraIterator = result.entrySet().iterator();
        while (niagaraIterator.hasNext()) {
            var entry = niagaraIterator.next();
            Identifier effectId = entry.getKey();
            EffectDefinition definition = entry.getValue();
            if (definition.niagara() == null) continue;
            try {
                Map<Identifier, PreparedNiagaraShaders> effectNiagaraShaders = new LinkedHashMap<>();
                boolean effectCpuRibbon = false, effectGpuRibbon = false, effectStateless = false,
                        effectGpuStateless = false, effectNeighborQuery = false;
                for (var emitter : definition.niagara().emitters()) {
                    var simulation = emitter.simulation();
                    boolean gpu = simulation instanceof NiagaraDefinition.GpuSimulation;
                    if (simulation instanceof NiagaraDefinition.StatelessSimulation stateless && stateless.target().equals("GPUComputeSim")) {
                        gpu = true;
                        effectGpuStateless = true;
                        effectStateless |= (stateless.metadataView().get("allowed_features").getAsInt() & 1) != 0;
                    }
                    for (var renderer : emitter.renderers()) {
                        if (!definition.emitters().stream().anyMatch(value -> value.name().equals(renderer.name())
                                && value.renderer() == EmitterDefinition.Renderer.RIBBON)) continue;
                        if (gpu) effectGpuRibbon = true;
                        else if (!(simulation instanceof NiagaraDefinition.DisabledSimulation)) effectCpuRibbon = true;
                    }
                    if (simulation instanceof NiagaraDefinition.GpuSimulation scripted) {
                        var scriptedMeta = scripted.metadataView();
                        for (var item : scriptedMeta.getAsJsonArray("interfaces"))
                            if (item.getAsJsonObject().has("neighbor_query")) effectNeighborQuery = true;
                        Identifier key = Identifier.fromNamespaceAndPath(scripted.hlslSource().getNamespace(), scripted.shaderPipeline());
                        if (!niagaraShaders.containsKey(key) && !effectNiagaraShaders.containsKey(key)) {
                            effectNiagaraShaders.put(key, NiagaraShaderResources.prepare(resources, key.getNamespace(), key.getPath(),
                                    scriptedMeta, emitter.attributes(),
                                    field -> fields.computeIfAbsent(field, value -> VectorFieldLoader.load(resources, value))));
                        }
                    }
                }
                niagaraShaders.putAll(effectNiagaraShaders);
                cpuRibbon |= effectCpuRibbon;
                needsGpuRibbon |= effectGpuRibbon;
                needsStateless |= effectStateless;
                needsGpuStateless |= effectGpuStateless;
                needsNeighborQuery |= effectNeighborQuery;
            } catch (RuntimeException error) {
                String reason = EffectLoadFailureNotifier.summarize(error);
                Identifier file = EFFECT_FILES.idToFile(effectId);
                LOGGER.error("Rejected invalid Niagara LumenFX effect {} ({}): {}", effectId, file, reason, error);
                failures.add(new EffectLoadFailureNotifier.Failure(effectId, file, reason));
                niagaraIterator.remove();
                virtualTextures.remove(effectId);
                runtimeTextures.remove(effectId);
                runtimePlacements.remove(effectId);
                runtimePrimitives.remove(effectId);
            }
        }
        boolean needsMeshScene = result.values().stream().flatMap(effect -> effect.emitters().stream())
                .anyMatch(emitter -> emitter.meshSettings() != null && emitter.meshSettings().sceneTransforms()
                        != MeshRendererSettings.SceneTransforms.LEGACY);
        boolean needsNanite = result.values().stream().flatMap(effect -> effect.emitters().stream())
                .anyMatch(emitter -> emitter.meshSettings() != null && emitter.meshSettings().nanite() != null);
        boolean needsSplat = PreparedNiagaraGaussianSplatShaders.isRequired(result.values());
        boolean loadGpuRibbons = needsGpuRibbon || cpuRibbon && PreparedNiagaraSortShaders.hasRibbonPipelineMetadata(resources);
        boolean loadCpuSort = PreparedNiagaraSortShaders.hasSortPipelines(resources)
                && (NiagaraGpuSpriteSorting.hasCpuSpriteWork(result.values()) || NiagaraGpuMeshSorting.hasCpuMeshWork(result.values()));
        boolean needsGpuUtilities = !niagaraShaders.isEmpty() || needsMeshScene || needsGpuStateless
                || needsNanite || needsSplat || loadGpuRibbons || loadCpuSort;
        var prewarmPriorities = PrewarmPriorityRegistry.loadFromResources(resources);
        return new Prepared(Map.copyOf(result), Map.copyOf(textures), Map.copyOf(shadingEnergy),
                needsVolume ? PreparedFogIntegration.prepare(resources) : null, Map.copyOf(niagaraShaders),
                needsGpuUtilities ? PreparedNiagaraDrawShaders.prepare(resources) : null,
                needsGpuUtilities ? PreparedNiagaraSortShaders.prepare(resources, loadGpuRibbons, needsNeighborQuery) : null,
                needsGpuUtilities ? PreparedNiagaraIdShaders.prepare(resources) : null,
                needsMeshScene ? PreparedNiagaraMeshSceneShaders.prepare(resources) : null,
                needsStateless ? PreparedNiagaraStatelessShaders.prepare(resources) : null,
                needsNanite ? PreparedNiagaraNaniteShaders.prepare(resources) : null,
                needsSplat ? PreparedNiagaraGaussianSplatShaders.prepare(resources) : null,
                new PreparedNaniteMaterials(Map.copyOf(naniteVertexMaterials), Map.copyOf(naniteRasterMaterials)),
                Map.copyOf(targets), Map.copyOf(arrayTargets), Map.copyOf(cubeTargets), Map.copyOf(volumeTargets),
                PreparedTextureMipShaders.prepare(resources), Map.copyOf(volumeMaterials),
                new VirtualTextureResources(virtualTextures, runtimeTextures, runtimePlacements, runtimePrimitives,
                        PreparedRuntimeVirtualTextureShaders.prepare(resources, runtimeTextures.values().stream()
                                .flatMap(values -> values.values().stream())
                                .anyMatch(value -> value.compress() && value.material() != Material.WorldHeight))),
                PreparedShadingEnergyShaders.prepare(resources), SubsurfaceProfiles.prepare(resources, profilePaths),
                SpecularProfiles.prepare(resources, specularProfilePaths), ToonProfiles.prepare(resources, toonProfilePaths),
                meshStreaming, skeletalMeshStreaming, prewarmPriorities, textureTrace, List.copyOf(failures));
    }

    record TexturePrepareResult(PreparedTexture texture, Throwable failure, String nativeFingerprint) {
        TexturePrepareResult(PreparedTexture texture, RuntimeException failure) { this(texture, failure, null); }
    }

    private record IndexedTextureResult(int index, TexturePrepareResult result) { }

    private static List<TexturePrepareResult> prepareOrdinaryTextures(List<Identifier> ids, ResourceManager resources,
            TexturePrepareTrace trace) {
        if (ids.isEmpty()) return List.of();
        ExecutorService workers = Executors.newFixedThreadPool(Math.min(4, ids.size()), task -> {
            Thread thread = new Thread(task, "LumenFX texture prepare");
            thread.setDaemon(true);
            return thread;
        });
        try {
            @SuppressWarnings("unchecked") TexturePrepareResult[] prepared = new TexturePrepareResult[ids.size()];
            Map<String, List<PreparedTexture>> candidates = new HashMap<>();
            var batch = new TextureSourceBatch(resources, ids.size());
            CompletionService<IndexedTextureResult> completions = new ExecutorCompletionService<>(workers);
            int submitted = 0, completed = 0;
            while (submitted < Math.min(4, ids.size())) {
                submitTexturePrepare(completions, submitted, ids.get(submitted), batch, candidates, trace);
                submitted++;
            }
            while (completed < ids.size()) {
                try {
                    var done = completions.take().get();
                    prepared[done.index()] = done.result();
                    completed++;
                    if (submitted < ids.size()) {
                        submitTexturePrepare(completions, submitted, ids.get(submitted), batch, candidates, trace);
                        submitted++;
                    }
                } catch (ExecutionException failure) {
                    rethrowTexturePrepareFailure(failure.getCause());
                }
            }
            return List.of(prepared);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while preparing effect textures", interrupted);
        } finally {
            workers.shutdownNow();
        }
    }

    static void rethrowTexturePrepareFailure(Throwable failure) {
        if (failure instanceof Error error) throw error;
        if (failure instanceof RuntimeException runtime) throw runtime;
        throw new IllegalStateException("Texture preparation failed", failure);
    }

    private static void submitTexturePrepare(CompletionService<IndexedTextureResult> completions, int index, Identifier id,
            TextureSourceBatch batch, Map<String, List<PreparedTexture>> candidates, TexturePrepareTrace trace) {
        long submittedNanos = trace == null ? 0L : System.nanoTime();
        completions.submit(() -> {
            if (trace != null) trace.add(TexturePrepareTrace.Stage.QUEUE_WAIT, submittedNanos);
            long start = MaterialTrace.start(id);
            long prepareStart = trace == null ? 0L : System.nanoTime();
            long itemPrepareStart = prepareStart;
            boolean failed = false;
            long outputBytes = 0;
            PreparedTexture preparedTexture = null;
            String failureMessage = null;
            try {
                preparedTexture = batch.prepare(id, trace);
                if (preparedTexture != null) outputBytes = preparedTexture.mips().stream().mapToLong(ByteBuffer::remaining).sum();
                long dedupStart = trace == null ? 0L : System.nanoTime();
                TexturePrepareResult prepared = shareNativeMipStorage(new TexturePrepareResult(preparedTexture, (RuntimeException) null), candidates, trace);
                if (trace != null) trace.add(TexturePrepareTrace.Stage.DEDUPLICATE, dedupStart);
                return new IndexedTextureResult(index, prepared);
            } catch (RuntimeException failure) {
                failed = true;
                failureMessage = failure.getClass().getSimpleName() + ": " + failure.getMessage();
                return new IndexedTextureResult(index, new TexturePrepareResult(null, failure));
            } catch (Error failure) {
                failed = true;
                throw failure;
            } finally {
                if (trace != null) {
                    trace.add(TexturePrepareTrace.Stage.PREPARE_TOTAL, prepareStart);
                    trace.prepared(outputBytes, failed);
                    trace.item(id, preparedTexture, System.nanoTime() - itemPrepareStart, failed, failureMessage);
                }
                MaterialTrace.finish("texture.prepare", id, start);
            }
        });
    }

    static TexturePrepareResult shareNativeMipStorage(TexturePrepareResult item,
                                                       Map<String, List<PreparedTexture>> candidates) {
        return shareNativeMipStorage(item, candidates, null);
    }

    private static TexturePrepareResult shareNativeMipStorage(TexturePrepareResult item,
            Map<String, List<PreparedTexture>> candidates, TexturePrepareTrace trace) {
        PreparedTexture texture = item.texture();
        if (texture == null || texture.metadata().mipMode() != TextureMetadata.MipMode.NATIVE_BUILD) return item;
        boolean eligible = !texture.array() && !texture.cube() && !texture.cubeArray() && !texture.volume()
                && texture.mips().stream().mapToLong(ByteBuffer::remaining).sum() >= MIN_SHARED_NATIVE_MIP_BYTES;
        if (!eligible) {
            return new TexturePrepareResult(withMipViews(texture, directMipStorage(texture.mips())), item.failure(), item.nativeFingerprint());
        }
        String fingerprint = item.nativeFingerprint() == null ? mipFingerprint(texture.mips()) : item.nativeFingerprint();
        List<PreparedTexture> sameHash;
        synchronized (candidates) {
            sameHash = candidates.computeIfAbsent(fingerprint, ignored -> new ArrayList<>());
        }
        synchronized (sameHash) {
            PreparedTexture match = null;
            for (PreparedTexture candidate : sameHash) {
                if (sameMipBytes(candidate.mips(), texture.mips())) { match = candidate; break; }
            }
            if (trace != null) trace.deduplicated(match != null);
            if (match == null) {
                texture = withMipViews(texture, readOnlyMipViews(directMipStorage(texture.mips())));
                sameHash.add(texture);
            } else {
                texture = withMipViews(texture, readOnlyMipViews(match.mips()));
            }
        }
        return new TexturePrepareResult(texture, null, fingerprint);
    }

    static List<TexturePrepareResult> shareNativeMipStorage(List<TexturePrepareResult> prepared,
            Map<String, List<PreparedTexture>> candidates) {
        return prepared.stream().map(item -> shareNativeMipStorage(item, candidates)).toList();
    }

    private static List<ByteBuffer> readOnlyMipViews(List<ByteBuffer> mips) {
        return mips.stream().map(mip -> mip.asReadOnlyBuffer().order(mip.order())).toList();
    }

    private static List<ByteBuffer> directMipStorage(List<ByteBuffer> mips) {
        return mips.stream().map(mip -> {
            if (mip.isDirect()) return mip;
            ByteBuffer source = mip.duplicate();
            ByteBuffer storage = ByteBuffer.allocateDirect(source.remaining()).order(mip.order());
            storage.put(source).flip();
            return storage;
        }).toList();
    }

    private static PreparedTexture withMipViews(PreparedTexture source, List<ByteBuffer> mips) {
        return new PreparedTexture(source.id(), source.metadata(), mips, source.arrayLayers(), source.cube(),
                source.volumeDepth(), source.volumeAddressZ(), source.cubeArrayLayers());
    }

    private static String mipFingerprint(List<ByteBuffer> mips) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (ByteBuffer mip : mips) {
                ByteBuffer bytes = mip.duplicate();
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.remaining()).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static boolean sameMipBytes(List<ByteBuffer> left, List<ByteBuffer> right) {
        if (left.size() != right.size()) return false;
        for (int i = 0; i < left.size(); i++) {
            ByteBuffer a = left.get(i).duplicate(), b = right.get(i).duplicate();
            if (a.remaining() != b.remaining() || a.mismatch(b) >= 0) return false;
        }
        return true;
    }

    private static void rejectEffectsUsingTexture(
            Identifier failedTexture, String reason, RuntimeException error,
            Map<Identifier, EffectDefinition> result,
            Map<Identifier, Map<String, VirtualTextureTileSource>> virtualTextures,
            Map<Identifier, Map<String, RuntimeVirtualTextureDefinition>> runtimeTextures,
            Map<Identifier, Map<String, RuntimeVirtualTexturePlacement>> runtimePlacements,
            Map<Identifier, Map<String, Settings>> runtimePrimitives,
            List<EffectLoadFailureNotifier.Failure> failures) {
        boolean rejectedAny = false;
        var iterator = result.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (!effectReferencesTexture(entry.getValue(), failedTexture)) continue;
            Identifier effectId = entry.getKey();
            Identifier file = EFFECT_FILES.idToFile(effectId);
            LOGGER.error("Rejected LumenFX effect {} ({}) due to invalid texture {}: {}",
                    effectId, file, failedTexture, reason, error);
            failures.add(new EffectLoadFailureNotifier.Failure(effectId, file, reason));
            iterator.remove();
            virtualTextures.remove(effectId);
            runtimeTextures.remove(effectId);
            runtimePlacements.remove(effectId);
            runtimePrimitives.remove(effectId);
            rejectedAny = true;
        }
        if (!rejectedAny) {
            LOGGER.error("Failed to prepare LumenFX texture {}: {}", failedTexture, reason, error);
            failures.add(new EffectLoadFailureNotifier.Failure(failedTexture, failedTexture, reason));
        }
    }

    private static boolean effectReferencesTexture(EffectDefinition definition, Identifier texture) {
        for (var pages : definition.materialFonts().values()) {
            if (pages.containsValue(texture)) return true;
        }
        for (var material : definition.materials().values()) {
            if (material.textures().containsValue(texture)) return true;
            if (material.instanceParameters().parentFontPages().containsValue(texture)) return true;
        }
        return NiagaraTextureResources.collect(definition).contains(texture);
    }

    @Override
    protected CompletableFuture<Void> apply(Prepared prepared, ResourceManager resources, Executor render,
                                            ReloadTicket ticket, Executor background) {
        LumenGpu.assertOnRenderThread();
        return VfxEngine.INSTANCE.planReload(prepared.definitions(),
                prepared.fogIntegration(), prepared.niagaraShaders(),
                prepared.niagaraDrawShaders(), prepared.niagaraSortShaders(), prepared.niagaraIdShaders(), prepared.meshSceneShaders(), prepared.statelessShaders(), prepared.naniteShaders(), prepared.gaussianSplatShaders(), prepared.naniteMaterials())
                .installStaged(render, new TextureInstallation(prepared, resources, ticket, background))
                .thenCompose(ignored -> VfxEngine.INSTANCE.prewarmReloadMaterials(render, background));
    }

    /** Holds unpublished textures across host frames. Prepared CPU payloads are released per upload. */
    private static final class TextureInstallation extends RenderUploadBatch<VfxEngine.PreparedReload> {
        private final Prepared prepared;
        private final ResourceManager resources;
        private final ReloadTicket ticket;
        private final Map<Identifier, EffectTexture> uploaded = new LinkedHashMap<>();
        private final Map<Identifier, RenderTargetTexture> targets = new LinkedHashMap<>();
        private final ArrayDeque<Runnable> remaining = new ArrayDeque<>();
        private final ArrayDeque<Identifier> vanilla = new ArrayDeque<>();
        private final Executor background;
        private TextureManager vanillaManager;
        private @Nullable VanillaTextureWarmup warmup;
        private final Set<Identifier> preparedTextureIds;
        private final BooleanSupplier nativeUploads;
        private TextureMipPrograms mipPrograms;
        private TextureTransferBatch transfers;
        private boolean published;

        TextureInstallation(Prepared prepared, ResourceManager resources, ReloadTicket ticket, Executor background) {
            super(LumenGpu.getDevice().supportsMaterialReloadPrewarm(), () -> WorldHdrCapture.INSTANCE.renderFrameSequence());
            this.prepared = prepared;
            this.resources = resources;
            this.ticket = ticket;
            this.background = background;
            preparedTextureIds = Set.copyOf(prepared.textures().keySet());
            nativeUploads = TexturePrepareBatch.steps(prepared.textures(), this::upload);
        }

        @Override protected void checkCurrent() {
            ticket.check();
        }

        @Override protected void begin() {
            mipPrograms = new TextureMipPrograms(prepared.textureMips());
            var device = LumenGpu.getDevice();
            if (device.isVulkan())
                transfers = new TextureTransferBatch(() -> LumenVulkanBridge.require().submitTextureTransfers(device));

            prepared.shadingEnergy().forEach((id, energy) -> remaining.addLast(() -> uploaded.put(id, energy.upload())));
            remaining.addLast(() -> {
                EffectTexture atlas = prepared.subsurfaceProfiles().upload();
                if (atlas != null) uploaded.put(SubsurfaceProfiles.ATLAS, atlas);
            });
            remaining.addLast(() -> {
                EffectTexture atlas = prepared.specularProfiles().upload();
                if (atlas != null) uploaded.put(SpecularProfiles.ATLAS, atlas);
            });
            remaining.addLast(() -> {
                EffectTexture atlas = prepared.toonProfiles().upload();
                if (atlas != null) uploaded.put(ToonProfiles.ATLAS, atlas);
            });
            prepared.arrayTargets().forEach((id, value) -> remaining.addLast(() ->
                    uploaded.put(id, EffectTextureLoader.uploadArrayTarget(value))));
            prepared.cubeTargets().forEach((id, value) -> remaining.addLast(() ->
                    uploaded.put(id, EffectTextureLoader.uploadCubeTarget(value))));
            prepared.volumeTargets().forEach((id, value) -> remaining.addLast(() ->
                    uploaded.put(id, EffectTextureLoader.uploadVolumeTarget(value))));
            prepared.textureTargets().forEach((id, value) -> remaining.addLast(() ->
                    targets.put(id, new RenderTargetTexture(id, value, mipPrograms))));
            remaining.addLast(this::enqueueVanilla);
        }

        private void upload(Identifier id, PreparedTexture texture) {
            if (transfers != null) {
                long batchStart = prepared.textureTrace() == null ? 0L : System.nanoTime();
                try { transfers.beforeUpload(texture.mips()); }
                finally {
                    if (prepared.textureTrace() != null)
                        prepared.textureTrace().add(TexturePrepareTrace.Stage.TRANSFER_BATCH, batchStart);
                }
            }
            long uploadStart = MaterialTrace.start(id);
            long traceUploadStart = prepared.textureTrace() == null ? 0L : System.nanoTime();
            try { uploaded.put(id, EffectTextureLoader.upload(texture)); }
            finally {
                if (prepared.textureTrace() != null)
                    prepared.textureTrace().add(TexturePrepareTrace.Stage.UPLOAD, traceUploadStart);
            }
            MaterialTrace.finish("texture.upload", id, uploadStart);
        }

        private void enqueueVanilla() {
            // Assets without a sidecar keep the vanilla TextureManager path.
            var textureManager = Minecraft.getInstance().getTextureManager();
            prepared.definitions().values().stream()
                .flatMap(effect -> effect.materials().values().stream())
                .flatMap(material -> material.textures().values().stream()).distinct()
                .filter(texture -> !preparedTextureIds.contains(texture) && !prepared.textureTargets().containsKey(texture)
                        && !prepared.arrayTargets().containsKey(texture) && !prepared.cubeTargets().containsKey(texture)
                        && !prepared.volumeTargets().containsKey(texture))
                    .forEach(vanilla::addLast);
            vanillaManager = textureManager;
            if (canDefer() && !vanilla.isEmpty() && textureManager instanceof VanillaTextureWarmup.Host host)
                warmup = host.lumenfx$beginImageDecode(resources, background);
            // Warm default MaterialSlotOverlay fallback textures during resource reload to prevent cold first-draw uploads.
            for (Identifier overlayDefault : List.of(
                    MaterialSlotOverlayProfile.DEFAULT_FLAT_NORMAL_MAP,
                    MaterialSlotOverlayProfile.DEFAULT_WHITE_TEXTURE)) {
                remaining.addLast(() -> {
                    if (resources.getResource(overlayDefault).isPresent()) textureManager.getTexture(overlayDefault);
                });
            }
        }

        @Override protected boolean next() {
            if (nativeUploads.getAsBoolean()) return false;
            if (!vanilla.isEmpty()) {
                if (warmup != null && !warmup.ready(vanilla)) return deferCpuStep();
                Identifier texture = vanilla.removeFirst();
                long textureLoadStart = MaterialTrace.start(texture);
                try {
                    if (warmup == null) vanillaManager.getTexture(texture);
                    else warmup.load(texture, () -> vanillaManager.getTexture(texture));
                } finally {
                    MaterialTrace.finish("texture.vanilla_load", texture, textureLoadStart);
                }
            } else {
                Runnable task = remaining.pollFirst();
                if (task != null) task.run();
            }
            return remaining.isEmpty() && vanilla.isEmpty();
        }

        @Override protected void flush() {
            if (transfers == null) return;
            long start = prepared.textureTrace() == null ? 0L : System.nanoTime();
            try { transfers.flush(); }
            finally {
                if (prepared.textureTrace() != null)
                    prepared.textureTrace().add(TexturePrepareTrace.Stage.TRANSFER_BATCH, start);
            }
        }

        @Override protected void publish(VfxEngine.PreparedReload candidate) {
            ticket.beginPublication();
            PrewarmPriorityRegistry.INSTANCE.replaceResourceDeclarations(prepared.prewarmPriorities());
            VfxEngine.ReplacedTextures previous;
            try {
                previous = VfxEngine.INSTANCE.commitReload(candidate, uploaded, targets, mipPrograms,
                        prepared.volumeMaterials(), prepared.virtualTextures(), prepared.shadingEnergyShaders(),
                        prepared.subsurfaceProfiles(), prepared.specularProfiles(), prepared.toonProfiles(), prepared.meshStreaming(), prepared.skeletalMeshStreaming());
            } finally {
                published = candidate.texturesInstalled();
            }
            try (var cleanup = new EffectTeardown()) {
                cleanup.run(() -> VfxEngine.INSTANCE.recordRejectedEffects(prepared.failures()));
                cleanup.run(() -> EffectTextures.releaseReplaced(previous));
            }
            EffectLoadFailureNotifier.notifyFailures(prepared.failures());
        }

        @Override protected void release() {
            remaining.clear();
            vanilla.clear();
            prepared.textures().clear();
            try (var cleanup = new EffectTeardown()) {
                if (warmup != null) cleanup.run(warmup::close);
                if (prepared.textureTrace() != null) cleanup.run(prepared.textureTrace()::finish);
                if (!published) {
                    uploaded.values().forEach(texture -> cleanup.run(texture::close));
                    targets.values().forEach(target -> cleanup.run(target::close));
                    if (mipPrograms != null) cleanup.run(mipPrograms::close);
                }
            }
        }

        @Override protected void closeCandidate(VfxEngine.PreparedReload candidate) {
            candidate.close();
        }
    }

    private static void resolveVibrantTextureSets(ResourceManager resources, JsonObject effectJson) {
        if (!effectJson.has("materials") || !effectJson.get("materials").isJsonObject()) return;
        JsonObject materials = effectJson.getAsJsonObject("materials");
        for (var entry : new ArrayList<>(materials.entrySet())) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject mat = entry.getValue().getAsJsonObject();
            var refEl = mat.has("vibrant_texture_set") ? mat.get("vibrant_texture_set") : mat.get("texture_set");
            if (refEl == null || !refEl.isJsonPrimitive() || !refEl.getAsJsonPrimitive().isString()) continue;
            String rawId = refEl.getAsString().trim();
            if (rawId.isEmpty()) continue;
            Identifier setId = Identifier.parse(rawId.endsWith(".texture_set.json") ? rawId : rawId + ".texture_set.json");
            var resOpt = resources.getResource(setId);
            if (resOpt.isEmpty()) continue;
            try (var reader = resOpt.get().openAsReader()) {
                var parsed = VibrantTextureSetLoader.parse(
                        JsonParser.parseReader(reader).getAsJsonObject());
                materials.add(entry.getKey(),
                        VibrantMaterialBridge.applyToMaterialJson(mat, parsed, setId));
            } catch (Exception ex) {
                LOGGER.warn("Failed to resolve Vibrant texture_set {} for material {}: {}", setId, entry.getKey(), ex.getMessage());
            }
        }
    }
}
