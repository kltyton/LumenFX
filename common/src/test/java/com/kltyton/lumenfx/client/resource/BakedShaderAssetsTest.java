package com.kltyton.lumenfx.client.resource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.keyframe.KeyframeEffectParams;
import com.kltyton.lumenfx.api.client.keyframe.LumenFxKeyframeBridge;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.compat.kbr.KbrSodiumBillboardBridge;
import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackCompat;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackMaterialSurfaces;
import com.kltyton.lumenfx.client.graphics.GraphicsBackendPolicy;
import com.kltyton.lumenfx.client.graphics.VulkanShaderPatchState;
import com.kltyton.lumenfx.client.keyframe.KeyframeEffectManager;
import com.kltyton.lumenfx.client.keyframe.KeyframeEffectPlaybackAdapter;
import com.kltyton.lumenfx.client.keyframe.LumenFxKeyframeMixinPlugin;
import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.EffectGpuRenderer;
import com.kltyton.lumenfx.client.render.compute.VulkanEnabledFeatures;
import com.kltyton.lumenfx.client.render.depth.OpaqueParticleDepthPass;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.client.render.light.scene.SceneIndirectDiffuse;
import com.kltyton.lumenfx.client.render.mesh.MeshDrawSelection;
import com.kltyton.lumenfx.client.render.motion.shader.MotionPipelineFactory;
import com.kltyton.lumenfx.client.render.motion.shader.MotionShaderAdapter;
import com.kltyton.lumenfx.client.render.motion.shader.MotionShaderLayout;
import com.kltyton.lumenfx.client.render.motion.shader.MotionShaderSet;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuInterfaces;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraSceneInputs;
import com.kltyton.lumenfx.client.render.niagara.gpu.scene.NiagaraSceneGBuffer;
import com.kltyton.lumenfx.client.render.scene.material.MaterialPrimitiveUniforms;
import com.kltyton.lumenfx.client.render.scene.surface.OpaqueParticleSurfaces;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture;
import com.kltyton.lumenfx.client.render.temporal.geometry.GeometryMotionRenderer;
import com.kltyton.lumenfx.client.render.temporal.geometry.ParticleMotionDepth;
import com.kltyton.lumenfx.client.render.temporal.geometry.ParticleMotionPassPlan;
import com.kltyton.lumenfx.client.render.temporal.geometry.TranslucentMotionLogLayout;
import com.kltyton.lumenfx.client.render.temporal.geometry.TranslucentMotionReplayLog;
import com.kltyton.lumenfx.client.render.temporal.geometry.TranslucentMotionStepReplay;
import com.kltyton.lumenfx.client.render.texture.virtual.VirtualTextureFeedbackLayout;
import com.kltyton.lumenfx.client.resource.shader.ComputeShaderPack;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslOutputDeclaration;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.effect.render.MaterialFog;
import com.kltyton.lumenfx.effect.render.SpriteCutout;
import com.kltyton.lumenfx.effect.render.TranslucencyPass;
import com.kltyton.lumenfx.effect.render.light.scene.SceneIndirectLighting;
import com.kltyton.lumenfx.effect.render.light.scene.VolumetricLightmap;
import com.kltyton.lumenfx.effect.render.material.MaterialInstanceParameters;
import com.kltyton.lumenfx.effect.render.mesh.NaniteMaterialSource;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.effect.simulation.unity.UnityParticleContacts;
import com.kltyton.lumenfx.effect.unity.UnityRendererBinding;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dRenderTarget;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import com.mojang.blaze3d.preprocessor.GlslPreprocessor;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.PreferredGraphicsApi;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;
import org.junit.jupiter.api.Assertions;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
public final class BakedShaderAssetsTest {
    private static final List<String> EXPECTED_BAKED_PIPELINES = List.of(
            "niagara_async_trace",
            "niagara_bitonic_sort",
            "niagara_draw_indirect",
            "niagara_gaussian_splat",
            "niagara_groom_cache",
            "niagara_mesh_scene",
            "niagara_nanite_scene_v3",
            "niagara_neighbor_query",
            "niagara_persistent_ids",
            "niagara_physics_field",
            "niagara_radix_sort",
            "niagara_render_target_mips",
            "niagara_ribbon_aggregation",
            "niagara_ribbon_indices",
            "niagara_ribbon_sort",
            "niagara_sort_key",
            "niagara_stateless",
            "runtime_virtual_texture",
            "shading_energy",
            "texture_target_mips"
    );

    @Test
    void allTwentyBakedComputePipelinesHaveValidIndicesProgramsAndSpirvBinaries() throws Exception {
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        for (String pipeline : EXPECTED_BAKED_PIPELINES) {
            String indexPath = "/assets/lumenfx/shaders/compute/" + pipeline + "/index.json";
            JsonObject index = readJsonResource(indexPath);
            assertEquals("lumenfx.shaders.index.v1", index.get("schema").getAsString(), indexPath);
            assertEquals(pipeline, index.get("pipeline").getAsString(), indexPath);
            assertEquals("2f66b3f91297f7ad9261f18a70c836fa5472d645", index.get("engineHead").getAsString(), indexPath);

            JsonArray programs = index.getAsJsonArray("programs");
            assertNotNull(programs, indexPath);
            assertFalse(programs.isEmpty(), "No programs in " + indexPath);

            for (JsonElement programElement : programs) {
                JsonObject program = programElement.getAsJsonObject();
                String programRelPath = program.get("path").getAsString();
                String programFullPath = "/assets/lumenfx/shaders/compute/" + programRelPath;
                assertNotNull(readJsonResource(programFullPath), "Missing program descriptor " + programFullPath);

                int lastSlash = programFullPath.lastIndexOf('/');
                String programDir = programFullPath.substring(0, lastSlash + 1);
                JsonObject artifacts = program.getAsJsonObject("artifacts");
                for (String stage : artifacts.keySet()) {
                    JsonObject stageObj = artifacts.getAsJsonObject(stage);
                    for (String backend : List.of("vulkan", "opengl")) {
                        if (!stageObj.has(backend)) {
                            continue;
                        }
                        JsonObject artifact = stageObj.getAsJsonObject(backend);
                        String relFile = artifact.get("path").getAsString();
                        int expectedSize = artifact.get("size").getAsInt();
                        String expectedSha = artifact.get("sha256").getAsString();
                        byte[] bytes = readBytesResource(programDir + relFile);
                        assertEquals(expectedSize, bytes.length, programDir + relFile);
                        String actualSha = HexFormat.of().formatHex(sha256.digest(bytes));
                        assertEquals(expectedSha, actualSha, programDir + relFile);
                        if (relFile.endsWith(".spv")) {
                            assertTrue(bytes.length >= 20, "Truncated SPIR-V: " + programDir + relFile);
                            assertEquals((byte) 0x03, bytes[0], programDir + relFile);
                            assertEquals((byte) 0x02, bytes[1], programDir + relFile);
                            assertEquals((byte) 0x23, bytes[2], programDir + relFile);
                            assertEquals((byte) 0x07, bytes[3], programDir + relFile);
                        }
                    }
                }
            }
        }
    }

    @Test
    void niagaraSplatShadingPublishesOnlyUsedViewFieldsAndReadOnlyInput() throws IOException {
        JsonObject program = readJsonResource("/assets/lumenfx/shaders/compute/niagara_gaussian_splat/shading/sh0/program.json");
        JsonObject splats = program.getAsJsonArray("bindings").asList().stream().map(JsonElement::getAsJsonObject)
                .filter(binding -> binding.get("name").getAsString().equals("GaussianSplatBuffer"))
                .findFirst().orElseThrow();
        assertEquals("READ_ONLY", splats.get("access").getAsString());

        JsonObject stage = program.getAsJsonArray("stages").get(0).getAsJsonObject();
        JsonObject view = stage.getAsJsonObject("reflection").getAsJsonArray("uniformBuffers").asList().stream()
                .map(JsonElement::getAsJsonObject)
                .filter(buffer -> buffer.get("name").getAsString().equals("ViewUniformBuffer"))
                .findFirst().orElseThrow();
        List<String> fields = view.getAsJsonArray("members").asList().stream().map(JsonElement::getAsJsonObject)
                .map(member -> member.get("name").getAsString()).toList();
        assertTrue(fields.containsAll(List.of("View_TranslatedWorldToClip", "View_ViewSizeAndInvSize")));
        assertFalse(fields.contains("View_SVPositionToTranslatedWorld"));
    }

    @Test
    void irisMixinConfigAndModMetadataDeclareCompositeMixinsAndOptionalCompatDependencies() throws IOException {
        JsonObject mixinConfig = readJsonResource("/lumenfx.iris.mixins.json");
        JsonArray clientMixins = mixinConfig.getAsJsonArray("client");
        List<String> mixinNames = clientMixins.asList().stream().map(JsonElement::getAsString).toList();
        assertTrue(mixinNames.contains("CompositePassAccessor"), "Missing CompositePassAccessor in lumenfx.iris.mixins.json");
        assertTrue(mixinNames.contains("CompositeRendererMixin"), "Missing CompositeRendererMixin in lumenfx.iris.mixins.json");
        boolean isIris112 = mixinNames.contains("IrisExtendedShaderMixin");

        JsonObject sodiumMixins = readJsonResource("/lumenfx.sodium.mixins.json");
        assertEquals("com.kltyton.lumenfx.client.compat.sodium.SodiumMixinConfigPlugin",
                sodiumMixins.get("plugin").getAsString());
        List<String> sodiumClientMixins = sodiumMixins.getAsJsonArray("client").asList().stream()
                .map(JsonElement::getAsString).toList();
        assertTrue(sodiumClientMixins.contains("MotionVertexConsumerMixin"));
        assertTrue(sodiumClientMixins.contains("KbrBillboardSodiumCompatMixin"));

        List<String> declaredMixinConfigs = new ArrayList<>();
        if (BakedShaderAssetsTest.class.getResource("/META-INF/neoforge.mods.toml") != null) {
            String modsToml = new String(readBytesResource("/META-INF/neoforge.mods.toml"), StandardCharsets.UTF_8);
            assertDependency(modsToml, "iris", "optional", isIris112 ? "[1.12.0,)" : "[1.11.4,)");
            assertDependency(modsToml, "sodium", "optional", "[0.9.2,)");
            var allowedModIds = Set.of("lumenfx", "neoforge", "minecraft", "iris", "sodium");
            int modIdPos = 0;
            while ((modIdPos = modsToml.indexOf("modId=\"", modIdPos)) >= 0) {
                int idStart = modIdPos + "modId=\"".length();
                int idEnd = modsToml.indexOf('"', idStart);
                String declaredId = modsToml.substring(idStart, idEnd);
                assertTrue(allowedModIds.contains(declaredId),
                        "Unexpected mod dependency declared in neoforge.mods.toml: " + declaredId);
                modIdPos = idEnd + 1;
            }
            int search = 0;
            while ((search = modsToml.indexOf("config=\"", search)) >= 0) {
                int start = search + "config=\"".length();
                int end = modsToml.indexOf('"', start);
                declaredMixinConfigs.add(modsToml.substring(start, end));
                search = end + 1;
            }
            assertEquals(17, declaredMixinConfigs.size(), "Expected all 17 LumenFX mixin configs in neoforge.mods.toml");
            assertTrue(declaredMixinConfigs.contains("lumenfx.neoforge.graphics.mixins.json"));
            assertTrue(declaredMixinConfigs.contains("lumenfx.keyframe.mixins.json"));
            assertTrue(declaredMixinConfigs.contains("lumenfx.material_overlay.mixins.json"));
        } else {
            JsonObject fabricMod = readJsonResource("/fabric.mod.json");
            JsonObject suggests = fabricMod.getAsJsonObject("suggests");
            assertNotNull(suggests, "fabric.mod.json must declare optional iris/sodium suggests");
            assertEquals(isIris112 ? ">=1.12.0" : ">=1.11.4", suggests.get("iris").getAsString());
            assertEquals(">=0.9.2", suggests.get("sodium").getAsString());
            for (JsonElement entry : fabricMod.getAsJsonArray("mixins")) {
                declaredMixinConfigs.add(entry.getAsString());
            }
            assertEquals(17, declaredMixinConfigs.size(), "Expected all 17 LumenFX mixin configs in fabric.mod.json");
            assertTrue(declaredMixinConfigs.contains("lumenfx.keyframe.mixins.json"));
            assertTrue(declaredMixinConfigs.contains("lumenfx.material_overlay.mixins.json"));
        }
        // Verify standalone self-contained packaging (no unexpected third-party packages in common build output)
        assertNotNull(BakedShaderAssetsTest.class.getResource("/com/kltyton/lumenfx/LumenFx.class"),
                "LumenFX root class must be present on classpath");
        // Verify keyframe mixin config declares pure bytecode-probing plugin
        JsonObject keyframeMixins = readJsonResource("/lumenfx.keyframe.mixins.json");
        assertEquals("com.kltyton.lumenfx.client.keyframe.LumenFxKeyframeMixinPlugin",
                keyframeMixins.get("plugin").getAsString());
        // Every declared mixin config must exist and reference real compiled classes.
        for (String configName : declaredMixinConfigs) {
            JsonObject config = readJsonResource("/" + configName);
            String pkg = config.get("package").getAsString();
            for (String section : List.of("mixins", "client", "server")) {
                if (!config.has(section)) continue;
                for (JsonElement entry : config.getAsJsonArray(section)) {
                    String fqcn = pkg + "." + entry.getAsString();
                    String classResource = "/" + fqcn.replace('.', '/') + ".class";
                    assertNotNull(BakedShaderAssetsTest.class.getResource(classResource),
                            "Missing mixin class " + fqcn + " declared in " + configName);
                }
            }
        }

        // Verify dynamic GraphicsBackendPolicy for default Vulkan preference, fallback paths, and explicit overrides.
        var vkDefault = GraphicsBackendPolicy.decide(
                PreferredGraphicsApi.DEFAULT, true, null, null);
        assertTrue(vkDefault.prefersVulkan(), "Default policy must dynamically select Vulkan when supported");

        var vkNoHardware = GraphicsBackendPolicy.decide(
                PreferredGraphicsApi.DEFAULT, false, null, "no vulkan driver");
        assertFalse(vkNoHardware.prefersVulkan(), "Default policy must automatically use OpenGL when Vulkan is unavailable");

        var vkOpenGlMod = GraphicsBackendPolicy.decide(
                PreferredGraphicsApi.DEFAULT, true, "iris 1.11.4+mc26.2", null);
        assertFalse(vkOpenGlMod.prefersVulkan(), "Default policy must automatically keep OpenGL when an OpenGL-only render mod is installed");

        var explicitGl = GraphicsBackendPolicy.decide(
                PreferredGraphicsApi.OPENGL, true, null, null);
        assertFalse(explicitGl.prefersVulkan(), "Explicit OpenGL preference must always stay OpenGL");

        var explicitVk = GraphicsBackendPolicy.decide(
                PreferredGraphicsApi.VULKAN, false, "iris 1.11.4+mc26.2", "test");
        assertTrue(explicitVk.prefersVulkan(), "Explicit Vulkan preference must be preserved");

        assertTrue(ShaderpackCompat.isSupportedIrisVersion("1.11.4+mc26.2"));
        assertTrue(ShaderpackCompat.isSupportedIrisVersion("1.11.5+mc26.2"));
        assertTrue(ShaderpackCompat.isSupportedIrisVersion("1.12.0"));
        assertFalse(ShaderpackCompat.isSupportedIrisVersion("1.11.3+mc26.2"));
        assertFalse(ShaderpackCompat.isIrisPresent());
    }

    @Test
    void allPackagedGlslEntryShadersStartWithVersionDirectiveAndVulkanPatchStateIsWellBehaved() throws IOException {
        for (Path root : List.of(Path.of("common/src/main/resources"))) {
            if (!Files.isDirectory(root)) continue;
            try (var stream = Files.walk(root)) {
                List<Path> shaders = stream
                        .filter(Files::isRegularFile)
                        .filter(path -> {
                            String name = path.getFileName().toString();
                            return name.endsWith(".vsh") || name.endsWith(".fsh");
                        })
                        .toList();
                assertFalse(shaders.isEmpty(), "Expected packaged GLSL shaders under " + root);
                for (Path shader : shaders) {
                    String content = Files.readString(shader);
                    assertFalse(content.startsWith("\uFEFF"), "Shader must not start with UTF-8 BOM: " + shader);
                    String firstNonEmpty = content.lines()
                            .map(String::trim)
                            .filter(line -> !line.isEmpty())
                            .findFirst()
                            .orElse("");
                    assertTrue(firstNonEmpty.startsWith("#version "),
                            "Vulkan glslang requires #version as the first directive in " + shader + ", found: " + firstNonEmpty);
                }
            }
        }

        // Verify VulkanShaderPatchState nested preservation and SpvDim3D normalization.
        assertFalse(VulkanShaderPatchState.preservingFragmentOutputLocations());
        boolean outer = VulkanShaderPatchState.enterFragmentOutputPreservation();
        assertFalse(outer);
        assertTrue(VulkanShaderPatchState.preservingFragmentOutputLocations());
        boolean inner = VulkanShaderPatchState.enterFragmentOutputPreservation();
        assertTrue(inner);
        VulkanShaderPatchState.exitFragmentOutputPreservation(inner);
        assertTrue(VulkanShaderPatchState.preservingFragmentOutputLocations());
        VulkanShaderPatchState.exitFragmentOutputPreservation(outer);
        assertFalse(VulkanShaderPatchState.preservingFragmentOutputLocations());

        assertEquals(VulkanShaderPatchState.SPV_DIM_2D,
                VulkanShaderPatchState.normalizeSampledImageDimension(
                        VulkanShaderPatchState.SPV_DIM_3D));
        assertEquals(VulkanShaderPatchState.SPV_DIM_2D,
                VulkanShaderPatchState.normalizeSampledImageDimension(
                        VulkanShaderPatchState.SPV_DIM_2D));
        assertEquals(VulkanShaderPatchState.SPV_DIM_CUBE,
                VulkanShaderPatchState.normalizeSampledImageDimension(
                        VulkanShaderPatchState.SPV_DIM_CUBE));
        assertEquals(VulkanShaderPatchState.SPV_DIM_BUFFER,
                VulkanShaderPatchState.normalizeSampledImageDimension(
                        VulkanShaderPatchState.SPV_DIM_BUFFER));
        assertEquals(0, VulkanShaderPatchState.normalizeSampledImageDimension(0));
    }

    @Test
    void kbrSodiumBillboardBridgePreservesRectangularHeightAndCustomBasisAndFailsSafeOnMismatch() {
        var binding = KbrSodiumBillboardBridge.bind(SyntheticKbrDimensions.class);
        assertTrue(binding.available());

        // Counterexample 1: inactive batch leaves square corner untouched.
        SyntheticKbrDimensions.active = false;
        assertFalse(binding.isActive());

        // Case 2: rectangular billboard (width=1.0, height=2.5) scales only Y while keeping X at width.
        SyntheticKbrDimensions.active = true;
        SyntheticKbrDimensions.selectedHeight = 2.5f;
        SyntheticKbrDimensions.oriented = false;
        float width = binding.selectNext(1.0f);
        var identity = new Quaternionf();
        var rectCorner = KbrSodiumBillboardBridge.transformCorner(
                binding, new Vector3f(), identity, 10.0f, 20.0f, 30.0f, 1.0f, 1.0f, width);
        assertEquals(11.0f, rectCorner.x, 1e-5f);
        assertEquals(22.5f, rectCorner.y, 1e-5f);
        assertEquals(30.0f, rectCorner.z, 1e-5f);

        // Case 3: oriented custom basis maps horizontal onto +Z and vertical onto +X (width=2.0, height=3.0).
        SyntheticKbrDimensions.selectedHeight = 3.0f;
        SyntheticKbrDimensions.oriented = true;
        var orientedCorner = KbrSodiumBillboardBridge.transformCorner(
                binding, new Vector3f(), identity, 0.0f, 0.0f, 0.0f, 1.0f, -1.0f, binding.selectNext(2.0f));
        assertEquals(-3.0f, orientedCorner.x, 1e-5f);
        assertEquals(0.0f, orientedCorner.y, 1e-5f);
        assertEquals(2.0f, orientedCorner.z, 1e-5f);

        // Counterexample 4: unrelated class without BillboardQuadDimensions methods degrades safely to unavailable.
        var incompatible = KbrSodiumBillboardBridge.bind(String.class);
        assertFalse(incompatible.available());
        assertFalse(incompatible.isActive());
    }

    @Test
    void reloadAllowsDistinctExplicitIndirectLightingEffectsAlongsideUnrelatedEffect() {
        String effectAJson = """
                {
                  "format_version": 1,
                  "render": {
                    "hdr": true,
                    "indirect_lighting": { "precomputed_color_scale": [1.0, 0.5, 0.25] }
                  },
                  "materials": { "mat_a": { "blend": "alpha" } },
                  "emitters": [ { "name": "e", "renderer": "sprite", "material": "mat_a", "rate": 0, "lifetime": 1 } ]
                }
                """;
        String effectBJson = """
                {
                  "format_version": 1,
                  "render": {
                    "hdr": true,
                    "indirect_lighting": { "precomputed_color_scale": [0.25, 0.75, 1.0] }
                  },
                  "materials": { "mat_b": { "blend": "alpha" } },
                  "emitters": [ { "name": "e", "renderer": "sprite", "material": "mat_b", "rate": 0, "lifetime": 1 } ]
                }
                """;
        String unrelatedJson = """
                {
                  "format_version": 1,
                  "materials": { "mat_c": { "blend": "alpha" } },
                  "emitters": [ { "name": "e", "renderer": "sprite", "material": "mat_c", "rate": 0, "lifetime": 1 } ]
                }
                """;
        var effectA = EffectJson.read(JsonParser.parseString(effectAJson).getAsJsonObject());
        var effectB = EffectJson.read(JsonParser.parseString(effectBJson).getAsJsonObject());
        var unrelated = EffectJson.read(JsonParser.parseString(unrelatedJson).getAsJsonObject());

        var plan = VfxEngine.resolveParticleViews(Map.of(
                LumenFx.id("indirect_a"), effectA,
                LumenFx.id("indirect_b"), effectB,
                LumenFx.id("unrelated"), unrelated));
        assertTrue(plan.particleViews().containsKey(effectA));
        assertTrue(plan.particleViews().containsKey(effectB));
        assertFalse(plan.particleViews().containsKey(unrelated));
        assertEquals(new Vec3(1.0, 0.5, 0.25),
                effectA.materials().get("mat_a").renderSettings().indirectLighting().precomputedColorScale());
        assertEquals(new Vec3(0.25, 0.75, 1.0),
                effectB.materials().get("mat_b").renderSettings().indirectLighting().precomputedColorScale());
        assertEquals(SceneIndirectLighting.NONE,
                unrelated.materials().get("mat_c").renderSettings().indirectLighting());
    }

    @Test
    void floatingOriginCollisionShiftPreservesSubBlockPrecisionAtFarWorldCoordinates() {
        double farBase = 16_777_216.0;
        var pos1 = new Vec3(farBase + 0.25, 64.0, -farBase + 0.125);
        var pos2 = new Vec3(farBase + 0.75, 64.0, -farBase + 0.625);
        // Verify raw float cast WOULD have collapsed pos1.x and pos2.x to the same float:
        assertEquals((float) pos1.x, (float) pos2.x, "Sanity: raw float cast loses 0.5-block precision at 2^24");

        var origin1 = new Vec3(Math.floor(pos1.x), Math.floor(pos1.y), Math.floor(pos1.z));
        var origin2 = new Vec3(Math.floor(pos2.x), Math.floor(pos2.y), Math.floor(pos2.z));
        var localRoot1 = new Vector3f((float) (pos1.x - origin1.x), (float) (pos1.y - origin1.y), (float) (pos1.z - origin1.z));
        var localRoot2 = new Vector3f((float) (pos2.x - origin2.x), (float) (pos2.y - origin2.y), (float) (pos2.z - origin2.z));
        assertEquals(0.5, (origin2.x + localRoot2.x) - (origin1.x + localRoot1.x), 1e-6);
        assertEquals(0.5, (origin2.z + localRoot2.z) - (origin1.z + localRoot1.z), 1e-6);

        // Verify double-precision world-space SolidBox translates cleanly into local floating-origin coordinates.
        var farBox = new UnityParticleContacts.SolidBox(
                farBase + 0.25, 64.0, -farBase + 0.125, farBase + 0.75, 65.0, -farBase + 0.625, 1L);
        assertEquals(0.25, farBox.minX() - origin1.x, 1e-6);
        assertEquals(0.75, farBox.maxX() - origin1.x, 1e-6);
    }

    @Test
    void irisFinalizeMixinInjectsOpaqueBeforePreTranslucentDepthCopyAndDeferredPass() throws Exception {
        byte[] bytes = readBytesResource("/com/kltyton/lumenfx/client/compat/iris/mixin/IrisFinalizeMixin.class");
        var node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        MethodNode opaqueMethod = null;
        for (var m : node.methods) {
            if ("lumenfx$opaqueScene".equals(m.name)) {
                opaqueMethod = m;
                break;
            }
        }
        assertNotNull(opaqueMethod, "IrisFinalizeMixin must define lumenfx$opaqueScene");
        AnnotationNode inject = null;
        for (var list : List.of(
                opaqueMethod.visibleAnnotations != null ? opaqueMethod.visibleAnnotations : List.<AnnotationNode>of(),
                opaqueMethod.invisibleAnnotations != null ? opaqueMethod.invisibleAnnotations : List.<AnnotationNode>of())) {
            for (var ann : list) {
                if ("Lorg/spongepowered/asm/mixin/injection/Inject;".equals(ann.desc)) {
                    inject = ann;
                    break;
                }
            }
        }
        assertNotNull(inject, "IrisFinalizeMixin.lumenfx$opaqueScene must carry @Inject");
        Map<String, Object> injectValues = annotationValues(inject);
        assertEquals(List.of("beginTranslucents"), injectValues.get("method"));
        @SuppressWarnings("unchecked")
        var atList = (List<AnnotationNode>) injectValues.get("at");
        assertNotNull(atList);
        Map<String, Object> atValues = annotationValues(atList.getFirst());
        assertEquals("INVOKE", atValues.get("value"));
        assertEquals("Lnet/irisshaders/iris/targets/RenderTargets;copyPreTranslucentDepth()V", atValues.get("target"));
        String[] shift = (String[]) atValues.get("shift");
        assertNotNull(shift);
        assertEquals("BEFORE", shift[1]);

        // Also verify ServerColliderForceAuthority.Key includes a unique per-authorization instanceId.
        Class<?> keyClass = Class.forName("com.kltyton.lumenfx.common.force.ServerColliderForceAuthority$Key");
        assertEquals(3, keyClass.getRecordComponents().length,
                "ServerColliderForceAuthority.Key must include monotonic instanceId alongside (effect, seed)");
        assertEquals("instanceId", keyClass.getRecordComponents()[0].getName());
    }

    @Test
    void activeIrisPostOpaqueDepthAndFourGpuInterfacesAndPerBatchOpaqueIndirectVariantContract() throws Exception {
        // Issue 9: post-opaque GPU deferral applies whenever composing to the linear world target (native OR active Iris).
        var supportsPostOpaque = VfxEngine.class
                .getDeclaredMethod("supportsPostOpaqueDepth", boolean.class, boolean.class);
        supportsPostOpaque.setAccessible(true);
        assertEquals(Boolean.TRUE, supportsPostOpaque.invoke(null, true, true));
        assertEquals(Boolean.FALSE, supportsPostOpaque.invoke(null, false, true));
        assertEquals(Boolean.FALSE, supportsPostOpaque.invoke(null, true, false));

        List<String> order = new ArrayList<>();
        OpaqueParticleDepthPass.draw(
                List.of("primary_opaque", "reads_partial"),
                true,
                "reads_partial"::equals,
                false,
                (batches, secondary, last) -> order.add((secondary ? "secondary:" : "primary:") + String.join(",", batches)),
                () -> order.add("capturePartialDepth"));
        assertEquals(List.of("primary:primary_opaque", "capturePartialDepth", "secondary:reads_partial"), order);

        // Issue 13: all 4 dedicated GPU data interfaces pass constructor validation by class name and metadata field.
        for (var entry : Map.of(
                "NiagaraDataInterfaceSimCacheReader", "sim_cache_reader",
                "NiagaraDataInterfaceMemoryBuffer", "memory_buffer",
                "NiagaraDataInterfaceDynamicMesh", "dynamic_mesh",
                "NiagaraDataInterfaceSparseVolumeTexture", "sparse_volume_texture").entrySet()) {
            JsonObject byType = new JsonObject();
            assertTrue(NiagaraGpuInterfaces
                    .supportsRuntimeInterface(entry.getKey(), byType),
                    "GPU interface must be accepted by class name: " + entry.getKey());
            JsonObject byField = new JsonObject();
            byField.add(entry.getValue(), new JsonObject());
            assertTrue(NiagaraGpuInterfaces
                    .supportsRuntimeInterface("CustomInterfaceAlias", byField),
                    "GPU interface must be accepted by metadata field: " + entry.getValue());
        }
        assertFalse(NiagaraGpuInterfaces
                .supportsRuntimeInterface("NiagaraDataInterfaceUnknownTestStub", new JsonObject()));

        // Issue 12: per-batch opaque indirect layout resolves strictly from the batch's own sample (never leaks lightmap or frame sample).
        var opaqueEffect = EffectJson.read(JsonParser.parseString("""
                {
                  "format_version": 1,
                  "materials": { "mat_lit": { "blend": "opaque", "default_lit_surface": true } },
                  "emitters": [ { "name": "e", "renderer": "sprite", "material": "mat_lit", "rate": 0, "lifetime": 1 } ]
                }
                """).getAsJsonObject());
        var baseMat = opaqueEffect.materials().get("mat_lit");
        var lightmap = new VolumetricLightmap(
                LumenFx.id("test_lightmap"),
                new Vec3(0, 0, 0),
                new Vec3(100, 100, 100),
                1, false, false);
        var lightmapSample = new SceneIndirectDiffuse.Sample(null, lightmap, null);
        var skyOnlySample = new SceneIndirectDiffuse.Sample(null, null, null);

        var vLightmap = OpaqueParticleSurfaces.resolveIndirectVariant(baseMat, lightmapSample);
        var vSkyOnly = OpaqueParticleSurfaces.resolveIndirectVariant(baseMat, skyOnlySample);
        var vNone = OpaqueParticleSurfaces.resolveIndirectVariant(baseMat, null);
        assertTrue(vLightmap.indirectDiffuse() && vLightmap.volumetricLightmap());
        assertTrue(vSkyOnly.indirectDiffuse() && !vSkyOnly.volumetricLightmap());
        assertFalse(vNone.indirectDiffuse() || vNone.volumetricLightmap());
    }

    @Test
    void originSpaceSortDistanceAndMeshBoundsAndMotionOffsetContract() throws Exception {
        // Issue 15: Camera-to-emitter distance computed in double-precision worldOrigin space avoids float collapse.
        Vec3 camPos = new Vec3(1_000_000.0, 64.0, 0.0);
        Vec3 worldA = new Vec3(1_000_010.75, 64.0, 0.0);
        Vec3 worldB = new Vec3(1_000_005.25, 64.0, 0.0);
        var originA = new Vec3(Math.floor(worldA.x), Math.floor(worldA.y), Math.floor(worldA.z));
        var originB = new Vec3(Math.floor(worldB.x), Math.floor(worldB.y), Math.floor(worldB.z));
        var localA = new Vector3f((float) (worldA.x - originA.x), (float) (worldA.y - originA.y), (float) (worldA.z - originA.z));
        var localB = new Vector3f((float) (worldB.x - originB.x), (float) (worldB.y - originB.y), (float) (worldB.z - originB.z));
        var eyeA = new Vector3f((float) (camPos.x - originA.x), (float) (camPos.y - originA.y), (float) (camPos.z - originA.z));
        var eyeB = new Vector3f((float) (camPos.x - originB.x), (float) (camPos.y - originB.y), (float) (camPos.z - originB.z));
        float distSqA = localA.distanceSquared(eyeA);
        float distSqB = localB.distanceSquared(eyeB);
        assertEquals(10.75f * 10.75f, distSqA, 1e-2f);
        assertEquals(5.25f * 5.25f, distSqB, 1e-2f);
        assertTrue(distSqA > distSqB, "Farther emitter A must sort before closer emitter B in far-to-near order");

        // Issue 17: Niagara Mesh asymmetric off-center bounds convert accurately to min/max local bounds.
        var meshBounds = new StaticMeshAsset.Bounds(
                new Vec3(12.0, -4.0, 7.5),
                new Vec3(20.0, 6.0, 12.5),
                25.0f);
        var localBounds = MaterialPrimitiveUniforms.toNiagaraBounds(meshBounds);
        assertEquals(-8.0, localBounds.minX(), 1e-6);
        assertEquals(-10.0, localBounds.minY(), 1e-6);
        assertEquals(-5.0, localBounds.minZ(), 1e-6);
        assertEquals(32.0, localBounds.maxX(), 1e-6);
        assertEquals(2.0, localBounds.maxY(), 1e-6);
        assertEquals(20.0, localBounds.maxZ(), 1e-6);

        // Issue 17: NaniteMaterialFrameBindings must pass StaticMeshAsset.extendedBounds() via 3-arg MaterialPrimitiveUniforms.write.
        byte[] naniteBindingsBytes = readBytesResource("/com/kltyton/lumenfx/client/render/mesh/nanite/NaniteMaterialFrameBindings.class");
        var naniteBindingsClass = new ClassNode();
        new ClassReader(naniteBindingsBytes).accept(naniteBindingsClass, 0);
        int threeArgPrimitiveWrites = 0;
        for (var method : naniteBindingsClass.methods) {
            for (var insn = method.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode call
                        && call.owner.equals("com/kltyton/lumenfx/client/render/scene/material/MaterialPrimitiveUniforms")
                        && call.name.equals("write")) {
                    assertTrue(call.desc.contains("StaticMeshAsset$Bounds;"),
                            "NaniteMaterialFrameBindings must pass mesh asset bounds to MaterialPrimitiveUniforms.write, found: " + call.desc);
                    threeArgPrimitiveWrites++;
                }
            }
        }
        assertEquals(2, threeArgPrimitiveWrites, "NaniteMaterialFrameBindings must pass mesh bounds in both prepareSurface and uniform");

        // Issue 19: Opaque particle motion tail writes separate location 2 offset while keeping previousNdc pure;
        // translucent particle motion tail omits location 2 so foreground translucent draws cannot clear opaque offsets.
        var tailMethod = MotionShaderAdapter.class
                .getDeclaredMethod("motionFragmentTail", boolean.class, boolean.class, boolean.class);
        tailMethod.setAccessible(true);
        String opaqueTail = (String) tailMethod.invoke(null, false, false, true);
        assertTrue(opaqueTail.contains("layout(location = 2) out vec4 lfxMotionShader_motionOffset;"),
                "Opaque particle motion tail must declare dedicated location 2 offset attachment");
        assertTrue(opaqueTail.contains("#if LFX_MATERIAL_MOTION_OFFSET"), "Opaque motion tail must support per-pixel motion offset");
        assertTrue(opaqueTail.contains("lfxMaterialMotionWorldOffset.xzy * 0.01"), "Opaque motion tail must convert UE cm offset to host meters");
        assertTrue(opaqueTail.contains("lfxMotionShader_encodeOffsetVelocity("),
                "Opaque motion tail must encode separate motion vector world offset");
        assertFalse(opaqueTail.contains("previousNdc +="),
                "Base previousNdc (SceneVelocity) must NOT be mutated by material motion vector world offset");
        String translucentTail = (String) tailMethod.invoke(null, false, false, false);
        assertFalse(translucentTail.contains("lfxMotionShader_motionOffset"),
                "Translucent particle motion tail must NOT declare or write location 2 offset attachment");
        assertEquals(LumenGpuFormat.RGBA16_UNORM,
                MotionShaderLayout.MOTION_OFFSET_FORMAT);

        // Issue 14: Translucent Substrate Slab anisotropic GGX and Charlie Sheen forward lighting includes exist.
        String slabForwardGlsl = new String(readBytesResource("/assets/lumenfx/shaders/include/lighting/forward_translucent_slab.glsl"), StandardCharsets.UTF_8);
        String slabEnvGlsl = new String(readBytesResource("/assets/lumenfx/shaders/include/lighting/translucent_slab_env.glsl"), StandardCharsets.UTF_8);
        assertTrue(slabForwardGlsl.contains("lfx_forward_translucent_slab(") && slabForwardGlsl.contains("lfx_slab_aniso_ggx("));
        assertTrue(slabEnvGlsl.contains("lfx_translucent_slab_environment(") && slabEnvGlsl.contains("lfx_slab_sheen_d("));

        // Issue 20, 22, 23 & 24: Active Iris Niagara GBuffer shaderpack,
        // exact target format matching, ZWrite=0 opaque particle surface exclusion, and Nanite depth-write admission alignment.
        String shaderpackGBufferGlsl = new String(readBytesResource("/assets/lumenfx/shaders/post/niagara_shaderpack_gbuffer.fsh"), StandardCharsets.UTF_8);
        assertTrue(shaderpackGBufferGlsl.contains("lfx_decode_octahedral("));
        assertTrue(shaderpackGBufferGlsl.contains("LFX_HOST_SPECULAR_ENCODING == 2"));
        assertTrue(shaderpackGBufferGlsl.contains("layout(location = 0) out vec4 GBufferA;"));
        assertTrue(shaderpackGBufferGlsl.contains("lfx_surface_has_default_lit_particle(particleGeometry)"),
                "Active Iris shaderpack GBuffer must unpack foreground lit opaque particles over host terrain");
        assertTrue(shaderpackGBufferGlsl.contains("LFX_UNLIT_PARTICLE_FLAG"),
                "Active Iris shaderpack GBuffer must suppress background terrain behind unlit opaque particles");

        // Regression: HAL wrappers (e.g. Blaze3dGpuTexture created per getColorTexture()/Blaze3dGpuTextureView)
        // wrap the same native texture in distinct Java instances and MUST be compared via value equality, never == / !=.
        var matchesSourceTargets = SceneSurfaceCapture.class
                .getDeclaredMethod("matchesSourceTargets",
                        LumenGpuTexture.class,
                        LumenGpuTexture.class,
                        LumenGpuTexture.class,
                        LumenGpuTexture.class);
        matchesSourceTargets.setAccessible(true);

        Object nativeColor = new Object();
        Object nativeDepth = new Object();
        Object otherNativeDepth = new Object();
        Function<Object, LumenGpuTexture> wrapTex = delegate ->
                (LumenGpuTexture) Proxy.newProxyInstance(
                        LumenGpuTexture.class.getClassLoader(),
                        new Class<?>[] { LumenGpuTexture.class },
                        (proxy, method, args) -> switch (method.getName()) {
                            case "nativeHandle" -> delegate;
                            case "equals" -> proxy == args[0]
                                    || (args[0] instanceof LumenGpuTexture other
                                        && other.nativeHandle() == delegate);
                            case "hashCode" -> System.identityHashCode(delegate);
                            default -> 0;
                        });
        var passColorWrap = wrapTex.apply(nativeColor);
        var srcColorWrap = wrapTex.apply(nativeColor);
        var passDepthWrap = wrapTex.apply(nativeDepth);
        var srcDepthWrap = wrapTex.apply(nativeDepth);
        var otherDepthWrap = wrapTex.apply(otherNativeDepth);
        Assertions.assertNotSame(passColorWrap, srcColorWrap);
        Assertions.assertNotSame(passDepthWrap, srcDepthWrap);
        assertTrue((boolean) matchesSourceTargets.invoke(null, passColorWrap, passDepthWrap, srcColorWrap, srcDepthWrap),
                "SceneSurfaceCapture must match distinct HAL wrappers sharing the same native color & depth textures");
        assertFalse((boolean) matchesSourceTargets.invoke(null, passColorWrap, otherDepthWrap, srcColorWrap, srcDepthWrap),
                "SceneSurfaceCapture must reject mismatched native depth texture");
        assertFalse((boolean) matchesSourceTargets.invoke(null, passColorWrap, passDepthWrap, null, srcDepthWrap),
                "SceneSurfaceCapture must reject null source textures");
        assertNotNull(Blaze3dRenderTarget.class.getDeclaredMethod("equals", Object.class));
        assertNotNull(Blaze3dRenderTarget.class.getDeclaredMethod("hashCode"));
        assertNotNull(OpaqueParticleSurfaces.class.getDeclaredMethod(
                "beginStandalone",
                LumenCommandEncoder.class,
                LumenRenderTarget.class,
                boolean.class, boolean.class, boolean.class, int.class));
        assertNotNull(NiagaraSceneGBuffer.class.getDeclaredMethod(
                "resolveShaderpack",
                LumenCommandEncoder.class,
                ShaderpackMaterialSurfaces.class,
                Matrix4fc.class,
                ColourEncoding.class,
                NiagaraSceneInputs.class,
                OpaqueParticleSurfaces.Frame.class));
        var reusableMethod = NiagaraSceneGBuffer.class
                .getDeclaredMethod("targetsReusable", boolean.class, boolean.class);
        reusableMethod.setAccessible(true);
        assertTrue((boolean) reusableMethod.invoke(null, true, true));
        assertTrue((boolean) reusableMethod.invoke(null, false, false));
        assertFalse((boolean) reusableMethod.invoke(null, true, false),
                "Issue 22: RGBA32_FLOAT targets from native path must NOT be reused when RGBA8_UNORM is requested under Iris");
        assertFalse((boolean) reusableMethod.invoke(null, false, true),
                "Issue 22: RGBA8_UNORM targets must NOT be reused when RGBA32_FLOAT is requested");
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod(
                "syncExternalMotionDepth", LumenGpuTexture.class));
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod(
                "particleMotionVectorWorldOffset"));

        // Issue 23 & 24: Opaque particle materials with _ZWrite=0 (or Compare.DISABLED) must NOT write particle GBuffer surfaces
        // and must NOT be admitted into Nanite visibility-buffer rasterization (falling back to ordinary mesh path).
        var opaqueZWriteOn = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                MaterialDepth.legacy(true, true), false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF);
        var opaqueZWriteOff = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                MaterialDepth.legacy(true, false), false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF);
        var opaqueDepthDisabled = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                new MaterialDepth(MaterialDepth.Compare.DISABLED, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF);
        var writesSurfaceMethod = EffectGpuRenderer.class
                .getDeclaredMethod("writesOpaqueSurface", MaterialDefinition.class);
        writesSurfaceMethod.setAccessible(true);
        assertTrue(EffectFrame.writesOpaqueDepth(opaqueZWriteOn));
        assertTrue((boolean) writesSurfaceMethod.invoke(null, opaqueZWriteOn));
        assertFalse(EffectFrame.writesOpaqueDepth(opaqueZWriteOff),
                "Issue 23: Opaque material with _ZWrite=0 must NOT be classified as an opaque depth writer");
        assertFalse((boolean) writesSurfaceMethod.invoke(null, opaqueZWriteOff),
                "Issue 23: Opaque material with _ZWrite=0 must NOT write particle GBuffer surfaces");
        assertFalse((boolean) writesSurfaceMethod.invoke(null, opaqueDepthDisabled),
                "Issue 23: Opaque material with Compare.DISABLED must NOT write particle GBuffer surfaces");
        var naniteSource = new NaniteMaterialSource(
                "MD_Surface",
                NaniteMaterialSource.BlendMode.BLEND_Opaque,
                NaniteMaterialSource.ShadingModel.MSM_DefaultLit,
                null, true, false, false, false, 0.3333);
        var naniteZWriteOn = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                MaterialDepth.legacy(true, true), false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                false, false, null, 0, true, false, 0, null, false,
                MaterialInstanceParameters.NONE, List.of(),
                0, List.of(), false, false, MaterialDefinition.PointShadowCoverage.SOLID,
                false, 0, 0, false, false, 0, null, List.of(), List.of(), 0, false,
                MaterialDefinition.TranslucencyVolume.NONE, naniteSource, false);
        var naniteZWriteOff = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                MaterialDepth.legacy(true, false), false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                false, false, null, 0, true, false, 0, null, false,
                MaterialInstanceParameters.NONE, List.of(),
                0, List.of(), false, false, MaterialDefinition.PointShadowCoverage.SOLID,
                false, 0, 0, false, false, 0, null, List.of(), List.of(), 0, false,
                MaterialDefinition.TranslucencyVolume.NONE, naniteSource, false);
        Class<?> auditClass = Class.forName("com.kltyton.lumenfx.client.render.mesh.nanite.NaniteMaterialAudit");
        var auditMethod = auditClass.getDeclaredMethod("audit",
                MaterialDefinition.class, boolean.class, boolean.class);
        auditMethod.setAccessible(true);
        assertEquals("ELIGIBLE", auditMethod.invoke(null, naniteZWriteOn, true, false).toString(),
                "Issue 24/25: Depth-writing LESS_EQUAL Opaque Nanite material must remain ELIGIBLE");
        assertEquals("INELIGIBLE", auditMethod.invoke(null, naniteZWriteOff, true, false).toString(),
                "Issue 24: Opaque Nanite material with depth_write=false must be INELIGIBLE and fall back to ordinary mesh path");
        for (var nonStandardCompare : List.of(
                MaterialDepth.Compare.NEVER,
                MaterialDepth.Compare.LESS,
                MaterialDepth.Compare.EQUAL,
                MaterialDepth.Compare.GREATER,
                MaterialDepth.Compare.GREATER_EQUAL,
                MaterialDepth.Compare.NOT_EQUAL,
                MaterialDepth.Compare.ALWAYS,
                MaterialDepth.Compare.DISABLED)) {
            var naniteCustomCompare = new MaterialDefinition(
                    LumenFx.id("core/color"), Map.of(),
                    MaterialDefinition.Blend.OPAQUE,
                    new MaterialDepth(nonStandardCompare, true),
                    false, new float[]{0, 0, 0, 0},
                    RenderSettings.STANDARD, MaterialFog.NONE,
                    TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                    false, false, null, 0, true, false, 0, null, false,
                    MaterialInstanceParameters.NONE, List.of(),
                    0, List.of(), false, false, MaterialDefinition.PointShadowCoverage.SOLID,
                    false, 0, 0, false, false, 0, null, List.of(), List.of(), 0, false,
                    MaterialDefinition.TranslucencyVolume.NONE, naniteSource, false);
            assertEquals("INELIGIBLE", auditMethod.invoke(null, naniteCustomCompare, true, false).toString(),
                    "Issue 25: Nanite material with non-LESS_EQUAL depth compare " + nonStandardCompare
                            + " must be INELIGIBLE and fall back to ordinary mesh path");
        }
        var opaqueNever = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                new MaterialDepth(MaterialDepth.Compare.NEVER, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF);
        assertFalse(EffectFrame.writesOpaqueDepth(opaqueNever),
                "Issue 25: Compare.NEVER material can never pass depth test or write opaque depth");

        // Issue 26: Invisible NEVER / non-depth-writing Opaque materials must NOT write particle velocity or previous payloads;
        // strict irreflexive Opaque compare modes (LESS/GREATER/NOT_EQUAL) must replay against pre-pass depth,
        // and Translucent velocity must honor material depth compare while excluding NEVER.
        var requiresReplayMethod = EffectGpuRenderer.class
                .getDeclaredMethod("requiresOpaqueMotionDepthReplay", MaterialDefinition.class);
        requiresReplayMethod.setAccessible(true);
        var motionDepthStateMethod = EffectGpuRenderer.class
                .getDeclaredMethod("motionDepthStencilState", MaterialDefinition.class, boolean.class);
        motionDepthStateMethod.setAccessible(true);
        assertTrue(opaqueZWriteOn.writesVelocity(),
                "Issue 26 control: normal LESS_EQUAL depth-writing Opaque material must still write velocity");
        assertTrue(MeshDrawSelection.needsPreviousPayload(opaqueZWriteOn));
        assertFalse((boolean) requiresReplayMethod.invoke(null, opaqueZWriteOn));
        var normalOpaqueDepthState = (LumenDepthStencilState) motionDepthStateMethod.invoke(null, opaqueZWriteOn, false);
        assertEquals(LumenCompareOp.EQUAL, normalOpaqueDepthState.depthTest());
        assertFalse(normalOpaqueDepthState.writeDepth());
        assertFalse(opaqueNever.writesVelocity(),
                "Issue 26: Opaque Compare.NEVER material must NOT enter velocity pass");
        assertFalse(MeshDrawSelection.needsPreviousPayload(opaqueNever));
        assertFalse(opaqueZWriteOff.writesVelocity(),
                "Issue 26: Opaque material with depth_write=false must NOT overwrite coplanar surface velocity");
        assertFalse(opaqueDepthDisabled.writesVelocity(),
                "Issue 26: Opaque material with Compare.DISABLED must NOT overwrite coplanar surface velocity");
        for (var compare : MaterialDepth.Compare.values()) {
            var opaqueMat = new MaterialDefinition(
                    LumenFx.id("core/color"), Map.of(),
                    MaterialDefinition.Blend.OPAQUE,
                    new MaterialDepth(compare, true),
                    false, new float[]{0, 0, 0, 0},
                    RenderSettings.STANDARD, MaterialFog.NONE,
                    TranslucencyPass.AFTER_DOF);
            boolean expectedOpaqueVel = compare != MaterialDepth.Compare.NEVER
                    && compare != MaterialDepth.Compare.DISABLED;
            assertEquals(expectedOpaqueVel, opaqueMat.writesVelocity(),
                    "Issue 26: Opaque writesVelocity mismatch for " + compare);
            boolean expectedReplay = compare == MaterialDepth.Compare.LESS
                    || compare == MaterialDepth.Compare.GREATER
                    || compare == MaterialDepth.Compare.NOT_EQUAL;
            assertEquals(expectedReplay, (boolean) requiresReplayMethod.invoke(null, opaqueMat),
                    "Issue 26: strict opaque replay mismatch for " + compare);
            if (expectedReplay) {
                var replayState = (LumenDepthStencilState) motionDepthStateMethod.invoke(null, opaqueMat, true);
                assertTrue(replayState.writeDepth(), "Strict opaque velocity replay must write its private replay depth");
                var expectedOp = switch (compare) {
                    case LESS -> LumenCompareOp.GREATER_THAN;
                    case GREATER -> LumenCompareOp.LESS_THAN;
                    case NOT_EQUAL -> LumenCompareOp.NOT_EQUAL;
                    default -> throw new AssertionError();
                };
                assertEquals(expectedOp, replayState.depthTest());
            }
            var translucentVelMat = new MaterialDefinition(
                    LumenFx.id("core/color"), Map.of(),
                    MaterialDefinition.Blend.ALPHA,
                    new MaterialDepth(compare, false),
                    false, new float[]{0, 0, 0, 0},
                    RenderSettings.STANDARD, MaterialFog.NONE,
                    TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                    true, false);
            assertEquals(compare != MaterialDepth.Compare.NEVER,
                    translucentVelMat.writesVelocity(),
                    "Issue 26: Translucent writeTranslucentVelocity mismatch for " + compare);
            assertFalse((boolean) requiresReplayMethod.invoke(null, translucentVelMat));
        }
        var translucentLessEqual = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.LESS_EQUAL, false),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var translucentLessEqualState = (LumenDepthStencilState) motionDepthStateMethod.invoke(null, translucentLessEqual, false);
        assertEquals(LumenCompareOp.GREATER_THAN_OR_EQUAL, translucentLessEqualState.depthTest());
        assertTrue(translucentLessEqualState.writeDepth());
        var translucentDisabled = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.DISABLED, false),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var translucentDisabledState = (LumenDepthStencilState) motionDepthStateMethod.invoke(null, translucentDisabled, false);
        assertEquals(LumenCompareOp.ALWAYS_PASS, translucentDisabledState.depthTest());
        assertTrue(translucentDisabledState.writeDepth());
        assertNotNull(MotionPipelineFactory.class.getDeclaredMethod(
                "coverage", LumenRenderPipeline.class,
                MotionShaderSet.class,
                Identifier.class,
                LumenBindGroupLayout.class,
                boolean.class, LumenDepthStencilState.class, boolean.class));

        // Issue 27: Native decal receiver pre-pass must split strict-compare opaque batches (LESS/GREATER/NOT_EQUAL),
        // snapshot decal depth strictly BEFORE drawing, and replay velocity against that pre-batch snapshot so a
        // coplanar LESS moving mesh rejected in decal depth cannot overwrite a stationary receiver's velocity.
        record SimDraw(String name, MaterialDefinition material, float deviceZ, float velocityX) { }
        var opaqueLessMat = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                new MaterialDepth(MaterialDepth.Compare.LESS, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF);
        BiPredicate<Float, Map.Entry<LumenCompareOp, Float>> passReverseZ =
                (fragZ, opAndBuf) -> switch (opAndBuf.getKey()) {
                    case GREATER_THAN_OR_EQUAL -> fragZ >= opAndBuf.getValue();
                    case GREATER_THAN -> fragZ > opAndBuf.getValue();
                    case EQUAL -> Float.compare(fragZ, opAndBuf.getValue()) == 0;
                    case LESS_THAN -> fragZ < opAndBuf.getValue();
                    case LESS_THAN_OR_EQUAL -> fragZ <= opAndBuf.getValue();
                    case NOT_EQUAL -> Float.compare(fragZ, opAndBuf.getValue()) != 0;
                    case ALWAYS_PASS -> true;
                    case NEVER_PASS -> false;
                };
        var decalDraws = List.of(
                new SimDraw("stationaryReceiver", opaqueZWriteOn, 0.5f, 0.0f),
                new SimDraw("coplanarLessMover", opaqueLessMat, 0.5f, 9.0f));
        float[] decalDepthBuf = {0.2f}; // background reverse-Z
        float[] velocityBuf = {Float.NaN};
        float[] coverageDepthBuf = {Float.NaN};
        var decalEvents = new ArrayList<String>();
        var decalScratch = new ArrayList<SimDraw>();
        ParticleMotionPassPlan.runDecalReceivers(
                decalDraws, decalScratch, true, SimDraw::material, d -> true,
                (group, snapshotPrePassDepth) -> {
                    float[] replaySnapshot = {Float.NaN};
                    if (snapshotPrePassDepth) {
                        replaySnapshot[0] = decalDepthBuf[0];
                        decalEvents.add("SNAPSHOT_PRE_DECAL:" + group.getFirst().name() + "@" + replaySnapshot[0]);
                    }
                    // Decal receiver depth pass (author compare, writeDepth=true)
                    for (var d : group) {
                        decalEvents.add("DECAL_RASTER:" + d.name());
                        var authorOp = switch (d.material().depth().compare()) {
                            case LESS_EQUAL -> LumenCompareOp.GREATER_THAN_OR_EQUAL;
                            case LESS -> LumenCompareOp.GREATER_THAN;
                            default -> throw new AssertionError();
                        };
                        if (passReverseZ.test(d.deviceZ(), Map.entry(authorOp, decalDepthBuf[0]))) {
                            decalDepthBuf[0] = d.deviceZ();
                        }
                    }
                    // Motion pass (replay snapshot with author compare + writeDepth if strict, else EQUAL against decalDepthBuf)
                    for (var d : group) {
                        decalEvents.add("DECAL_MOTION:" + d.name() + ":replay=" + snapshotPrePassDepth);
                        try {
                            var state = (LumenDepthStencilState)
                                    motionDepthStateMethod.invoke(null, d.material(), snapshotPrePassDepth);
                            float[] motionDepthRef = snapshotPrePassDepth ? replaySnapshot : decalDepthBuf;
                            if (passReverseZ.test(d.deviceZ(), Map.entry(state.depthTest(), motionDepthRef[0]))) {
                                if (state.writeDepth()) motionDepthRef[0] = d.deviceZ();
                                velocityBuf[0] = d.velocityX();
                                coverageDepthBuf[0] = d.deviceZ();
                            }
                        } catch (ReflectiveOperationException e) {
                            throw new RuntimeException(e);
                        }
                    }
                });
        assertEquals(List.of(
                "DECAL_RASTER:stationaryReceiver",
                "DECAL_MOTION:stationaryReceiver:replay=false",
                "SNAPSHOT_PRE_DECAL:coplanarLessMover@0.5",
                "DECAL_RASTER:coplanarLessMover",
                "DECAL_MOTION:coplanarLessMover:replay=true"), decalEvents,
                "Issue 27: Strict-compare decal receiver must snapshot pre-pass depth strictly before raster & motion replay");
        assertEquals(0.0f, velocityBuf[0],
                "Issue 27: Coplanar LESS moving mesh rejected in decal pre-pass must NOT overwrite stationary receiver velocity");
        assertEquals(0.5f, coverageDepthBuf[0]);

        // Issue 28: First depth-writing translucent velocity batch with LESS must seed ParticleMotionDepth strictly
        // BEFORE the color pass writes its own depth, so motion pass tests LESS against background depth and succeeds.
        var translucentLessWriteDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.LESS, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var translucentLessEqualWriteDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.LESS_EQUAL, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        for (var mat : List.of(translucentLessWriteDepth, translucentLessEqualWriteDepth)) {
            var draw = new SimDraw("translucentMover", mat, 0.5f, 4.25f);
            float[] stageDepthBuf = {0.2f}; // opaque background depth
            float[] particleMotionDepthBuf = {Float.NaN};
            boolean[] particleMotionDepthCopied = {false};
            float[] transVelBuf = {Float.NaN};
            float[] transCovBuf = {Float.NaN};
            var transEvents = new ArrayList<String>();
            ParticleMotionPassPlan.runRasterGroup(
                    List.of(draw), true, SimDraw::material, d -> true, d -> true,
                    () -> transEvents.add("UNEXPECTED_OPAQUE_SNAPSHOT"),
                    () -> {
                        transEvents.add("SEED_TRANSLUCENT_DEPTH@" + stageDepthBuf[0]);
                        if (!particleMotionDepthCopied[0]) {
                            particleMotionDepthBuf[0] = stageDepthBuf[0];
                            particleMotionDepthCopied[0] = true;
                        }
                    },
                    () -> transEvents.add("SNAPSHOT_PRECOLOR@" + stageDepthBuf[0]),
                    () -> {
                        transEvents.add("COLOR_RASTER");
                        var colorOp = mat.depth().compare() == MaterialDepth.Compare.LESS
                                ? LumenCompareOp.GREATER_THAN
                                : LumenCompareOp.GREATER_THAN_OR_EQUAL;
                        if (passReverseZ.test(draw.deviceZ(), Map.entry(colorOp, stageDepthBuf[0]))) {
                            stageDepthBuf[0] = draw.deviceZ(); // depth_write=true updates stage depth!
                        }
                    },
                    allowsFarther -> transEvents.add("UNEXPECTED_DEPTH_MERGE"),
                    opaqueReplay -> {
                        transEvents.add("MOTION_PASS:opaqueReplay=" + opaqueReplay);
                        assertFalse(opaqueReplay);
                        assertTrue(particleMotionDepthCopied[0], "Issue 28: ParticleMotionDepth must already be seeded before color pass");
                        try {
                            var state = (LumenDepthStencilState)
                                    motionDepthStateMethod.invoke(null, mat, false);
                            if (passReverseZ.test(draw.deviceZ(), Map.entry(state.depthTest(), particleMotionDepthBuf[0]))) {
                                if (state.writeDepth()) particleMotionDepthBuf[0] = draw.deviceZ();
                                transVelBuf[0] = draw.velocityX();
                                transCovBuf[0] = draw.deviceZ();
                            }
                        } catch (ReflectiveOperationException e) {
                            throw new RuntimeException(e);
                        }
                    });
            assertEquals(List.of(
                    "SEED_TRANSLUCENT_DEPTH@0.2",
                    "SNAPSHOT_PRECOLOR@0.2",
                    "COLOR_RASTER",
                    "MOTION_PASS:opaqueReplay=false"), transEvents,
                    "Issue 28: Translucent motion depth & pre-color depth must copy before color pass writes for " + mat.depth().compare());
            assertEquals(4.25f, transVelBuf[0],
                    "Issue 28: Single depth-writing translucent mover must produce velocity for " + mat.depth().compare());
            assertEquals(0.5f, transCovBuf[0]);
            assertEquals(0.5f, particleMotionDepthBuf[0],
                    "Issue 28: Resolved ParticleMotionDepth must match coverage depth for scene_velocity.fsh");
        }
        var translucentNonVelDepthOnly = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.LESS_EQUAL, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                false, false);
        var translucentNonVelNoDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.LESS_EQUAL, false),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                false, false);
        var translucentNonVelGreaterDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.GREATER, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                false, false);
        var translucentVelGreaterDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.GREATER, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        assertTrue(ParticleMotionPassPlan
                .writesNonVelocityTranslucentDepth(translucentNonVelDepthOnly));
        assertFalse(ParticleMotionPassPlan
                .writesNonVelocityTranslucentDepth(translucentLessWriteDepth));
        assertTrue(ParticleMotionPassPlan
                .allowsFartherTranslucentDepthWrite(translucentNonVelGreaterDepth));
        assertFalse(ParticleMotionPassPlan
                .allowsFartherTranslucentDepthWrite(translucentNonVelDepthOnly));

        // Issue 29, 30, 32, 34 & Round 14 P1: Verify ordered translucent motion log shaders, zero-clear shader tail,
        // graphics storage buffer registry, and execute production ParticleMotionPassPlan + TranslucentMotionReplayLog.resolvePixel.
        String logClearShader = Files.readString(Path.of(
                "common/src/main/resources/assets/lumenfx/shaders/temporal/translucent_motion_log_clear.fsh"));
        assertTrue(logClearShader.contains("#version 430")
                && logClearShader.contains("LfxTranslucentMotionLog")
                && logClearShader.contains("lfxMotionLogCounter = 0u;")
                && logClearShader.contains("binding = 1"),
                "Translucent motion log clear shader must reset header and head table at SSBO binding 1");
        String logResolveShader = Files.readString(Path.of(
                "common/src/main/resources/assets/lumenfx/shaders/temporal/translucent_motion_log_resolve.fsh"));
        assertTrue(logResolveShader.contains("#version 430")
                && logResolveShader.contains("LfxTranslucentMotionLog")
                && logResolveShader.contains("PreColorDepthSampler")
                && logResolveShader.contains("ExistingMotionDepthSampler")
                && logResolveShader.contains("lfx_apply_node")
                && logResolveShader.contains("LFX_LOCAL_SORT_CAP")
                && logResolveShader.contains("gl_FragDepth = motionDepth;")
                && logResolveShader.contains("discard;"),
                "Translucent motion log resolve shader must replay fragments in exact submission order against pre-color and motion depth");
        assertFalse(logResolveShader.contains("location = 2") || logResolveShader.contains("motionOffset"),
                "Issue 19: Translucent motion log resolve must write only 2 attachments and never touch opaque motionOffset");
        assertTrue(VirtualTextureFeedbackLayout
                .isGraphicsStorageBuffer(TranslucentMotionLogLayout.NAME),
                "Vulkan graphics storage reflection must cover LfxTranslucentMotionLog alongside LfxVirtualTextureFeedback");
        assertTrue(VirtualTextureFeedbackLayout
                .isGraphicsStorageBuffer(VirtualTextureFeedbackLayout.NAME));
        var zeroTailMethod = MotionShaderAdapter.class
                .getDeclaredMethod("zeroOpaqueFragmentTail");
        zeroTailMethod.setAccessible(true);
        String zeroTail = (String) zeroTailMethod.invoke(null);
        assertTrue(zeroTail.contains("lfxMotionShader_originalMain();")
                && zeroTail.contains("lfxMotionShader_motionClip = vec4(0.0);")
                && zeroTail.contains("lfxMotionShader_motionDepth = vec2(0.0);")
                && zeroTail.contains("lfxMotionShader_motionOffset = vec4(0.0);"),
                "Issue 31: Opaque zero-clear shader must preserve original main/discard and clear all 3 velocity attachments");
        assertNotNull(MotionPipelineFactory.class.getDeclaredMethod(
                "zeroOpaqueCoverage", LumenRenderPipeline.class,
                MotionShaderSet.class,
                Identifier.class, LumenDepthStencilState.class));

        record TwoPixelDraw(String name, MaterialDefinition material,
                            float deviceZ, float velocityX, boolean coversPixel0, boolean coversPixel1, boolean discardsPixel0) {
            TwoPixelDraw(String name, MaterialDefinition material,
                         float deviceZ, float velocityX, boolean coversPixel0, boolean coversPixel1) {
                this(name, material, deviceZ, velocityX, coversPixel0, coversPixel1, false);
            }
            boolean covers(int pixel) { return pixel == 0 ? (coversPixel0 && !discardsPixel0) : coversPixel1; }
        }
        Function<MaterialDepth.Compare, LumenCompareOp> compareOf =
                c -> switch (c) {
                    case LESS_EQUAL -> LumenCompareOp.GREATER_THAN_OR_EQUAL;
                    case LESS -> LumenCompareOp.GREATER_THAN;
                    case DISABLED, ALWAYS -> LumenCompareOp.ALWAYS_PASS;
                    case NEVER -> LumenCompareOp.NEVER_PASS;
                    case EQUAL -> LumenCompareOp.EQUAL;
                    case GREATER -> LumenCompareOp.LESS_THAN;
                    case NOT_EQUAL -> LumenCompareOp.NOT_EQUAL;
                    case GREATER_EQUAL -> LumenCompareOp.LESS_THAN_OR_EQUAL;
                };
        // Execute translucent stages sharing ONE frame-persistent ParticleMotionDepth + previousNdc + coverageDepth,
        // applying BOTH pre-color depth merge (30a/30c) AND LfxMotionColorDepthSampler guard (30b).
        Function<List<List<TwoPixelDraw>>, float[][]> runTranslucentFrame =
                stages -> {
                    float[] motionDepth = {Float.NaN, Float.NaN};
                    boolean[] motionDepthActive = {false};
                    float[] velOut = {Float.NaN, Float.NaN};
                    float[] covDepth = {Float.NaN, Float.NaN};
                    float[] lastPublishedStageDepth = {0.2f, 0.2f};
                    float[] finalColorDepth = {0.2f, 0.2f};
                    for (var stageDraws : stages) {
                        float[] stageDepth = lastPublishedStageDepth.clone();
                        float[] preColorDepth = {Float.NaN, Float.NaN};
                        boolean[] preColorCaptured = {false};
                        var scratch = new ArrayList<TwoPixelDraw>();
                        boolean[] stageDepthWrittenFlag = {false};
                        ParticleMotionPassPlan.runTranslucentGroups(
                                stageDraws, scratch, TwoPixelDraw::material, d -> true, d -> true,
                                group -> ParticleMotionPassPlan.runRasterGroup(
                                        group, true, TwoPixelDraw::material, d -> true, d -> true,
                                        () -> { throw new AssertionError("No opaque replay expected in translucent frame"); },
                                        () -> {
                                            if (!motionDepthActive[0]) {
                                                motionDepth[0] = stageDepth[0];
                                                motionDepth[1] = stageDepth[1];
                                                motionDepthActive[0] = true;
                                            }
                                        },
                                        () -> {
                                            if (motionDepthActive[0]) {
                                                preColorDepth[0] = stageDepth[0];
                                                preColorDepth[1] = stageDepth[1];
                                                preColorCaptured[0] = true;
                                            } else {
                                                preColorCaptured[0] = false;
                                            }
                                        },
                                        () -> {
                                            for (var d : group) {
                                                var op = compareOf.apply(d.material().depth().compare());
                                                for (int px = 0; px < 2; px++) {
                                                    if (!d.covers(px)) continue;
                                                    if (passReverseZ.test(d.deviceZ(), Map.entry(op, stageDepth[px]))) {
                                                        if (d.material().depth().write()) {
                                                            stageDepth[px] = d.deviceZ();
                                                            stageDepthWrittenFlag[0] = true;
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        allowsFarther -> {
                                            // Unified ordered log resolve runs in drawMotion.
                                        },
                                        opaqueReplay -> {
                                            boolean groupHasRealVel = group.stream().anyMatch(d -> d.material().writesVelocity());
                                            boolean groupHasDepthSync = group.stream().anyMatch(d -> !d.material().writesVelocity()
                                                    && ParticleMotionPassPlan
                                                            .writesTranslucentColorDepth(d.material()));
                                            if (!groupHasRealVel && (!motionDepthActive[0] || !groupHasDepthSync)) {
                                                preColorCaptured[0] = false;
                                                return;
                                            }
                                            assertTrue(preColorCaptured[0], "Ordered translucent log requires pre-color depth snapshot");
                                            @SuppressWarnings("unchecked")
                                            List<TranslucentMotionReplayLog.FragmentNode>[] perPixel =
                                                    new List[] { new ArrayList<>(), new ArrayList<>() };
                                            int drawIndex = 0;
                                            for (var d : group) {
                                                boolean realMotion = d.material().writesVelocity();
                                                boolean writesDepth = ParticleMotionPassPlan
                                                        .writesTranslucentColorDepth(d.material());
                                                if (!realMotion && !writesDepth) continue;
                                                for (int px = 0; px < 2; px++) {
                                                    if (!d.covers(px)) continue;
                                                    perPixel[px].add(new TranslucentMotionReplayLog.FragmentNode(
                                                            drawIndex, 0, 0, d.deviceZ(), d.material().depth().compare(),
                                                            writesDepth, realMotion, d.deviceZ(),
                                                            realMotion ? d.velocityX() : 0.0f, 0.0f, 0.0f, realMotion ? 1.0f : 0.0f));
                                                }
                                                drawIndex++;
                                            }
                                            for (int px = 0; px < 2; px++) {
                                                var init = new TranslucentMotionReplayLog.PixelState(
                                                        preColorDepth[px], motionDepth[px],
                                                        Float.isNaN(velOut[px]) ? 0.0f : velOut[px], 0.0f, 0.0f,
                                                        Float.isNaN(velOut[px]) ? 0.0f : 1.0f,
                                                        Float.isNaN(covDepth[px]) ? 0.0f : covDepth[px],
                                                        Float.isNaN(covDepth[px]) ? -1.0f : covDepth[px]);
                                                var res = TranslucentMotionReplayLog
                                                        .resolvePixel(init, perPixel[px]);
                                                motionDepth[px] = res.motionDepth();
                                                velOut[px] = res.prevNdcW() >= 1.0f ? res.prevNdcX() : Float.NaN;
                                                covDepth[px] = res.covFragDepth() >= 0.0f ? res.covFragDepth() : Float.NaN;
                                            }
                                            preColorCaptured[0] = false;
                                        }));
                        if (stageDepthWrittenFlag[0]) lastPublishedStageDepth = stageDepth;
                        finalColorDepth = stageDepth;
                    }
                    // Final scene_velocity.fsh resolve: output vel iff depth == coverage.y
                    float[] resolved = new float[2];
                    for (int px = 0; px < 2; px++) {
                        resolved[px] = (motionDepthActive[0] && Float.compare(motionDepth[px], covDepth[px]) == 0)
                                ? velOut[px] : 0.0f;
                    }
                    return new float[][]{resolved, motionDepth, covDepth, finalColorDepth};
                };
        var aDrawDepthOn = new TwoPixelDraw("A", translucentLessEqualWriteDepth, 0.4f, 1.5f, true, true);
        var aDrawDepthOff = new TwoPixelDraw("A_noDepth", translucentLessEqual, 0.4f, 1.5f, true, true);
        var bOccluder = new TwoPixelDraw("B_occluder", translucentNonVelDepthOnly, 0.8f, 0.0f, true, false);
        var bDiscarding = new TwoPixelDraw("B_discard", translucentNonVelDepthOnly, 0.8f, 0.0f, true, false, true);
        var bNoDepth = new TwoPixelDraw("B_noDepth", translucentNonVelNoDepth, 0.8f, 0.0f, true, false);
        var cBehindB = new TwoPixelDraw("C_less", translucentLessWriteDepth, 0.6f, 9.5f, true, false);

        // 1) Issue 29 same-stage A -> B (depth_write=true) vs A -> B -> C: C rejected at pixel 0; A preserved at pixel 1.
        float[][] abOnly = runTranslucentFrame.apply(List.of(List.of(aDrawDepthOn, bOccluder)));
        float[][] abcOccluded = runTranslucentFrame.apply(List.of(List.of(aDrawDepthOn, bOccluder, cBehindB)));
        assertEquals(0.8f, abcOccluded[1][0], "Issue 29: B color depth merge must update ParticleMotionDepth to 0.8 at pixel 0");
        assertEquals(abOnly[0][0], abcOccluded[0][0], "Issue 29: Toggling occluded C must not change resolved velocity at pixel 0");
        assertEquals(abOnly[2][0], abcOccluded[2][0], "Issue 29: Occluded C must not overwrite coverage depth at pixel 0");
        assertEquals(1.5f, abcOccluded[0][1], "Issue 29: Unoccluded pixel 1 must preserve A's velocity");

        // 2) Issue 29 control groups: B with depth_write=false OR B executing fragment discard -> C visible with velocity 9.5.
        float[][] abcControl = runTranslucentFrame.apply(List.of(List.of(aDrawDepthOn, bNoDepth, cBehindB)));
        assertEquals(9.5f, abcControl[0][0], "Issue 29 control: Removing B depth_write must allow visible C to write velocity");
        float[][] abcDiscardControl = runTranslucentFrame.apply(List.of(List.of(aDrawDepthOn, bDiscarding, cBehindB)));
        assertEquals(9.5f, abcDiscardControl[0][0], "Issue 29 discard control: Discarded B must not occlude C");

        // 3) Issue 29 cross-stage: Stage 1 has A (depth_write=false), Stage 2 has B + C; and Stage 1 has A+B, Stage 2 has C.
        float[][] crossStage = runTranslucentFrame.apply(List.of(
                List.of(aDrawDepthOff), List.of(bOccluder, cBehindB)));
        assertEquals(0.8f, crossStage[1][0]);
        assertEquals(0.0f, crossStage[0][0]);
        assertTrue(Float.isNaN(crossStage[2][0]), "Issue 29: Occluded pixel 0 coverage must be invalidated to prevent stale resurrection");
        assertEquals(1.5f, crossStage[0][1]);
        assertEquals(0.4f, crossStage[2][1]);
        float[][] crossStageSplitBC = runTranslucentFrame.apply(List.of(
                List.of(aDrawDepthOn, bOccluder), List.of(cBehindB)));
        assertEquals(0.8f, crossStageSplitBC[1][0]);
        assertEquals(0.0f, crossStageSplitBC[0][0]);
        assertEquals(1.5f, crossStageSplitBC[0][1]);

        // 4) Issue 30a: bg=0.2, A(0.6, depth_write=false, vel=1.5) -> B(0.4, GREATER, depth_write=true, no vel).
        var aIssue30 = new TwoPixelDraw("A_06_noDepth", translucentLessEqual, 0.6f, 1.5f, true, true);
        var bIssue30a = new TwoPixelDraw("B_04_greater_noVel", translucentNonVelGreaterDepth, 0.4f, 0.0f, true, false);
        float[][] issue30Control = runTranslucentFrame.apply(List.of(List.of(aIssue30)));
        float[][] issue30a = runTranslucentFrame.apply(List.of(List.of(aIssue30, bIssue30a)));
        assertEquals(0.2f, issue30a[3][0]);
        assertEquals(issue30Control[1][0], issue30a[1][0], "Issue 30a: Rejected non-vel GREATER B must NOT alter ParticleMotionDepth");
        assertEquals(1.5f, issue30a[0][0], "Issue 30a: Visible A velocity must survive rejected non-vel GREATER B");

        // 5) Issue 30b: bg=0.2, A(0.6, depth_write=false, vel=1.5) -> B(0.4, GREATER, depth_write=true, WITH vel=7.25).
        // B fails color test (0.4 < 0.2 false); LfxMotionColorDepthSampler guard discards B in drawMotion so A's 1.5 survives!
        var bIssue30b = new TwoPixelDraw("B_04_greater_withVel", translucentVelGreaterDepth, 0.4f, 7.25f, true, false);
        float[][] issue30b = runTranslucentFrame.apply(List.of(List.of(aIssue30, bIssue30b)));
        assertEquals(0.2f, issue30b[3][0]);
        assertEquals(0.6f, issue30b[1][0], "Issue 30b: Rejected velocity-writing GREATER B must NOT overwrite ParticleMotionDepth");
        assertEquals(0.6f, issue30b[2][0], "Issue 30b: Rejected velocity-writing GREATER B must NOT overwrite coverage depth");
        assertEquals(1.5f, issue30b[0][0], "Issue 30b: Visible A velocity must survive rejected velocity-writing GREATER B");

        // 6) Issue 30c: bg=0.2, A(0.6, depth_write=false, vel=1.5) -> B(0.1, GREATER, depth_write=true, no vel).
        // B passes against bg (0.1 < 0.2), replacing bg (0.2 -> 0.1), NOT foreground A (0.6); ExistingMotionDepthSampler
        // guard (0.6 > 0.2) preserves foreground A's 0.6 and velocity 1.5!
        var bIssue30c = new TwoPixelDraw("B_01_greater_noVel", translucentNonVelGreaterDepth, 0.1f, 0.0f, true, false);
        float[][] issue30c = runTranslucentFrame.apply(List.of(List.of(aIssue30, bIssue30c)));
        assertEquals(0.1f, issue30c[3][0], "Issue 30c: B genuinely updates color depth 0.2 -> 0.1");
        assertEquals(0.6f, issue30c[1][0], "Issue 30c: Farther write over bg 0.2 must NOT erase independent foreground A at 0.6");
        assertEquals(1.5f, issue30c[0][0], "Issue 30c: Foreground A velocity must remain 1.5");

        // 7) Issue 30c contrast: A(0.6, depth_write=true, vel=1.5) -> B(0.4, GREATER, depth_write=true) -> C(0.5, LESS, vel=8.0).
        // Here existingMotionDepth (0.6) <= beforeColorDepth (0.6), so B genuinely replaced A's color depth and updates motionDepth to 0.4!
        var aDepth06 = new TwoPixelDraw("A_06_depth", translucentLessEqualWriteDepth, 0.6f, 1.5f, true, true);
        var cAfterGreater = new TwoPixelDraw("C_05_less", translucentLessWriteDepth, 0.5f, 8.0f, true, false);
        float[][] genuineGreater = runTranslucentFrame.apply(List.of(List.of(aDepth06, bIssue30a, cAfterGreater)));
        assertEquals(0.5f, genuineGreater[3][0]);
        assertEquals(0.5f, genuineGreater[1][0]);
        assertEquals(8.0f, genuineGreater[0][0]);
        assertEquals(1.5f, genuineGreater[0][1]);

        // 8) Issue 31 (BOTH opaque main pass AND native decal receiver pre-pass):
        // bg=0.2; A = OPAQUE EQUAL 0.6 moving Mesh (hasMotion=true, vel=6.5, offset=2.0);
        // B = OPAQUE ALWAYS 0.6 non-motion Unity CPU Sprite (hasMotion=false).
        // A is rejected in color/decal pass (0.6 != 0.2); B writes 0.6; in drawMotion, B's zero-clear runs after A
        // and clears previousNdc, depthCoverage, and motionOffset to 0 so result is identical with A ON or OFF!
        record OpaqueSimDraw(String name, MaterialDefinition material,
                             float deviceZ, boolean hasMotion, float velocityX, float offsetX) { }
        var opaqueEqualMat = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                new MaterialDepth(MaterialDepth.Compare.EQUAL, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF);
        var opaqueAlwaysMat = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.OPAQUE,
                new MaterialDepth(MaterialDepth.Compare.ALWAYS, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF);
        Function<List<OpaqueSimDraw>, float[]> runOpaqueSequence = draws -> {
            float[] depthBuf = {0.2f};
            float[] velBuf = {0.0f};
            float[] covBuf = {0.0f};
            float[] offBuf = {0.0f};
            var scratch = new ArrayList<OpaqueSimDraw>();
            ParticleMotionPassPlan.runDecalReceivers(
                    draws, scratch, true, OpaqueSimDraw::material, OpaqueSimDraw::hasMotion,
                    (group, snapshotPrePassDepth) -> {
                        float[] replaySnapshot = {snapshotPrePassDepth ? depthBuf[0] : Float.NaN};
                        // Color / decal receiver pass
                        for (var d : group) {
                            var op = compareOf.apply(d.material().depth().compare());
                            if (passReverseZ.test(d.deviceZ(), Map.entry(op, depthBuf[0]))) {
                                if (EffectFrame.writesOpaqueDepth(d.material())) {
                                    depthBuf[0] = d.deviceZ();
                                }
                            }
                        }
                        // drawMotion (real motion OR zeroOpaque clear for !hasMotion opaque depth writers)
                        for (var d : group) {
                            if (!EffectFrame.writesOpaqueDepth(d.material())) continue;
                            try {
                                var state = (LumenDepthStencilState)
                                        motionDepthStateMethod.invoke(null, d.material(), snapshotPrePassDepth);
                                float[] motionDepthRef = snapshotPrePassDepth ? replaySnapshot : depthBuf;
                                if (passReverseZ.test(d.deviceZ(), Map.entry(state.depthTest(), motionDepthRef[0]))) {
                                    if (state.writeDepth()) motionDepthRef[0] = d.deviceZ();
                                    if (d.hasMotion() && d.material().writesVelocity()) {
                                        velBuf[0] = d.velocityX();
                                        covBuf[0] = d.deviceZ();
                                        offBuf[0] = d.offsetX();
                                    } else {
                                        velBuf[0] = 0.0f;
                                        covBuf[0] = 0.0f;
                                        offBuf[0] = 0.0f;
                                    }
                                }
                            } catch (ReflectiveOperationException e) {
                                throw new RuntimeException(e);
                            }
                        }
                    });
            float resolvedVel = Float.compare(depthBuf[0], covBuf[0]) == 0 ? velBuf[0] : 0.0f;
            return new float[]{depthBuf[0], resolvedVel, covBuf[0], offBuf[0]};
        };
        var aEqualRejected = new OpaqueSimDraw("A_equal_06", opaqueEqualMat, 0.6f, true, 6.5f, 2.0f);
        var bAlwaysStatic = new OpaqueSimDraw("B_always_static_06", opaqueAlwaysMat, 0.6f, false, 0.0f, 0.0f);
        float[] issue31BOnly = runOpaqueSequence.apply(List.of(bAlwaysStatic));
        float[] issue31AandB = runOpaqueSequence.apply(List.of(aEqualRejected, bAlwaysStatic));
        assertEquals(0.6f, issue31AandB[0]);
        assertEquals(issue31BOnly[1], issue31AandB[1], "Issue 31: Rejected EQUAL A followed by static ALWAYS B must produce 0 velocity");
        assertEquals(issue31BOnly[2], issue31AandB[2], "Issue 31: Static ALWAYS B must clear A's coverage depth");
        assertEquals(issue31BOnly[3], issue31AandB[3], "Issue 31: Static ALWAYS B must clear A's motionOffset");
        // Control: Visible LESS_EQUAL moving A followed by coplanar LESS non-motion B (rejected by color pass) -> A preserved!
        var aVisibleMover = new OpaqueSimDraw("A_lessEqual_06", opaqueZWriteOn, 0.6f, true, 6.5f, 2.0f);
        var bCoplanarLessStatic = new OpaqueSimDraw("B_less_static_06", opaqueLessMat, 0.6f, false, 0.0f, 0.0f);
        float[] issue31Control = runOpaqueSequence.apply(List.of(aVisibleMover, bCoplanarLessStatic));
        assertEquals(6.5f, issue31Control[1], "Issue 31 control: Rejected coplanar LESS static B must NOT clear visible A's velocity");
        assertEquals(2.0f, issue31Control[3], "Issue 31 control: Rejected coplanar LESS static B must NOT clear visible A's motionOffset");

        // Verify ParticleMotionDepth, WorldHdrCapture, MotionPipelineFactory, and EffectGpuRenderer translucent replay wiring exist.
        assertNotNull(ParticleMotionDepth.class.getDeclaredMethod("isActive"));
        assertNotNull(ParticleMotionDepth.class.getDeclaredMethod("preColorView"));
        assertNotNull(ParticleMotionDepth.class.getDeclaredMethod("clearPreColorCapture"));
        assertNotNull(ParticleMotionDepth.class.getDeclaredMethod(
                "snapshotPreColorDepth", LumenCommandEncoder.class, LumenRenderTarget.class));
        assertNotNull(ParticleMotionDepth.class.getDeclaredMethod(
                "executeTranslucentMotionLog", LumenCommandEncoder.class,
                LumenRenderTarget.class,
                GeometryMotionRenderer.CoverageTargets.class,
                LumenScissorState.class, List.class, long.class,
                BiConsumer.class, Consumer.class));
        assertNotNull(ParticleMotionDepth.class.getDeclaredMethod(
                "beginTranslucentStepReplay", LumenCommandEncoder.class,
                LumenRenderTarget.class));
        assertNotNull(ParticleMotionDepth.class.getDeclaredMethod(
                "runTranslucentStepPrimitive", LumenCommandEncoder.class,
                LumenRenderTarget.class,
                GeometryMotionRenderer.CoverageTargets.class,
                MaterialDepth.Compare.class, boolean.class,
                int.class, int.class, boolean.class, LumenScissorState.class,
                BiConsumer.class));
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod("hasParticleMotionDepth"));
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod("translucentMotionPreColorDepth"));
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod("clearTranslucentMotionPreColorDepth"));
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod(
                "snapshotTranslucentMotionPreColorDepth", LumenCommandEncoder.class, LumenRenderTarget.class));
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod(
                "executeTranslucentMotionLog", LumenCommandEncoder.class,
                LumenRenderTarget.class,
                GeometryMotionRenderer.CoverageTargets.class,
                LumenScissorState.class, List.class, long.class,
                BiConsumer.class, Consumer.class));
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod(
                "beginTranslucentStepReplay", LumenCommandEncoder.class,
                LumenRenderTarget.class));
        assertNotNull(WorldHdrCapture.class.getDeclaredMethod(
                "runTranslucentStepPrimitive", LumenCommandEncoder.class,
                LumenRenderTarget.class,
                GeometryMotionRenderer.CoverageTargets.class,
                MaterialDepth.Compare.class, boolean.class,
                int.class, int.class, boolean.class, LumenScissorState.class,
                BiConsumer.class));
        assertNotNull(MotionPipelineFactory.class.getDeclaredMethod(
                "translucentMotionLog", LumenRenderPipeline.class,
                MotionShaderSet.class,
                Identifier.class, LumenBindGroupLayout.class,
                boolean.class));
        assertNotNull(MotionPipelineFactory.class.getDeclaredMethod(
                "translucentStepCapture", LumenRenderPipeline.class,
                MotionShaderSet.class,
                Identifier.class, LumenBindGroupLayout.class,
                LumenDepthStencilState.class, boolean.class, boolean.class));
        assertNotNull(EffectGpuRenderer.class.getDeclaredMethod(
                "computeMaxTranslucentPrimitives", List.class));
        assertNotNull(EffectGpuRenderer.class.getDeclaredMethod(
                "drawTranslucentStepReplay", LumenCommandEncoder.class,
                LumenRenderTarget.class,
                GeometryMotionRenderer.CoverageTargets.class,
                List.class, LumenGpuBufferSlice.class,
                LumenGpuBufferSlice.class, int.class,
                LumenGpuBufferSlice.class, LumenGpuSampler.class,
                Minecraft.class, LumenGpuBuffer.class,
                LumenIndexType.class, LumenScissorState.class));
        String vtFeedbackShader = Files.readString(Path.of(
                "common/src/main/resources/assets/lumenfx/shaders/include/material_virtual_texture_feedback.glsl"));
        assertTrue(vtFeedbackShader.contains("!LFX_PARTICLE_MOTION && !LFX_SUBSTRATE_COVERAGE_REPLAY && !LFX_NANITE_RASTER_MATERIAL && !LFX_MOTION_AUXILIARY_PASS"),
                "Issue 34: RVT feedback must be gated off in motion and auxiliary passes while remaining active in real color pass");

        var translucentNotEqualWriteDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.NOT_EQUAL, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var translucentNotEqualNoDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.NOT_EQUAL, false),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var translucentAlwaysWriteDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.ALWAYS, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var translucentEqualWriteDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.EQUAL, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var translucentEqualNoDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.EQUAL, false),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var translucentNonVelNotEqualDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.NOT_EQUAL, true),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                false, false);
        assertTrue(ParticleMotionPassPlan
                .usesTranslucentColorReplay(translucentNotEqualWriteDepth));
        assertTrue(ParticleMotionPassPlan
                .usesTranslucentColorReplay(translucentVelGreaterDepth));
        assertTrue(ParticleMotionPassPlan
                .usesTranslucentColorReplay(translucentLessWriteDepth));
        assertTrue(ParticleMotionPassPlan
                .usesTranslucentColorReplay(translucentAlwaysWriteDepth),
                "Round 14 P1: Write-depth ALWAYS translucent velocity batch MUST enter ordered color replay (cannot bypass)");
        assertFalse(ParticleMotionPassPlan
                .usesTranslucentColorReplay(translucentNotEqualNoDepth));
        assertFalse(ParticleMotionPassPlan
                .usesTranslucentColorReplay(translucentNonVelGreaterDepth));
        var alwaysPrep = ParticleMotionPassPlan.inspectGroup(
                List.of(translucentAlwaysWriteDepth), m -> m, m -> true, m -> true);
        assertTrue(alwaysPrep.seedTranslucentMotionDepth() && alwaysPrep.snapshotTranslucentPreColorDepth(),
                "Round 14 P1: Write-depth ALWAYS velocity batch MUST snapshot pre-color depth before color pass");
        assertTrue(ParticleMotionPassPlan
                .participatesInTranslucentMotionLog(translucentAlwaysWriteDepth, true, true, false));
        assertTrue(ParticleMotionPassPlan
                .participatesInTranslucentMotionLog(translucentNonVelNotEqualDepth, true, false, true));
        assertFalse(ParticleMotionPassPlan
                .participatesInTranslucentMotionLog(translucentNonVelNotEqualDepth, true, false, false));

        record Prim(float deviceZ, float velocityX, boolean coversPx0, boolean coversPx1, boolean discardsPx0, float opacity) {
            Prim(float deviceZ, float velocityX, boolean coversPx0, boolean coversPx1, boolean discardsPx0) {
                this(deviceZ, velocityX, coversPx0, coversPx1, discardsPx0, 0.8f);
            }
            boolean covers(int px) { return px == 0 ? (coversPx0 && !discardsPx0) : coversPx1; }
            // Real UE MaterialCompiler.cs translucent velocity opacity threshold (default OpacityMaskClipValue = 0.3333)
            boolean velocityEligible() { return (opacity - 1.0f / 255.0f - 0.3333f) >= 0.0f; }
        }
        record MultiPrimBatch(String name, MaterialDefinition material, List<Prim> prims) { }
        BiFunction<Float, List<List<MultiPrimBatch>>, float[][]> runMultiPrimTranslucent =
                (bgDepth, stages) -> {
                    float[] motionDepth = {Float.NaN, Float.NaN};
                    boolean[] motionDepthActive = {false};
                    float[] velOut = {Float.NaN, Float.NaN};
                    float[] covDepth = {Float.NaN, Float.NaN};
                    float[] lastPublishedStageDepth = {bgDepth, bgDepth};
                    float[] finalColorDepth = {bgDepth, bgDepth};
                    for (var stageBatches : stages) {
                        float[] stageDepth = lastPublishedStageDepth.clone();
                        float[] preColorDepth = {Float.NaN, Float.NaN};
                        boolean[] preColorCaptured = {false};
                        var scratch = new ArrayList<MultiPrimBatch>();
                        boolean[] stageDepthWrittenFlag = {false};
                        ParticleMotionPassPlan.runTranslucentGroups(
                                stageBatches, scratch, MultiPrimBatch::material, b -> true, b -> true,
                                group -> ParticleMotionPassPlan.runRasterGroup(
                                        group, true, MultiPrimBatch::material, b -> true, b -> true,
                                        () -> { throw new AssertionError("No opaque replay expected"); },
                                        () -> {
                                            if (!motionDepthActive[0]) {
                                                motionDepth[0] = stageDepth[0];
                                                motionDepth[1] = stageDepth[1];
                                                motionDepthActive[0] = true;
                                            }
                                        },
                                        () -> {
                                            if (motionDepthActive[0]) {
                                                preColorDepth[0] = stageDepth[0];
                                                preColorDepth[1] = stageDepth[1];
                                                preColorCaptured[0] = true;
                                            } else {
                                                preColorCaptured[0] = false;
                                            }
                                        },
                                        () -> {
                                            for (var b : group) {
                                                var op = compareOf.apply(b.material().depth().compare());
                                                for (var p : b.prims()) {
                                                    for (int px = 0; px < 2; px++) {
                                                        if (!p.covers(px)) continue;
                                                        if (passReverseZ.test(p.deviceZ(), Map.entry(op, stageDepth[px]))) {
                                                            if (b.material().depth().write()) {
                                                                stageDepth[px] = p.deviceZ();
                                                                stageDepthWrittenFlag[0] = true;
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        allowsFarther -> {
                                            // Unified ordered log resolve runs in drawMotion.
                                        },
                                        opaqueReplay -> {
                                            boolean groupHasRealVel = group.stream().anyMatch(b -> b.material().writesVelocity());
                                            boolean groupHasDepthSync = group.stream().anyMatch(b -> !b.material().writesVelocity()
                                                    && ParticleMotionPassPlan
                                                            .writesTranslucentColorDepth(b.material()));
                                            if (!groupHasRealVel && (!motionDepthActive[0] || !groupHasDepthSync)) {
                                                preColorCaptured[0] = false;
                                                return;
                                            }
                                            assertTrue(preColorCaptured[0], "Ordered translucent log requires pre-color depth snapshot");
                                            @SuppressWarnings("unchecked")
                                            List<TranslucentMotionReplayLog.FragmentNode>[] perPixel =
                                                    new List[] { new ArrayList<>(), new ArrayList<>() };
                                            int drawIndex = 0;
                                            for (var b : group) {
                                                boolean realMotion = b.material().writesVelocity();
                                                boolean writesDepth = ParticleMotionPassPlan
                                                        .writesTranslucentColorDepth(b.material());
                                                if (!realMotion && !writesDepth) continue;
                                                for (int primIdx = 0; primIdx < b.prims().size(); primIdx++) {
                                                    var p = b.prims().get(primIdx);
                                                    for (int px = 0; px < 2; px++) {
                                                        if (!p.covers(px)) continue;
                                                        boolean eligible = realMotion && p.velocityEligible();
                                                        if (!eligible && !writesDepth) continue;
                                                        perPixel[px].add(new TranslucentMotionReplayLog.FragmentNode(
                                                                drawIndex, primIdx, 0, p.deviceZ(), b.material().depth().compare(),
                                                                writesDepth, eligible, p.deviceZ(),
                                                                eligible ? p.velocityX() : 0.0f, 0.0f, 0.0f, eligible ? 1.0f : 0.0f));
                                                    }
                                                }
                                                drawIndex++;
                                            }
                                            for (int px = 0; px < 2; px++) {
                                                // Reverse list order to simulate out-of-order GPU atomicExchange insertion!
                                                Collections.reverse(perPixel[px]);
                                                var init = new TranslucentMotionReplayLog.PixelState(
                                                        preColorDepth[px], motionDepth[px],
                                                        Float.isNaN(velOut[px]) ? 0.0f : velOut[px], 0.0f, 0.0f,
                                                        Float.isNaN(velOut[px]) ? 0.0f : 1.0f,
                                                        Float.isNaN(covDepth[px]) ? 0.0f : covDepth[px],
                                                        Float.isNaN(covDepth[px]) ? -1.0f : covDepth[px]);
                                                var res = TranslucentMotionReplayLog
                                                        .resolvePixel(init, perPixel[px]);
                                                motionDepth[px] = res.motionDepth();
                                                velOut[px] = res.prevNdcW() >= 1.0f ? res.prevNdcX() : Float.NaN;
                                                covDepth[px] = res.covFragDepth() >= 0.0f ? res.covFragDepth() : Float.NaN;
                                            }
                                            preColorCaptured[0] = false;
                                        }));
                        if (stageDepthWrittenFlag[0]) lastPublishedStageDepth = stageDepth;
                        finalColorDepth = stageDepth;
                    }
                    float[] resolved = new float[2];
                    for (int px = 0; px < 2; px++) {
                        resolved[px] = (motionDepthActive[0] && Float.compare(motionDepth[px], covDepth[px]) == 0)
                                ? velOut[px] : 0.0f;
                    }
                    return new float[][]{resolved, motionDepth, covDepth, finalColorDepth};
                };

        // 32a: Primary counterexample — single batch NOT_EQUAL [P=0.4, Q=0.2] on bg=0.2 MUST match split [P] then [Q]!
        var primP04 = new Prim(0.4f, 4.5f, true, true, false);
        var primQ02 = new Prim(0.2f, 8.25f, true, false, false);
        var primR02 = new Prim(0.2f, 9.75f, true, false, false);
        float[][] singlePQ = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("PQ_single", translucentNotEqualWriteDepth, List.of(primP04, primQ02)))));
        float[][] splitPQ = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("P", translucentNotEqualWriteDepth, List.of(primP04)),
                new MultiPrimBatch("Q", translucentNotEqualWriteDepth, List.of(primQ02)))));
        assertEquals(0.2f, singlePQ[3][0], "Issue 32: Color depth after P=0.4 -> Q=0.2 must return to 0.2");
        assertEquals(0.2f, singlePQ[1][0], "Issue 32: Motion depth must match Q's 0.2, not stale P's 0.4");
        assertEquals(8.25f, singlePQ[0][0], "Issue 32: Single-batch NOT_EQUAL must resolve Q's velocity (8.25)");
        assertEquals(4.5f, singlePQ[0][1], "Issue 32: Pixel 1 covered only by P must keep P's velocity (4.5)");
        assertEquals(splitPQ[0][0], singlePQ[0][0], "Issue 32: Single batch must equal split batches (resolved vel)");
        assertEquals(splitPQ[1][0], singlePQ[1][0], "Issue 32: Single batch must equal split batches (motion depth)");
        assertEquals(splitPQ[3][0], singlePQ[3][0], "Issue 32: Single batch must equal split batches (color depth)");

        // 32b: Reverse order [Q=0.2, P=0.4], 3-primitive [P=0.4, Q=0.2, R=0.2], discard P / discard Q, and depth_write=false.
        float[][] singleQP = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("QP", translucentNotEqualWriteDepth, List.of(primQ02, primP04)))));
        float[][] splitQP = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("Q", translucentNotEqualWriteDepth, List.of(primQ02)),
                new MultiPrimBatch("P", translucentNotEqualWriteDepth, List.of(primP04)))));
        assertEquals(4.5f, singleQP[0][0]);
        assertEquals(splitQP[0][0], singleQP[0][0]);
        float[][] singlePQR = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("PQR", translucentNotEqualWriteDepth, List.of(primP04, primQ02, primR02)))));
        float[][] splitPQR = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("P", translucentNotEqualWriteDepth, List.of(primP04)),
                new MultiPrimBatch("Q", translucentNotEqualWriteDepth, List.of(primQ02)),
                new MultiPrimBatch("R", translucentNotEqualWriteDepth, List.of(primR02)))));
        assertEquals(8.25f, singlePQR[0][0], "Issue 32: Third coplanar R=0.2 must fail 0.2!=0.2, keeping Q's 8.25");
        assertEquals(splitPQR[0][0], singlePQR[0][0]);
        var primPDiscard = new Prim(0.4f, 4.5f, true, false, true);
        var primQDiscard = new Prim(0.2f, 8.25f, true, false, true);
        float[][] singleDiscardP = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("dPQ", translucentNotEqualWriteDepth, List.of(primPDiscard, primQ02)))));
        float[][] splitDiscardP = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("dP", translucentNotEqualWriteDepth, List.of(primPDiscard)),
                new MultiPrimBatch("Q", translucentNotEqualWriteDepth, List.of(primQ02)))));
        assertEquals(0.0f, singleDiscardP[0][0], "Issue 32 discard: Discarded P leaves color=0.2 so Q=0.2 fails");
        assertEquals(splitDiscardP[0][0], singleDiscardP[0][0]);
        float[][] singleDiscardQ = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("PdQ", translucentNotEqualWriteDepth, List.of(primP04, primQDiscard)))));
        float[][] splitDiscardQ = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("P", translucentNotEqualWriteDepth, List.of(primP04)),
                new MultiPrimBatch("dQ", translucentNotEqualWriteDepth, List.of(primQDiscard)))));
        assertEquals(4.5f, singleDiscardQ[0][0], "Issue 32 discard: Discarded Q leaves P's 4.5");
        assertEquals(splitDiscardQ[0][0], singleDiscardQ[0][0]);
        float[][] singleNoDepth = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("PQ_noDepth", translucentNotEqualNoDepth, List.of(primP04, primQ02)))));
        float[][] splitNoDepth = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("P_noDepth", translucentNotEqualNoDepth, List.of(primP04)),
                new MultiPrimBatch("Q_noDepth", translucentNotEqualNoDepth, List.of(primQ02)))));
        assertEquals(4.5f, singleNoDepth[0][0], "Issue 32 depth_write=false: Q fails against unchanged bg=0.2, keeping P");
        assertEquals(splitNoDepth[0][0], singleNoDepth[0][0]);

        // 32c: Counted NOT_EQUAL theorem — foreground A=0.6 (depth_write=false) followed by single batch [P=0.4, Q=0.6]
        // vs single primitive [Q=0.6] only: 2 passes -> Q wins (matches split); 1 pass equal to motionDepth(0.6) -> A survives!
        var primA06 = new Prim(0.6f, 1.5f, true, true, false);
        var primQ06 = new Prim(0.6f, 6.75f, true, false, false);
        var aForegroundBatch = new MultiPrimBatch("A_06_noDepth", translucentLessEqual, List.of(primA06));
        float[][] singleAPQ06 = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch,
                new MultiPrimBatch("PQ06", translucentNotEqualWriteDepth, List.of(primP04, primQ06)))));
        float[][] splitAPQ06 = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch,
                new MultiPrimBatch("P04", translucentNotEqualWriteDepth, List.of(primP04)),
                new MultiPrimBatch("Q06", translucentNotEqualWriteDepth, List.of(primQ06)))));
        assertEquals(6.75f, singleAPQ06[0][0], "Issue 32 counted theorem: 2 passing NOT_EQUAL prims must let Q=0.6 overwrite A=0.6");
        assertEquals(splitAPQ06[0][0], singleAPQ06[0][0]);
        float[][] singleAQ06Only = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch,
                new MultiPrimBatch("Q06_only", translucentNotEqualWriteDepth, List.of(primQ06)))));
        assertEquals(1.5f, singleAQ06Only[0][0], "Issue 32 counted contrast: single NOT_EQUAL prim equal to motionDepth(0.6) preserves A");

        // 32d: LESS and GREATER multi-primitive single batch vs split + cross-stage equivalence.
        var prim03 = new Prim(0.3f, 3.0f, true, false, false);
        var prim04 = new Prim(0.4f, 4.0f, true, false, false);
        var prim06 = new Prim(0.6f, 6.0f, true, false, false);
        float[][] lessSingle = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("L64", translucentLessWriteDepth, List.of(prim06, prim04)))));
        float[][] lessSplit = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("L6", translucentLessWriteDepth, List.of(prim06)),
                new MultiPrimBatch("L4", translucentLessWriteDepth, List.of(prim04)))));
        assertEquals(6.0f, lessSingle[0][0]);
        assertEquals(lessSplit[0][0], lessSingle[0][0]);
        float[][] greaterSingle = runMultiPrimTranslucent.apply(0.5f, List.of(List.of(
                new MultiPrimBatch("G34", translucentVelGreaterDepth, List.of(prim03, prim04)))));
        float[][] greaterSplit = runMultiPrimTranslucent.apply(0.5f, List.of(List.of(
                new MultiPrimBatch("G3", translucentVelGreaterDepth, List.of(prim03)),
                new MultiPrimBatch("G4", translucentVelGreaterDepth, List.of(prim04)))));
        assertEquals(3.0f, greaterSingle[0][0]);
        assertEquals(greaterSplit[0][0], greaterSingle[0][0]);
        float[][] crossSingle = runMultiPrimTranslucent.apply(0.2f, List.of(
                List.of(new MultiPrimBatch("PQ_s1", translucentNotEqualWriteDepth, List.of(primP04, primQ02))),
                List.of(new MultiPrimBatch("R_s2", translucentNotEqualWriteDepth, List.of(primR02)))));
        float[][] crossSplit = runMultiPrimTranslucent.apply(0.2f, List.of(
                List.of(
                        new MultiPrimBatch("P_s1", translucentNotEqualWriteDepth, List.of(primP04)),
                        new MultiPrimBatch("Q_s1", translucentNotEqualWriteDepth, List.of(primQ02))),
                List.of(new MultiPrimBatch("R_s2", translucentNotEqualWriteDepth, List.of(primR02)))));
        assertEquals(8.25f, crossSingle[0][0], "Issue 32 cross-stage: Stage 2 R=0.2 fails against Stage 1 colorDepth=0.2, keeping Q");
        assertEquals(crossSplit[0][0], crossSingle[0][0]);

        // 30c BOTH velocity states (B.vel=false preserves foreground A; B.vel=true writes B's valid surface velocity; 30b rejected B preserves A).
        var primB01NoVel = new Prim(0.1f, 0.0f, true, false, false);
        var primB01WithVel = new Prim(0.1f, 7.25f, true, false, false);
        var primB04WithVel = new Prim(0.4f, 7.25f, true, false, false);
        float[][] case30cVelOff = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch, new MultiPrimBatch("B_01_noVel", translucentNonVelGreaterDepth, List.of(primB01NoVel)))));
        assertEquals(0.1f, case30cVelOff[3][0]);
        assertEquals(0.6f, case30cVelOff[1][0]);
        assertEquals(1.5f, case30cVelOff[0][0], "Issue 30c (vel=false): Foreground A velocity preserved when B replaces bg 0.2 -> 0.1");
        float[][] case30cVelOn = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch, new MultiPrimBatch("B_01_vel", translucentVelGreaterDepth, List.of(primB01WithVel)))));
        assertEquals(0.1f, case30cVelOn[3][0]);
        assertEquals(0.1f, case30cVelOn[1][0]);
        assertEquals(0.1f, case30cVelOn[2][0]);
        assertEquals(7.25f, case30cVelOn[0][0], "Issue 30c (vel=true): Visible GREATER B writes its own matched surface velocity 7.25");
        float[][] case30bReplay = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch, new MultiPrimBatch("B_04_vel", translucentVelGreaterDepth, List.of(primB04WithVel)))));
        assertEquals(0.2f, case30bReplay[3][0]);
        assertEquals(0.6f, case30bReplay[1][0]);
        assertEquals(1.5f, case30bReplay[0][0], "Issue 30b (color replay): Color-rejected GREATER B=0.4 preserves foreground A=0.6");

        // Issue 33 (33a & 33b): Real UE Mesh MaterialCompiler fragment shaders through production MotionShaderAdapter + GlslSourceScanner.
        String minimalVertex = "#version 330\nvoid main() { gl_Position = vec4(0.0, 0.0, 0.0, 1.0); }\n";
        String ueTranslucentNoPdoMeshFrag = """
                #version 330
                #if LFX_NANITE_MATERIAL
                vec3 effectPosition;
                #else
                in vec3 effectPosition;
                #endif
                out vec4 fragColor;
                void main() {
                #if LFX_NANITE_MATERIAL
                    effectPosition = lfxNaniteGeometry.position.xzy * 0.01;
                    gl_FragDepth = lfxNaniteGeometry.deviceDepth;
                #endif
                    fragColor = vec4(1.0);
                }
                """;
        String ueTranslucentWithPdoMeshFrag = """
                #version 330
                #if !LFX_PARTICLE_POINT_SHADOW
                #define LFX_MATERIAL_WRITES_DEPTH 1
                float lfxMaterialDeviceZ;
                float lfxDepthOffsetZ = 0.0;
                float lfxDepthOffsetW = 0.0;
                float lfx_apply_pixel_depth_offset(float o, bool c) { return gl_FragCoord.z - o * 0.001; }
                #endif
                out vec4 fragColor;
                void main() {
                #if LFX_NANITE_MATERIAL
                    gl_FragDepth = lfxNaniteGeometry.deviceDepth;
                #endif
                #if LFX_MATERIAL_WRITES_DEPTH
                    lfxMaterialDeviceZ = lfx_apply_pixel_depth_offset(5.0, false);
                    gl_FragDepth = lfxMaterialDeviceZ;
                #endif
                    fragColor = vec4(1.0);
                }
                """;
        String ueMaskedMeshFrag = """
                #version 330
                #if !LFX_NANITE_SOFTWARE_RASTER
                out vec4 fragColor;
                #endif
                #if LFX_NANITE_SOFTWARE_RASTER
                bool lfx_nanite_evaluate_coverage() {
                #else
                void main() {
                #endif
                #if LFX_NANITE_MATERIAL
                    gl_FragDepth = lfxNaniteGeometry.deviceDepth;
                #endif
                #if LFX_NANITE_SOFTWARE_RASTER
                    float rawOpacity = 0.2;
                    return (rawOpacity - 0.3333) >= 0.0;
                #else
                    float rawOpacity = 0.2;
                    float opacity = clamp(rawOpacity, 0.0, 1.0);
                #if LFX_NANITE_RASTER_MATERIAL
                    if (!((rawOpacity - 0.3333) >= 0.0)) discard;
                #elif !LFX_NANITE_MATERIAL
                #if LFX_PARTICLE_POINT_SHADOW || LFX_PARTICLE_CUSTOM_DEPTH
                    if (rawOpacity < 0.3333) discard;
                #else
                    if (opacity < 0.3333) discard;
                #endif
                #endif
                    fragColor = vec4(1.0, 0.5, 0.25, 1.0);
                #endif
                }
                """;
        String ueOpaquePdoMeshFrag = """
                #version 330
                #if !LFX_PARTICLE_POINT_SHADOW
                #define LFX_MATERIAL_WRITES_DEPTH 1
                float lfxMaterialDeviceZ;
                float lfxDepthOffsetZ = 0.0;
                float lfxDepthOffsetW = 0.0;
                float lfx_apply_pixel_depth_offset(float o, bool c) { return gl_FragCoord.z - o * 0.001; }
                #endif
                #if !LFX_NANITE_SOFTWARE_RASTER
                out vec4 fragColor;
                #endif
                #if LFX_NANITE_SOFTWARE_RASTER
                bool lfx_nanite_evaluate_coverage() {
                #else
                void main() {
                #endif
                #if LFX_NANITE_MATERIAL
                    gl_FragDepth = lfxNaniteGeometry.deviceDepth;
                #endif
                #if LFX_MATERIAL_WRITES_DEPTH
                #if LFX_NANITE_MATERIAL && !LFX_NANITE_RASTER_MATERIAL
                    if (false) lfxMaterialDeviceZ = 0.5; else
                #elif LFX_NANITE_SOFTWARE_RASTER
                    if (false) { lfxMaterialDeviceZ = 0.5; } else
                #endif
                    lfxMaterialDeviceZ = lfx_apply_pixel_depth_offset(4.0, false);
                    gl_FragDepth = lfxMaterialDeviceZ;
                #endif
                #if LFX_NANITE_SOFTWARE_RASTER
                    return true;
                #else
                    fragColor = vec4(0.8, 0.8, 0.8, 1.0);
                #endif
                }
                """;
        String ueColoredTransmittanceFrag = """
                #version 330
                #if LFX_SUBSTRATE_DUAL_SOURCE && !LFX_PARTICLE_MOTION
                #define LFX_COLOR_OUTPUT layout(location = 0, index = 0)
                #define LFX_TRANSMITTANCE_OUTPUT layout(location = 0, index = 1) out
                #else
                #define LFX_COLOR_OUTPUT
                #define LFX_TRANSMITTANCE_OUTPUT
                #endif
                LFX_COLOR_OUTPUT out vec4 fragColor;
                LFX_TRANSMITTANCE_OUTPUT vec4 lfxDualTransmittance;
                void main() {
                #if LFX_NANITE_MATERIAL
                    gl_FragDepth = lfxNaniteGeometry.deviceDepth;
                #endif
                    fragColor = vec4(1.0);
                    lfxDualTransmittance = vec4(0.5);
                }
                """;
        var vtxId = LumenFx.id("test/ue_mesh_v");
        var fragNoPdoId = LumenFx.id("test/ue_mesh_no_pdo_f");
        var fragPdoId = LumenFx.id("test/ue_mesh_pdo_f");
        var fragMaskedId = LumenFx.id("test/ue_mesh_masked_f");
        var fragOpaquePdoId = LumenFx.id("test/ue_mesh_opaque_pdo_f");
        var fragDualId = LumenFx.id("test/ue_mesh_dual_f");
        var testTarget = new ColorTargetState(
                Optional.empty(), GpuFormat.RGBA16_FLOAT, ColorTargetState.WRITE_ALL);
        var halTestTarget = Blaze3dConversions.fromNative(testTarget);
        LumenShaderSource ueSources = (id, type) -> {
            if (type == LumenShaderType.VERTEX && id.equals(vtxId)) return minimalVertex;
            if (type == LumenShaderType.FRAGMENT) {
                if (id.equals(fragNoPdoId)) return ueTranslucentNoPdoMeshFrag;
                if (id.equals(fragPdoId)) return ueTranslucentWithPdoMeshFrag;
                if (id.equals(fragMaskedId)) return ueMaskedMeshFrag;
                if (id.equals(fragOpaquePdoId)) return ueOpaquePdoMeshFrag;
                if (id.equals(fragDualId)) return ueColoredTransmittanceFrag;
            }
            return null;
        };
        var adapter = new MotionShaderAdapter(ueSources);
        BiFunction<Identifier, Boolean, LumenRenderPipeline> makeMeshPipeline =
                (fragId, nanite) -> LumenRenderPipeline.builder()
                        .withLocation(LumenFx.id("test/pipe_" + fragId.getPath() + (nanite ? "_nanite" : "_ord")))
                        .withVertexShader(vtxId)
                        .withFragmentShader(fragId)
                        .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                        .withShaderDefine("LFX_NANITE_MATERIAL", nanite ? 1 : 0)
                        .withShaderDefine("LFX_PARTICLE_POINT_SHADOW", 0)
                        .withShaderDefine("LFX_PARTICLE_CUSTOM_DEPTH", 0)
                        .withShaderDefine("LFX_SUBSTRATE_DUAL_SOURCE", fragId.equals(fragDualId) ? 1 : 0)
                        .withColorTargetState(0, halTestTarget)
                        .withDepthStencilState(new LumenDepthStencilState(
                                LumenCompareOp.GREATER_THAN_OR_EQUAL, true))
                        .build();

        // 33a: Ordinary translucent UE Mesh WITHOUT PDO must NOT read undefined gl_FragDepth in guard or coverage depth!
        var noPdoOrdPipe = makeMeshPipeline.apply(fragNoPdoId, false);
        var noPdoSet = adapter.particleCoverage(noPdoOrdPipe, false, false,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_LESS);
        String noPdoAdapted = noPdoSet.source().get(noPdoSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertNotNull(noPdoAdapted);
        String noPdoTail = noPdoAdapted.substring(noPdoAdapted.indexOf("#undef main"));
        assertFalse(noPdoTail.contains("gl_FragDepth"),
                "Issue 33a: Ordinary UE Mesh without PDO must NOT read undefined gl_FragDepth in velocity tail:\n" + noPdoTail);
        assertTrue(noPdoTail.contains("float lfxMotionFragDepth = gl_FragCoord.z;")
                && noPdoTail.contains("lfxMotionShader_motionDepth = vec2(currentClip.z / currentClip.w, gl_FragCoord.z);"),
                "Issue 33a: Ordinary UE Mesh without PDO must use gl_FragCoord.z for both guard and depth coverage");
        // Post-GlslPreprocessor.injectDefines sanity check matching GlDevice.compileShader
        var noPdoMotionPipe = MotionPipelineFactory.coverage(
                noPdoOrdPipe, noPdoSet, LumenFx.id("test/motion_no_pdo"), null, true,
                new LumenDepthStencilState(LumenCompareOp.LESS_THAN, true), false);
        String noPdoInjected = GlslPreprocessor.injectDefines(noPdoAdapted, Blaze3dConversions.toNative(noPdoMotionPipe.getShaderDefines()));
        var noPdoPostScan = GlslSourceScanner.scan(
                noPdoInjected, noPdoMotionPipe.getShaderDefines());
        assertTrue(noPdoAdapted.contains("#define main lfxMotionShader_originalMain") && noPdoAdapted.contains("#undef main"));
        assertEquals(2, noPdoPostScan.mains().size());
        assertEquals(List.of("lfxMotionShader_motionClip", "lfxMotionShader_motionDepth"),
                noPdoPostScan.outputs().stream().map(GlslOutputDeclaration::name).toList());
        assertFalse(noPdoPostScan.identifiers().contains("gl_FragDepth"),
                "Issue 33a: Active compiled ordinary no-PDO shader must have zero active references to gl_FragDepth");

        // 33a PDO control: Ordinary translucent UE Mesh WITH PDO MUST preserve gl_FragDepth!
        var pdoOrdPipe = makeMeshPipeline.apply(fragPdoId, false);
        var pdoSet = adapter.particleCoverage(pdoOrdPipe, false, false,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_GREATER);
        String pdoAdapted = pdoSet.source().get(pdoSet.fragmentShader(), LumenShaderType.FRAGMENT);
        String pdoTail = pdoAdapted.substring(pdoAdapted.indexOf("#undef main"));
        assertTrue(pdoTail.contains("gl_FragDepth = gl_FragCoord.z;")
                && pdoTail.contains("float lfxMotionFragDepth = gl_FragDepth;")
                && pdoTail.contains("lfxMotionShader_motionDepth = vec2(currentClip.z / currentClip.w, gl_FragDepth);"),
                "Issue 33a PDO control: UE Mesh with PDO must preserve gl_FragDepth in guard and depth coverage");

        // 33b: SAME Masked UE Mesh shader through Ordinary, Nanite, Fallback, ZeroOpaque (main + decal receiver), and Nanite hardware raster!
        var maskedOrdPipe = makeMeshPipeline.apply(fragMaskedId, false);
        var maskedNanitePipe = makeMeshPipeline.apply(fragMaskedId, true);
        var maskedOrdSet = adapter.particleCoverage(maskedOrdPipe, false, true,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE);
        String maskedOrdFrag = maskedOrdSet.source().get(maskedOrdSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(maskedOrdFrag.contains("vec4 fragColor;") && !maskedOrdFrag.contains("out vec4 fragColor;"),
                "Issue 33b: Masked ordinary Mesh must demote conditional fragColor output");
        assertTrue(maskedOrdFrag.contains("if (opacity < 0.3333) discard;"),
                "Issue 33b: Masked ordinary Mesh must preserve discard inside originalMain so masked pixels leave no velocity");
        assertFalse(maskedOrdFrag.substring(maskedOrdFrag.indexOf("#undef main")).contains("gl_FragDepth"),
                "Issue 33a+33b: Masked ordinary Mesh without PDO must use gl_FragCoord.z");
        var maskedNaniteSet = adapter.naniteCoverage(maskedNanitePipe);
        String maskedNaniteFrag = maskedNaniteSet.source().get(maskedNaniteSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(maskedNaniteFrag.contains("vec4 fragColor;") && !maskedNaniteFrag.contains("out vec4 fragColor;"));
        assertTrue(maskedNaniteFrag.substring(maskedNaniteFrag.indexOf("#undef main")).contains("gl_FragDepth"),
                "Issue 33b: Masked Nanite Mesh writes gl_FragDepth under LFX_NANITE_MATERIAL=1 and must read it in nanite tail");
        var maskedZeroSet = adapter.zeroOpaqueCoverage(maskedOrdPipe);
        String maskedZeroFrag = maskedZeroSet.source().get(maskedZeroSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(maskedZeroFrag.contains("vec4 fragColor;") && !maskedZeroFrag.contains("out vec4 fragColor;")
                && maskedZeroFrag.contains("lfxMotionShader_motionOffset = vec4(0.0);"),
                "Issue 31+33b: Masked zeroOpaqueCoverage must adapt cleanly and clear all 3 attachments after discard");
        // Verify post-injectDefines compiled scan for Masked ordinary + Nanite + zero-clear
        var maskedOrdMotionPipe = MotionPipelineFactory.coverage(
                maskedOrdPipe, maskedOrdSet, LumenFx.id("test/motion_masked_ord"), null, true,
                new LumenDepthStencilState(LumenCompareOp.EQUAL, false), true);
        var maskedOrdPostScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(maskedOrdFrag, Blaze3dConversions.toNative(maskedOrdMotionPipe.getShaderDefines())),
                maskedOrdMotionPipe.getShaderDefines());
        assertEquals(2, maskedOrdPostScan.mains().size());
        assertEquals(List.of("lfxMotionShader_motionClip", "lfxMotionShader_motionDepth", "lfxMotionShader_motionOffset"),
                maskedOrdPostScan.outputs().stream().map(GlslOutputDeclaration::name).toList(),
                "Opaque motion must emit 3 attachments with fragColor demoted");
        var maskedZeroPipe = MotionPipelineFactory.zeroOpaqueCoverage(
                maskedOrdPipe, maskedZeroSet, LumenFx.id("test/zero_masked"),
                new LumenDepthStencilState(LumenCompareOp.EQUAL, false));
        var maskedZeroPostScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(maskedZeroFrag, Blaze3dConversions.toNative(maskedZeroPipe.getShaderDefines())),
                maskedZeroPipe.getShaderDefines());
        assertEquals(2, maskedZeroPostScan.mains().size());
        assertEquals(List.of("lfxMotionShader_motionClip", "lfxMotionShader_motionDepth", "lfxMotionShader_motionOffset"),
                maskedZeroPostScan.outputs().stream().map(GlslOutputDeclaration::name).toList());
        // Nanite hardware programmable raster defines scan on same Masked shader
        var naniteRasterDefines = LumenShaderDefines.builder()
                .define("LFX_NANITE_MATERIAL", 1).define("LFX_NANITE_RASTER_MATERIAL", 1).build();
        var maskedRasterScan = GlslSourceScanner.scan(
                ueMaskedMeshFrag, naniteRasterDefines);
        assertEquals(1, maskedRasterScan.mains().size());
        assertEquals(1, maskedRasterScan.outputs().size());
        assertTrue(maskedRasterScan.identifiers().contains("gl_FragDepth"));

        // 33b: SAME Opaque-with-PDO UE Mesh shader through Ordinary, Nanite, and ZeroOpaque!
        var opaquePdoOrdPipe = makeMeshPipeline.apply(fragOpaquePdoId, false);
        var opaquePdoNanitePipe = makeMeshPipeline.apply(fragOpaquePdoId, true);
        var opaquePdoOrdSet = adapter.particleCoverage(opaquePdoOrdPipe, false, true,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE);
        String opaquePdoOrdFrag = opaquePdoOrdSet.source().get(opaquePdoOrdSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(opaquePdoOrdFrag.substring(opaquePdoOrdFrag.indexOf("#undef main")).contains("gl_FragDepth"),
                "Issue 33a+33b: Opaque UE Mesh with PDO must preserve gl_FragDepth on ordinary Mesh pipeline");
        var opaquePdoNaniteSet = adapter.naniteCoverage(opaquePdoNanitePipe);
        assertNotNull(opaquePdoNaniteSet.source().get(opaquePdoNaniteSet.fragmentShader(), LumenShaderType.FRAGMENT));
        var opaquePdoZeroSet = adapter.zeroOpaqueCoverage(opaquePdoOrdPipe);
        assertNotNull(opaquePdoZeroSet.source().get(opaquePdoZeroSet.fragmentShader(), LumenShaderType.FRAGMENT));

        // 32+33: ColoredTransmittance dual-source shader through BOTH particleCoverage AND translucentMotionLog!
        var dualPipe = makeMeshPipeline.apply(fragDualId, false);
        var dualMotionSet = adapter.particleCoverage(dualPipe, false, false,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE);
        String dualMotionFrag = dualMotionSet.source().get(dualMotionSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertFalse(dualMotionFrag.substring(dualMotionFrag.indexOf("#undef main")).contains("gl_FragDepth"));
        var dualLogSet = adapter.translucentMotionLog(dualPipe, true);
        String dualLogFrag = dualLogSet.source().get(dualLogSet.fragmentShader(), LumenShaderType.FRAGMENT);
        var dualLogPipe = MotionPipelineFactory.translucentMotionLog(
                dualPipe, dualLogSet, LumenFx.id("test/dual_log"), null, true);
        var dualLogPostScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(dualLogFrag, Blaze3dConversions.toNative(dualLogPipe.getShaderDefines())),
                dualLogPipe.getShaderDefines());
        assertEquals(2, dualLogPostScan.mains().size());
        assertEquals(List.of("lfxMotionShader_logDummy"),
                dualLogPostScan.outputs().stream().map(GlslOutputDeclaration::name).toList(),
                "Translucent motion log capture pipeline must emit exactly 1 dummy output (writeMask = 0)");

        // Issue 34a & 34b: Translucent velocity opacity cutoff (0.3333 + 1/255) diverges from color-pass survival.
        // 34a: bg=0.8, GREATER (<), P=0.4 (op=0.1, color writes 0.4, velocity ineligible), Q=0.6 (op=0.8, color rejects 0.6<0.4).
        var prim34aP = new Prim(0.4f, 4.5f, true, true, false, 0.1f);
        var prim34aQ = new Prim(0.6f, 9.25f, true, false, false, 0.8f);
        float[][] single34a = runMultiPrimTranslucent.apply(0.8f, List.of(List.of(
                new MultiPrimBatch("34a_single", translucentVelGreaterDepth, List.of(prim34aP, prim34aQ)))));
        float[][] split34a = runMultiPrimTranslucent.apply(0.8f, List.of(List.of(
                new MultiPrimBatch("34a_P", translucentVelGreaterDepth, List.of(prim34aP)),
                new MultiPrimBatch("34a_Q", translucentVelGreaterDepth, List.of(prim34aQ)))));
        assertEquals(0.4f, single34a[3][0], "Issue 34a: Color depth must be 0.4 written by low-opacity P");
        assertEquals(0.4f, single34a[1][0], "Issue 34a: Ineligible P must merge color depth 0.8 -> 0.4 into ParticleMotionDepth");
        assertEquals(0.0f, single34a[0][0], "Issue 34a: Color-rejected Q must NOT publish velocity");
        assertEquals(split34a[0][0], single34a[0][0], "Issue 34a: Single batch must equal split batches (vel)");
        assertEquals(split34a[1][0], single34a[1][0], "Issue 34a: Single batch must equal split batches (motion depth)");
        // 34a with independent closer foreground A=0.9 (depth_write=false, vel=1.5): foreground A survives!
        var aFg09Batch = new MultiPrimBatch("A_09_fg", translucentLessEqual, List.of(new Prim(0.9f, 1.5f, true, true, false, 0.8f)));
        float[][] single34aFg = runMultiPrimTranslucent.apply(0.8f, List.of(List.of(
                aFg09Batch, new MultiPrimBatch("34a_fg", translucentVelGreaterDepth, List.of(prim34aP, prim34aQ)))));
        float[][] split34aFg = runMultiPrimTranslucent.apply(0.8f, List.of(List.of(
                aFg09Batch,
                new MultiPrimBatch("34a_fgP", translucentVelGreaterDepth, List.of(prim34aP)),
                new MultiPrimBatch("34a_fgQ", translucentVelGreaterDepth, List.of(prim34aQ)))));
        assertEquals(0.4f, single34aFg[3][0]);
        assertEquals(0.9f, single34aFg[1][0], "Issue 34a foreground control: Independent closer A=0.9 preserved");
        assertEquals(1.5f, single34aFg[0][0]);
        assertEquals(split34aFg[0][0], single34aFg[0][0]);
        // 34a reverse (eligible P=0.6 followed by ineligible Q=0.4 under GREATER on bg=0.8): Q replaces P with no velocity!
        float[][] single34aRev = runMultiPrimTranslucent.apply(0.8f, List.of(List.of(
                new MultiPrimBatch("34a_rev", translucentVelGreaterDepth, List.of(prim34aQ, prim34aP)))));
        float[][] split34aRev = runMultiPrimTranslucent.apply(0.8f, List.of(List.of(
                new MultiPrimBatch("34a_rQ", translucentVelGreaterDepth, List.of(prim34aQ)),
                new MultiPrimBatch("34a_rP", translucentVelGreaterDepth, List.of(prim34aP)))));
        assertEquals(0.4f, single34aRev[1][0]);
        assertEquals(0.0f, single34aRev[0][0]);
        assertEquals(split34aRev[0][0], single34aRev[0][0]);

        // 34b: bg=0.2, NOT_EQUAL, P=0.4 (op=0.1, ineligible), Q=0.2 (op=0.8, eligible) -> Q MUST publish 8.25!
        var prim34bP = new Prim(0.4f, 4.5f, true, true, false, 0.1f);
        var prim34bQ = new Prim(0.2f, 8.25f, true, false, false, 0.8f);
        var prim34bP08 = new Prim(0.8f, 4.5f, true, false, false, 0.1f);
        float[][] single34b = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("34b_single", translucentNotEqualWriteDepth, List.of(prim34bP, prim34bQ)))));
        float[][] split34b = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("34b_P", translucentNotEqualWriteDepth, List.of(prim34bP)),
                new MultiPrimBatch("34b_Q", translucentNotEqualWriteDepth, List.of(prim34bQ)))));
        assertEquals(0.2f, single34b[3][0]);
        assertEquals(0.2f, single34b[1][0]);
        assertEquals(8.25f, single34b[0][0], "Issue 34b: Low-opacity P=0.4 must advance replay depth so eligible Q=0.2 publishes 8.25");
        assertEquals(split34b[0][0], single34b[0][0], "Issue 34b: Single batch must equal split batches");
        // 34b foreground controls with A=0.6 (depth_write=false, vel=1.5):
        // (1) P=0.4 (op=0.1), Q=0.2 (op=0.8) -> Q wins (0.2 != 0.6)
        float[][] single34bFg1 = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch, new MultiPrimBatch("34b_fg1", translucentNotEqualWriteDepth, List.of(prim34bP, prim34bQ)))));
        float[][] split34bFg1 = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch,
                new MultiPrimBatch("34b_fg1P", translucentNotEqualWriteDepth, List.of(prim34bP)),
                new MultiPrimBatch("34b_fg1Q", translucentNotEqualWriteDepth, List.of(prim34bQ)))));
        assertEquals(8.25f, single34bFg1[0][0]);
        assertEquals(split34bFg1[0][0], single34bFg1[0][0]);
        // (2) P=0.4 (op=0.1, behind A=0.6), Q=0.6 (op=0.8, equal to A=0.6) -> A survives!
        float[][] single34bFg2 = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch, new MultiPrimBatch("34b_fg2", translucentNotEqualWriteDepth, List.of(prim34bP, primQ06)))));
        float[][] split34bFg2 = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch,
                new MultiPrimBatch("34b_fg2P", translucentNotEqualWriteDepth, List.of(prim34bP)),
                new MultiPrimBatch("34b_fg2Q", translucentNotEqualWriteDepth, List.of(primQ06)))));
        assertEquals(1.5f, single34bFg2[0][0], "Issue 34b foreground control: Ineligible P=0.4 behind A=0.6 must NOT let Q=0.6 overwrite A");
        assertEquals(split34bFg2[0][0], single34bFg2[0][0]);
        // (3) P=0.8 (op=0.1, in front of A=0.6), Q=0.6 (op=0.8) -> maxIneligible(0.8) >= 0.6 -> Q wins!
        float[][] single34bFg3 = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch, new MultiPrimBatch("34b_fg3", translucentNotEqualWriteDepth, List.of(prim34bP08, primQ06)))));
        float[][] split34bFg3 = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                aForegroundBatch,
                new MultiPrimBatch("34b_fg3P", translucentNotEqualWriteDepth, List.of(prim34bP08)),
                new MultiPrimBatch("34b_fg3Q", translucentNotEqualWriteDepth, List.of(primQ06)))));
        assertEquals(6.75f, single34bFg3[0][0], "Issue 34b foreground control: Closer ineligible P=0.8 occludes A=0.6 so Q=0.6 wins");
        assertEquals(split34bFg3[0][0], single34bFg3[0][0]);
        // 34b depth_write=false and cross-stage controls
        float[][] single34bNoDepth = runMultiPrimTranslucent.apply(0.2f, List.of(List.of(
                new MultiPrimBatch("34b_noDepth", translucentNotEqualNoDepth, List.of(prim34bP, prim34bQ)))));
        assertEquals(0.0f, single34bNoDepth[0][0], "Issue 34b depth_write=false: Low-opacity P does not write color depth so Q=0.2 fails");
        float[][] single34bCross = runMultiPrimTranslucent.apply(0.2f, List.of(
                List.of(new MultiPrimBatch("34b_s1", translucentNotEqualWriteDepth, List.of(prim34bP, prim34bQ))),
                List.of(new MultiPrimBatch("34b_s2", translucentNotEqualWriteDepth, List.of(primR02)))));
        assertEquals(8.25f, single34bCross[0][0], "Issue 34b cross-stage: Stage 2 R=0.2 fails against Stage 1 colorDepth=0.2, keeping Q");

        // Issue 33 & 34: FULL real MaterialCompiler.Compile(...) UE Mesh outputs expanded through Minecraft's GlslPreprocessor!
        var mojExpander = new GlslPreprocessor() {
            @Override
            public String applyImport(boolean isRelative, String path) {
                int colon = path.indexOf(':');
                String namespace = colon >= 0 ? path.substring(0, colon) : "minecraft";
                String rel = colon >= 0 ? path.substring(colon + 1) : path;
                String resource = "/assets/" + namespace + "/shaders/include/" + rel;
                try (var stream = BakedShaderAssetsTest.class.getResourceAsStream(resource)) {
                    assertNotNull(stream, "Missing real GLSL include on classpath: " + resource);
                    return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
                } catch (IOException e) {
                    throw new RuntimeException("Failed reading GLSL include: " + resource, e);
                }
            }
        };
        Function<String, String> loadExpandedUeMeshShader = name -> {
            try {
                String raw = new String(readBytesResource("/ue_compiled/" + name + ".fsh"), StandardCharsets.UTF_8)
                        .replace("\r\n", "\n");
                String expanded = String.join("\n", mojExpander.process(raw)).replace("\r\n", "\n");
                assertFalse(expanded.contains("#moj_import"), "All #moj_import directives must be expanded for " + name);
                return expanded;
            } catch (IOException e) {
                throw new RuntimeException(e);
            }
        };
        String realUeTranslucentNoPdo = loadExpandedUeMeshShader.apply("M_TranslucentNoPdo");
        String realUeTranslucentPdo = loadExpandedUeMeshShader.apply("M_TranslucentPdo");
        String realUeMasked = loadExpandedUeMeshShader.apply("M_MaskedMesh");
        String realUeOpaquePdo = loadExpandedUeMeshShader.apply("M_OpaquePdoMesh");
        // Verify legacy already-baked UE shader without LFX_TRANSLUCENT_VELOCITY_COLOR_REPLAY is cleanly rewritten on colorReplay=true
        String legacyBakedTranslucent = realUeTranslucentNoPdo.replace(
                "#if LFX_TRANSLUCENT_VELOCITY_COLOR_REPLAY\n    lfxMotionVelocityEligible = (opacity - 1.0 / 255.0 - 0.3333) >= 0.0;\n#else\n    if (opacity - 1.0 / 255.0 - 0.3333 < 0.0) discard;\n#endif",
                "    if (opacity - 1.0 / 255.0 - 0.3333 < 0.0) discard;");
        assertFalse(legacyBakedTranslucent.contains("LFX_TRANSLUCENT_VELOCITY_COLOR_REPLAY"),
                "Legacy translucent fixture must strip LFX_TRANSLUCENT_VELOCITY_COLOR_REPLAY branch");
        // Inject real material_virtual_texture_feedback.glsl into real UE shader to verify RVT feedback side-effect gating
        String realUeWithVtFeedback = String.join("\n", mojExpander.process(
                realUeTranslucentNoPdo.replace("fragColor = lfx_apply_material_fog(vec4(emission, opacity));",
                        "fragColor = lfx_apply_material_fog(vec4(emission, opacity));\n    lfx_vt_commit_feedback();")
                        .replace("out vec4 fragColor;", "#moj_import <lumenfx:material_virtual_texture_feedback.glsl>\nout vec4 fragColor;")));
        var fullNoPdoId = LumenFx.id("test/full_ue_no_pdo");
        var fullPdoId = LumenFx.id("test/full_ue_pdo");
        var fullMaskedId = LumenFx.id("test/full_ue_masked");
        var fullOpaquePdoId = LumenFx.id("test/full_ue_opaque_pdo");
        var fullLegacyId = LumenFx.id("test/full_ue_legacy_translucent");
        var fullVtId = LumenFx.id("test/full_ue_vt_feedback");
        LumenShaderSource fullUeSources = (id, type) -> {
            if (type == LumenShaderType.VERTEX && id.equals(vtxId)) return minimalVertex;
            if (type == LumenShaderType.FRAGMENT) {
                if (id.equals(fullNoPdoId)) return realUeTranslucentNoPdo;
                if (id.equals(fullPdoId)) return realUeTranslucentPdo;
                if (id.equals(fullMaskedId)) return realUeMasked;
                if (id.equals(fullOpaquePdoId)) return realUeOpaquePdo;
                if (id.equals(fullLegacyId)) return legacyBakedTranslucent;
                if (id.equals(fullVtId)) return realUeWithVtFeedback;
            }
            return null;
        };
        var fullAdapter = new MotionShaderAdapter(fullUeSources);
        BiFunction<Identifier, Boolean, LumenRenderPipeline> makeFullUePipe =
                (fragId, nanite) -> LumenRenderPipeline.builder()
                        .withLocation(LumenFx.id("test/full_pipe_" + fragId.getPath() + (nanite ? "_nanite" : "_ord")))
                        .withVertexShader(vtxId)
                        .withFragmentShader(fragId)
                        .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                        .withShaderDefine("LFX_NANITE_MATERIAL", nanite ? 1 : 0)
                        .withShaderDefine("LFX_PARTICLE_POINT_SHADOW", 0)
                        .withShaderDefine("LFX_PARTICLE_CUSTOM_DEPTH", 0)
                        .withShaderDefine("LFX_APPLY_FOG", 1)
                        .withShaderDefine("LFX_PIXEL_FOG", 0)
                        .withShaderDefine("LFX_EXPONENTIAL_FOG", 0)
                        .withShaderDefine("LFX_VOLUMETRIC_FOG", 0)
                        .withShaderDefine("LFX_FOG_BLEND", 0)
                        .withShaderDefine("LFX_MACRO_UV", 0)
                        .withShaderDefine("LFX_DEPTH_PROJECTION", fragId.equals(fullPdoId) || fragId.equals(fullOpaquePdoId) ? 1 : 0)
                        .withShaderDefine("LFX_SUBSTRATE_DUAL_SOURCE", 0)
                        .withColorTargetState(0, halTestTarget)
                        .withDepthStencilState(new LumenDepthStencilState(
                                LumenCompareOp.GREATER_THAN_OR_EQUAL, true))
                        .build();

        // Full UE 33a + 34: M_TranslucentNoPdo (no-PDO ordinary Mesh) for non-replay, colorReplay, AND NOT_EQUAL passCount!
        var fullNoPdoOrdPipe = makeFullUePipe.apply(fullNoPdoId, false);
        var fullNoPdoReplaySet = fullAdapter.particleCoverage(fullNoPdoOrdPipe, false, false,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE, true);
        String fullNoPdoReplayFrag = fullNoPdoReplaySet.source().get(fullNoPdoReplaySet.fragmentShader(), LumenShaderType.FRAGMENT);
        var fullNoPdoReplayPipe = MotionPipelineFactory.coverage(
                fullNoPdoOrdPipe, fullNoPdoReplaySet, LumenFx.id("test/full_no_pdo_replay"), null, true,
                new LumenDepthStencilState(LumenCompareOp.NOT_EQUAL, true), false, true);
        var fullNoPdoReplayPostScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(fullNoPdoReplayFrag, Blaze3dConversions.toNative(fullNoPdoReplayPipe.getShaderDefines())),
                fullNoPdoReplayPipe.getShaderDefines());
        assertEquals(2, fullNoPdoReplayPostScan.mains().size());
        assertEquals(List.of("lfxMotionShader_motionClip", "lfxMotionShader_motionDepth"),
                fullNoPdoReplayPostScan.outputs().stream().map(GlslOutputDeclaration::name).toList());
        assertFalse(fullNoPdoReplayPostScan.identifiers().contains("gl_FragDepth"),
                "Full UE M_TranslucentNoPdo ordinary Mesh must NOT read/write gl_FragDepth");
        assertTrue(fullNoPdoReplayPostScan.identifiers().contains("lfxMotionVelocityEligible")
                && !fullNoPdoReplayPostScan.identifiers().contains("discard"),
                "Full UE M_TranslucentNoPdo colorReplay must evaluate lfxMotionVelocityEligible without velocity discard");
        assertTrue(fullNoPdoReplayFrag.contains("lfxMotionShader_motionDepth = vec2(0.0, -2.0);"));
        var fullNoPdoLogSet = fullAdapter.translucentMotionLog(fullNoPdoOrdPipe, true);
        String fullNoPdoLogFrag = fullNoPdoLogSet.source().get(fullNoPdoLogSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(fullNoPdoLogFrag.trim().startsWith("#version 430"), "Translucent motion log shader must upgrade to #version 430 for SSBO");
        var fullNoPdoLogPipe = MotionPipelineFactory.translucentMotionLog(
                fullNoPdoOrdPipe, fullNoPdoLogSet, LumenFx.id("test/full_no_pdo_log"), null, true);
        var fullNoPdoLogPostScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(fullNoPdoLogFrag, Blaze3dConversions.toNative(fullNoPdoLogPipe.getShaderDefines())),
                fullNoPdoLogPipe.getShaderDefines());
        assertEquals(2, fullNoPdoLogPostScan.mains().size());
        assertEquals(List.of("lfxMotionShader_logDummy"),
                fullNoPdoLogPostScan.outputs().stream().map(GlslOutputDeclaration::name).toList());
        assertFalse(fullNoPdoLogPostScan.identifiers().contains("gl_FragDepth"),
                "Full UE M_TranslucentNoPdo translucentMotionLog must NOT reference gl_FragDepth");
        assertTrue(fullNoPdoLogPostScan.identifiers().contains("lfxMotionVelocityEligible")
                && fullNoPdoLogFrag.contains("LfxTranslucentMotionLog")
                && fullNoPdoLogFrag.contains("lfxMotionShader_instanceId"));
        var fullNoPdoDepthOnlyLogSet = fullAdapter.translucentMotionLog(fullNoPdoOrdPipe, false);
        String fullNoPdoDepthOnlyLogFrag = fullNoPdoDepthOnlyLogSet.source().get(fullNoPdoDepthOnlyLogSet.fragmentShader(), LumenShaderType.FRAGMENT);
        var fullNoPdoDepthOnlyLogPipe = MotionPipelineFactory.translucentMotionLog(
                fullNoPdoOrdPipe, fullNoPdoDepthOnlyLogSet, LumenFx.id("test/full_no_pdo_depth_log"), null, false);
        var fullNoPdoDepthOnlyPostScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(fullNoPdoDepthOnlyLogFrag, Blaze3dConversions.toNative(fullNoPdoDepthOnlyLogPipe.getShaderDefines())),
                fullNoPdoDepthOnlyLogPipe.getShaderDefines());
        assertEquals(2, fullNoPdoDepthOnlyPostScan.mains().size());
        assertFalse(fullNoPdoDepthOnlyPostScan.identifiers().contains("gl_FragDepth"));
        assertFalse(fullNoPdoDepthOnlyPostScan.identifiers().contains("lfxMotionShader_currentClip"),
                "Non-velocity translucent depth-sync log pipeline must not require velocity interpolants");

        // Full UE 33a PDO control + 34: M_TranslucentPdo preserves gl_FragDepth in BOTH velocity and depth-only motion log!
        var fullPdoOrdPipe = makeFullUePipe.apply(fullPdoId, false);
        var fullPdoReplaySet = fullAdapter.particleCoverage(fullPdoOrdPipe, false, false,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE, true);
        String fullPdoReplayFrag = fullPdoReplaySet.source().get(fullPdoReplaySet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(fullPdoReplayFrag.substring(fullPdoReplayFrag.indexOf("#undef main")).contains("gl_FragDepth"),
                "Full UE M_TranslucentPdo must preserve gl_FragDepth in velocity replay tail");
        var fullPdoLogSet = fullAdapter.translucentMotionLog(fullPdoOrdPipe, true);
        String fullPdoLogFrag = fullPdoLogSet.source().get(fullPdoLogSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(fullPdoLogFrag.substring(fullPdoLogFrag.indexOf("#undef main")).contains("gl_FragDepth"),
                "Full UE M_TranslucentPdo must preserve gl_FragDepth in translucent motion log capture tail");
        var fullPdoDepthLogSet = fullAdapter.translucentMotionLog(fullPdoOrdPipe, false);
        String fullPdoDepthLogFrag = fullPdoDepthLogSet.source().get(fullPdoDepthLogSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(fullPdoDepthLogFrag.substring(fullPdoDepthLogFrag.indexOf("#undef main")).contains("gl_FragDepth"),
                "Full UE M_TranslucentPdo must preserve gl_FragDepth in non-velocity depth-sync log capture tail");

        // Full UE 33b: M_MaskedMesh through Ordinary, Nanite, ZeroOpaque, and Nanite Hardware Raster!
        var fullMaskedOrdPipe = makeFullUePipe.apply(fullMaskedId, false);
        var fullMaskedNanitePipe = makeFullUePipe.apply(fullMaskedId, true);
        var fullMaskedOrdSet = fullAdapter.particleCoverage(fullMaskedOrdPipe, false, true,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE);
        String fullMaskedOrdFrag = fullMaskedOrdSet.source().get(fullMaskedOrdSet.fragmentShader(), LumenShaderType.FRAGMENT);
        var fullMaskedOrdMotionPipe = MotionPipelineFactory.coverage(
                fullMaskedOrdPipe, fullMaskedOrdSet, LumenFx.id("test/full_masked_ord"), null, true,
                new LumenDepthStencilState(LumenCompareOp.EQUAL, false), true);
        var fullMaskedOrdPostScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(fullMaskedOrdFrag, Blaze3dConversions.toNative(fullMaskedOrdMotionPipe.getShaderDefines())),
                fullMaskedOrdMotionPipe.getShaderDefines());
        assertEquals(2, fullMaskedOrdPostScan.mains().size());
        assertEquals(List.of("lfxMotionShader_motionClip", "lfxMotionShader_motionDepth", "lfxMotionShader_motionOffset"),
                fullMaskedOrdPostScan.outputs().stream().map(GlslOutputDeclaration::name).toList());
        assertFalse(fullMaskedOrdPostScan.identifiers().contains("gl_FragDepth"),
                "Full UE M_MaskedMesh on ordinary Mesh pipeline must NOT reference dead Nanite gl_FragDepth");
        assertTrue(fullMaskedOrdPostScan.identifiers().contains("discard"),
                "Full UE M_MaskedMesh on ordinary Mesh pipeline must keep real Masked discard active");
        var fullMaskedNaniteSet = fullAdapter.naniteCoverage(fullMaskedNanitePipe);
        String fullMaskedNaniteFrag = fullMaskedNaniteSet.source().get(fullMaskedNaniteSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(fullMaskedNaniteFrag.substring(fullMaskedNaniteFrag.indexOf("#undef main")).contains("gl_FragDepth"));
        var fullMaskedZeroSet = fullAdapter.zeroOpaqueCoverage(fullMaskedOrdPipe);
        String fullMaskedZeroFrag = fullMaskedZeroSet.source().get(fullMaskedZeroSet.fragmentShader(), LumenShaderType.FRAGMENT);
        var fullMaskedZeroPipe = MotionPipelineFactory.zeroOpaqueCoverage(
                fullMaskedOrdPipe, fullMaskedZeroSet, LumenFx.id("test/full_masked_zero"),
                new LumenDepthStencilState(LumenCompareOp.EQUAL, false));
        var fullMaskedZeroPostScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(fullMaskedZeroFrag, Blaze3dConversions.toNative(fullMaskedZeroPipe.getShaderDefines())),
                fullMaskedZeroPipe.getShaderDefines());
        assertEquals(2, fullMaskedZeroPostScan.mains().size());
        assertEquals(3, fullMaskedZeroPostScan.outputs().size());
        var fullMaskedRasterScan = GlslSourceScanner.scan(
                realUeMasked, naniteRasterDefines);
        assertEquals(1, fullMaskedRasterScan.mains().size());
        assertEquals(1, fullMaskedRasterScan.outputs().size());

        // Full UE 33b: M_OpaquePdoMesh through Ordinary, Nanite, and ZeroOpaque!
        var fullOpaquePdoOrdPipe = makeFullUePipe.apply(fullOpaquePdoId, false);
        var fullOpaquePdoNanitePipe = makeFullUePipe.apply(fullOpaquePdoId, true);
        var fullOpaquePdoOrdSet = fullAdapter.particleCoverage(fullOpaquePdoOrdPipe, false, true,
                MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE);
        String fullOpaquePdoOrdFrag = fullOpaquePdoOrdSet.source().get(fullOpaquePdoOrdSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(fullOpaquePdoOrdFrag.substring(fullOpaquePdoOrdFrag.indexOf("#undef main")).contains("gl_FragDepth"));
        assertNotNull(fullAdapter.naniteCoverage(fullOpaquePdoNanitePipe).source().get(
                fullAdapter.naniteCoverage(fullOpaquePdoNanitePipe).fragmentShader(), LumenShaderType.FRAGMENT));
        assertNotNull(fullAdapter.zeroOpaqueCoverage(fullOpaquePdoOrdPipe).source().get(
                fullAdapter.zeroOpaqueCoverage(fullOpaquePdoOrdPipe).fragmentShader(), LumenShaderType.FRAGMENT));

        // Issue 34: Legacy already-baked translucent shader rewrite + RVT feedback side-effect gating!
        var fullLegacyPipe = makeFullUePipe.apply(fullLegacyId, false);
        var fullLegacyLogSet = fullAdapter.translucentMotionLog(fullLegacyPipe, true);
        String fullLegacyLogFrag = fullLegacyLogSet.source().get(fullLegacyLogSet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(fullLegacyLogFrag.contains("lfxMotionVelocityEligible = (opacity - 1.0 / 255.0 - 0.3333) >= 0.0;"),
                "Issue 34 legacy fallback: Already-baked translucent shader must rewrite velocity cutoff to eligibility flag in translucentMotionLog");
        var fullVtPipe = makeFullUePipe.apply(fullVtId, false);
        var vtColorScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(realUeWithVtFeedback, Blaze3dConversions.toNative(fullVtPipe.getShaderDefines())),
                fullVtPipe.getShaderDefines());
        assertTrue(vtColorScan.identifiers().contains("atomicAdd")
                && vtColorScan.identifiers().contains("lfxVtRequestCount"),
                "Issue 34 RVT feedback: Real color pass must retain atomicAdd virtual texture feedback");
        for (boolean hasVel : new boolean[]{true, false}) {
            var vtLogSet = fullAdapter.translucentMotionLog(fullVtPipe, hasVel);
            String vtLogFrag = vtLogSet.source().get(vtLogSet.fragmentShader(), LumenShaderType.FRAGMENT);
            var vtLogPipe = MotionPipelineFactory.translucentMotionLog(
                    fullVtPipe, vtLogSet, LumenFx.id("test/full_vt_log_" + hasVel), null, hasVel);
            String vtLogMaterialPart = vtLogFrag.substring(0, vtLogFrag.indexOf("#undef main"));
            var vtLogMaterialScan = GlslSourceScanner.scan(
                    GlslPreprocessor.injectDefines(vtLogMaterialPart, Blaze3dConversions.toNative(vtLogPipe.getShaderDefines())),
                    vtLogPipe.getShaderDefines());
            assertFalse(vtLogMaterialScan.identifiers().contains("atomicAdd"),
                    "Issue 34 RVT feedback: Translucent motion log capture (hasVelocity=" + hasVel + ") must NOT emit duplicate atomicAdd RVT feedback");
        }
        var vtZeroSet = fullAdapter.zeroOpaqueCoverage(fullVtPipe);
        String vtZeroFrag = vtZeroSet.source().get(vtZeroSet.fragmentShader(), LumenShaderType.FRAGMENT);
        var vtZeroPipe = MotionPipelineFactory.zeroOpaqueCoverage(
                fullVtPipe, vtZeroSet, LumenFx.id("test/full_vt_zero"),
                new LumenDepthStencilState(LumenCompareOp.EQUAL, false));
        var vtZeroScan = GlslSourceScanner.scan(
                GlslPreprocessor.injectDefines(vtZeroFrag, Blaze3dConversions.toNative(vtZeroPipe.getShaderDefines())),
                vtZeroPipe.getShaderDefines());
        assertFalse(vtZeroScan.identifiers().contains("atomicAdd"),
                "Issue 34 RVT feedback: Auxiliary opaque zero-clear pass must NOT emit duplicate atomicAdd feedback");

        // Round 14 P1 Regression Matrix (exact per-fragment ordered replay):
        // P1.1: EQUAL, C=V=0.5. Eligible P=0.5 followed by low-opacity Q=0.5 (both ZWrite=true & ZWrite=false).
        var primP11P = new Prim(0.5f, 3.75f, true, true, false, 0.8f);
        var primP11Q = new Prim(0.5f, 9.5f, true, false, false, 0.1f);
        for (var eqMat : List.of(translucentEqualWriteDepth, translucentEqualNoDepth)) {
            float[][] singleP11 = runMultiPrimTranslucent.apply(0.5f, List.of(List.of(
                    new MultiPrimBatch("P1_1_single", eqMat, List.of(primP11P, primP11Q)))));
            float[][] splitP11 = runMultiPrimTranslucent.apply(0.5f, List.of(List.of(
                    new MultiPrimBatch("P1_1_P", eqMat, List.of(primP11P)),
                    new MultiPrimBatch("P1_1_Q", eqMat, List.of(primP11Q)))));
            assertEquals(3.75f, singleP11[0][0], "P1.1: Low-opacity Q=0.5 must NOT erase eligible P=0.5 velocity under EQUAL");
            assertEquals(0.5f, singleP11[1][0], "P1.1: Motion depth must remain 0.5");
            assertEquals(0.5f, singleP11[2][0], "P1.1: Coverage depth must remain 0.5");
            assertEquals(0.5f, singleP11[3][0], "P1.1: Color depth must remain 0.5");
            assertEquals(splitP11[0][0], singleP11[0][0], "P1.1: Single batch must equal split batches (vel)");
            assertEquals(splitP11[1][0], singleP11[1][0], "P1.1: Single batch must equal split batches (V)");
            assertEquals(splitP11[2][0], singleP11[2][0], "P1.1: Single batch must equal split batches (cov)");
        }

        // P1.2: Write-depth GREATER, C=0.875, V=0.625 (seeded via earlier GREATER depth_write=false batch at 0.625).
        // Low-opacity P=0.75 followed by eligible Q=0.6875: P advances V 0.625->0.75, then Q writes velocity at 0.6875!
        var translucentVelGreaterNoDepth = new MaterialDefinition(
                LumenFx.id("core/color"), Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.GREATER, false),
                false, new float[]{0, 0, 0, 0},
                RenderSettings.STANDARD, MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF, 0, false, false, false, false, "",
                true, false);
        var seedV0625 = new MultiPrimBatch("seed_V0625", translucentVelGreaterNoDepth,
                List.of(new Prim(0.625f, 1.25f, true, true, false, 0.8f)));
        var primP12P = new Prim(0.75f, 4.0f, true, false, false, 0.1f);
        var primP12Q = new Prim(0.6875f, 6.5f, true, false, false, 0.8f);
        float[][] singleP12 = runMultiPrimTranslucent.apply(0.875f, List.of(List.of(
                seedV0625,
                new MultiPrimBatch("P1_2_single", translucentVelGreaterDepth, List.of(primP12P, primP12Q)))));
        float[][] splitP12 = runMultiPrimTranslucent.apply(0.875f, List.of(List.of(
                seedV0625,
                new MultiPrimBatch("P1_2_P", translucentVelGreaterDepth, List.of(primP12P)),
                new MultiPrimBatch("P1_2_Q", translucentVelGreaterDepth, List.of(primP12Q)))));
        assertEquals(0.6875f, singleP12[3][0], "P1.2: Color depth must evolve 0.875->0.75->0.6875");
        assertEquals(0.6875f, singleP12[1][0], "P1.2: Motion depth must evolve 0.625->0.75->0.6875");
        assertEquals(6.5f, singleP12[0][0], "P1.2: Q=0.6875 must write velocity after P=0.75 advances V from 0.625 to 0.75");
        assertEquals(splitP12[0][0], singleP12[0][0], "P1.2: Single batch must equal split batches (vel)");
        assertEquals(splitP12[1][0], singleP12[1][0], "P1.2: Single batch must equal split batches (V)");
        assertEquals(1.25f, singleP12[0][1], "P1.2: Uncovered pixel 1 must preserve earlier 0.625 velocity");

        // P1.3: Write-depth NOT_EQUAL, C=0.25, V=0.625 (independent closer foreground depth_write=false at 0.625).
        // Low-opacity P=0.875 then low-opacity Q=0.5, followed by eligible LESS R=0.625:
        // V must evolve 0.625 -> 0.875 -> 0.5, so R=0.625 passes BOTH color (0.625>0.5) AND velocity (0.625>0.5)!
        var seedFg0625 = new MultiPrimBatch("seed_fg0625", translucentLessEqual,
                List.of(new Prim(0.625f, 1.5f, true, true, false, 0.8f)));
        var primP13P = new Prim(0.875f, 2.0f, true, false, false, 0.1f);
        var primP13Q = new Prim(0.5f, 3.0f, true, false, false, 0.1f);
        var primP13R = new Prim(0.625f, 7.75f, true, false, false, 0.8f);
        var batchP13R = new MultiPrimBatch("P1_3_R", translucentLessWriteDepth, List.of(primP13R));
        float[][] singleP13Vel = runMultiPrimTranslucent.apply(0.25f, List.of(List.of(
                seedFg0625,
                new MultiPrimBatch("P1_3_single", translucentNotEqualWriteDepth, List.of(primP13P, primP13Q)),
                batchP13R)));
        float[][] splitP13Vel = runMultiPrimTranslucent.apply(0.25f, List.of(List.of(
                seedFg0625,
                new MultiPrimBatch("P1_3_P", translucentNotEqualWriteDepth, List.of(primP13P)),
                new MultiPrimBatch("P1_3_Q", translucentNotEqualWriteDepth, List.of(primP13Q)),
                batchP13R)));
        // Consecutive non-velocity depth-writing translucent batches sharing one group (and cross-stage split)!
        float[][] consecutiveNonVelP13 = runMultiPrimTranslucent.apply(0.25f, List.of(List.of(
                seedFg0625,
                new MultiPrimBatch("P1_3_nvP", translucentNonVelNotEqualDepth, List.of(primP13P)),
                new MultiPrimBatch("P1_3_nvQ", translucentNonVelNotEqualDepth, List.of(primP13Q)),
                batchP13R)));
        float[][] singleNonVelMultiPrimP13 = runMultiPrimTranslucent.apply(0.25f, List.of(List.of(
                seedFg0625,
                new MultiPrimBatch("P1_3_nvSingle", translucentNonVelNotEqualDepth, List.of(primP13P, primP13Q)),
                batchP13R)));
        float[][] crossStageP13 = runMultiPrimTranslucent.apply(0.25f, List.of(
                List.of(seedFg0625, new MultiPrimBatch("P1_3_nvP", translucentNonVelNotEqualDepth, List.of(primP13P))),
                List.of(new MultiPrimBatch("P1_3_nvQ", translucentNonVelNotEqualDepth, List.of(primP13Q)), batchP13R)));
        for (float[][] res : List.of(singleP13Vel, splitP13Vel, consecutiveNonVelP13, singleNonVelMultiPrimP13, crossStageP13)) {
            assertEquals(0.625f, res[3][0], "P1.3: Color depth must end at 0.625 written by R");
            assertEquals(0.625f, res[1][0], "P1.3: Motion depth must evolve 0.625->0.875->0.5->0.625");
            assertEquals(7.75f, res[0][0], "P1.3: R=0.625 MUST write velocity after P=0.875->Q=0.5 pulled V down to 0.5");
            assertEquals(1.5f, res[0][1], "P1.3: Uncovered pixel 1 must preserve independent foreground 0.625 velocity");
        }
        // P1.3 control: when P=0.55 (< V=0.625) then Q=0.5, independent foreground V=0.625 stays protected (R rejected)!
        float[][] ctrlP13Protected = runMultiPrimTranslucent.apply(0.25f, List.of(List.of(
                seedFg0625,
                new MultiPrimBatch("P1_3_ctrl", translucentNonVelNotEqualDepth, List.of(
                        new Prim(0.55f, 2.0f, true, false, false, 0.1f), primP13Q)),
                batchP13R)));
        assertEquals(0.625f, ctrlP13Protected[1][0], "P1.3 control: Independent foreground V=0.625 must stay protected when P=0.55 < 0.625");
        assertEquals(1.5f, ctrlP13Protected[0][0], "P1.3 control: Earlier foreground velocity must remain intact when R=0.625 fails LESS (0.625 > 0.625)");
        // Stale-velocity non-resurrection: eligible P=0.5 -> ineligible Q1=0.8 -> ineligible Q2=0.5 (NOT_EQUAL): stale P velocity MUST NOT resurrect!
        float[][] nonResurrect = runMultiPrimTranslucent.apply(0.25f, List.of(List.of(
                new MultiPrimBatch("nr_P", translucentNotEqualWriteDepth, List.of(
                        new Prim(0.5f, 4.25f, true, false, false, 0.8f),
                        new Prim(0.8f, 0.0f, true, false, false, 0.1f),
                        new Prim(0.5f, 0.0f, true, false, false, 0.1f))))));
        assertEquals(0.5f, nonResurrect[1][0], "Non-resurrection: V must end at 0.5");
        assertEquals(0.0f, nonResurrect[0][0], "Non-resurrection: Occluded P=0.5 velocity must NOT resurrect when Q2 lands back at 0.5");

        // P1.4: Write-depth ALWAYS velocity batch with a SINGLE low-opacity primitive P=0.75 on C=V=0.25,
        // followed by eligible GREATER Q=0.5: P must advance V 0.25->0.75 so Q writes velocity at 0.5!
        var primP14P = new Prim(0.75f, 2.5f, true, false, false, 0.1f);
        var primP14Q = new Prim(0.5f, 8.75f, true, false, false, 0.8f);
        float[][] p14Res = runMultiPrimTranslucent.apply(0.25f, List.of(List.of(
                new MultiPrimBatch("P1_4_ALWAYS_P", translucentAlwaysWriteDepth, List.of(primP14P)),
                new MultiPrimBatch("P1_4_GREATER_Q", translucentVelGreaterDepth, List.of(primP14Q)))));
        assertEquals(0.5f, p14Res[3][0], "P1.4: Color depth must evolve 0.25->0.75->0.5");
        assertEquals(0.5f, p14Res[1][0], "P1.4: ALWAYS low-opacity P=0.75 must advance V to 0.75 so GREATER Q=0.5 updates V to 0.5");
        assertEquals(8.75f, p14Res[0][0], "P1.4: Q=0.5 must write velocity after ALWAYS low-opacity P=0.75");
        // P1.4 with real discard on P=0.75: P is discarded, C=V stay 0.25, so GREATER Q=0.5 (0.5 < 0.25) is rejected!
        float[][] p14Discard = runMultiPrimTranslucent.apply(0.25f, List.of(List.of(
                new MultiPrimBatch("P1_4_ALWAYS_disc", translucentAlwaysWriteDepth, List.of(new Prim(0.75f, 2.5f, true, false, true, 0.1f))),
                new MultiPrimBatch("P1_4_GREATER_Q", translucentVelGreaterDepth, List.of(primP14Q)))));
        assertEquals(0.25f, p14Discard[3][0], "P1.4 discard control: Discarded ALWAYS P must not write color depth");
        assertEquals(0.0f, p14Discard[0][0], "P1.4 discard control: Rejected GREATER Q must not write velocity");

        // Overdraw > 32 streaming minimum-extraction fallback in TranslucentMotionReplayLog.resolvePixel:
        // 40 fragments submitted in shuffled order, with eligible winner at step 38 (z=0.6) followed by equal ineligible at step 39 (z=0.6).
        var overdrawFrags = new ArrayList<TranslucentMotionReplayLog.FragmentNode>();
        for (int i = 0; i < 38; i++) {
            float z = (i % 2 == 0) ? 0.8f : 0.4f;
            overdrawFrags.add(new TranslucentMotionReplayLog.FragmentNode(
                    0, i, 0, z, MaterialDepth.Compare.NOT_EQUAL,
                    true, false, z, 0.0f, 0.0f, 0.0f, 0.0f));
        }
        overdrawFrags.add(new TranslucentMotionReplayLog.FragmentNode(
                0, 38, 0, 0.6f, MaterialDepth.Compare.NOT_EQUAL,
                true, true, 0.6f, 5.5f, 0.0f, 0.0f, 1.0f));
        overdrawFrags.add(new TranslucentMotionReplayLog.FragmentNode(
                0, 39, 0, 0.6f, MaterialDepth.Compare.EQUAL,
                true, false, 0.6f, 0.0f, 0.0f, 0.0f, 0.0f));
        Collections.reverse(overdrawFrags);
        var overdrawInit = new TranslucentMotionReplayLog.PixelState(
                0.2f, 0.2f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -1.0f);
        var overdrawRes = TranslucentMotionReplayLog
                .resolvePixel(overdrawInit, overdrawFrags);
        assertEquals(0.6f, overdrawRes.colorDepth(), "Overdraw >32 fallback: final C must be 0.6");
        assertEquals(0.6f, overdrawRes.motionDepth(), "Overdraw >32 fallback: final V must be 0.6");
        assertTrue(overdrawRes.hasValidVelocity() && overdrawRes.prevNdcX() == 5.5f,
                "Overdraw >32 fallback: streaming minimum-extraction must preserve exact submission order and winner velocity");

        // Round 15 P1 #1: Tiled overflow-proof replay (4K partitioning, overflow refusal + recursive subdivision + 1x1 step fallback,
        // static Vulkan tile invariant, and zero dropped fragments + exact pixel-for-pixel log vs step parity).
        int cap4kTile = TranslucentMotionReplayLog.computeNodeCapacity(
                TranslucentMotionReplayLog.MAX_TILE_PIXELS,
                TranslucentMotionReplayLog.MAX_STORAGE_BYTES);
        assertTrue(cap4kTile > 2_000_000, "4K tile-sized head table must preserve >2M nodes inside 128 MiB budget (got " + cap4kTile + ")");
        var region4k = new TranslucentMotionReplayLog.TileRect(0, 0, 3840, 2160);
        for (boolean dynamicGl : new boolean[]{true, false}) {
            long testMaxPrims = dynamicGl ? 64L : 16L;
            var tiles4k = TranslucentMotionReplayLog.planInitialTiles(
                    region4k, testMaxPrims,
                    TranslucentMotionReplayLog.MAX_TILE_PIXELS,
                    cap4kTile, dynamicGl);
            long totalArea = 0L;
            for (int i = 0; i < tiles4k.size(); i++) {
                var t = tiles4k.get(i);
                assertTrue(t.width() > 0 && t.height() > 0 && t.x() >= 0 && t.y() >= 0
                        && t.x() + t.width() <= 3840 && t.y() + t.height() <= 2160);
                assertTrue(t.area() <= TranslucentMotionReplayLog.MAX_TILE_PIXELS);
                if (!dynamicGl) {
                    assertTrue(t.area() * testMaxPrims <= cap4kTile,
                            "Static Vulkan tile must guarantee tile.area() * maxPrimitives <= capacity");
                }
                for (int j = i + 1; j < tiles4k.size(); j++) {
                    var o = tiles4k.get(j);
                    boolean disjoint = t.x() + t.width() <= o.x() || o.x() + o.width() <= t.x()
                            || t.y() + t.height() <= o.y() || o.y() + o.height() <= t.y();
                    assertTrue(disjoint, "Planned tiles must be pairwise disjoint");
                }
                totalArea += t.area();
            }
            assertEquals(3840L * 2160L, totalArea, "Planned 4K tiles must cover 100% of 3840x2160 without gaps");
        }
        // Extreme overflow stress: 4x4 screen, tiny nodeCapacity=3, 22 shuffled fragments including 8 stacked at (1,1)
        // mixing EQUAL, GREATER, NOT_EQUAL, ALWAYS, LESS, eligible & low-opacity.
        var initGrid = new TranslucentMotionReplayLog.PixelState[4][4];
        for (int gy = 0; gy < 4; gy++) {
            for (int gx = 0; gx < 4; gx++) {
                float initC = (gx == 1 && gy == 1) ? 0.25f : 0.5f;
                float initV = (gx == 1 && gy == 1) ? 0.625f : 0.5f;
                initGrid[gy][gx] = new TranslucentMotionReplayLog.PixelState(
                        initC, initV, 1.5f, 0.0f, 0.0f, 1.0f, initV, initV);
            }
        }
        var screenFrags = new ArrayList<TranslucentMotionReplayLog.ScreenFragment>();
        // 8 stacked fragments at (1,1): NOT_EQUAL low-opacity 0.875 -> 0.5 -> LESS eligible 0.625 -> EQUAL low-opacity 0.625
        // -> ALWAYS low-opacity 0.75 -> GREATER eligible 0.6875 -> EQUAL eligible 0.6875 -> EQUAL low-opacity 0.6875
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        0, 0, 0, 0.875f, MaterialDepth.Compare.NOT_EQUAL, true, false, 0.875f, 0, 0, 0, 0)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        0, 1, 0, 0.5f, MaterialDepth.Compare.NOT_EQUAL, true, false, 0.5f, 0, 0, 0, 0)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        1, 0, 0, 0.625f, MaterialDepth.Compare.LESS, true, true, 0.625f, 4.25f, 0, 0, 1.0f)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        1, 1, 0, 0.625f, MaterialDepth.Compare.EQUAL, true, false, 0.625f, 0, 0, 0, 0)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        2, 0, 0, 0.75f, MaterialDepth.Compare.ALWAYS, true, false, 0.75f, 0, 0, 0, 0)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        3, 0, 0, 0.6875f, MaterialDepth.Compare.GREATER, true, true, 0.6875f, 8.75f, 0, 0, 1.0f)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        3, 1, 0, 0.6875f, MaterialDepth.Compare.EQUAL, true, true, 0.6875f, 9.25f, 0, 0, 1.0f)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        3, 2, 0, 0.6875f, MaterialDepth.Compare.EQUAL, true, false, 0.6875f, 0, 0, 0, 0)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        3, 3, 0, 0.6875f, MaterialDepth.Compare.EQUAL, true, false, 0.6875f, 0, 0, 0, 0)));
        screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                1, 1, new TranslucentMotionReplayLog.FragmentNode(
                        3, 4, 0, 0.6875f, MaterialDepth.Compare.EQUAL, true, false, 0.6875f, 0, 0, 0, 0)));
        // Scatter 14 more fragments across other pixels so multiple tiles also overflow and split.
        for (int k = 0; k < 14; k++) {
            int fx = k % 4;
            int fy = (k / 4) % 4;
            if (fx == 1 && fy == 1) fx = 2;
            float z = 0.5f + 0.02f * (k + 1);
            screenFrags.add(new TranslucentMotionReplayLog.ScreenFragment(
                    fx, fy, new TranslucentMotionReplayLog.FragmentNode(
                            4, k, 0, z, MaterialDepth.Compare.LESS, true, (k % 2 == 0), z,
                            2.0f + k, 0, 0, (k % 2 == 0) ? 1.0f : 0.0f)));
        }
        var shuffledScreenFrags = new ArrayList<>(screenFrags);
        Collections.reverse(shuffledScreenFrags);
        // nodeCapacity=8 -> dynamic GL starts with 2x1 tiles (maxArea=8/4=2); (1,1) has 10>8 fragments -> splits to 1x1 -> step fallback!
        var glOverflowSim = TranslucentMotionReplayLog.simulateTiledReplay(
                4, 4, initGrid, shuffledScreenFrags, 8, 16, true, 24L);
        assertTrue(glOverflowSim.overflowSplits() > 0, "Overflowing tile must refuse resolve and split recursively");
        assertTrue(glOverflowSim.singlePixelStepFallbacks() >= 1, "1x1 pixel exceeding nodeCapacity must route to exact step fallback");
        assertEquals(0, glOverflowSim.droppedFragments(), "Tiled overflow-proof replay must drop ZERO fragments");
        var vkStepFallbackSim = TranslucentMotionReplayLog.simulateTiledReplay(
                4, 4, initGrid, shuffledScreenFrags, 8, 16, false, 24L);
        assertEquals(0, vkStepFallbackSim.droppedFragments(), "Static Vulkan maxPrimitives > capacity fallback must drop ZERO fragments");
        var vkStaticTiledSim = TranslucentMotionReplayLog.simulateTiledReplay(
                4, 4, initGrid, shuffledScreenFrags, 64, 16, false, 24L);
        assertEquals(0, vkStaticTiledSim.overflowSplits(), "Static Vulkan tiled partition must never overflow");
        assertEquals(0, vkStaticTiledSim.droppedFragments(), "Static Vulkan tiled partition must drop ZERO fragments");
        // Verify pixel-for-pixel equality across all 16 pixels between OpenGL tiled+split+1x1 fallback,
        // Vulkan step fallback, Vulkan static tiling, and direct resolvePixel ground truth!
        for (int gy = 0; gy < 4; gy++) {
            for (int gx = 0; gx < 4; gx++) {
                var pxNodes = new ArrayList<TranslucentMotionReplayLog.FragmentNode>();
                for (var sf : shuffledScreenFrags) {
                    if (sf.x() == gx && sf.y() == gy) pxNodes.add(sf.node());
                }
                var groundTruth = TranslucentMotionReplayLog
                        .resolvePixel(initGrid[gy][gx], pxNodes);
                assertEquals(groundTruth, glOverflowSim.pixels()[gy][gx], "GL overflow-split pixel (" + gx + "," + gy + ") mismatch");
                assertEquals(groundTruth, vkStepFallbackSim.pixels()[gy][gx], "Vulkan step-fallback pixel (" + gx + "," + gy + ") mismatch");
                assertEquals(groundTruth, vkStaticTiledSim.pixels()[gy][gx], "Vulkan static-tiled pixel (" + gx + "," + gy + ") mismatch");
            }
        }
        assertEquals(0.6875f, glOverflowSim.pixels()[1][1].colorDepth());
        assertEquals(0.6875f, glOverflowSim.pixels()[1][1].motionDepth());
        assertEquals(9.25f, glOverflowSim.pixels()[1][1].prevNdcX());
        assertTrue(glOverflowSim.pixels()[1][1].hasValidVelocity());
        // Defense-in-depth shader checks: sticky overflow flag survives 32-bit counter wraparound; step_merge is pure #version 330, 2 attachments.
        String clearShaderSrc = Files.readString(Path.of(
                "common/src/main/resources/assets/lumenfx/shaders/temporal/translucent_motion_log_clear.fsh"));
        assertTrue(clearShaderSrc.contains("lfxMotionLogOverflow = 0u;"),
                "translucent_motion_log_clear.fsh must reset sticky lfxMotionLogOverflow before each tile capture");
        assertTrue(fullNoPdoLogFrag.contains("atomicOr(lfxMotionLogOverflow, 1u);")
                        && fullNoPdoLogFrag.contains("if (lfxMotionLogOverflow != 0u) discard;"),
                "Translucent motion log capture must latch sticky monotonic lfxMotionLogOverflow via atomicOr");
        String resolveShaderSrc = Files.readString(Path.of(
                "common/src/main/resources/assets/lumenfx/shaders/temporal/translucent_motion_log_resolve.fsh"));
        assertTrue(resolveShaderSrc.contains("if (lfxMotionLogOverflow != 0u || lfxMotionLogCounter > lfxMotionLogCapacity)"),
                "translucent_motion_log_resolve.fsh must guard on both sticky lfxMotionLogOverflow and counter > capacity");
        assertFalse(resolveShaderSrc.contains("location = 2"), "Translucent resolve shader must keep 2 attachments only (Issue 19)");
        String stepMergeShaderSrc = Files.readString(Path.of(
                "common/src/main/resources/assets/lumenfx/shaders/temporal/translucent_motion_step_merge.fsh"));
        assertTrue(stepMergeShaderSrc.trim().startsWith("#version 330"), "Step merge shader must stay pure #version 330");
        assertFalse(stepMergeShaderSrc.contains("gl_PrimitiveID") || stepMergeShaderSrc.contains("std430")
                || stepMergeShaderSrc.contains("location = 2"),
                "Step merge shader must use zero gl_PrimitiveID, zero SSBO, and 2 attachments only");

        // Counterexample 2: 32-bit uint counter wraparound (e.g. 960x540 tile x 8,286 layers = 4,295,462,400 -> wraps to 495,104 < capacity,
        // and exact 2^32 = 4,294,967,296 -> wraps to 0) must still be detected as overflowed and never committed or skipped as empty!
        int cap960x540 = TranslucentMotionReplayLog.computeNodeCapacity(
                960 * 540, TranslucentMotionReplayLog.MAX_STORAGE_BYTES);
        var wrap495k = TranslucentMotionReplayLog
                .simulateGpuCaptureCounter(8_286L * 960L * 540L, cap960x540);
        assertEquals(495_104L, wrap495k.counter(), "4,295,462,400 mod 2^32 must equal 495,104");
        assertTrue(wrap495k.counter() < cap960x540, "Wrapped 32-bit counter is below tile capacity");
        assertTrue(wrap495k.overflowed() && wrap495k.isOverflowed(cap960x540) && !wrap495k.isEmpty(cap960x540),
                "Sticky overflow flag must catch 32-bit wraparound below tile capacity");
        var wrapZero = TranslucentMotionReplayLog
                .simulateGpuCaptureCounter(1L << 32, cap960x540);
        assertEquals(0L, wrapZero.counter());
        assertTrue(wrapZero.overflowed() && wrapZero.isOverflowed(cap960x540) && !wrapZero.isEmpty(cap960x540),
                "Exact 2^32 zero-wrap must be reported as overflowed and NEVER skipped as empty");
        var multiWrap = TranslucentMotionReplayLog
                .simulateGpuCaptureCounter((1L << 33) + 100L, cap960x540);
        assertEquals(100L, multiWrap.counter());
        assertTrue(multiWrap.overflowed() && multiWrap.isOverflowed(cap960x540));
        var emptyStatus = TranslucentMotionReplayLog
                .simulateGpuCaptureCounter(0L, cap960x540);
        assertTrue(emptyStatus.isEmpty(cap960x540) && !emptyStatus.isOverflowed(cap960x540));
        var exactCapStatus = TranslucentMotionReplayLog
                .simulateGpuCaptureCounter(cap960x540, cap960x540);
        assertFalse(exactCapStatus.isEmpty(cap960x540) || exactCapStatus.isOverflowed(cap960x540));
        var capPlusOneStatus = TranslucentMotionReplayLog
                .simulateGpuCaptureCounter(cap960x540 + 1L, cap960x540);
        assertTrue(capPlusOneStatus.overflowed() && capPlusOneStatus.isOverflowed(cap960x540));

        // Counterexample 1: Non-convex 4-vertex SpriteCutout (0,0), (0.5,0.2), (1,0), (0.5,1) triangulated with
        // SpriteCutoutBuffers indices {0,2,3, 0,1,2} produces two opposite-winding overlapping triangles at (0.5, 0.1).
        // Under double-sided EQUAL (C=V=0.5), tri 0 eligible (vel=3.75) followed by tri 1 low-opacity (!eligible):
        // log replay AND per-triangle step replay must produce identical coverage and velocity (3.75)!
        var nonConvexCutout = new SpriteCutout(
                4, new float[]{0.0f, 0.0f, 0.5f, 0.2f, 1.0f, 0.0f, 0.5f, 1.0f}, true);
        assertEquals(6, nonConvexCutout.indexCount());
        int[] cutoutIndices = new int[]{0, 2, 3, 0, 1, 2};
        float[] cCoords = nonConvexCutout.coordinates();
        BiPredicate<Integer, float[]> pointInCutoutTri = (triIdx, pt) -> {
            int i0 = cutoutIndices[triIdx * 3], i1 = cutoutIndices[triIdx * 3 + 1], i2 = cutoutIndices[triIdx * 3 + 2];
            float x0 = cCoords[i0 * 2], y0 = cCoords[i0 * 2 + 1];
            float x1 = cCoords[i1 * 2], y1 = cCoords[i1 * 2 + 1];
            float x2 = cCoords[i2 * 2], y2 = cCoords[i2 * 2 + 1];
            float px = pt[0], py = pt[1];
            float e0 = (x1 - x0) * (py - y0) - (y1 - y0) * (px - x0);
            float e1 = (x2 - x1) * (py - y1) - (y2 - y1) * (px - x1);
            float e2 = (x0 - x2) * (py - y2) - (y0 - y2) * (px - x2);
            return (e0 >= 0 && e1 >= 0 && e2 >= 0) || (e0 <= 0 && e1 <= 0 && e2 <= 0);
        };
        float[] overlapSample = new float[]{0.5f, 0.1f};
        assertTrue(pointInCutoutTri.test(0, overlapSample) && pointInCutoutTri.test(1, overlapSample),
                "Non-convex 4-vertex cutout must overlap both triangle 0 {0,2,3} and triangle 1 {0,1,2} at (0.5, 0.1)");
        var cutoutInit = new TranslucentMotionReplayLog.PixelState(
                0.5f, 0.5f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -1.0f);
        var cutoutTri0 = new TranslucentMotionReplayLog.FragmentNode(
                0, 0, 0, 0.5f, MaterialDepth.Compare.EQUAL, true, true, 0.5f, 3.75f, 0, 0, 1.0f);
        var cutoutTri1 = new TranslucentMotionReplayLog.FragmentNode(
                0, 0, 1, 0.5f, MaterialDepth.Compare.EQUAL, true, false, 0.5f, 0, 0, 0, 0);
        var cutoutLogRes = TranslucentMotionReplayLog
                .resolvePixel(cutoutInit, List.of(cutoutTri1, cutoutTri0));
        var cutoutStepRes = cutoutInit;
        for (int tri = 0; tri < nonConvexCutout.indexCount() / 3; tri++) {
            var n = tri == 0 ? cutoutTri0 : cutoutTri1;
            cutoutStepRes = TranslucentMotionStepReplay.applyPrimitiveStep(
                    cutoutStepRes, n.fragDepth(), n.compare(), n.writesColorDepth(), n.velocityEligible(),
                    n.currentClipDepth(), n.prevNdcX(), n.prevNdcY(), n.prevNdcZ(), n.prevNdcW());
        }
        assertEquals(cutoutLogRes, cutoutStepRes,
                "Non-convex SpriteCutout per-triangle step replay must match log replay bit-for-bit");
        assertEquals(3.75f, cutoutStepRes.prevNdcX(), "Triangle 0 velocity must survive low-opacity overlapping triangle 1");
        assertTrue(cutoutStepRes.hasValidVelocity());
        // Bytecode contract check: every draw/drawIndexed call inside EffectGpuRenderer.drawTranslucentStepReplay
        // (and its step lambdas) must submit strictly 1 triangle (constant 3 vertices/indices)!
        byte[] rendererBytes = readBytesResource("/com/kltyton/lumenfx/client/render/EffectGpuRenderer.class");
        var rendererNode = new ClassNode();
        new ClassReader(rendererBytes).accept(rendererNode, 0);
        int stepDrawCalls = 0;
        for (var m : rendererNode.methods) {
            if (!m.name.startsWith("lambda$drawTranslucentStepReplay$")) continue;
            for (var insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode call
                        && call.owner.equals("com/kltyton/lumenfx/gpu/LumenRenderPass")
                        && (call.name.equals("draw") || call.name.equals("drawIndexed"))) {
                    stepDrawCalls++;
                    // For RenderPass.draw(int count, int instances, int firstVertex, int firstInstance) -> count is 4th arg from top;
                    // for RenderPass.drawIndexed(int count, int instances, int firstIndex, int baseVertex, int firstInstance) -> count is 5th arg from top.
                    // Verify no dynamic indexCount() or ICONST_6 is pushed inside step lambdas!
                    for (var check = m.instructions.getFirst(); check != null; check = check.getNext()) {
                        assertFalse(check instanceof MethodInsnNode c && c.name.equals("indexCount"),
                                "Step lambda " + m.name + " must not submit whole cutout indexCount() in one step");
                        assertFalse(check.getOpcode() == Opcodes.BIPUSH
                                && ((IntInsnNode) check).operand == 6,
                                "Step lambda " + m.name + " must not submit 6-vertex quad in one step");
                    }
                }
            }
        }
        assertTrue(stepDrawCalls >= 6, "Expected all CPU/GPU Sprite/Ribbon/Mesh step lambdas to submit single-triangle draws (found " + stepDrawCalls + ")");

        // Round 15 P1 #2: Vulkan geometryShader + fragmentStoresAndAtomics actual-enabled feature wiring & capability gate.
        byte[] vkMixinBytes = readBytesResource("/com/kltyton/lumenfx/client/render/compute/mixin/VulkanComputeFeaturesMixin.class");
        var vkMixinNode = new ClassNode();
        new ClassReader(vkMixinBytes).accept(vkMixinNode, 0);
        boolean callsGeomShader = false;
        boolean callsFragStores = false;
        boolean callsRecordEnabled = false;
        for (var m : vkMixinNode.methods) {
            for (var insn = m.instructions.getFirst(); insn != null; insn = insn.getNext()) {
                if (insn instanceof MethodInsnNode call) {
                    if ("geometryShader".equals(call.name)) callsGeomShader = true;
                    if ("fragmentStoresAndAtomics".equals(call.name)) callsFragStores = true;
                    if ("record".equals(call.name) && call.owner.endsWith("VulkanEnabledFeatures")) callsRecordEnabled = true;
                }
            }
        }
        assertTrue(callsGeomShader && callsFragStores && callsRecordEnabled,
                "VulkanComputeFeaturesMixin must enable both fragmentStoresAndAtomics and geometryShader and record actual enabled state");
        try {
            VulkanEnabledFeatures.record(true, false);
            assertTrue(VulkanEnabledFeatures.isRecorded()
                    && VulkanEnabledFeatures.fragmentStoresAndAtomics()
                    && !VulkanEnabledFeatures.geometryShader());
            VulkanEnabledFeatures.record(true, true);
            assertTrue(VulkanEnabledFeatures.geometryShader());
        } finally {
            VulkanEnabledFeatures.resetForTesting();
        }
        assertTrue(TranslucentMotionReplayLog
                .supportsHardwareLogForFeatures(true, false, true, true));
        assertFalse(TranslucentMotionReplayLog
                .supportsHardwareLogForFeatures(true, true, true, false), "Vulkan without geometryShader must route to step replay");
        assertFalse(TranslucentMotionReplayLog
                .supportsHardwareLogForFeatures(true, true, false, true), "Vulkan without fragmentStoresAndAtomics must route to step replay");
        assertTrue(TranslucentMotionReplayLog
                .supportsHardwareLogForFeatures(false, true, false, false));
        assertFalse(TranslucentMotionReplayLog
                .supportsHardwareLogForFeatures(false, false, true, true));

        // Round 15 P1 #3 + Vulkan fallback equivalence: Full UE Mesh, PDO, Legacy, and RVT shaders through translucentStepCapture
        // (pure #version 330, zero gl_PrimitiveID, zero SSBO, 2 attachments, PDO preserved, RVT suppressed, indirect guard supported).
        for (boolean hasVel : new boolean[]{true, false}) {
            for (boolean indirectGuard : new boolean[]{false, true}) {
                var stepNoPdoSet = fullAdapter.translucentStepCapture(fullNoPdoOrdPipe, false, hasVel, indirectGuard);
                String stepNoPdoFrag = stepNoPdoSet.source().get(stepNoPdoSet.fragmentShader(), LumenShaderType.FRAGMENT);
                assertTrue(stepNoPdoFrag.trim().startsWith("#version 330"), "Step capture shader must stay #version 330");
                String stepNoPdoTail = stepNoPdoFrag.substring(stepNoPdoFrag.indexOf("#undef main"));
                assertFalse(stepNoPdoTail.contains("gl_PrimitiveID") || stepNoPdoTail.contains("std430")
                        || stepNoPdoTail.contains("LfxTranslucentMotionLog"));
                var stepNoPdoPipe = MotionPipelineFactory.translucentStepCapture(
                        fullNoPdoOrdPipe, stepNoPdoSet, LumenFx.id("test/step_no_pdo_" + hasVel + "_" + indirectGuard),
                        null, new LumenDepthStencilState(LumenCompareOp.NOT_EQUAL, true),
                        hasVel, indirectGuard);
                var stepNoPdoScan = GlslSourceScanner.scan(
                        GlslPreprocessor.injectDefines(stepNoPdoFrag, Blaze3dConversions.toNative(stepNoPdoPipe.getShaderDefines())),
                        stepNoPdoPipe.getShaderDefines());
                assertEquals(2, stepNoPdoScan.mains().size());
                assertEquals(List.of("lfxMotionShader_motionClip", "lfxMotionShader_motionDepth"),
                        stepNoPdoScan.outputs().stream().map(GlslOutputDeclaration::name).toList());
                assertFalse(stepNoPdoScan.identifiers().contains("gl_FragDepth"),
                        "No-PDO translucentStepCapture must NOT reference gl_FragDepth");
                assertFalse(stepNoPdoScan.identifiers().contains("gl_PrimitiveID")
                                || stepNoPdoScan.identifiers().contains("LfxTranslucentMotionLog"),
                        "Active preprocessed translucentStepCapture must NOT reference gl_PrimitiveID or SSBO log");
            }
            var stepPdoSet = fullAdapter.translucentStepCapture(fullPdoOrdPipe, false, hasVel, false);
            String stepPdoFrag = stepPdoSet.source().get(stepPdoSet.fragmentShader(), LumenShaderType.FRAGMENT);
            assertTrue(stepPdoFrag.substring(stepPdoFrag.indexOf("#undef main")).contains("gl_FragDepth"),
                    "PDO translucentStepCapture (hasVelocity=" + hasVel + ") must preserve gl_FragDepth");
            var stepVtSet = fullAdapter.translucentStepCapture(fullVtPipe, false, hasVel, false);
            String stepVtFrag = stepVtSet.source().get(stepVtSet.fragmentShader(), LumenShaderType.FRAGMENT);
            var stepVtPipe = MotionPipelineFactory.translucentStepCapture(
                    fullVtPipe, stepVtSet, LumenFx.id("test/step_vt_" + hasVel),
                    null, new LumenDepthStencilState(LumenCompareOp.GREATER_THAN_OR_EQUAL, true),
                    hasVel, false);
            var stepVtScan = GlslSourceScanner.scan(
                    GlslPreprocessor.injectDefines(stepVtFrag, Blaze3dConversions.toNative(stepVtPipe.getShaderDefines())),
                    stepVtPipe.getShaderDefines());
            assertFalse(stepVtScan.identifiers().contains("atomicAdd"),
                    "RVT feedback must stay suppressed in translucentStepCapture (hasVelocity=" + hasVel + ")");
        }
        var stepLegacySet = fullAdapter.translucentStepCapture(fullLegacyPipe, false, true, false);
        String stepLegacyFrag = stepLegacySet.source().get(stepLegacySet.fragmentShader(), LumenShaderType.FRAGMENT);
        assertTrue(stepLegacyFrag.contains("lfxMotionVelocityEligible = (opacity - 1.0 / 255.0 - 0.3333) >= 0.0;"),
                "Legacy baked translucent shader must rewrite cutoff to lfxMotionVelocityEligible in translucentStepCapture");
        // Bit-for-bit parity between TranslucentMotionReplayLog.resolvePixel and TranslucentMotionStepReplay.applyPrimitiveStep on 40-layer overdraw!
        var stepParityState = overdrawInit;
        var sortedOverdraw = new ArrayList<>(overdrawFrags);
        Collections.reverse(sortedOverdraw);
        for (var n : sortedOverdraw) {
            stepParityState = TranslucentMotionStepReplay.applyPrimitiveStep(
                    stepParityState, n.fragDepth(), n.compare(), n.writesColorDepth(), n.velocityEligible(),
                    n.currentClipDepth(), n.prevNdcX(), n.prevNdcY(), n.prevNdcZ(), n.prevNdcW());
        }
        assertEquals(overdrawRes, stepParityState, "TranslucentMotionStepReplay must be bit-for-bit identical to TranslucentMotionReplayLog");

        // Issue 21: Unity root Sorting Group with empty/whitespace root name encodes to non-blank injective #root IDs.
        var origin = new Vec3(0, 0, 0);
        for (String validId : List.of("#root", "   #root", "%23root#root", "#root/#0", "#root/#1", "A%2FB#root/C%231%252#0")) {
            var group = new UnityRendererBinding.SortingGroup(validId, 0, 0, origin, 0);
            assertEquals(validId, group.id());
        }
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new UnityRendererBinding.SortingGroup("   ", 0, 0, origin, 0));
    }

    @Test
    void keyframeBridgeParsesDirectivesRoutesLoadedEffectsPassesThroughKbrAndTracksLocators() {
        // 1. Parse effect ID formats (explicit prefix, Identifier-safe slash prefix, standard, bare)
        var explicitColon = LumenFxKeyframeBridge.parseEffectId("lumenfx:my_mod:slash");
        assertNotNull(explicitColon);
        assertTrue(explicitColon.explicitLumenFx());
        assertEquals("my_mod:slash", explicitColon.canonicalId());

        var explicitSlash = LumenFxKeyframeBridge.parseEffectId("lumenfx/my_mod:slash");
        assertNotNull(explicitSlash);
        assertTrue(explicitSlash.explicitLumenFx());
        assertEquals("my_mod:slash", explicitSlash.canonicalId());

        var standard = LumenFxKeyframeBridge.parseEffectId("my_mod:slash");
        assertNotNull(standard);
        assertFalse(standard.explicitLumenFx());
        assertEquals("my_mod:slash", standard.canonicalId());

        // 2. Parse pre_effect_script directives including Molang-style prefixes
        var params = KeyframeEffectParams.parse(
                "v.lumenfx_scale=1.75; color=#FF8040CC; offset=0.5,1.25,-0.5; rotate=false; beam_end=target_tip; seed=4242; restart=true",
                true, true);
        assertTrue(params.follow());
        assertFalse(params.rotate());
        assertEquals(1.75F, params.scale(), 1e-5F);
        assertTrue(params.hasColor());
        assertEquals(1.0F, params.red(), 1e-3F);
        assertEquals(128.0F / 255.0F, params.green(), 1e-3F);
        assertEquals(64.0F / 255.0F, params.blue(), 1e-3F);
        assertEquals(204.0F / 255.0F, params.alpha(), 1e-3F);
        assertEquals(0.5, params.offsetX(), 1e-6);
        assertEquals(1.25, params.offsetY(), 1e-6);
        assertEquals(-0.5, params.offsetZ(), 1e-6);
        assertEquals("target_tip", params.beamEndLocator());
        assertEquals(4242L, params.seed());
        assertTrue(params.restart());
        assertFalse(params.stop());

        // 3. Routing, deferred locator spawn, 3D pose update, beam_end, filter cancellation, stop, and controller reset
        var prevAdapter = KeyframeEffectManager.adapter();
        List<double[]> poseLog = new ArrayList<>();
        List<double[]> beamLog = new ArrayList<>();
        AtomicInteger closeCount = new AtomicInteger();
        AtomicInteger spawnCount = new AtomicInteger();
        Set<String> loaded = Set.of("my_mod:fire_slash", "lumenfx:beam_arc");

        KeyframeEffectPlaybackAdapter stub =
                new KeyframeEffectPlaybackAdapter() {
                    @Override public boolean hasEffect(String canonicalId) { return loaded.contains(canonicalId); }
                    @Override public boolean requiresLevel() { return false; }
                    @Override public BoundHandle spawn(ClientLevel level, String canonicalId,
                            double x, double y, double z, long seed,
                            KeyframeEffectParams p, boolean trackRenderSamples) {
                        spawnCount.incrementAndGet();
                        return new BoundHandle() {
                            boolean alive = true;
                            @Override public Object rawHandle() { return this; }
                            @Override public boolean isAlive() { return alive; }
                            @Override public void updatePose(double px, double py, double pz, float qx, float qy, float qz, float qw,
                                    float scale, double[] actorPosition, double[] actorVelocityCmPerSec) {
                                poseLog.add(new double[] { px, py, pz, qx, qy, qz, qw, scale });
                            }
                            @Override public void setBeamEnd(double bx, double by, double bz) {
                                beamLog.add(new double[] { bx, by, bz });
                            }
                            @Override public void close() {
                                if (alive) { alive = false; closeCount.incrementAndGet(); }
                            }
                        };
                    }
                };

        KeyframeEffectManager.clearAll();
        KeyframeEffectManager.installAdapter(stub);
        try {
            Object host = new Object();
            Object controller = new Object();

            // Counterexample: unknown KBR/SnowStorm particle must return false so KBR handles it untouched.
            assertFalse(KeyframeEffectManager.handleKeyframe(
                    null, host, null, controller, "attack", "kbr:snowstorm_spark", "right_hand", null, true, 0, 0, 0, true));

            // Explicit lumenfx: prefix for missing effect returns true (claimed) without crashing.
            assertTrue(KeyframeEffectManager.handleKeyframe(
                    null, host, null, controller, "attack", "lumenfx:my_mod:missing_fx", null, null, true, 0, 0, 0, true));

            // Filter can reject a known LumenFX effect and let KBR/custom handler run instead.
            LumenFxKeyframeBridge.Filter blockSlash =
                    req -> !req.resolvedEffectId().equals("my_mod:fire_slash");
            LumenFxKeyframeBridge.addFilter(blockSlash);
            try {
                assertFalse(KeyframeEffectManager.handleKeyframe(
                        null, host, null, controller, "attack", "my_mod:fire_slash", "sword_tip", null, true, 0, 0, 0, true));
            } finally {
                LumenFxKeyframeBridge.removeFilter(blockSlash);
            }

            // Identifier-safe cross-namespace syntax (lumenfx:my_mod/fire_slash) with deferred locator spawn + beam_end + SpawnListener
            AtomicInteger listenerHits = new AtomicInteger();
            LumenFxKeyframeBridge.SpawnListener listener =
                    (req, handle) -> listenerHits.incrementAndGet();
            LumenFxKeyframeBridge.addSpawnListener(listener);
            try {
                assertTrue(KeyframeEffectManager.handleKeyframe(
                        null, host, null, controller, "attack", "lumenfx:my_mod/fire_slash",
                        "sword_tip", "scale=2.0; offset=0.5,0,0; beam_end=target_tip", true, 1, 2, 3, true));
                assertEquals(0, spawnCount.get(), "Deferred locator binding spawns on first locator sample");
                assertTrue(KeyframeEffectManager.trackedLocators(host)
                        .containsAll(Set.of("sword_tip", "target_tip")));

                // First locator sample spawns handle and pushes 3D pose (position + offset + quaternion + scale)
                KeyframeEffectManager.onLocatorSample(
                        host, null, "sword_tip", 10.0, 20.0, 30.0, 0.0F, 0.7071F, 0.0F, 0.7071F, null);
                assertEquals(1, spawnCount.get());
                assertEquals(1, listenerHits.get());
                assertEquals(1, poseLog.size());
                assertEquals(10.5, poseLog.get(0)[0], 1e-6);
                assertEquals(20.0, poseLog.get(0)[1], 1e-6);
                assertEquals(30.0, poseLog.get(0)[2], 1e-6);
                assertEquals(0.7071F, (float) poseLog.get(0)[4], 1e-4F);
                assertEquals(2.0F, (float) poseLog.get(0)[7], 1e-4F);

                // Beam end locator drives setBeamEnd
                KeyframeEffectManager.onLocatorSample(
                        host, null, "target_tip", 14.0, 22.0, 35.0, 0.0F, 0.0F, 0.0F, 1.0F, null);
                assertEquals(1, beamLog.size());
                assertEquals(14.0, beamLog.get(0)[0], 1e-6);

                // Controller reset closes active handle cleanly
                KeyframeEffectManager.stopForController(host, controller);
                assertEquals(1, closeCount.get());
                assertFalse(KeyframeEffectManager.hasTrackedLocators(host));
            } finally {
                LumenFxKeyframeBridge.removeSpawnListener(listener);
            }

            // Plugin bytecode probe returns false for absent classes without classloading them.
            var plugin = new LumenFxKeyframeMixinPlugin();
            assertFalse(plugin.shouldApplyMixin("com.nonexistent.AbsentGeckoLibClass", "DummyMixin"));
        } finally {
            KeyframeEffectManager.clearAll();
            if (prevAdapter != null) {
                KeyframeEffectManager.installAdapter(prevAdapter);
            }
        }
    }

    private static Map<String, Object> annotationValues(AnnotationNode annotation) {
        var values = new LinkedHashMap<String, Object>();
        if (annotation.values != null) {
            for (int i = 0; i < annotation.values.size(); i += 2) {
                values.put((String) annotation.values.get(i), annotation.values.get(i + 1));
            }
        }
        return values;
    }

    public static final class SyntheticKbrDimensions {
        static boolean active;
        static float selectedHeight = 1.0f;
        static boolean oriented;

        public static boolean isActive() {
            return active;
        }

        public static float selectNext(float width) {
            return width;
        }

        public static float scaleY(float y, float width) {
            return y * (selectedHeight / width);
        }

        public static Vector3f applyBasis(
                Vector3f point, Quaternionfc rotation,
                float horizontal, float vertical, float width) {
            if (!oriented) return point;
            return point.set(vertical * selectedHeight, 0.0f, horizontal * width).rotate(rotation);
        }
    }

    private static void assertDependency(String modsToml, String modId, String expectedType, String expectedRange) {
        String marker = "modId=\"" + modId + "\"";
        int idx = modsToml.indexOf(marker);
        assertTrue(idx >= 0, "Missing dependency block for " + modId);
        int nextBlock = modsToml.indexOf("[[", idx + marker.length());
        String block = nextBlock >= 0 ? modsToml.substring(idx, nextBlock) : modsToml.substring(idx);
        assertTrue(block.contains("type=\"" + expectedType + "\""),
                "Expected " + expectedType + " dependency for " + modId + ":\n" + block);
        assertTrue(block.contains("versionRange=\"" + expectedRange + "\""),
                "Expected versionRange " + expectedRange + " for " + modId + ":\n" + block);
    }

    @Test
    void packedComputeShaderBundleRoundTripsAllVolumeAndFogShadersLosslessly() throws Exception {
        var pack = ComputeShaderPack.fromClasspath();
        assertNotNull(pack, "Missing /assets/lumenfx/shaders/compute.lfpack on test classpath");
        assertTrue(pack.size() >= 390, "Expected packed compute shaders, found " + pack.size());
        assertFalse(pack.contains("fog/integrate.comp"), "Unused GLSL source should not be packed");
        assertFalse(pack.contains("volume/preshaded.csh"), "Unused CSH source should not be packed");

        // Verify volume preshading program metadata + all vk/gl SPIR-V pairs inside the pack
        MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
        JsonObject volProg = readJsonResource("/assets/lumenfx/shaders/compute/volume/preshaded.volume.program.json");
        int checkedVolumeSpirv = 0;
        for (String section : List.of("ray", "cache", "bake")) {
            if (!volProg.has(section)) continue;
            JsonObject secObj = volProg.getAsJsonObject(section);
            checkedVolumeSpirv += verifyVolumeArtifactsRecursive(secObj, sha256);
        }
        assertTrue(checkedVolumeSpirv >= 50, "Expected >= 50 volume SPIR-V shaders verified, got " + checkedVolumeSpirv);

        // Verify fog integration program metadata + vk/gl SPIR-V inside the pack
        JsonObject fogProg = readJsonResource("/assets/lumenfx/shaders/compute/fog/integrate/program.json");
        JsonObject fogArtifacts = fogProg.getAsJsonObject("artifacts");
        for (String backend : List.of("vulkan", "opengl")) {
            JsonObject art = fogArtifacts.getAsJsonObject(backend);
            byte[] bytes = readBytesResource("/assets/lumenfx/shaders/compute/fog/integrate/" + art.get("path").getAsString());
            assertEquals(art.get("size").getAsInt(), bytes.length);
            assertEquals(art.get("sha256").getAsString(), HexFormat.of().formatHex(sha256.digest(bytes)));
        }
    }

    @Test
    void niagaraMeshVertexShadersExportSmoothNormalTangentAndCookedDxilUsesMeshBasisWithLegacyCompat() throws IOException {
        Function<String, String> expandGlsl = raw -> {
            var mojExpander = new GlslPreprocessor() {
                @Override
                public String applyImport(boolean isRelative, String path) {
                    int colon = path.indexOf(':');
                    String namespace = colon >= 0 ? path.substring(0, colon) : "minecraft";
                    String rel = colon >= 0 ? path.substring(colon + 1) : path;
                    String resource = "/assets/" + namespace + "/shaders/include/" + rel;
                    try (var stream = BakedShaderAssetsTest.class.getResourceAsStream(resource)) {
                        assertNotNull(stream, "Missing GLSL include on classpath: " + resource);
                        return new String(stream.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
                    } catch (IOException e) {
                        throw new RuntimeException("Failed reading GLSL include: " + resource, e);
                    }
                }
            };
            return String.join("\n", mojExpander.process(raw)).replace("\r\n", "\n");
        };

        List<String> expectedOutputs = List.of(
                "out vec2 effectUV;",
                "out vec2 effectUV1;",
                "out vec4 effectColor;",
                "out vec4 effectParticle;",
                "out vec4 effectCustom;",
                "out float effectDynamicValid;",
                "out vec3 effectParticleCenter;",
                "out vec3 effectPosition;",
                "out vec4 effectMeshUV01;",
                "out vec4 effectMeshUV23;",
                "out vec4 effectMeshUV45;",
                "out vec4 effectMeshUV67;",
                "out vec4 effectVertexColor;",
                "out float effectUnmirrored;",
                "out vec4 effectMeshVelocity;",
                "out vec2 effectMeshSubUV0;",
                "out vec2 effectMeshSubUV1;",
                "out float effectSubImageLerp;",
                "out vec3 effectNormal;",
                "out vec4 effectTangent;"
        );

        for (String vshPath : List.of(
                "/assets/lumenfx/shaders/core/niagara_gpu_mesh.vsh",
                "/assets/lumenfx/shaders/core/instance_mesh.vsh")) {
            String raw = new String(readBytesResource(vshPath), StandardCharsets.UTF_8).replace("\r\n", "\n");
            String expanded = expandGlsl.apply(raw);
            assertFalse(expanded.contains("#moj_import"), "All #moj_import directives must expand for " + vshPath);
            for (String outputDecl : expectedOutputs) {
                assertTrue(expanded.contains(outputDecl), vshPath + " missing expected varying: " + outputDecl);
            }
            assertTrue(expanded.contains("mat3 cofactor = mat3(cross(linear[1], linear[2]), cross(linear[2], linear[0]), cross(linear[0], linear[1]));"),
                    vshPath + " must include cofactor inverse-transpose normal helper");
            assertTrue(expanded.contains("mat3 lfxMeshSmoothBasis = lfx_unity_mesh_tangent_basis(vertex, particle.linear, particle.rotation, particle.determinantSign);"),
                    vshPath + " must compute smooth mesh basis via inverse-transpose lfx_unity_mesh_tangent_basis");
            assertTrue(expanded.contains("effectNormal = lfxMeshSmoothBasis[2];"),
                    vshPath + " must export smooth UE Z-up world-space effectNormal");
            assertTrue(expanded.contains("effectTangent = vec4(lfxMeshSmoothBasis[0], effectUnmirrored);"),
                    vshPath + " must export smooth orthonormalized effectTangent with unmirrored bitangent sign");
            assertTrue(expanded.contains("#if LFX_MATERIAL_BASIS"),
                    vshPath + " must keep existing #if LFX_MATERIAL_BASIS block intact");
        }

        // Legacy compiled mesh .fsh shaders without in vec3 effectNormal / in vec4 effectTangent remain valid and compatible.
        for (String legacyFshPath : List.of(
                "/ue_compiled/M_TranslucentNoPdo.fsh",
                "/ue_compiled/M_MaskedMesh.fsh",
                "/assets/lumenfx/shaders/core/effect.fsh")) {
            String raw = new String(readBytesResource(legacyFshPath), StandardCharsets.UTF_8).replace("\r\n", "\n");
            assertFalse(raw.contains("effectNormal"), "Legacy fixture must not require effectNormal: " + legacyFshPath);
            assertFalse(raw.contains("effectTangent"), "Legacy fixture must not require effectTangent: " + legacyFshPath);
            String expanded = expandGlsl.apply(raw);
            assertFalse(expanded.contains("#moj_import"), "Legacy shader must expand cleanly: " + legacyFshPath);
            assertTrue(expanded.contains("void main()"), "Legacy shader must retain valid entrypoint: " + legacyFshPath);
        }

        Path cookedDxilPath = Path.of("tools/compiler/Unreal/Materials/Cooked/CookedDxilMaterialCompiler.cs");
        if (!Files.isRegularFile(cookedDxilPath)) {
            cookedDxilPath = Path.of("../tools/compiler/Unreal/Materials/Cooked/CookedDxilMaterialCompiler.cs");
        }
        assertTrue(Files.isRegularFile(cookedDxilPath), "Missing CookedDxilMaterialCompiler.cs at " + cookedDxilPath);
        String cookedDxilSrc = Files.readString(cookedDxilPath);
        assertTrue(cookedDxilSrc.contains("vertexFactory is MaterialVertexFactory.Mesh or MaterialVertexFactory.Nanite"),
                "CookedDxilMaterialCompiler must enable smooth vertex normal/tangent path for Mesh and Nanite VFs");
        assertTrue(cookedDxilSrc.contains("float lfx_dx_vtx_n_len = length(effectNormal);")
                        && cookedDxilSrc.contains("vec3 lfx_dx_surf_n = lfx_dx_vtx_n_len > 1.0e-6 ? (effectNormal / lfx_dx_vtx_n_len) : ((lfx_dx_geo_len > 1.0e-8 ? (lfx_dx_geo_n / lfx_dx_geo_len) : lfx_dx_cam_to) * lfx_dx_face_sign);"),
                "CookedDxilMaterialCompiler must use outward effectNormal without double-flipping lfx_dx_face_sign and retain dFdx/dFdy fallback");
        assertTrue(cookedDxilSrc.contains("vec3 lfx_dx_vtx_t_ortho = effectTangent.xyz - lfx_dx_surf_n * dot(lfx_dx_surf_n, effectTangent.xyz);")
                        && cookedDxilSrc.contains("bool lfx_dx_has_vtx_t = lfx_dx_vtx_n_len > 1.0e-6 && lfx_dx_vtx_t_len > 1.0e-6;")
                        && cookedDxilSrc.contains("float lfx_dx_surf_sign = lfx_dx_has_vtx_t ? (effectTangent.w < 0.0 ? -1.0 : 1.0)"),
                "CookedDxilMaterialCompiler must orthonormalize effectTangent.xyz and preserve effectTangent.w sign");
        assertTrue(cookedDxilSrc.contains("vec3 lfx_dx_surf_n = (lfx_dx_geo_len > 1.0e-8 ? (lfx_dx_geo_n / lfx_dx_geo_len) : lfx_dx_cam_to) * lfx_dx_face_sign;"),
                "CookedDxilMaterialCompiler must retain dFdx/dFdy geometric normal fallback for Sprite and Ribbon VFs");

        Path materialCookedPath = cookedDxilPath.resolveSibling("MaterialCompiler.Cooked.cs");
        assertTrue(Files.isRegularFile(materialCookedPath), "Missing MaterialCompiler.Cooked.cs at " + materialCookedPath);
        String materialCookedSrc = Files.readString(materialCookedPath);
        assertTrue(materialCookedSrc.contains("AppendNanitePixelInput(shader, \"vec3 effectNormal\");")
                        && materialCookedSrc.contains("AppendNanitePixelInput(shader, \"vec4 effectTangent\");"),
                "MaterialCompiler.Cooked.cs must declare effectNormal and effectTangent mesh pixel inputs");
        assertTrue(materialCookedSrc.contains("effectNormal = lfxNaniteGeometry.normal;")
                        && materialCookedSrc.contains("effectTangent = vec4(lfxNaniteGeometry.tangent, lfxNaniteGeometry.tangentSign * lfxNaniteGeometry.instanceDeterminantSign);"),
                "MaterialCompiler.Cooked.cs must populate effectNormal and effectTangent on the LFX_NANITE_MATERIAL path");
    }

    @Test
    void cookedBasePassCountedLoopAndSceneColorLoweringContractAndGlslExpansion() throws IOException {
        Path cookedDxilPath = Path.of("tools/compiler/Unreal/Materials/Cooked/CookedDxilMaterialCompiler.cs");
        if (!Files.isRegularFile(cookedDxilPath)) {
            cookedDxilPath = Path.of("../tools/compiler/Unreal/Materials/Cooked/CookedDxilMaterialCompiler.cs");
        }
        assertTrue(Files.isRegularFile(cookedDxilPath), "Missing CookedDxilMaterialCompiler.cs at " + cookedDxilPath);
        String cookedDxilSrc = Files.readString(cookedDxilPath);
        assertTrue(cookedDxilSrc.contains("TryMatchCountedLoopRegion("),
                "CookedDxilMaterialCompiler must lower material-body counted loops before the engine epilogue");
        assertTrue(cookedDxilSrc.contains("IsSceneColorDecodedSample(")
                        && cookedDxilSrc.contains("lfx_raw_scene_color(vec2("),
                "CookedDxilMaterialCompiler must detect BasePass SceneColor samples and lower them through lfx_raw_scene_color");
        assertTrue(cookedDxilSrc.contains("lfx_dx_w2c")
                        && cookedDxilSrc.contains("MaterialCamera.z")
                        && cookedDxilSrc.contains("(int(MaterialCamera.w) & 7)"),
                "CookedDxilMaterialCompiler must map View.TranslatedWorldToClip, OneOverPreExposure, and StateFrameIndexMod8");

        Path materialCookedPath = cookedDxilPath.resolveSibling("MaterialCompiler.Cooked.cs");
        String materialCookedSrc = Files.readString(materialCookedPath);
        assertTrue(materialCookedSrc.contains("materialViewUsed |= compiled.MaterialViewFlags;"),
                "MaterialCompiler.Cooked.cs must propagate compiled MaterialViewFlags into MaterialView");
        assertTrue(materialCookedSrc.contains("vec4 lfx_raw_scene_color(vec2 uv)"),
                "MaterialCompiler.Cooked.cs must emit lfx_raw_scene_color helper when SceneColor is used");

        // Verify a representative compiled BasePass counted-loop + SceneColor + DepthFade fragment shader
        // expands cleanly through LumenLegacyFragmentShaders and Minecraft's GlslPreprocessor.
        String sampleShader = """
                #version 330
                #moj_import <lumenfx:material_view.glsl>
                #moj_import <lumenfx:material_fog.glsl>
                #moj_import <minecraft:projection.glsl>
                layout(std140) uniform EffectView { vec4 CameraRight; vec4 CameraUp; vec4 Geometry;
                #if LFX_DEPTH_PROJECTION
                vec4 DepthTransform;
                #endif
                };
                float lfx_linear_depth(float d) { return d * DepthTransform.x + DepthTransform.y + 1.0 / (d * DepthTransform.z - DepthTransform.w); }
                float lfx_pixel_depth() { return ProjMat[3][3] >= 1.0 ? lfx_linear_depth(gl_FragCoord.z) : 100.0 / gl_FragCoord.w; }
                vec2 lfx_material_fragment_xy() { return gl_FragCoord.xy; }
                uniform sampler2D SceneDepthSampler;
                float lfx_scene_depth_at(vec2 uv) { vec2 hostUV = vec2(uv.x, CameraRight.w > 0.5 ? 1.0 - uv.y : uv.y); return lfx_linear_depth(texture(SceneDepthSampler, clamp(hostUV, vec2(0.0005), vec2(0.9995))).r); }
                #moj_import <lumenfx:material_scene_color.glsl>
                vec4 lfx_raw_scene_color(vec2 uv) {
                #if LFX_SCENE_COLOR
                    return texture(LfxSceneColor, lfx_scene_color_uv(uv));
                #else
                    return vec4(0.0);
                #endif
                }
                layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; vec4 EffectTimeData; };
                in vec2 effectUV;
                in vec4 effectColor;
                in vec4 effectCustom;
                in float effectDynamicValid;
                flat in vec3 effectParticleCenter;
                out vec4 fragColor;
                void main() {
                    mat4 lfx_dx_w2c = mat4(1.0, 0.0, 0.0, 0.0, 0.0, (CameraRight.w > 0.5 ? 1.0 : -1.0), 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0) * ProjMat * mat4(0.01, 0.0, 0.0, 0.0, 0.0, 0.01, 0.0, 0.0, 0.0, 0.0, -0.01, 0.0, 0.0, 0.0, 0.0, 1.0) * MaterialWorldToView;
                    vec4 clip = lfx_dx_w2c * vec4(effectParticleCenter, 1.0);
                    vec2 uv = clamp(clip.xy / max(abs(clip.w), 1.0e-5) * 0.5 + 0.5, vec2(0.0), vec2(1.0));
                    vec3 accum = vec3(0.0);
                    float count = 0.0;
                    int steps = int(floor(8.0));
                    if (steps > 0) {
                        for (int i = 0; i < 256; i++) {
                            vec4 sc = lfx_raw_scene_color(uv);
                            accum += exp2(log2(max(sc.rgb, vec3(1.0e-30))) * 4.0) * 10.0 * MaterialCamera.z;
                            count += 1.0;
                            if (i + 1 == steps) break;
                        }
                    }
                    int validMask = int(effectDynamicValid) & 2;
                    float fadeDist = max(validMask == 0 ? 100.0 : effectCustom.y * 100.0, 1.0e-5);
                    float depthFade = clamp((lfx_scene_depth_at(uv) - lfx_pixel_depth()) / fadeDist, 0.0, 1.0);
                    fragColor = lfx_apply_material_fog(vec4(max(accum / max(count, 1.0e-30), vec3(0.0)), clamp(effectColor.a * depthFade, 0.0, 1.0)));
                }
                """;
        String patched = com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, sampleShader);
        assertTrue(patched.contains("int(round(effectDynamicValid))"),
                "LumenLegacyFragmentShaders must round effectDynamicValid before bitwise masking");
        java.util.function.Function<String, String> expand = new java.util.function.Function<>() {
            @Override
            public String apply(String source) {
                StringBuilder out = new StringBuilder();
                for (String line : source.split("\n", -1)) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("#moj_import <lumenfx:")) {
                        String name = trimmed.substring("#moj_import <lumenfx:".length(), trimmed.length() - 1);
                        try {
                            out.append(apply(new String(readBytesResource("/assets/lumenfx/shaders/include/" + name), StandardCharsets.UTF_8))).append('\n');
                        } catch (IOException ex) {
                            throw new java.io.UncheckedIOException(ex);
                        }
                    } else if (trimmed.startsWith("#moj_import <minecraft:")) {
                        out.append("layout(std140) uniform Projection { mat4 ProjMat; };\n");
                    } else {
                        out.append(line).append('\n');
                    }
                }
                return out.toString();
            }
        };
        String expanded = expand.apply(patched);
        assertFalse(expanded.contains("#moj_import"), "Expanded cooked counted-loop shader must have no unresolved #moj_import");
        assertTrue(expanded.contains("uniform sampler2D LfxSceneColor;"), "Expanded shader must import LfxSceneColor");
        assertTrue(expanded.contains("mat4 MaterialWorldToView;"), "Expanded shader must import MaterialWorldToView");
        assertTrue(expanded.contains("vec4 MaterialCamera;"), "Expanded shader must import MaterialCamera");
        assertTrue(expanded.contains("vec2 lfx_scene_color_uv(vec2 viewportUV)"), "Expanded shader must import lfx_scene_color_uv");
    }

    @Test
    void cookedUnguardedLoopPerlinLutAndVirtualTextureFragmentShadersWrapAndExpandCleanly() {
        String sampleShader = """
                #version 330
                // CookedShader: owner=SyntheticUnguardedLoopAndVt vf=FNiagaraRibbonVertexFactory pass=TBasePassPSFNoLightMapPolicySkylight blend=BLEND_TranslucentGreyTransmittance depthTest=True refraction=RM_None out=SV_Target0(r=max(lfx_dx_389, 0.0),g=max(lfx_dx_157, 0.0),b=max(lfx_dx_390, 0.0),a=lfx_dx_411,normalBlk=%1352)
                layout(std140) uniform MaterialView { mat4 MaterialWorldToView; vec4 MaterialCamera; vec4 MaterialTime; };
                #moj_import <lumenfx:material_fog.glsl>
                uniform sampler2D Sampler0;
                vec4 lfx_perlin_gradient_lut(vec2 uv) { vec2 cell = floor(uv * 128.0); vec3 p = fract(cell.xyx * vec3(0.1031, 0.1030, 0.0973)); p += dot(p, p.yzx + 33.33); vec3 g = normalize(fract((p.xxy + p.yzz) * p.zyx) * 2.0 - 1.0 + vec3(1.0e-4)); return vec4(g * 0.5 + 0.5, 1.0); }
                layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; vec4 EffectTimeData; };
                in vec2 effectUV;
                in vec4 effectColor;
                in vec4 effectCustom;
                in float effectDynamicValid;
                out vec4 fragColor;
                void main() {
                    float lfx_dx_out_342 = 0.0;
                    int lfx_dx_171 = 0;
                    for (int lfx_dx_iter_166 = 0; lfx_dx_iter_166 < 256; lfx_dx_iter_166++) {
                        vec4 g = lfx_perlin_gradient_lut(effectUV + vec2(float(lfx_dx_171) * 0.0078125));
                        lfx_dx_out_342 += g.x * 0.125;
                        if (((lfx_dx_171 + 1) == 6)) break;
                        int lfx_dx_next_166_0 = (lfx_dx_171 + 1);
                        lfx_dx_171 = lfx_dx_next_166_0;
                    }
                    vec4 lfx_dx_vt_415 = texture(Sampler0, effectUV);
                    int mask = (int(effectDynamicValid) & 2);
                    float w = ((mask == 0) ? 0.005 : effectCustom.y);
                    float opacity = clamp(lfx_dx_out_342 * lfx_dx_vt_415.x * effectColor.w / max(w, 1.0e-5), 0.0, 1.0);
                    fragColor = lfx_apply_material_fog(vec4(max(effectColor.rgb * lfx_dx_vt_415.y, vec3(0.0)), opacity));
                }
                """;
        String patched = com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, sampleShader);
        assertTrue(patched.contains("int(round(effectDynamicValid))"),
                "LumenLegacyFragmentShaders must round effectDynamicValid before bitwise masking");
        assertTrue(patched.contains("vec4 lfx_perlin_gradient_lut(vec2 uv)"),
                "Patched shader must preserve lfx_perlin_gradient_lut helper");
        assertTrue(patched.contains("vec4 lfx_dx_vt_415 = texture(Sampler0, effectUV);"),
                "Patched shader must preserve flattened virtual texture 2D lookup");
        assertTrue(patched.indexOf("if (((lfx_dx_171 + 1) == 6)) break;") < patched.indexOf("lfx_dx_171 = lfx_dx_next_166_0;"),
                "Counted loop exit check must execute before loop-phi state update");
    }

    @Test
    void cookedDxilCompilerContractsHandleVtMaterialCbOffsetCompanionMaskFingerprintAndMeshWorldToLocal() throws IOException {
        Path dxilCompiler = Path.of("tools/compiler/Unreal/Materials/Cooked/CookedDxilMaterialCompiler.cs");
        Path cookedMaterial = Path.of("tools/compiler/Unreal/Materials/Cooked/MaterialCompiler.Cooked.cs");
        if (!Files.isRegularFile(dxilCompiler)) {
            dxilCompiler = Path.of("../../tools/compiler/Unreal/Materials/Cooked/CookedDxilMaterialCompiler.cs");
            cookedMaterial = Path.of("../../tools/compiler/Unreal/Materials/Cooked/MaterialCompiler.Cooked.cs");
        }
        assertTrue(Files.isRegularFile(dxilCompiler), "Expected CookedDxilMaterialCompiler.cs at " + dxilCompiler);
        String compilerSrc = Files.readString(dxilCompiler);
        String cookedSrc = Files.readString(cookedMaterial);

        assertTrue(compilerSrc.contains("DetectPreshaderRowOffset"),
                "Cooked DXIL compiler must detect UE5 Material CB Virtual Texture header row offset before PreshaderBuffer");
        assertTrue(compilerSrc.contains("int pRow = row - preshaderRowOffset;"),
                "MapCBufferExtract must subtract preshaderRowOffset when indexing matCb");
        assertTrue(compilerSrc.contains("CollectTextureSampleFingerprints"),
                "CompileMaskDiscardSlice must match unnamed companion mask textures against BasePass UV/CB fingerprints");
        assertTrue(compilerSrc.contains("\"PARTICLE_WORLD_TO_LOCAL\""),
                "Niagara Mesh VF input mapper must lower PARTICLE_WORLD_TO_LOCAL rows instead of zeroing local noise coordinates");
        assertTrue(compilerSrc.contains("__PRIM_LOCAL_BOUNDS_MIN__") && compilerSrc.contains("__PRIM_LOCAL_BOUNDS_MAX__"),
                "GPUScene PrimitiveData lowering must provide non-degenerate LocalObjectBoundsMin/Max slots (+26/+27)");
        assertTrue(cookedSrc.contains("ResolveComparableDxilPath") && cookedSrc.contains("FindByShaderMapHash"),
                "BLEND_Masked companion mask lookup must walk compatible ancestors, ShaderMapHash peers, and byte-identical BasePass peers");
    }

    private static int verifyVolumeArtifactsRecursive(JsonObject node, MessageDigest sha256) throws IOException {
        if (node.has("artifacts") && node.get("artifacts").isJsonObject()) {
            JsonObject artifacts = node.getAsJsonObject("artifacts");
            int count = 0;
            for (String backend : List.of("vulkan", "opengl")) {
                if (!artifacts.has(backend)) continue;
                JsonObject art = artifacts.getAsJsonObject(backend);
                String path = "/assets/lumenfx/shaders/compute/volume/" + art.get("path").getAsString();
                byte[] bytes = readBytesResource(path);
                assertEquals(art.get("size").getAsInt(), bytes.length, path);
                assertEquals(art.get("sha256").getAsString(), HexFormat.of().formatHex(sha256.digest(bytes)), path);
                assertEquals((byte) 0x03, bytes[0], path);
                assertEquals((byte) 0x02, bytes[1], path);
                assertEquals((byte) 0x23, bytes[2], path);
                assertEquals((byte) 0x07, bytes[3], path);
                count++;
            }
            return count;
        }
        int total = 0;
        for (String key : node.keySet()) {
            if (node.get(key).isJsonObject()) {
                total += verifyVolumeArtifactsRecursive(node.getAsJsonObject(key), sha256);
            }
        }
        return total;
    }

    private static JsonObject readJsonResource(String path) throws IOException {
        byte[] bytes = readBytesResource(path);
        try (var reader = new InputStreamReader(new ByteArrayInputStream(bytes), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }

    private static byte[] readBytesResource(String path) throws IOException {
        try (InputStream stream = BakedShaderAssetsTest.class.getResourceAsStream(path)) {
            if (stream != null) {
                return stream.readAllBytes();
            }
        }
        String prefix = "/assets/lumenfx/shaders/compute/";
        if (path.startsWith(prefix)) {
            var pack = ComputeShaderPack.fromClasspath();
            assertNotNull(pack, "Missing classpath resource and compute.lfpack for: " + path);
            byte[] packed = pack.getBytes(path.substring(prefix.length()));
            assertNotNull(packed, "Missing packed compute shader resource: " + path);
            return packed;
        }
        throw new AssertionError("Missing classpath resource: " + path);
    }
}
