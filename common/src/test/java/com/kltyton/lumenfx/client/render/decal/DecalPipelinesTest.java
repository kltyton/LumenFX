package com.kltyton.lumenfx.client.render.decal;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.texture.NativeColorFormats;
import com.kltyton.lumenfx.client.resource.texture.TextureStorageFormat;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureStorage;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.effect.render.MaterialFog;
import com.kltyton.lumenfx.effect.render.TranslucencyPass;
import com.kltyton.lumenfx.effect.render.decal.DecalMaterialSettings;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DecalPipelinesTest {
    private static MaterialDefinition decalMaterial(String path, int outputs, DecalMaterialSettings.Blend blend) {
        return new MaterialDefinition(
                Identifier.fromNamespaceAndPath("testmod", path),
                Map.of("Sampler0", Identifier.fromNamespaceAndPath("testmod", "textures/decal.png")),
                MaterialDefinition.Blend.ALPHA,
                MaterialDepth.legacy(false, false),
                false,
                new float[] { 0f, 0f, 0f, 0f },
                RenderSettings.STANDARD,
                MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF,
                0,
                false,
                false,
                false,
                false,
                "",
                false,
                false,
                new DecalMaterialSettings(outputs, blend));
    }

    @Test
    void prewarmsExactRuntimeKeysAndAttachmentsAcrossAllThreeDecalStages() {
        int allOutputs = DecalMaterialSettings.BASE_COLOR | DecalMaterialSettings.NORMAL
                | DecalMaterialSettings.MATERIAL | DecalMaterialSettings.EMISSIVE
                | DecalMaterialSettings.AMBIENT_OCCLUSION;
        var mat = decalMaterial("lumenfx/decal_full", allOutputs, DecalMaterialSettings.Blend.TRANSLUCENT);
        var compiled = new ArrayList<LumenRenderPipeline>();
        var pipelines = new DecalPipelines(compiled::add, 8, Long.MAX_VALUE, Set.of());

        var warmup = new DecalPipelines.Warmup();
        warmup.add(mat, LumenGpuFormat.RGBA16_FLOAT, true, false, false, false);
        warmup.add(mat, LumenGpuFormat.RGBA16_FLOAT, true, false, false, false); // duplicate ignored
        var stats = pipelines.prewarm(warmup);

        assertEquals(3, stats.created());
        assertEquals(0, stats.hits());
        assertEquals(0, stats.failed());
        assertEquals(0, stats.deferred());
        assertEquals(3, compiled.size());

        // Runtime get(...) must return the exact precompiled pipelines with zero cold rebuilds.
        var dbuffer = pipelines.get(mat, DecalPipelines.Stage.DBUFFER, LumenGpuFormat.RGBA8_UNORM, true, false, false, false);
        var emissive = pipelines.get(mat, DecalPipelines.Stage.EMISSIVE, LumenGpuFormat.RGBA16_FLOAT, true, false, false, false);
        var ao = pipelines.get(mat, DecalPipelines.Stage.AMBIENT_OCCLUSION, LumenGpuFormat.R8_UNORM, true, false, false, false);

        assertSame(compiled.get(0), dbuffer);
        assertSame(compiled.get(1), emissive);
        assertSame(compiled.get(2), ao);

        // Verify exact attachment formats, depth-stencil, blend, write mask, and defines.
        assertNull(dbuffer.getDepthStencilState());
        assertEquals(3, dbuffer.getColorTargetStates().length);
        for (int i = 0; i < 3; i++) {
            assertEquals(LumenGpuFormat.RGBA8_UNORM, dbuffer.getColorTargetStates()[i].format());
            assertEquals(15, dbuffer.getColorTargetStates()[i].writeMask());
        }
        assertEquals("0", dbuffer.getShaderDefines().values().get("LFX_DECAL_STAGE"));
        assertTrue(dbuffer.getShaderDefines().flags().contains("LFX_DECAL_CAPTURED_SURFACE"));
        IntBuffer vkFormats = IntBuffer.allocate(3);
        NativeColorFormats.applyVulkan(dbuffer, vkFormats);
        assertEquals(new NativeTextureStorage(TextureStorageFormat.BGRA8, true).vkFormat(), vkFormats.get(0));
        assertEquals(new NativeTextureStorage(TextureStorageFormat.BGRA8, false).vkFormat(), vkFormats.get(1));
        assertEquals(new NativeTextureStorage(TextureStorageFormat.BGRA8, false).vkFormat(), vkFormats.get(2));

        assertEquals(1, emissive.getColorTargetStates().length);
        assertEquals(LumenGpuFormat.RGBA16_FLOAT, emissive.getColorTargetStates()[0].format());
        assertEquals(7, emissive.getColorTargetStates()[0].writeMask());
        assertEquals(new LumenBlendFunction(LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE, LumenBlendFactor.ZERO, LumenBlendFactor.ONE),
                emissive.getColorTargetStates()[0].blendFunction().orElseThrow());
        assertEquals("1", emissive.getShaderDefines().values().get("LFX_DECAL_STAGE"));

        assertEquals(1, ao.getColorTargetStates().length);
        assertEquals(LumenGpuFormat.R8_UNORM, ao.getColorTargetStates()[0].format());
        assertEquals(1, ao.getColorTargetStates()[0].writeMask());
        assertEquals(new LumenBlendFunction(LumenBlendFactor.DST_COLOR, LumenBlendFactor.ZERO, LumenBlendFactor.ZERO, LumenBlendFactor.ONE),
                ao.getColorTargetStates()[0].blendFunction().orElseThrow());
        assertEquals("2", ao.getShaderDefines().values().get("LFX_DECAL_STAGE"));

        // Second prewarm hits cache without recompiling.
        var second = pipelines.prewarm(warmup);
        assertEquals(0, second.created());
        assertEquals(3, second.hits());
        assertEquals(3, compiled.size());
    }

    @Test
    void respectsDeclaredPriorityBudgetAndOnDemandFallback() {
        var cold = decalMaterial("lumenfx/decal_cold", DecalMaterialSettings.BASE_COLOR, DecalMaterialSettings.Blend.TRANSLUCENT);
        var hot = decalMaterial("lumenfx/decal_hot", DecalMaterialSettings.BASE_COLOR | DecalMaterialSettings.EMISSIVE,
                DecalMaterialSettings.Blend.ALPHA_COMPOSITE);
        var warmup = new DecalPipelines.Warmup();
        warmup.add(cold, LumenGpuFormat.RGBA16_FLOAT, true, false, false, false);
        warmup.add(hot, LumenGpuFormat.RGBA16_FLOAT, true, false, false, false);

        var compiled = new ArrayList<LumenRenderPipeline>();
        var pipelines = new DecalPipelines(compiled::add, 2, Long.MAX_VALUE, Set.of());
        var stats = pipelines.prewarm(warmup, List.of("testmod:lumenfx/decal_hot"));

        assertEquals(2, stats.created());
        assertEquals(1, stats.deferred());
        assertEquals(Identifier.fromNamespaceAndPath("testmod", "lumenfx/decal_hot"), compiled.get(0).getFragmentShader());
        assertEquals(Identifier.fromNamespaceAndPath("testmod", "lumenfx/decal_hot"), compiled.get(1).getFragmentShader());

        // Deferred cold material still resolves cleanly on demand at draw time.
        var onDemand = pipelines.get(cold, DecalPipelines.Stage.DBUFFER, LumenGpuFormat.RGBA8_UNORM, true, false, false, false);
        assertSame(onDemand, pipelines.get(cold, DecalPipelines.Stage.DBUFFER, LumenGpuFormat.RGBA8_UNORM, true, false, false, false));

        // Clear resets budget and cache across reload.
        pipelines.clear();
        assertEquals(2, pipelines.prewarm(warmup, List.of("testmod:lumenfx/decal_hot")).created());
    }

    @Test
    void slicedDecalsUseTheGlobalPriorityOrderAndDoNotRepeatSuccessfulCompiles() {
        int outputs = DecalMaterialSettings.BASE_COLOR | DecalMaterialSettings.EMISSIVE;
        var cold = decalMaterial("cold", outputs, DecalMaterialSettings.Blend.TRANSLUCENT);
        var hot = decalMaterial("hot", outputs, DecalMaterialSettings.Blend.TRANSLUCENT);
        var warmup = new DecalPipelines.Warmup();
        warmup.add(cold, LumenGpuFormat.RGBA16_FLOAT, true, false, false, false);
        warmup.add(hot, LumenGpuFormat.RGBA16_FLOAT, true, false, false, false);
        var order = new ArrayList<LumenRenderPipeline>();
        var pipelines = new DecalPipelines(order::add, 2, Long.MAX_VALUE, Set.of());
        var tasks = new ArrayList<Runnable>();
        var reports = new ArrayList<DecalPipelines.Stats>();
        pipelines.enqueuePrewarm(warmup, List.of("testmod:hot"), tasks::add, reports::add);
        assertEquals(4, tasks.size());
        assertTrue(order.isEmpty());
        tasks.forEach(Runnable::run);
        assertEquals(2, order.size());
        assertEquals(hot.fragmentShader(), order.get(0).getFragmentShader());
        assertEquals(hot.fragmentShader(), order.get(1).getFragmentShader());
        assertEquals(2, reports.stream().mapToInt(DecalPipelines.Stats::deferred).sum());
        var full = pipelines.prewarm(warmup);
        assertEquals(0, full.created());
        assertEquals(2, full.hits());
        assertEquals(2, full.deferred());
        pipelines.clear();
        assertEquals(2, pipelines.prewarm(warmup).created());
    }

    @Test
    void normalReprojectionAppliesOnlyToDBufferStageAndFailedPrewarmDoesNotPoisonCache() {
        var mat = decalMaterial("lumenfx/decal_reproj",
                DecalMaterialSettings.BASE_COLOR | DecalMaterialSettings.EMISSIVE,
                DecalMaterialSettings.Blend.TRANSLUCENT);
        var warmup = new DecalPipelines.Warmup();
        warmup.add(mat, LumenGpuFormat.RGBA16_FLOAT, true, false, false, true);

        var calls = new AtomicInteger();
        var pipelines = new DecalPipelines(p -> calls.incrementAndGet() > 1, 4, Long.MAX_VALUE, Set.of());
        var stats = pipelines.prewarm(warmup);
        assertEquals(1, stats.failed());
        assertEquals(1, stats.created());

        // Failed DBuffer pipeline is not cached, so runtime get builds it fresh on demand.
        var dbuffer = pipelines.get(mat, DecalPipelines.Stage.DBUFFER, LumenGpuFormat.RGBA8_UNORM, true, false, false, true);
        assertTrue(dbuffer.getShaderDefines().flags().contains("LFX_DECAL_NORMAL_REPROJECTION"));
        var emissive = pipelines.get(mat, DecalPipelines.Stage.EMISSIVE, LumenGpuFormat.RGBA16_FLOAT, true, false, false, false);
        assertFalse(emissive.getShaderDefines().flags().contains("LFX_DECAL_NORMAL_REPROJECTION"));
        assertEquals(LumenFx.id("core/particle_decal"), dbuffer.getVertexShader());
    }
}
