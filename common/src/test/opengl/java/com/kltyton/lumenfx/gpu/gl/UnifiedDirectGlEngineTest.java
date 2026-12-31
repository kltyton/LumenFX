package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField;
import com.kltyton.lumenfx.api.client.water.NiagaraWaterBody;
import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackInteropCapabilities;
import com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend;
import com.kltyton.lumenfx.client.scene.physics.MinecraftChaosBridge;
import com.kltyton.lumenfx.client.scene.physics.MinecraftPhysicsFieldBridge;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop;
import com.kltyton.lumenfx.client.scene.water.MinecraftWaterBody;
import com.kltyton.lumenfx.client.scene.water.MinecraftWaterRegionSnapshot;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.terrain.MinecraftLandscape;
import com.kltyton.lumenfx.compat.LumenMath;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetBinaryReader;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetPackage;
import com.kltyton.lumenfx.compat.LumenOffHeapCopy;
import com.kltyton.lumenfx.gpu.buffer.LumenStd140Builder;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.math.HalfFloat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerModelLoader;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage;
import com.kltyton.lumenfx.effect.asset.fx.FxEffectMapper;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.host.LumenMcCompat;
import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.OptionalDouble;
import net.minecraft.client.Camera;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Assumptions;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL33C;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unified engine verification suite for all OpenGL-direct targets (26.1.2, 1.21.1, 1.20.1; Java 17/21/25).
 * Intentionally avoids importing Minecraft Identifier/ResourceLocation directly so it compiles identically
 * across both Identifier (26.1.2) and ResourceLocation (1.21.1/1.20.1) targets.
 */
class UnifiedDirectGlEngineTest {

    @Test
    void halfFloatMatchesIeee754Binary16Semantics() {
        assertEquals(0.0f, HalfFloat.toFloat(HalfFloat.fromFloat(0.0f)));
        assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(HalfFloat.toFloat(HalfFloat.fromFloat(-0.0f))));
        assertEquals(1.0f, HalfFloat.toFloat(HalfFloat.fromFloat(1.0f)));
        assertEquals(-2.5f, HalfFloat.toFloat(HalfFloat.fromFloat(-2.5f)));
        assertEquals(65504.0f, HalfFloat.toFloat(HalfFloat.fromFloat(65504.0f)));
        assertTrue(Float.isInfinite(HalfFloat.toFloat(HalfFloat.fromFloat(100000.0f))));
        assertTrue(Float.isNaN(HalfFloat.toFloat(HalfFloat.fromFloat(Float.NaN))));

        // Subnormal round-trip (smallest positive binary16 subnormal = 2^-24)
        float minSubnormal = Math.scalb(1.0f, -24);
        short encodedSub = HalfFloat.fromFloat(minSubnormal);
        assertEquals(1, encodedSub & 0xFFFF);
        assertEquals(minSubnormal, HalfFloat.toFloat(encodedSub));

        float piHalf = HalfFloat.toFloat(HalfFloat.fromFloat(3.1415927f));
        assertEquals(3.140625f, piHalf, 1e-6f);
    }

    @Test
    void lumenMathClampAndCeilDivMatchJdkSemantics() {
        assertEquals(5, LumenMath.clamp(5, 0, 10));
        assertEquals(0, LumenMath.clamp(-3, 0, 10));
        assertEquals(10, LumenMath.clamp(42, 0, 10));
        assertEquals(10, LumenMath.clamp(42L, 0, 10));
        assertEquals(1.5f, LumenMath.clamp(1.5f, 0.0f, 2.0f));
        assertEquals(2.0, LumenMath.clamp(3.0, 0.0, 2.0));
        assertThrows(IllegalArgumentException.class, () -> LumenMath.clamp(1, 5, 2));
        assertThrows(IllegalArgumentException.class, () -> LumenMath.clamp(1.0f, Float.NaN, 2.0f));

        assertEquals(3, LumenMath.ceilDiv(7, 3));
        assertEquals(3, LumenMath.ceilDiv(9, 3));
        assertEquals(-2, LumenMath.ceilDiv(-7, 3));
        assertEquals(3L, LumenMath.ceilDiv(7L, 3));
    }

    @Test
    void offHeapFloatCopyWritesExactSubrangeAndChecksBounds() {
        ByteBuffer direct = ByteBuffer.allocateDirect(8 * Float.BYTES).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 8; i++) {
            direct.putFloat(i * Float.BYTES, -1.0f);
        }
        float[] src = {10.5f, 20.25f, 30.75f, 40.125f, 50.0f};
        LumenOffHeapCopy.Target target = LumenOffHeapCopy.ofBuffer(direct);
        target.copyFloats(src, 1, 2L * Float.BYTES, 3);

        assertEquals(-1.0f, direct.getFloat(0));
        assertEquals(-1.0f, direct.getFloat(Float.BYTES));
        assertEquals(20.25f, direct.getFloat(2 * Float.BYTES));
        assertEquals(30.75f, direct.getFloat(3 * Float.BYTES));
        assertEquals(40.125f, direct.getFloat(4 * Float.BYTES));
        assertEquals(-1.0f, direct.getFloat(5 * Float.BYTES));

        assertThrows(IndexOutOfBoundsException.class, () -> target.copyFloats(src, 0, 6L * Float.BYTES, 3));
        assertThrows(IllegalArgumentException.class, () -> LumenOffHeapCopy.ofBuffer(ByteBuffer.allocate(16)));
    }

    @Test
    void shaderPreprocessorExpandsBuiltinIncludesDefinesAndDeduplicatesCycles() {
        String source = """
                #version 330 core
                #moj_import <minecraft:projection.glsl>
                #moj_import <minecraft:dynamictransforms.glsl>
                #moj_import <minecraft:globals.glsl>
                #moj_import <minecraft:fog.glsl>
                #moj_import <minecraft:sample_lightmap.glsl>
                #moj_import <lumenfx:custom_a.glsl>
                void main() { gl_Position = ProjMat * ModelViewMat * vec4(0.0, 0.0, 0.0, 1.0); }
                """;
        LumenShaderDefines defines = LumenShaderDefines.builder()
                .define("LUMEN_TEST_FLAG")
                .define("LUMEN_QUALITY", 2)
                .build();

        var shaderId = LumenFx.id("shaders/core/test_shader.vsh");
        String processed = DirectGlShaderPreprocessor.preprocess(source, shaderId, defines, key -> {
            String s = key.toString();
            if (s.endsWith("custom_a.glsl")) {
                return "#moj_import <lumenfx:custom_b.glsl>\nfloat helperA() { return helperB(); }\n";
            }
            if (s.endsWith("custom_b.glsl")) {
                // Deliberate cyclic reference back to custom_a.glsl must be deduplicated cleanly
                return "#moj_import <lumenfx:custom_a.glsl>\nfloat helperB() { return 1.0; }\n";
            }
            return null;
        });

        assertTrue(processed.contains("#version 330 core\n#define LUMEN_QUALITY 2\n#define LUMEN_TEST_FLAG\n"));
        assertTrue(processed.contains("uniform Projection"));
        assertTrue(processed.contains("uniform DynamicTransforms"));
        assertTrue(processed.contains("uniform Globals"));
        assertTrue(processed.contains("uniform Fog"));
        assertTrue(processed.contains("sample_lightmap("));
        assertTrue(processed.contains("float helperA()"));
        assertTrue(processed.contains("float helperB()"));
        assertFalse(processed.contains("#moj_import"));

        assertThrows(IllegalStateException.class, () -> DirectGlShaderPreprocessor.preprocess(
                "#version 330 core\n#moj_import <lumenfx:does_not_exist.glsl>\nvoid main() {}\n",
                shaderId, LumenShaderDefines.EMPTY, key -> null));
    }

    @Test
    void allUnifiedCoreAndPostShadersPreprocessWithoutUnresolvedImports() throws IOException {
        Path shadersRoot = Path.of("common/src/main/resources/assets/lumenfx/shaders");
        assertTrue(Files.isDirectory(shadersRoot), "Expected shaders directory at " + shadersRoot.toAbsolutePath());

        List<Path> shaderFiles = new ArrayList<>();
        for (String subdir : new String[]{"core", "post"}) {
            Path dir = shadersRoot.resolve(subdir);
            if (Files.isDirectory(dir)) {
                try (Stream<Path> walk = Files.walk(dir)) {
                    walk.filter(Files::isRegularFile)
                            .filter(p -> {
                                String n = p.getFileName().toString();
                                return n.endsWith(".vsh") || n.endsWith(".fsh");
                            })
                            .forEach(shaderFiles::add);
                }
            }
        }
        assertFalse(shaderFiles.isEmpty(), "Expected unified core/post shaders to exist");

        ClassLoader cl = UnifiedDirectGlEngineTest.class.getClassLoader();
        for (Path shaderPath : shaderFiles) {
            String rel = shadersRoot.relativize(shaderPath).toString().replace('\\', '/');
            String raw = Files.readString(shaderPath, StandardCharsets.UTF_8);
            var id = LumenFx.id("shaders/" + rel);
            String expanded = DirectGlShaderPreprocessor.preprocess(raw, id, LumenShaderDefines.EMPTY, key -> {
                String k = key.toString();
                int colon = k.indexOf(':');
                String ns = colon >= 0 ? k.substring(0, colon) : "minecraft";
                String p = colon >= 0 ? k.substring(colon + 1) : k;
                Path disk = Path.of("common/src/main/resources/assets", ns, p);
                if (Files.isRegularFile(disk)) {
                    try {
                        return Files.readString(disk, StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
                try (InputStream in = cl.getResourceAsStream("assets/" + ns + "/" + p)) {
                    if (in != null) {
                        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    }
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                return null;
            });
            assertFalse(expanded.contains("#moj_import"), "Unresolved #moj_import remained in " + rel);
        }
    }

    @Test
    void pipelineBuilderAndToBuilderPreserveMrtDualSourceAndVertexBindings() {
        LumenVertexFormat vfmt = LumenVertexFormat.builder(0)
                .addAttribute("Position", LumenGpuFormat.RGB32_FLOAT)
                .addAttribute("UV0", LumenGpuFormat.RG32_FLOAT)
                .build();
        assertEquals(20, vfmt.getVertexSize());

        LumenColorTargetState dualSourceTarget = new LumenColorTargetState(
                Optional.of(ParticleDualSourceBlend.SCENE), LumenGpuFormat.RGBA16_FLOAT, LumenColorTargetState.WRITE_ALL);
        LumenColorTargetState velocityTarget = new LumenColorTargetState(
                Optional.empty(), LumenGpuFormat.RG16_FLOAT, LumenColorTargetState.WRITE_RED | LumenColorTargetState.WRITE_GREEN);
        LumenDepthStencilState depthState = new LumenDepthStencilState(LumenCompareOp.LESS_THAN_OR_EQUAL, false);

        LumenRenderPipeline base = LumenRenderPipeline.builder(LumenRenderPipeline.MATRICES_PROJECTION_SNIPPET)
                .withLocation(LumenFx.id("pipeline/test_mrt"))
                .withVertexShader(LumenFx.id("core/instance_sprite"))
                .withFragmentShader(LumenFx.id("core/effect"))
                .withShaderDefine("TEST_DEF", 1)
                .withVertexBinding(0, vfmt)
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withColorTargetState(0, dualSourceTarget)
                .withColorTargetState(1, velocityTarget)
                .withDepthStencilState(depthState)
                .withCull(false)
                .build();

        LumenRenderPipeline derived = base.toBuilder()
                .withLocation(LumenFx.id("pipeline/test_mrt_derived"))
                .withShaderDefine("DERIVED_FLAG")
                .build();

        assertEquals(2, derived.getColorTargetStates().length);
        assertSame(ParticleDualSourceBlend.SCENE, derived.getColorTargetStates()[0].blendFunction().orElseThrow());
        assertEquals(LumenGpuFormat.RG16_FLOAT, derived.getColorTargetStates()[1].format());
        assertEquals(depthState, derived.getDepthStencilState());
        assertFalse(derived.isCull());
        assertEquals(vfmt, derived.getVertexFormatBinding(0));
        assertEquals("1", derived.getShaderDefines().values().get("TEST_DEF"));
        assertTrue(derived.getShaderDefines().flags().contains("DERIVED_FLAG"));
    }

    @Test
    void std140BuilderPacksAlignedScalarsVectorsAndMatrices() {
        Matrix4f mat = new Matrix4f().identity().m30(7.0f).m33(2.0f);
        ByteBuffer heapPacked = packStd140Sample(ByteBuffer.allocate(128), mat);
        ByteBuffer directPacked = packStd140Sample(ByteBuffer.allocateDirect(128), mat);

        assertEquals(112, heapPacked.remaining());
        assertEquals(112, directPacked.remaining());
        for (int i = 0; i < 112; i++) {
            assertEquals(directPacked.get(i), heapPacked.get(i), "Mismatch at byte " + i);
        }

        assertEquals(1.5f, heapPacked.getFloat(0));
        assertEquals(2.0f, heapPacked.getFloat(8));
        assertEquals(3.0f, heapPacked.getFloat(12));
        assertEquals(4.0f, heapPacked.getFloat(16));
        assertEquals(6.0f, heapPacked.getFloat(24));
        assertEquals(99, heapPacked.getInt(28));
        assertEquals(4.0f, heapPacked.getFloat(44));
        assertEquals(1.0f, heapPacked.getFloat(48));
        assertEquals(7.0f, heapPacked.getFloat(48 + 12 * 4));
        assertEquals(2.0f, heapPacked.getFloat(48 + 15 * 4));
    }

    private static ByteBuffer packStd140Sample(ByteBuffer storage, Matrix4f mat) {
        return LumenStd140Builder.intoBuffer(storage.order(ByteOrder.LITTLE_ENDIAN))
                .putFloat(1.5f)        // offset 0..4
                .putVec2(2.0f, 3.0f)   // aligned to 8..16
                .putVec3(4.0f, 5.0f, 6.0f) // aligned to 16..28
                .putInt(99)            // offset 28..32 (fits in vec3 tail!)
                .putVec4(1.0f, 2.0f, 3.0f, 4.0f) // aligned to 32..48
                .putMat4f(mat)         // aligned to 48..112
                .get();
    }

    @Test
    void irisBridgeDegradesSafelyWithoutIrisInstalled() {
        boolean irisOnClasspath = isClassPresent("net.irisshaders.iris.api.v0.IrisApi")
                || isClassPresent("net.coderbot.iris.api.v0.IrisApi");
        if (irisOnClasspath) {
            assertTrue(IrisBridge.initialize());
            assertTrue(IrisBridge.isActive());
            assertFalse(IrisBridge.isShaderPackInUse());
            assertFalse(IrisBridge.isRenderingShadowPass());
            assertNull(IrisBridge.activeSceneDepth());
            assertTrue(IrisBridge.capabilities().modDetected());
        } else {
            assertFalse(IrisBridge.initialize());
            assertFalse(IrisBridge.isActive());
            assertFalse(IrisBridge.isShaderPackInUse());
            assertFalse(IrisBridge.isRenderingShadowPass());
            assertNull(IrisBridge.activeSceneDepth());
            assertEquals(ShaderpackInteropCapabilities.NONE, IrisBridge.capabilities());
        }
    }

    private static boolean isClassPresent(String className) {
        try {
            Class.forName(className, false, UnifiedDirectGlEngineTest.class.getClassLoader());
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Test
    void nativeMcWaterPhysicsChaosAndSmoothLandscapeBridgesWorkAcrossAllTargets() {
        // 1. Water region snapshot & UE Z-up coordinate mapping
        boolean[] hasWater = {true, true, true, true};
        float[] surfaceY = {63.0f, 63.0f, 63.0f, 63.0f};
        float[] depth = {4.0f, 4.0f, 4.0f, 4.0f};
        float[] flowX = {1.0f, 1.0f, 1.0f, 1.0f};
        float[] flowY = {0.0f, 0.0f, 0.0f, 0.0f};
        float[] flowZ = {0.5f, 0.5f, 0.5f, 0.5f};
        var region = new MinecraftWaterRegionSnapshot(0, 0, 2, 2, 1.0f, 0.2f, 0.0f, hasWater, surfaceY, depth, flowX, flowY, flowZ);
        var waterBody = new MinecraftWaterBody(0, region);
        var sample = assertInstanceOf(NiagaraWaterBody.Surface.class, waterBody.query(
                new Vec3(100.0, 100.0, 6300.0),
                new NiagaraWaterBody.Flags(true, true, true, true, true, false)));
        assertFalse(sample.excluded());
        assertEquals(6300.0, sample.planeLocation().z, 1.0);
        assertEquals(100.0, sample.velocity().x, 1.0e-3);
        assertEquals(50.0, sample.velocity().y, 1.0e-3);

        // 2. PhysicsField weather + explosion analytic graph
        var imp = new MinecraftPhysicsFieldBridge.TransientImpulse(
                new Vec3(0.0, 64.0, 0.0), 6.0f, 20.0f, 1.0f, 0.5f);
        NiagaraPhysicsField field = MinecraftPhysicsFieldBridge.buildField(
                1.1f, new Vec3(0.0, 64.0, 0.0), 0.8f, 0.5f, List.of(imp), List.of());
        assertNotNull(field.gpu());
        assertFalse(field.commands().isEmpty());

        // 3. PhysicsModInterop AABB raycast & Chaos scene
        var rb = new PhysicsModInterop.RigidBodySample("ship",
                new Vec3(5.0, 64.0, 0.0),
                new Vec3(3.0, 0.0, 0.0),
                Vec3.ZERO,
                500.0f, new AABB(4.0, 63.0, -1.0, 6.0, 65.0, 1.0), true, "test:ship");
        var hit = PhysicsModInterop.raycastRigidBodies(List.of(rb),
                new Vec3(0.0, 64.0, 0.0),
                new Vec3(10.0, 64.0, 0.0), true);
        assertNotNull(hit);
        assertEquals(4.0, hit.position().x, 1.0e-4);
        var chaos = MinecraftChaosBridge.buildScene(1.0f, List.of(), List.of(),
                List.of(MinecraftChaosBridge.toChaosTrailing(rb)));
        assertNotNull(chaos.worldSolver());

        // 4. Machine-Max-inspired edge-preserving heightfield smoothing
        float[] raw = {6400f, 6500f, 6900f, 6400f, 6500f, 6900f, 6400f, 6500f, 6900f};
        float[] smoothed = MinecraftLandscape.smoothHeightField(raw, 3, 3);
        assertTrue(smoothed[4] > 6400f && smoothed[4] < 6500f);
        assertEquals(6900f, smoothed[5], 1.0e-3f);

        // 5. UE5 UAsset binary reader (UTF-8 & UTF-16LE FString + magic validation)
        byte[] u16Sample = {
                6, 0, 0, 0, 'h', 'e', 'l', 'l', 'o', 0,
                -3, -1, -1, -1, 'U', 0, 'E', 0, 0, 0
        };
        UAssetBinaryReader reader = new UAssetBinaryReader(u16Sample);
        assertEquals("hello", reader.readFString());
        assertEquals("UE", reader.readFString());
        assertThrows(IllegalArgumentException.class, () -> UAssetPackage.parse(new byte[32]));
    }

    @Test
    void allOfficialShowcasePackEffectsAndFxArchivesCompileOnDirectGl() throws IOException {
        Path showcaseRoot = Path.of("../examples/showcase-pack/assets/lumenfx_showcase/lumenfx");
        if (!Files.isDirectory(showcaseRoot)) {
            showcaseRoot = Path.of("examples/showcase-pack/assets/lumenfx_showcase/lumenfx");
        }
        Path showcaseDir = showcaseRoot.resolve("effects");
        assertTrue(Files.isDirectory(showcaseDir), "Expected showcase-pack effects directory");
        List<Path> jsonFiles = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(showcaseDir)) {
            walk.filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted()
                    .forEach(jsonFiles::add);
        }
        assertEquals(27, jsonFiles.size());
        Path finalRoot = showcaseRoot;
        var meshCache = new HashMap<String, StaticMeshAsset>();
        for (Path jsonFile : jsonFiles) {
            JsonObject root = JsonParser
                    .parseString(Files.readString(jsonFile, StandardCharsets.UTF_8)).getAsJsonObject();
            assertNotNull(EffectJson.read(
                    root, id -> null, id -> meshCache.computeIfAbsent(id.toString(), key -> {
                        try {
                            byte[] bytes = Files.readAllBytes(finalRoot.resolve("meshes").resolve(id.getPath() + ".lfmesh"));
                            return StaticMeshAssetLoader.fromGeometry(
                                    StaticMeshGeometryLoader.load(bytes, id));
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    }), id -> null, id -> null, id -> null,
                    id -> null, id -> null, id -> null, id -> null), "Failed on " + jsonFile.getFileName());
        }
        assertEquals(6, meshCache.size());

        // Verify instanced vertex format semantics (stepRate, offsets, vertexSize)
        var particleFmt = LumenVertexFormat.builder()
                .addAttribute("Position", LumenGpuFormat.RGB32_FLOAT)
                .addAttribute("Color", LumenGpuFormat.RGBA8_UNORM)
                .addAttribute("UV0", LumenGpuFormat.RG32_FLOAT)
                .addAttribute("UV2", LumenGpuFormat.RG16_SINT)
                .addAttribute("Normal", LumenGpuFormat.RGBA8_SNORM)
                .build();
        assertEquals(5, particleFmt.getElements().size());
        assertEquals(32, particleFmt.getVertexSize());
        var modelInst = LumenVertexFormat.builder(1)
                .addAttribute("InstanceTransform", LumenGpuFormat.RGBA32_FLOAT, 4)
                .addAttribute("InstanceColor", LumenGpuFormat.RGBA32_FLOAT)
                .build();
        assertEquals(1, modelInst.getStepRate());
        assertEquals(0, modelInst.getElements().get(0).offset());
        assertTrue(modelInst.getVertexSize() >= 48);

        // Verify standalone .fx NBT archive compilation into native LumenFX EffectDefinition
        CompoundTag fxSample = new CompoundTag();
        fxSample.putString("type", "particle");
        fxSample.putString("name", "fx_directgl_test");
        fxSample.putFloat("duration", 40f);
        fxSample.putBoolean("looping", true);
        fxSample.putFloat("emissionRate", 2.5f);
        var mapped = FxEffectMapper.mapCompound(fxSample, "fx_directgl_test");
        assertEquals(1, mapped.mappedEmitterCount());
        var compiled = EffectJson.read(
                mapped.effectJson(), id -> null, id -> null, id -> null, id -> null, id -> null,
                id -> null, id -> null, id -> null, id -> null);
        assertEquals("fx_directgl_test", compiled.emitters().get(0).name());
        assertEquals(2.0, compiled.emitters().get(0).duration(), 1e-6);
        assertTrue(compiled.emitters().get(0).looping());
    }

    @Test
    void directGlDepthCompareMappingLegacyShadersSceneFormatsAndEffekseerWork() throws IOException {
        // Blocker #5a: DirectGL Standard-Z (reversedZ=false) vs Reversed-Z (reversedZ=true) depth compare mapping
        assertEquals(GL11C.GL_LEQUAL,
                DirectGlRenderPass.toGlCompare(LumenCompareOp.GREATER_THAN_OR_EQUAL, false));
        assertEquals(GL11C.GL_GEQUAL,
                DirectGlRenderPass.toGlCompare(LumenCompareOp.GREATER_THAN_OR_EQUAL, true));
        assertEquals(GL11C.GL_LESS,
                DirectGlRenderPass.toGlCompare(LumenCompareOp.GREATER_THAN, false));
        assertEquals(GL11C.GL_ALWAYS,
                DirectGlRenderPass.toGlCompare(LumenCompareOp.ALWAYS_PASS, false));

        // Blocker #2: Default depthStencilState is null for depthless fullscreen passes
        LumenRenderPipeline depthless = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/directgl_depthless"))
                .withVertexShader(LumenFx.id("core/fullscreen"))
                .withFragmentShader(LumenFx.id("core/fullscreen"))
                .build();
        assertNull(depthless.getDepthStencilState());

        // Blocker #3 & #4: Legacy inline custom_glsl & external showcase .fsh wrapping
        String wrapped = LumenLegacyFragmentShaders.wrapIfLegacySnippet(
                null, "void main() { float s = lfx_soft_particle_alpha(0.5); fragColor = vColor * vec4(vUv, 1.0, s); }");
        assertTrue(wrapped.contains("#version 330"));
        assertTrue(wrapped.contains("#define vUv effectUV"));
        assertTrue(wrapped.contains("SceneDepthSampler"));

        // Blocker #6: Legacy standalone gaussian_splats JSON loads cleanly on DirectGL
        JsonObject splatOnly = JsonParser.parseString("""
                {
                  "format_version": 1,
                  "gaussian_splats": [
                    { "name": "directgl_splat", "position": [0, 1, 0], "color": [0.3, 0.9, 1.0, 0.85], "radius": 0.5 }
                  ]
                }
                """).getAsJsonObject();
        var splatDef = EffectJson.read(splatOnly);
        assertEquals(1, splatDef.emitters().size());

        // Effekseer pure-Java loader smoke test across Java 17 / 21 / 25
        var ringAsset = EffekseerModelLoader.buildRingAsset(
                12, 1.5f, 0f, 0.5f, 0f, 0.5f, 270f,
                EffekseerBinaryReader.ColorRgba.WHITE,
                EffekseerBinaryReader.ColorRgba.WHITE,
                EffekseerBinaryReader.ColorRgba.WHITE);
        assertEquals(1, ringAsset.lods().size());
        assertThrows(IllegalArgumentException.class,
                () -> EffekseerPackage.parse(new byte[12]));
    }

    private static void checkAtlasUnpackIsolation() {
        int pbo = GL15C.glGenBuffers();
        int oldTexture = GL11C.glGenTextures();
        int white = 0;
        try {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, oldTexture);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, pbo);
            GL15C.glBufferData(GL21C.GL_PIXEL_UNPACK_BUFFER, 512L, GL15C.GL_STATIC_DRAW);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 8);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 16);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 3);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 4);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, 1);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, 2);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, 32);
            white = GlPixelUnpack.createWhiteTexture();
            assertEquals(oldTexture, GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D));
            assertEquals(pbo, GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING));
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, white);
            ByteBuffer color = ByteBuffer.allocateDirect(4);
            GL11C.glGetTexImage(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, color);
            assertEquals(0xFFFFFFFF, color.getInt(0));
            try (var unpack = GlPixelUnpack.tight(true)) {
                assertEquals(0, GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING));
                assertEquals(0, GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_IMAGES));
                assertEquals(0, GL11C.glGetInteger(GL12C.GL_UNPACK_IMAGE_HEIGHT));
                assertEquals(0, GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS));
                assertEquals(0, GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS));
            }
            assertEquals(8, GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT));
            assertEquals(16, GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH));
            assertEquals(3, GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS));
            assertEquals(4, GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS));
            assertEquals(1, GL11C.glGetInteger(GL11C.GL_UNPACK_SWAP_BYTES));
            assertEquals(2, GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_IMAGES));
            assertEquals(32, GL11C.glGetInteger(GL12C.GL_UNPACK_IMAGE_HEIGHT));
            assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());
        } finally {
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
            GL15C.glDeleteBuffers(pbo);
            GL11C.glDeleteTextures(oldTexture);
            GL11C.glDeleteTextures(white);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 4);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, 0);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, 0);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, 0);
        }
    }

    @Test
    void directGlRealGpuDeferredBindingsDepthCopyClearSingleMipAndStateIsolation() throws IOException {
        Assumptions.assumeTrue(GLFW.glfwInit(),
                "GLFW unavailable in headless environment");
        long window = 0L;
        try {
            GLFW.glfwDefaultWindowHints();
            GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MAJOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_CONTEXT_VERSION_MINOR, 3);
            GLFW.glfwWindowHint(GLFW.GLFW_OPENGL_PROFILE, GLFW.GLFW_OPENGL_CORE_PROFILE);
            window = GLFW.glfwCreateWindow(64, 64, "LumenFX-DirectGL-Test", 0L, 0L);
            Assumptions.assumeTrue(window != 0L, "Unable to create offscreen OpenGL 3.3 context");
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            drainGlErrors();
            checkAtlasUnpackIsolation();

            String deferredVs = """
                    #version 330 core
                    #moj_import <minecraft:projection.glsl>
                    #moj_import <minecraft:dynamictransforms.glsl>
                    in vec3 Position;
                    out vec4 vColor;
                    void main() {
                        vColor = ColorModulator;
                        gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
                    }
                    """;
            String magentaFs = """
                    #version 330 core
                    in vec4 vColor;
                    out vec4 fragColor;
                    void main() {
                        fragColor = vec4(1.0, 0.0, 1.0, 1.0) * vColor;
                    }
                    """;
            String yellowFs = """
                    #version 330 core
                    in vec4 vColor;
                    out vec4 fragColor;
                    void main() {
                        fragColor = vec4(1.0, 1.0, 0.0, 1.0) * vColor;
                    }
                    """;
            String fullscreenVs = """
                    #version 330 core
                    out vec2 vUv;
                    void main() {
                        vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
                        vUv = pos * 0.5 + 0.5;
                        gl_Position = vec4(pos, 0.0, 1.0);
                    }
                    """;
            String sampleFs = """
                    #version 330 core
                    uniform sampler2D Sampler0;
                    in vec2 vUv;
                    out vec4 fragColor;
                    void main() {
                        fragColor = texture(Sampler0, vUv);
                    }
                    """;

            LumenShaderSource shaders = (id, type) -> {
                String p = id.getPath();
                if (p.endsWith("test_deferred_vs")) return deferredVs;
                if (p.endsWith("test_magenta_fs")) return magentaFs;
                if (p.endsWith("test_yellow_fs")) return yellowFs;
                if (p.endsWith("test_fullscreen_vs")) return fullscreenVs;
                if (p.endsWith("test_sample_fs")) return sampleFs;
                return null;
            };
            DirectGlDevice device = new DirectGlDevice(shaders, id -> null);
            DirectGlCommandEncoder encoder = (DirectGlCommandEncoder) device.createCommandEncoder();
            int align = Math.max(256, device.getDeviceInfo().limits().minUniformOffsetAlignment());

            try {
                // --- 1. Deferred uniform binding BEFORE setPipeline + mid-pass pipeline switch ---
                LumenVertexFormat posFmt = LumenVertexFormat.builder(0)
                        .addAttribute("Position", LumenGpuFormat.RGB32_FLOAT)
                        .build();
                var uboLayout = LumenBindGroupLayout.builder()
                        .withUniform("Projection", LumenUniformType.UNIFORM_BUFFER)
                        .withUniform("DynamicTransforms", LumenUniformType.UNIFORM_BUFFER)
                        .build();
                LumenRenderPipeline pMagenta = LumenRenderPipeline.builder()
                        .withLocation(LumenFx.id("test/deferred_magenta"))
                        .withVertexShader(LumenFx.id("test_deferred_vs"))
                        .withFragmentShader(LumenFx.id("test_magenta_fs"))
                        .withBindGroupLayout(uboLayout)
                        .withVertexBinding(0, posFmt)
                        .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                        .withColorTargetState(new LumenColorTargetState(
                                Optional.empty(), LumenGpuFormat.RGBA8_UNORM, LumenColorTargetState.WRITE_ALL))
                        .withCull(false)
                        .build();
                LumenRenderPipeline pYellow = pMagenta.toBuilder()
                        .withLocation(LumenFx.id("test/deferred_yellow"))
                        .withFragmentShader(LumenFx.id("test_yellow_fs"))
                        .build();

                var colorTex = device.createTexture(() -> "test_color",
                        LumenGpuTexture.USAGE_RENDER_ATTACHMENT
                                | LumenGpuTexture.USAGE_COPY_SRC
                                | LumenGpuTexture.USAGE_TEXTURE_BINDING,
                        LumenGpuFormat.RGBA8_UNORM, 32, 32, 1, 1);
                var colorView = device.createTextureView(colorTex);

                ByteBuffer leftQuad = ByteBuffer.allocateDirect(6 * 12).order(ByteOrder.nativeOrder());
                putQuad(leftQuad, -1f, -1f, 0f, 1f);
                leftQuad.flip();
                var leftVb = device.createBuffer(() -> "left_vb",
                        LumenGpuBuffer.USAGE_VERTEX, leftQuad);

                ByteBuffer rightQuad = ByteBuffer.allocateDirect(6 * 12).order(ByteOrder.nativeOrder());
                putQuad(rightQuad, 0f, -1f, 1f, 1f);
                rightQuad.flip();
                var rightVb = device.createBuffer(() -> "right_vb",
                        LumenGpuBuffer.USAGE_VERTEX, rightQuad);

                ByteBuffer projBytes = LumenStd140Builder.intoBuffer(ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()))
                        .putMat4f(new Matrix4f().identity()).get();
                var projSlice = device.transientMemory().uploadGpu(projBytes, align,
                        LumenGpuBuffer.USAGE_UNIFORM);

                ByteBuffer dynBytes = LumenStd140Builder.intoBuffer(ByteBuffer.allocateDirect(160).order(ByteOrder.nativeOrder()))
                        .putMat4f(new Matrix4f().identity())
                        .putVec4(1f, 1f, 1f, 1f)
                        .putVec3(0f, 0f, 0f)
                        .putMat4f(new Matrix4f().identity())
                        .get();
                var dynSlice = device.transientMemory().uploadGpu(dynBytes, align,
                        LumenGpuBuffer.USAGE_UNIFORM);

                try (var pass = encoder.createRenderPass(() -> "deferred_binding_pass", colorView,
                        Optional.of(new Vector4f(0f, 0f, 0f, 1f)))) {
                    // Bind uniforms BEFORE setPipeline (Blaze3D/EffectGpuRenderer order)
                    pass.setUniform("Projection", projSlice);
                    pass.setUniform("DynamicTransforms", dynSlice);
                    pass.setPipeline(pMagenta);
                    pass.setVertexBuffer(0, leftVb.slice());
                    pass.draw(6, 1, 0, 0);

                    // Switch pipeline mid-pass WITHOUT re-binding pass-level uniforms
                    pass.setPipeline(pYellow);
                    pass.setVertexBuffer(0, rightVb.slice());
                    pass.draw(6, 1, 0, 0);
                }
                int[] leftPx = readRgbaPixel(colorTex.glHandle(), 8, 16);
                int[] rightPx = readRgbaPixel(colorTex.glHandle(), 24, 16);
                assertArrayEquals(new int[]{255, 0, 255, 255}, leftPx, "Left half must render magenta with pre-pipeline UBOs");
                assertArrayEquals(new int[]{255, 255, 0, 255}, rightPx, "Right half must render yellow after mid-pass pipeline switch");
                assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());

                // --- 2. copyDepthViaShader followed immediately by clearColorTexture((0,0,0,1)) + translucency composite ---
                var srcDepth = device.createTexture(() -> "src_d24s8",
                        LumenGpuTexture.USAGE_RENDER_ATTACHMENT
                                | LumenGpuTexture.USAGE_TEXTURE_BINDING
                                | LumenGpuTexture.USAGE_COPY_SRC,
                        LumenGpuFormat.D24_UNORM_S8_UINT, 32, 32, 1, 1);
                var dstDepth = device.createTexture(() -> "dst_d32f",
                        LumenGpuTexture.USAGE_RENDER_ATTACHMENT
                                | LumenGpuTexture.USAGE_TEXTURE_BINDING
                                | LumenGpuTexture.USAGE_COPY_DST,
                        LumenGpuFormat.D32_FLOAT, 32, 32, 1, 1);
                encoder.clearDepthTexture(srcDepth, 0.75);
                encoder.copyTextureToTexture(srcDepth, dstDepth, 0, 0, 0, 0, 0, 32, 32);

                var translucencyTex = device.createTexture(() -> "translucency_layer",
                        LumenGpuTexture.USAGE_RENDER_ATTACHMENT
                                | LumenGpuTexture.USAGE_TEXTURE_BINDING
                                | LumenGpuTexture.USAGE_COPY_DST,
                        LumenGpuFormat.RGBA8_UNORM, 32, 32, 1, 1);
                var translucencyView = device.createTextureView(translucencyTex);
                // Seed to (0,0,0,0) first, then run copyDepthViaShader -> clearColorTexture((0,0,0,1))
                encoder.clearColorTexture(translucencyTex, new Vector4f(0f, 0f, 0f, 0f));
                encoder.copyTextureToTexture(srcDepth, dstDepth, 0, 0, 0, 0, 0, 32, 32);
                encoder.clearColorTexture(translucencyTex, new Vector4f(0f, 0f, 0f, 1f));
                int[] clearedLayerPx = readRgbaPixel(translucencyTex.glHandle(), 16, 16);
                assertArrayEquals(new int[]{0, 0, 0, 255}, clearedLayerPx,
                        "clearColorTexture after copyDepthViaShader must write alpha=255 (not silently no-op under GL_NONE)");

                // Composite cleared translucency (0,0,0,1) over sky-blue world with ONE / SRC_ALPHA -> world must stay sky-blue
                encoder.clearColorTexture(colorTex, new Vector4f(0.25f, 0.625f, 1.0f, 1.0f));
                LumenRenderPipeline compositePipe = LumenRenderPipeline.builder()
                        .withLocation(LumenFx.id("test/translucency_composite"))
                        .withVertexShader(LumenFx.id("test_fullscreen_vs"))
                        .withFragmentShader(LumenFx.id("test_sample_fs"))
                        .withBindGroupLayout(LumenBindGroupLayout.builder()
                                .withSampler("Sampler0").build())
                        .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                        .withColorTargetState(new LumenColorTargetState(
                                Optional.of(new LumenBlendFunction(
                                        LumenBlendFactor.ONE,
                                        LumenBlendFactor.SRC_ALPHA)),
                                LumenGpuFormat.RGBA8_UNORM, LumenColorTargetState.WRITE_ALL))
                        .withCull(false)
                        .build();
                var clampNearest = device.createSampler(
                        LumenAddressMode.CLAMP_TO_EDGE,
                        LumenAddressMode.CLAMP_TO_EDGE,
                        LumenFilterMode.NEAREST,
                        LumenFilterMode.NEAREST,
                        1, OptionalDouble.of(0.0));
                try (var pass = encoder.createRenderPass(() -> "composite_pass", colorView, Optional.empty())) {
                    pass.setPipeline(compositePipe);
                    pass.bindTexture("Sampler0", translucencyView, clampNearest);
                    pass.draw(3, 1, 0, 0);
                }
                int[] worldPx = readRgbaPixel(colorTex.glHandle(), 16, 16);
                assertTrue(worldPx[0] >= 60 && worldPx[1] >= 155 && worldPx[2] >= 250,
                        "World color must remain sky-blue after translucency composite, got " + Arrays.toString(worldPx));
                assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());

                // --- 3. Single-mip external GL_TEXTURE_2D (default GL_TEXTURE_MAX_LEVEL=1000) with mipmapped sampler ---
                int extTexId = GL11C.glGenTextures();
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, extTexId);
                ByteBuffer cyanPixels = ByteBuffer.allocateDirect(4 * 4 * 4);
                for (int i = 0; i < 16; i++) {
                    cyanPixels.put((byte) 0).put((byte) 255).put((byte) 200).put((byte) 255);
                }
                cyanPixels.flip();
                GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0,
                        GL11C.GL_RGBA8, 4, 4, 0,
                        GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, cyanPixels);
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, 0);

                DirectGlTexture extAdopted = DirectGlTexture.adopt(extTexId, GL11C.GL_TEXTURE_2D,
                        "external_single_mip", LumenGpuTexture.USAGE_TEXTURE_BINDING,
                        LumenGpuFormat.RGBA8_UNORM, 4, 4, 1, 1, false, null);
                DirectGlTextureView extView = new DirectGlTextureView(extAdopted, 0, 1);
                var mipmappedSampler = device.createSampler(
                        LumenAddressMode.REPEAT,
                        LumenAddressMode.REPEAT,
                        LumenFilterMode.LINEAR,
                        LumenFilterMode.LINEAR,
                        1, OptionalDouble.empty());
                LumenRenderPipeline samplePipe = compositePipe.toBuilder()
                        .withLocation(LumenFx.id("test/sample_single_mip"))
                        .withColorTargetState(new LumenColorTargetState(
                                Optional.empty(), LumenGpuFormat.RGBA8_UNORM, LumenColorTargetState.WRITE_ALL))
                        .build();
                try (var pass = encoder.createRenderPass(() -> "single_mip_pass", colorView,
                        Optional.of(new Vector4f(0f, 0f, 0f, 1f)))) {
                    pass.bindTexture("Sampler0", extView, mipmappedSampler);
                    pass.setPipeline(samplePipe);
                    pass.draw(3, 1, 0, 0);
                }
                int[] sampledPx = readRgbaPixel(colorTex.glHandle(), 16, 16);
                assertArrayEquals(new int[]{0, 255, 200, 255}, sampledPx,
                        "Single-mip external texture must sample cyan (not mipmap-incomplete black)");
                assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());

                // --- 4. DirectGlStateGuard restores host textures, samplers, indexed UBOs, VAO, and EBO ---
                int hostVao = GL30C.glGenVertexArrays();
                int hostEbo = GL15C.glGenBuffers();
                int hostUbo0 = GL15C.glGenBuffers();
                int hostUbo1 = GL15C.glGenBuffers();
                int hostTex0 = GL11C.glGenTextures();
                int hostSampler0 = GL33C.glGenSamplers();
                try {
                    GL30C.glBindVertexArray(hostVao);
                    GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, hostEbo);
                    GL15C.glBindBuffer(GL31C.GL_UNIFORM_BUFFER, hostUbo0);
                    GL15C.glBufferData(GL31C.GL_UNIFORM_BUFFER, 512L, GL15C.GL_STATIC_DRAW);
                    GL15C.glBindBuffer(GL31C.GL_UNIFORM_BUFFER, hostUbo1);
                    GL15C.glBufferData(GL31C.GL_UNIFORM_BUFFER, 512L, GL15C.GL_STATIC_DRAW);
                    GL30C.glBindBufferBase(GL31C.GL_UNIFORM_BUFFER, 0, hostUbo0);
                    GL30C.glBindBufferRange(GL31C.GL_UNIFORM_BUFFER, 1, hostUbo1, align, 64L);
                    GL15C.glBindBuffer(GL31C.GL_UNIFORM_BUFFER, hostUbo0);
                    GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
                    GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, hostTex0);
                    GL33C.glBindSampler(0, hostSampler0);

                    try (var pass = encoder.createRenderPass(() -> "isolation_pass", colorView, Optional.empty())) {
                        pass.setUniform("Projection", projSlice);
                        pass.setUniform("DynamicTransforms", dynSlice);
                        pass.bindTexture("Sampler0", extView, mipmappedSampler);
                        pass.setPipeline(pMagenta);
                        pass.setVertexBuffer(0, leftVb.slice());
                        pass.draw(6, 1, 0, 0);
                        pass.setPipeline(samplePipe);
                        pass.draw(3, 1, 0, 0);
                    }

                    assertEquals(hostVao, GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING));
                    assertEquals(hostEbo, GL11C.glGetInteger(GL15C.GL_ELEMENT_ARRAY_BUFFER_BINDING));
                    assertEquals(hostUbo0, GL30C.glGetIntegeri(GL31C.GL_UNIFORM_BUFFER_BINDING, 0));
                    assertEquals(hostUbo1, GL30C.glGetIntegeri(GL31C.GL_UNIFORM_BUFFER_BINDING, 1));
                    assertEquals(align, GL32C.glGetInteger64i(GL31C.GL_UNIFORM_BUFFER_START, 1));
                    assertEquals(64L, GL32C.glGetInteger64i(GL31C.GL_UNIFORM_BUFFER_SIZE, 1));
                    assertEquals(hostUbo0, GL11C.glGetInteger(GL31C.GL_UNIFORM_BUFFER_BINDING));
                    GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
                    assertEquals(hostTex0, GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D));
                    assertEquals(hostSampler0, GL11C.glGetInteger(GL33C.GL_SAMPLER_BINDING));
                    assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());
                } finally {
                    GL30C.glBindVertexArray(0);
                    GL30C.glDeleteVertexArrays(hostVao);
                    GL15C.glDeleteBuffers(hostEbo);
                    GL15C.glDeleteBuffers(hostUbo0);
                    GL15C.glDeleteBuffers(hostUbo1);
                    GL11C.glDeleteTextures(hostTex0);
                    GL33C.glDeleteSamplers(hostSampler0);
                    GL11C.glDeleteTextures(extTexId);
                }

                // --- 5. Default billboard orientation (MC 1.20.1 +Z Camera.rotation() normalization) under cull=true ---
                Camera testCamera = new Camera() {
                    { setRotation(0.0f, 0.0f); }
                };
                Quaternionf camRot = LumenMcCompat.cameraRotation(testCamera);
                Vector3f billboardNormal = camRot.transform(new Vector3f(0f, 0f, 1f));
                assertTrue(billboardNormal.z < -0.99f,
                        "Normalized cameraRotation(yRot=0,xRot=0) must orient billboard +Z normal toward viewer (-Z), got " + billboardNormal);

                // Render TileParticleRenderer's exact quad vertices with cull=true and camera-relative view looking +Z
                Vector3f[] tileQuad = {
                        new Vector3f(1f, -1f, 0f),
                        new Vector3f(1f, 1f, 0f),
                        new Vector3f(-1f, 1f, 0f),
                        new Vector3f(-1f, -1f, 0f)
                };
                for (var v : tileQuad) {
                    v.mul(0.8f);
                    camRot.transform(v);
                    v.add(0f, 0f, 3.0f); // 3 blocks in front along +Z (yRot=0 looks +Z)
                }
                ByteBuffer bbBuf = ByteBuffer.allocateDirect(6 * 12).order(ByteOrder.nativeOrder());
                for (int idx : new int[]{0, 1, 2, 0, 2, 3}) {
                    bbBuf.putFloat(tileQuad[idx].x).putFloat(tileQuad[idx].y).putFloat(tileQuad[idx].z);
                }
                bbBuf.flip();
                var bbVb = device.createBuffer(() -> "billboard_vb",
                        LumenGpuBuffer.USAGE_VERTEX, bbBuf);
                Matrix4f perspMat = new Matrix4f().perspective((float) Math.toRadians(70.0), 1.0f, 0.05f, 100.0f);
                Matrix4f lookSouthMat = new Matrix4f().lookAt(0f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f);
                ByteBuffer bbProj = LumenStd140Builder.intoBuffer(ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()))
                        .putMat4f(perspMat).get();
                ByteBuffer bbDyn = LumenStd140Builder.intoBuffer(ByteBuffer.allocateDirect(160).order(ByteOrder.nativeOrder()))
                        .putMat4f(lookSouthMat).putVec4(1f, 1f, 1f, 1f).putVec3(0f, 0f, 0f).putMat4f(new Matrix4f().identity()).get();
                var bbProjSlice = device.transientMemory().uploadGpu(bbProj, align, LumenGpuBuffer.USAGE_UNIFORM);
                var bbDynSlice = device.transientMemory().uploadGpu(bbDyn, align, LumenGpuBuffer.USAGE_UNIFORM);
                LumenRenderPipeline culledBillboardPipe = pMagenta.toBuilder()
                        .withLocation(LumenFx.id("test/culled_billboard"))
                        .withCull(true)
                        .build();
                try (var pass = encoder.createRenderPass(() -> "culled_billboard_pass", colorView,
                        Optional.of(new Vector4f(0f, 0f, 0f, 1f)))) {
                    pass.setUniform("Projection", bbProjSlice);
                    pass.setUniform("DynamicTransforms", bbDynSlice);
                    pass.setPipeline(culledBillboardPipe);
                    pass.setVertexBuffer(0, bbVb.slice());
                    pass.draw(6, 1, 0, 0);
                }
                int[] bbCenterPx = readRgbaPixel(colorTex.glHandle(), 16, 16);
                assertArrayEquals(new int[]{255, 0, 255, 255}, bbCenterPx,
                        "Default-cull billboard must NOT be back-face culled under normalized cameraRotation");
                bbVb.close();
                assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());

                // --- 6. Real-GPU end-to-end prism_sentinel.lfmesh render through production instance_mesh.vsh + color.fsh ---
                Path sentinelPath = Path.of("../examples/showcase-pack/assets/lumenfx_showcase/lumenfx/meshes/prism_sentinel.lfmesh");
                if (!Files.isRegularFile(sentinelPath)) {
                    sentinelPath = Path.of("examples/showcase-pack/assets/lumenfx_showcase/lumenfx/meshes/prism_sentinel.lfmesh");
                }
                assertTrue(Files.isRegularFile(sentinelPath), "Expected prism_sentinel.lfmesh");
                var sentinelAsset = StaticMeshAssetLoader.fromGeometry(
                        StaticMeshGeometryLoader.load(
                                Files.readAllBytes(sentinelPath), LumenFx.id("prism_sentinel")));
                assertTrue(sentinelAsset.extendedBounds().extent().y > 50.0, "Sentinel extent Y must be in cm");
                assertTrue(sentinelAsset.extendedBounds().extent().z > 30.0, "Sentinel extent Z (height) must be in cm");
                var sentinelGeom = sentinelAsset.lods().get(0).geometry();
                assertNotNull(sentinelGeom);

                Path shadersDir = Path.of("../common/src/main/resources/assets");
                if (!Files.isDirectory(shadersDir)) {
                    shadersDir = Path.of("common/src/main/resources/assets");
                }
                Path finalShadersDir = shadersDir;
                LumenShaderSource prodShaders = (id, type) -> {
                    String ext = type == LumenShaderType.VERTEX ? ".vsh" : ".fsh";
                    String p = id.getPath().startsWith("shaders/") ? id.getPath() : "shaders/" + id.getPath();
                    if (!p.endsWith(ext)) p = p + ext;
                    Path f = finalShadersDir.resolve(id.getNamespace()).resolve(p);
                    if (Files.isRegularFile(f)) {
                        try { return Files.readString(f, StandardCharsets.UTF_8); }
                        catch (IOException e) { throw new UncheckedIOException(e); }
                    }
                    return null;
                };
                DirectGlDevice meshDev = new DirectGlDevice(prodShaders, key -> {
                    String k = key.toString();
                    int colon = k.indexOf(':');
                    String ns = colon >= 0 ? k.substring(0, colon) : "minecraft";
                    String p = colon >= 0 ? k.substring(colon + 1) : k;
                    Path f = finalShadersDir.resolve(ns).resolve(p);
                    if (Files.isRegularFile(f)) {
                        try { return Files.readString(f, StandardCharsets.UTF_8); }
                        catch (IOException e) { throw new UncheckedIOException(e); }
                    }
                    return null;
                });
                try {
                    DirectGlCommandEncoder meshEnc = (DirectGlCommandEncoder) meshDev.createCommandEncoder();
                    int mAlign = Math.max(256, meshDev.getDeviceInfo().limits().minUniformOffsetAlignment());
                    // Upload prism sentinel vertices (RGBA32F texels) and indices
                    long vBytes = (long) sentinelGeom.vertexCount() * sentinelGeom.vertexTexels() * 16L;
                    ByteBuffer vData = ByteBuffer.allocateDirect((int) vBytes).order(ByteOrder.nativeOrder());
                    sentinelGeom.writeVertices(vData);
                    vData.flip();
                    var sentinelVertBuf = meshDev.createBuffer(() -> "sentinel_verts",
                            LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, vData);
                    ByteBuffer iData = ByteBuffer.allocateDirect(sentinelGeom.indexCount() * 4).order(ByteOrder.nativeOrder());
                    for (int k = 0; k < sentinelGeom.indexCount(); k++) iData.putInt(sentinelGeom.index(k));
                    iData.flip();
                    var sentinelIdxBuf = meshDev.createBuffer(() -> "sentinel_idx",
                            LumenGpuBuffer.USAGE_INDEX, iData);
                    ByteBuffer infoData = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
                            .putInt(sentinelGeom.vertexTexels()).putInt(sentinelGeom.textureCoordinateCount())
                            .putInt(sentinelGeom.wideTextureCoordinates() ? 1 : 0).putInt(0);
                    infoData.flip();
                    var sentinelInfoSlice = meshDev.transientMemory().uploadGpu(infoData, mAlign,
                            LumenGpuBuffer.USAGE_UNIFORM);

                    // Pack 1 prism sentinel mesh instance at (0, 0, -2.5) relative to camera, scale 1.8, hot magenta (1.0, 0.11, 0.63, 1.0)
                    ByteBuffer instData = ByteBuffer.allocateDirect(35 * 4).order(ByteOrder.nativeOrder());
                    // Center (XZY cm): mc=(0, -0.4, -2.5) -> xzy_cm=(0, -250, -40)
                    instData.putFloat(0f).putFloat(-250f).putFloat(-40f);
                    // Orientation: identity
                    instData.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(1f);
                    // ScaleCamera: (1.8, 1.8, 1.8, 0)
                    instData.putFloat(1.8f).putFloat(1.8f).putFloat(1.8f).putFloat(0f);
                    // Velocity: (0, 0, 0, 1.0 -> Shuriken)
                    instData.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(1f);
                    // Color: hot magenta
                    instData.putFloat(1f).putFloat(0.11f).putFloat(0.63f).putFloat(1f);
                    // MaterialData, ParticleData
                    instData.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f);
                    instData.putFloat(0.2f).putFloat(0.5f).putFloat(0f).putFloat(15f);
                    // OwnerPositionScale (0, 0, 0, 1.0), MeshOwnerRotation (0, 0, 0, 1)
                    instData.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(1f);
                    instData.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(1f);
                    instData.flip();
                    var instVb = meshDev.createBuffer(() -> "sentinel_inst",
                            LumenGpuBuffer.USAGE_VERTEX, instData);

                    ByteBuffer extraData = ByteBuffer.allocateDirect(40 * 4).order(ByteOrder.nativeOrder());
                    for (int k = 0; k < 40; k++) extraData.putFloat(k >= 36 ? 1f : (k == 0 || k == 1 ? 1f : 0f));
                    extraData.flip();
                    var extraBuf = meshDev.createBuffer(() -> "sentinel_extra",
                            LumenGpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, extraData);
                    ByteBuffer extraInfo = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder())
                            .putInt(0).putInt(40).putInt(1).putInt(0);
                    extraInfo.flip();
                    var extraInfoSlice = meshDev.transientMemory().uploadGpu(extraInfo, mAlign,
                            LumenGpuBuffer.USAGE_UNIFORM);

                    ByteBuffer meshData = ByteBuffer.allocateDirect(96).order(ByteOrder.nativeOrder())
                            .putFloat(1f).putFloat(1f).putFloat(1f).putFloat(0f)
                            .putFloat(0f).putFloat(0f).putFloat(0f).putFloat(1f)
                            .putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f)
                            .putFloat(0f).putFloat(0f).putFloat(0f).putFloat(2f)
                            .putFloat(0f).putFloat(0f).putFloat(1f).putFloat(2f)
                            .putFloat(1f).putFloat(1f).putFloat(1f).putFloat(1f);
                    meshData.flip();
                    var meshDataSlice = meshDev.transientMemory().uploadGpu(meshData, mAlign,
                            LumenGpuBuffer.USAGE_UNIFORM);

                    ByteBuffer viewData = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder())
                            .putFloat(1f).putFloat(0f).putFloat(0f).putFloat(0f)
                            .putFloat(0f).putFloat(1f).putFloat(0f).putFloat(0f)
                            .putFloat(0.5f).putFloat(0.5f).putFloat(0f).putFloat(0f)
                            .putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f);
                    viewData.flip();
                    var viewSlice = meshDev.transientMemory().uploadGpu(viewData, mAlign,
                            LumenGpuBuffer.USAGE_UNIFORM);

                    ByteBuffer frameData = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder())
                            .putFloat(1f).putFloat(0f).putFloat(0f).putFloat(0f)
                            .putFloat(0f).putFloat(1f).putFloat(0f).putFloat(0f);
                    frameData.flip();
                    var frameSlice = meshDev.transientMemory().uploadGpu(frameData, mAlign,
                            LumenGpuBuffer.USAGE_UNIFORM);

                    Matrix4f sentinelMv = new Matrix4f().lookAt(0f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f);
                    ByteBuffer sentinelProjBuf = LumenStd140Builder.intoBuffer(ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder()))
                            .putMat4f(perspMat).get();
                    ByteBuffer sentinelDynBuf = LumenStd140Builder.intoBuffer(ByteBuffer.allocateDirect(160).order(ByteOrder.nativeOrder()))
                            .putMat4f(sentinelMv).putVec4(1f, 1f, 1f, 1f).putVec3(0f, 0f, 0f).putMat4f(new Matrix4f().identity()).get();
                    var sentinelProjSlice = meshDev.transientMemory().uploadGpu(sentinelProjBuf, mAlign,
                            LumenGpuBuffer.USAGE_UNIFORM);
                    var sentinelDynSlice = meshDev.transientMemory().uploadGpu(sentinelDynBuf, mAlign,
                            LumenGpuBuffer.USAGE_UNIFORM);

                    LumenVertexFormat meshFmt = LumenVertexFormat.builder(1)
                            .addAttribute("Center", LumenGpuFormat.RGB32_FLOAT).addAttribute("Orientation", LumenGpuFormat.RGBA32_FLOAT)
                            .addAttribute("ScaleCamera", LumenGpuFormat.RGBA32_FLOAT).addAttribute("Velocity", LumenGpuFormat.RGBA32_FLOAT)
                            .addAttribute("Color", LumenGpuFormat.RGBA32_FLOAT).addAttribute("MaterialData", LumenGpuFormat.RGBA32_FLOAT)
                            .addAttribute("ParticleData", LumenGpuFormat.RGBA32_FLOAT).addAttribute("OwnerPositionScale", LumenGpuFormat.RGBA32_FLOAT)
                            .addAttribute("MeshOwnerRotation", LumenGpuFormat.RGBA32_FLOAT).build();
                    var meshBindings = LumenBindGroupLayout.builder()
                            .withUniform("EffectFrame", LumenUniformType.UNIFORM_BUFFER)
                            .withUniform("EffectView", LumenUniformType.UNIFORM_BUFFER)
                            .withUniform("NiagaraExtraInfo", LumenUniformType.UNIFORM_BUFFER)
                            .withUniform("NiagaraExtraData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT)
                            .withUniform("NiagaraMeshData", LumenUniformType.UNIFORM_BUFFER)
                            .withUniform("NiagaraMeshInfo", LumenUniformType.UNIFORM_BUFFER)
                            .withUniform("NiagaraMeshVertices", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.RGBA32_FLOAT)
                            .build();
                    LumenRenderPipeline sentinelPipe = LumenRenderPipeline.builder()
                            .withLocation(LumenFx.id("test/prism_sentinel_mesh"))
                            .withVertexShader(LumenFx.id("core/instance_mesh"))
                            .withFragmentShader(LumenFx.id("core/color"))
                            .withShaderDefine("LFX_KIND_MESH", 1)
                            .withShaderDefine("LFX_GPU_NIAGARA", 0)
                            .withShaderDefine("LFX_MESH_SCENE", 0)
                            .withShaderDefine("LFX_DYNAMIC_MESH", 0)
                            .withShaderDefine("LFX_EXTRA_MATERIAL", 0)
                            .withShaderDefine("LFX_PARTICLE_MOTION", 0)
                            .withShaderDefine("LFX_APPLY_FOG", 0)
                            .withShaderDefine("LFX_PIXEL_FOG", 0)
                            .withShaderDefine("LFX_MACRO_UV", 0)
                            .withShaderDefine("LFX_DEPTH_PROJECTION", 0)
                            .withShaderDefine("LFX_SG_UV4_MASK", 0)
                            .withShaderDefine("LFX_VERTEX_MATERIAL", 0)
                            .withShaderDefine("LFX_TRANSLUCENCY_LIGHTING", 0)
                            .withShaderDefine("LFX_TLV_VERTEX", 0)
                            .withShaderDefine("LFX_TRANSLUCENT_MOTION_LOG", 0)
                            .withBindGroupLayout(LumenBindGroupLayout.MATRICES_PROJECTION)
                            .withBindGroupLayout(meshBindings)
                            .withVertexBinding(0, meshFmt)
                            .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                            .withColorTargetState(new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA8_UNORM, LumenColorTargetState.WRITE_ALL))
                            .withCull(false)
                            .build();
                    var sentinelTarget = meshDev.createTexture(() -> "sentinel_target",
                            LumenGpuTexture.USAGE_RENDER_ATTACHMENT
                                    | LumenGpuTexture.USAGE_COPY_SRC,
                            LumenGpuFormat.RGBA8_UNORM, 64, 64, 1, 1);
                    var sentinelTargetView = meshDev.createTextureView(sentinelTarget);
                    try (var pass = meshEnc.createRenderPass(() -> "sentinel_mesh_pass", sentinelTargetView,
                            Optional.of(new Vector4f(0f, 0f, 0f, 1f)))) {
                        pass.setUniform("Projection", sentinelProjSlice);
                        pass.setUniform("DynamicTransforms", sentinelDynSlice);
                        pass.setPipeline(sentinelPipe);
                        pass.setUniform("EffectFrame", frameSlice);
                        pass.setUniform("EffectView", viewSlice);
                        pass.setUniform("NiagaraMeshData", meshDataSlice);
                        pass.setUniform("NiagaraMeshInfo", sentinelInfoSlice);
                        pass.setUniform("NiagaraMeshVertices", sentinelVertBuf);
                        pass.setUniform("NiagaraExtraData", extraBuf);
                        pass.setUniform("NiagaraExtraInfo", extraInfoSlice);
                        pass.setVertexBuffer(0, instVb.slice());
                        pass.setIndexBuffer(sentinelIdxBuf, LumenIndexType.INT);
                        pass.drawIndexed(sentinelGeom.indexCount(), 1, 0, 0, 0);
                    }
                    int magentaPixels = countPixelsMatching(sentinelTarget.glHandle(), 64, 64, 200, 80, 120);
                    assertTrue(magentaPixels >= 50,
                            "prism_sentinel.lfmesh must render visible full-scale prism geometry (>=50 magenta pixels), got " + magentaPixels);
                    assertEquals(GL11C.GL_NO_ERROR, GL11C.glGetError());

                    sentinelTargetView.close();
                    sentinelTarget.close();
                    extraBuf.close();
                    instVb.close();
                    sentinelIdxBuf.close();
                    sentinelVertBuf.close();
                } finally {
                    meshDev.close();
                }

                clampNearest.close();
                mipmappedSampler.close();
                leftVb.close();
                rightVb.close();
                translucencyView.close();
                translucencyTex.close();
                srcDepth.close();
                dstDepth.close();
                colorView.close();
                colorTex.close();
            } finally {
                device.close();
            }
        } finally {
            if (window != 0L) {
                GLFW.glfwDestroyWindow(window);
            }
            GLFW.glfwTerminate();
        }
    }

    private static void putQuad(ByteBuffer buf, float x0, float y0, float x1, float y1) {
        buf.putFloat(x0).putFloat(y0).putFloat(0f);
        buf.putFloat(x1).putFloat(y0).putFloat(0f);
        buf.putFloat(x1).putFloat(y1).putFloat(0f);
        buf.putFloat(x0).putFloat(y0).putFloat(0f);
        buf.putFloat(x1).putFloat(y1).putFloat(0f);
        buf.putFloat(x0).putFloat(y1).putFloat(0f);
    }

    private static int[] readRgbaPixel(int glTexId, int x, int y) {
        int fbo = GL30C.glGenFramebuffers();
        int prevRead = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        try {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, fbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER,
                    GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, glTexId, 0);
            GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            ByteBuffer px = ByteBuffer.allocateDirect(4);
            GL11C.glReadPixels(x, y, 1, 1,
                    GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px);
            return new int[]{px.get(0) & 0xFF, px.get(1) & 0xFF, px.get(2) & 0xFF, px.get(3) & 0xFF};
        } finally {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, prevRead);
            GL30C.glDeleteFramebuffers(fbo);
        }
    }

    private static int countPixelsMatching(int glTexId, int width, int height, int minR, int maxG, int minB) {
        int fbo = GL30C.glGenFramebuffers();
        int prevRead = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        try {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, fbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER,
                    GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, glTexId, 0);
            GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            ByteBuffer px = ByteBuffer.allocateDirect(width * height * 4);
            GL11C.glReadPixels(0, 0, width, height,
                    GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, px);
            int count = 0;
            for (int i = 0; i < width * height; i++) {
                int r = px.get(i * 4) & 0xFF;
                int g = px.get(i * 4 + 1) & 0xFF;
                int b = px.get(i * 4 + 2) & 0xFF;
                if (r >= minR && g <= maxG && b >= minB) count++;
            }
            return count;
        } finally {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, prevRead);
            GL30C.glDeleteFramebuffers(fbo);
        }
    }

    private static void drainGlErrors() {
        while (GL11C.glGetError() != GL11C.GL_NO_ERROR) {
            // drain
        }
    }
}
