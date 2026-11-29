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
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.lowdragmc.photon.client.fx.FXData;
import com.lowdragmc.photon.client.gameobject.IFXObject;
import com.lowdragmc.photon.client.gameobject.emitter.data.number.Constant;
import com.lowdragmc.photon.client.gameobject.emitter.data.number.curve.Curve;
import com.lowdragmc.photon.client.gameobject.emitter.particle.ParticleEmitter;
import com.lowdragmc.photon.client.render.PhotonInstanceLayouts;
import com.lowdragmc.photon.client.render.PhotonPipelines;
import com.lowdragmc.photon.integration.PhotonLDLibPlugin;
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
 * color stops / RGB, and legacy Photon .fx NBT constant & rising-curve decoding.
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
        assertEquals(15, jsonFiles.size(), "Expected all 15 showcase-pack JSON effects");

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
        VertexFormat particleNative = Blaze3dConversions.toNative(PhotonPipelines.PARTICLE_FORMAT);
        assertEquals(5, particleNative.getElements().size());
        assertEquals(32, particleNative.getVertexSize());
        assertEquals("Position", particleNative.getElements().get(0).name());
        assertEquals(0, particleNative.getElements().get(0).offset());
        assertEquals("Normal", particleNative.getElements().get(4).name());
        assertEquals(28, particleNative.getElements().get(4).offset());

        LumenVertexFormat instanceFmt = PhotonInstanceLayouts.MODEL.instanceFormat(Map.of());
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
    void legacyPhotonConstantAndRisingCurveFxDecodeCleanly() {
        PhotonLDLibPlugin.ensureLoaded();

        // 1. Legacy short type "particle" + constant emission & startSize
        CompoundTag legacyClean = new CompoundTag();
        legacyClean.putString("type", "particle");
        legacyClean.putString("name", "photon_clean");
        legacyClean.putFloat("duration", 40f);
        legacyClean.putBoolean("looping", true);
        legacyClean.putFloat("emissionRate", 2.0f);
        legacyClean.putFloat("startLifetime", 30f);

        IFXObject cleanObj = assertDoesNotThrow(() -> IFXObject.deserializeWrapper(legacyClean));
        ParticleEmitter cleanEmitter = assertInstanceOf(ParticleEmitter.class, cleanObj);
        assertEquals("photon_clean", cleanEmitter.getName());
        assertEquals(40, cleanEmitter.config.getDuration());
        assertTrue(cleanEmitter.config.isLooping());

        // 2. Legacy rising curve .fx with 4-float segments & unwrapped data
        CompoundTag legacyCurve = new CompoundTag();
        legacyCurve.putString("_type", "particle");
        CompoundTag curveData = new CompoundTag();
        curveData.putString("name", "photon_rising_curve");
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

        FXData fxData = new FXData();
        assertDoesNotThrow(() -> fxData.deserializeNBT(null, fxRoot));
        assertEquals(2, fxData.objects().size());
        ParticleEmitter curveEmitter = assertInstanceOf(ParticleEmitter.class, fxData.objects().get(1));
        assertInstanceOf(Curve.class, curveEmitter.config.emission.getEmissionRate());
        float early = curveEmitter.config.emission.getEmissionRate().get(0.1f, () -> 0.5f).floatValue();
        float late = curveEmitter.config.emission.getEmissionRate().get(0.9f, () -> 0.5f).floatValue();
        assertTrue(late > early, "Expected rising curve rate at t=0.9 (" + late + ") > t=0.1 (" + early + ")");
        assertInstanceOf(Constant.class, cleanEmitter.config.getStartLifetime());
    }
}
