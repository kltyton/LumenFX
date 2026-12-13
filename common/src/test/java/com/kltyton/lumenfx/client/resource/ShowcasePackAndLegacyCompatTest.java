package com.kltyton.lumenfx.client.resource;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.asset.EffectJsonFields;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.effect.curve.ColorFunction;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.effect.asset.fx.FxEffectMapper;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

/**
 * Regression suite covering all real-client blocking findings from runtime-retest-034-7fd6502:
 * Blaze3D transient buffer double-slice prevention, modern VertexFormat column conversion,
 * all 15 official showcase-pack JSON effects + 6 standalone .lfmesh binaries, omitted materials,
 * color stops / RGB, and clean-room .fx NBT archive constant & rising-curve compilation.
 */
final class ShowcasePackAndLegacyCompatTest {

    private static Path resolveShowcaseRoot() {
        Path root = Path.of("../examples/showcase-pack/assets/lumenfx_showcase/lumenfx");
        if (!Files.isDirectory(root)) {
            root = Path.of("examples/showcase-pack/assets/lumenfx_showcase/lumenfx");
        }
        return root;
    }

    private static StaticMeshAsset loadShowcaseMesh(Path showcaseRoot, Map<Identifier, StaticMeshAsset> cache, Identifier id) {
        return cache.computeIfAbsent(id, key -> {
            Path lfmesh = showcaseRoot.resolve("meshes").resolve(key.getPath() + ".lfmesh");
            try {
                byte[] bytes = Files.readAllBytes(lfmesh);
                return StaticMeshAssetLoader.fromGeometry(StaticMeshGeometryLoader.load(bytes, key));
            } catch (IOException e) {
                throw new UncheckedIOException("Failed loading showcase .lfmesh " + lfmesh, e);
            }
        });
    }

    @Test
    void allFifteenOfficialShowcasePackJsonEffectsParseCleanly() throws IOException {
        Path showcaseRoot = resolveShowcaseRoot();
        Path showcaseDir = showcaseRoot.resolve("effects");
        assertTrue(Files.isDirectory(showcaseDir), "Expected showcase-pack effects directory at " + showcaseDir.toAbsolutePath());

        List<Path> jsonFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(showcaseDir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .forEach(jsonFiles::add);
        }
        assertEquals(27, jsonFiles.size(), "Expected all 27 showcase-pack JSON effects");

        Map<Identifier, StaticMeshAsset> meshCache = new HashMap<>();
        for (Path jsonFile : jsonFiles) {
            JsonObject root = JsonParser.parseString(Files.readString(jsonFile, StandardCharsets.UTF_8)).getAsJsonObject();
            EffectDefinition def = assertDoesNotThrow(() -> EffectJson.read(
                    root,
                    id -> null,
                    id -> loadShowcaseMesh(showcaseRoot, meshCache, id),
                    id -> null,
                    id -> null,
                    id -> null,
                    id -> null,
                    id -> null,
                    id -> null,
                    id -> null), "Failed to parse showcase effect " + jsonFile.getFileName());
            assertNotNull(def);
            assertFalse(def.emitters().isEmpty(), "Expected emitters in " + jsonFile.getFileName());
        }
        assertEquals(6, meshCache.size(), "Expected all 6 showcase .lfmesh assets loaded");
        StaticMeshAsset fox = meshCache.get(Identifier.fromNamespaceAndPath("lumenfx_showcase", "hologram_fox"));
        assertNotNull(fox, "Expected hologram_fox static mesh loaded");
        assertTrue(fox.extendedBounds().extent().y > 50.0,
                "Standalone .lfmesh must be converted to XZY cm source space (extent.y in cm), got " + fox.extendedBounds().extent());
        assertTrue(fox.extendedBounds().extent().z > 30.0,
                "Standalone .lfmesh height must map to source Z in cm, got " + fox.extendedBounds().extent());

        // Verify standalone analytic mesh emitter synthesizes uniform depth from width
        JsonObject foxSwarmJson = JsonParser.parseString(
                Files.readString(showcaseDir.resolve("photon/hologram_fox_swarm.json"), StandardCharsets.UTF_8)).getAsJsonObject();
        EffectDefinition foxSwarm = EffectJson.read(foxSwarmJson, id -> null, id -> loadShowcaseMesh(showcaseRoot, meshCache, id),
                id -> null, id -> null, id -> null, id -> null, id -> null, id -> null, id -> null);
        var foxUnity = foxSwarm.unityRenderers().get("holo_fox_0");
        assertNotNull(foxUnity);
        assertNotNull(foxUnity.meshMotion());
        assertEquals(1.25, foxUnity.meshMotion().depth().sample(0.0, 0.5), 1e-4);
    }

    @Test
    void effectJsonAllowsOmittedMaterialsAndColorStopsOrRgb() {
        JsonObject noMaterials = JsonParser.parseString("""
                {
                  "format_version": 1,
                  "emitters": [
                    {
                      "name": "light_without_materials",
                      "renderer": "light",
                      "integrator": "niagara",
                      "light": {},
                      "start_color": [1.0, 0.5, 0.25],
                      "color": {
                        "stops": [
                          {"time": 0.0, "color": [1.0, 0.0, 0.0, 0.0]},
                          {"time": 1.0, "color": [0.0, 1.0, 0.5, 1.0]}
                        ]
                      }
                    }
                  ]
                }
                """).getAsJsonObject();
        EffectDefinition def = EffectJson.read(noMaterials, id -> null, id -> null, id -> null,
                id -> null, id -> null, id -> null, id -> null, id -> null, id -> null);
        assertTrue(def.materials().isEmpty());
        assertEquals(1, def.emitters().size());

        ColorFunction stops = def.emitters().get(0).colorOverLife();
        assertEquals(1.0f, stops.sample(0.0, 0.5).red(), 1e-4f);
        assertEquals(0.0f, stops.sample(0.0, 0.5).alpha(), 1e-4f);
        assertEquals(0.5f, stops.sample(0.5, 0.5).green(), 1e-4f);
        assertEquals(1.0f, stops.sample(1.0, 0.5).alpha(), 1e-4f);

        ColorFunction rgb = EffectJsonFields.color(noMaterials.getAsJsonArray("emitters").get(0).getAsJsonObject(), "start_color");
        ColorFunction.Color sampledRgb = rgb.sample(0.0, 0.5);
        assertEquals(1.0f, sampledRgb.red(), 1e-4f);
        assertEquals(0.5f, sampledRgb.green(), 1e-4f);
        assertEquals(0.25f, sampledRgb.blue(), 1e-4f);
        assertEquals(1.0f, sampledRgb.alpha(), 1e-4f);
    }

    @Test
    void blaze3dVertexFormatPreservesAttributesOffsetsStrideAndColumns() {
        LumenVertexFormat particleFmt = LumenVertexFormat.builder()
                .addAttribute("Position", LumenGpuFormat.RGB32_FLOAT)
                .addAttribute("Color", LumenGpuFormat.RGBA8_UNORM)
                .addAttribute("UV0", LumenGpuFormat.RG32_FLOAT)
                .addAttribute("UV2", LumenGpuFormat.RG16_SINT)
                .addAttribute("Normal", LumenGpuFormat.RGBA8_SNORM)
                .build();
        VertexFormat particleNative = Blaze3dConversions.toNative(particleFmt);
        assertEquals(5, particleNative.getElements().size());
        assertEquals(32, particleNative.getVertexSize());
        assertEquals("Position", particleNative.getElements().get(0).name());
        assertEquals(0, particleNative.getElements().get(0).offset());
        assertEquals("Normal", particleNative.getElements().get(4).name());
        assertEquals(28, particleNative.getElements().get(4).offset());

        LumenVertexFormat instanceFmt = LumenVertexFormat.builder(1)
                .addAttribute("InstanceTransform", LumenGpuFormat.RGBA32_FLOAT, 4)
                .addAttribute("InstanceColor", LumenGpuFormat.RGBA32_FLOAT)
                .addAttribute("InstanceLight", LumenGpuFormat.RG16_SINT)
                .build();
        VertexFormat instanceNative = Blaze3dConversions.toNative(instanceFmt);
        assertEquals(1, instanceNative.getStepRate());
        assertEquals(instanceFmt.getElements().size(), instanceNative.getElements().size());
        assertEquals(instanceFmt.getVertexSize(), instanceNative.getVertexSize());
        for (int i = 0; i < instanceFmt.getElements().size(); i++) {
            assertEquals(instanceFmt.getElements().get(i).name(), instanceNative.getElements().get(i).name());
            assertEquals(instanceFmt.getElements().get(i).offset(), instanceNative.getElements().get(i).offset());
        }

        // Multi-column attribute (4-column mat4) + round-trip
        LumenVertexFormat matFmt = LumenVertexFormat.builder(1)
                .addAttribute("InstanceMat", LumenGpuFormat.RGBA32_FLOAT, 4)
                .build();
        assertEquals(4, matFmt.getElements().size());
        assertEquals(64, matFmt.getVertexSize());
        VertexFormat nativeMat = Blaze3dConversions.toNative(matFmt);
        assertEquals(4, nativeMat.getElements().size());
        assertEquals(64, nativeMat.getVertexSize());
        LumenVertexFormat roundTrip = Blaze3dConversions.fromNative(nativeMat);
        assertEquals(matFmt, roundTrip);
    }

    @Test
    void blaze3dTransientBufferSliceNeverCallsTransientBufferSlice() {
        // 1. Verify LumenGpuBufferSlice preserves nativeHandle across exact and sub-slices without calling buffer.slice()
        com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer throwingLumenBuf = new com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer() {
            @Override public long size() { return 4096L; }
            @Override public int usage() { return USAGE_UNIFORM; }
            @Override public boolean isClosed() { return false; }
            @Override public LumenGpuBufferSlice slice(long offset, long length) {
                throw new IllegalStateException("Cannot slice transient buffer");
            }
            @Override public LumenGpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
                throw new UnsupportedOperationException();
            }
            @Override public void close() { }
        };
        Object sentinelHandle = new Object();
        LumenGpuBufferSlice rootSlice = new LumenGpuBufferSlice(throwingLumenBuf, 256L, 512L, sentinelHandle);
        assertSame(sentinelHandle, rootSlice.nativeHandle());
        LumenGpuBufferSlice subSlice = assertDoesNotThrow(() -> rootSlice.slice(64L, 128L));
        assertSame(sentinelHandle, subSlice.nativeHandle());
        assertEquals(320L, subSlice.offset());
        assertEquals(128L, subSlice.length());

        // 2. On MC 26.3 (RenderPearl), GpuBuffer is an interface: verify real Blaze3dConversions.fromNative/toNative round-trip
        if (GpuBuffer.class.isInterface()) {
            GpuBuffer transientLike = (GpuBuffer) java.lang.reflect.Proxy.newProxyInstance(
                    GpuBuffer.class.getClassLoader(),
                    new Class<?>[]{GpuBuffer.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "size" -> 4096L;
                        case "usage" -> GpuBuffer.USAGE_UNIFORM;
                        case "isClosed" -> false;
                        case "slice" -> throw new IllegalStateException("Cannot slice transient buffer");
                        case "close" -> null;
                        default -> throw new UnsupportedOperationException(method.getName());
                    });
            GpuBufferSlice nativeSlice = new GpuBufferSlice(transientLike, 256L, 512L);
            LumenGpuBufferSlice wrapped = Blaze3dConversions.fromNative(nativeSlice);
            assertNotNull(wrapped);
            assertSame(nativeSlice, Blaze3dConversions.toNative(wrapped));

            LumenGpuBufferSlice sub = wrapped.slice(64L, 128L);
            GpuBufferSlice nativeSub = assertDoesNotThrow(() -> Blaze3dConversions.toNative(sub));
            assertSame(transientLike, nativeSub.buffer());
            assertEquals(320L, nativeSub.offset());
            assertEquals(128L, nativeSub.length());
        }
    }

    @Test
    void fxArchiveConstantAndRisingCurveCompileToNativeEffectDefinition() {
        // 1. Flat short type "particle" + constant emission & startLifetime (ticks -> seconds)
        CompoundTag legacyClean = new CompoundTag();
        legacyClean.putString("type", "particle");
        legacyClean.putString("name", "fx_clean");
        legacyClean.putFloat("duration", 40f);
        legacyClean.putBoolean("looping", true);
        legacyClean.putFloat("emissionRate", 2.0f);
        legacyClean.putFloat("startLifetime", 30f);

        FxNbtArchive.FxScene singleScene = assertDoesNotThrow(() -> FxNbtArchive.parse(legacyClean, "fx_clean"));
        assertEquals(1, singleScene.nodes().size());
        assertEquals("fx_clean", singleScene.nodes().get(0).name());
        assertEquals(2.0, singleScene.nodes().get(0).durationSec(), 1e-6);
        assertTrue(singleScene.nodes().get(0).looping());

        // 2. Rising curve .fx with 4-float segments & nested data/config/emission
        CompoundTag legacyCurve = new CompoundTag();
        legacyCurve.putString("_type", "particle");
        CompoundTag curveData = new CompoundTag();
        curveData.putString("name", "fx_rising_curve");
        CompoundTag cfg = new CompoundTag();
        cfg.putFloat("duration", 60f);
        CompoundTag emission = new CompoundTag();
        CompoundTag risingRate = new CompoundTag();
        risingRate.putFloat("min", 0.5f);
        risingRate.putFloat("max", 4.0f);
        ListTag segments = new ListTag();
        ListTag seg = new ListTag();
        seg.add(FloatTag.valueOf(0.0f));
        seg.add(FloatTag.valueOf(0.1f));
        seg.add(FloatTag.valueOf(1.0f));
        seg.add(FloatTag.valueOf(0.95f));
        segments.add(seg);
        risingRate.put("curves", segments);
        emission.put("emissionRate", risingRate);
        cfg.put("emission", emission);
        curveData.put("config", cfg);
        legacyCurve.put("data", curveData);

        CompoundTag fxRoot = new CompoundTag();
        ListTag fxObjects = new ListTag();
        fxObjects.add(legacyClean);
        fxObjects.add(legacyCurve);
        fxRoot.put("fxObjects", fxObjects);

        FxEffectMapper.MappedEffect mapped = assertDoesNotThrow(() -> FxEffectMapper.mapCompound(fxRoot, "test_fx"));
        assertEquals(2, mapped.mappedEmitterCount());
        EffectDefinition compiled = assertDoesNotThrow(() -> EffectJson.read(
                mapped.effectJson(), id -> null, id -> null, id -> null, id -> null, id -> null,
                id -> null, id -> null, id -> null, id -> null));
        assertEquals(2, compiled.emitters().size());

        var cleanDef = compiled.emitters().get(0);
        assertEquals("fx_clean", cleanDef.name());
        assertEquals(2.0, cleanDef.duration(), 1e-6);
        assertTrue(cleanDef.looping());
        assertEquals(1.5, cleanDef.lifetime().sample(0.5, 0.5), 1e-6);
        assertEquals(40.0, cleanDef.rate().sample(0.5, 0.5), 1e-6);

        var curveDef = compiled.emitters().get(1);
        assertEquals("fx_rising_curve", curveDef.name());
        assertEquals(3.0, curveDef.duration(), 1e-6);
        double early = curveDef.rate().sample(0.1, 0.5);
        double late = curveDef.rate().sample(0.9, 0.5);
        assertTrue(late > early, "Expected rising curve rate at t=0.9 (" + late + ") > t=0.1 (" + early + ")");
    }

    @Test
    void releaseBlockersVulkanDepthlessPipelineLegacyShadersHdrSoftAndSceneFormats() throws IOException {
        // Blocker #2: LumenRenderPipeline.Builder must default depthStencilState to null so Vulkan compiles withoutDepthPipeline
        LumenVertexFormat testFmt = LumenVertexFormat.builder()
                .addAttribute("Position", LumenGpuFormat.RGB32_FLOAT)
                .addAttribute("Color", LumenGpuFormat.RGBA8_UNORM)
                .addAttribute("UV0", LumenGpuFormat.RG32_FLOAT)
                .build();
        var depthless = com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline.builder()
                .withLocation(Identifier.fromNamespaceAndPath("lumenfx", "pipeline/test_depthless"))
                .withVertexShader(Identifier.fromNamespaceAndPath("lumenfx", "core/fullscreen"))
                .withFragmentShader(Identifier.fromNamespaceAndPath("lumenfx", "core/fullscreen"))
                .withVertexBinding(0, testFmt)
                .build();
        assertNull(depthless.getDepthStencilState(),
                "Depthless fullscreen pipelines must leave depthStencilState == null for Vulkan withoutDepthPipeline compilation");

        // Blocker #3: Strict host hdr_soft material (custom_glsl + soft_particles + hdr, no textures)
        JsonObject hdrSoft = JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": {
                    "hdr_soft": {
                      "blend": "additive",
                      "hdr": true,
                      "soft_particles": true,
                      "soft_fade_distance": 1.25,
                      "emissive_scale": 2.5,
                      "custom_glsl": "void main() { float a = lfx_soft_particle_alpha(1.25); fragColor = vec4(vColor.rgb * 2.5, vColor.a * a); }"
                    }
                  },
                  "emitters": [
                    {
                      "name": "hdr_glow",
                      "renderer": "sprite",
                      "material": "hdr_soft",
                      "rate": 10,
                      "lifetime": 1.0,
                      "width": 0.5,
                      "height": 0.5
                    }
                  ]
                }
                """).getAsJsonObject();
        EffectDefinition hdrDef = EffectJson.read(hdrSoft);
        var hdrMat = hdrDef.materials().get("hdr_soft");
        assertNotNull(hdrMat);
        assertTrue(hdrMat.sceneDepth());
        assertTrue(hdrMat.depthProjection());
        assertTrue(hdrMat.renderSettings().hdr());
        assertTrue(com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders.isCustomShader(hdrMat.fragmentShader()));
        String wrappedCustom = com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders.getCustomShader(hdrMat.fragmentShader());
        assertNotNull(wrappedCustom);
        assertTrue(wrappedCustom.contains("#version 330"));
        assertTrue(wrappedCustom.contains("lfx_soft_particle_alpha"));
        assertTrue(wrappedCustom.contains("SceneDepthSampler"));

        // Verify core/effect.fsh gates Sampler0 behind LFX_HAS_SAMPLER0
        Path effectFsh = Path.of("common/src/main/resources/assets/lumenfx/shaders/core/effect.fsh");
        if (!Files.isRegularFile(effectFsh)) {
            effectFsh = Path.of("../common/src/main/resources/assets/lumenfx/shaders/core/effect.fsh");
        }
        String effectFshSrc = Files.readString(effectFsh, StandardCharsets.UTF_8);
        assertTrue(effectFshSrc.contains("#if LFX_HAS_SAMPLER0"), "core/effect.fsh must gate Sampler0 with LFX_HAS_SAMPLER0");

        // Blocker #4: All official showcase-pack external .fsh snippets wrap cleanly into valid GLSL 330
        Path showcaseShaders = resolveShowcaseRoot().getParent().resolve("shaders");
        assertTrue(Files.isDirectory(showcaseShaders), "Expected showcase-pack shaders directory at " + showcaseShaders.toAbsolutePath());
        int checkedShaders = 0;
        try (Stream<Path> walk = Files.walk(showcaseShaders)) {
            for (Path fsh : walk.filter(p -> p.getFileName().toString().endsWith(".fsh")).toList()) {
                String raw = Files.readString(fsh, StandardCharsets.UTF_8);
                String wrapped = com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, raw);
                assertTrue(wrapped.contains("#version "), "Expected #version header in wrapped " + fsh.getFileName());
                assertTrue(wrapped.contains("fragColor"), "Expected fragColor output in wrapped " + fsh.getFileName());
                checkedShaders++;
            }
        }
        assertTrue(checkedShaders >= 5, "Expected at least 5 showcase-pack .fsh shaders checked, got " + checkedShaders);

        // Complete modern shader must pass through wrapIfLegacySnippet untouched
        String modernComplete = "#version 330\nin vec2 texCoord0;\nout vec4 fragColor;\nvoid main(){ fragColor = vec4(1.0); }\n";
        assertEquals(modernComplete, com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, modernComplete));

        // Blocker #6: Standalone gaussian_splats & composite legacy scene JSON (grooms, volumes, decals, lights)
        JsonObject legacyScene = JsonParser.parseString("""
                {
                  "format_version": 1,
                  "gaussian_splats": [
                    { "name": "solo_splat", "position": [0, 1, 0], "color": [0.2, 0.8, 1.0, 0.9], "radius": 0.45 }
                  ],
                  "grooms": [
                    {
                      "gravity": 9.8,
                      "strands": [
                        { "root_width": 0.04, "tip_width": 0.01, "color": [1.0, 0.6, 0.2, 1.0], "points": [[1, 1.2, 0], [1, 0.8, 0.1]] }
                      ]
                    }
                  ],
                  "volumes": [
                    { "name": "fog_puff", "position": [-1, 1, 0], "size": [1.2, 1.2, 1.2], "color": [0.6, 0.7, 0.9, 0.4] }
                  ],
                  "decals": [
                    { "name": "scorch", "position": [0, 0.1, 1], "size": [1.5, 0.2, 1.5] }
                  ],
                  "lights": [
                    { "name": "point_glow", "position": [0, 2, 0], "radius": 6.0, "color": [1.0, 0.9, 0.5] }
                  ]
                }
                """).getAsJsonObject();
        EffectDefinition sceneDef = EffectJson.read(legacyScene);
        assertEquals(5, sceneDef.emitters().size(), "Expected all 5 legacy scene blocks mapped into unified emitters");
    }
}
