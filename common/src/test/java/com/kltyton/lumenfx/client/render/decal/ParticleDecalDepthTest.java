package com.kltyton.lumenfx.client.render.decal;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ParticleDecalDepthTest {
    private static final LumenShaderSource SHADERS = (id, stage) -> stage == LumenShaderType.FRAGMENT
            ? "#version 330\nout vec4 color;\nvoid main(){color=vec4(1.0);}\n" : "vertex";

    private static LumenRenderPipeline base(String vertex, String fragment) {
        return LumenRenderPipeline.builder().withLocation(LumenFx.id("test/" + vertex))
                .withVertexShader(LumenFx.id("core/" + vertex)).withFragmentShader(LumenFx.id(fragment)).build();
    }

    @Test
    void cachesExactGeometryAndReceptionWithoutExpandingCombinations() {
        var sprite = base("instance_sprite", "test/shared");
        var mesh = base("niagara_gpu_mesh", "test/shared");
        var compiled = new ArrayList<LumenRenderPipeline>();
        var depth = new ParticleDecalDepth((pipeline, shaders) -> {
            compiled.add(pipeline);
            assertEquals("vertex", shaders.get(pipeline.getVertexShader(), LumenShaderType.VERTEX));
            var source = shaders.get(pipeline.getFragmentShader(), LumenShaderType.FRAGMENT);
            assertNotNull(source);
            assertTrue(source.contains("#define main lfxDecalReceiverMain"));
            assertTrue(source.contains("lfxDecalReceiverMain();"));
            assertEquals(0, pipeline.getColorTargetStates()[0].writeMask());
            assertEquals(LumenGpuFormat.RGBA32_FLOAT, pipeline.getColorTargetStates()[1].format());
            assertEquals(LumenGpuFormat.RGBA16_FLOAT, pipeline.getColorTargetStates()[2].format());
            return true;
        }, 8, Long.MAX_VALUE, Set.of());
        var plan = new ParticleDecalDepth.Warmup();
        plan.add(sprite, true);
        plan.add(sprite, true);
        plan.add(mesh, false);
        var stats = depth.prewarm(plan, SHADERS);
        assertEquals(2, stats.created());
        assertEquals(0, stats.failed());
        assertEquals(0, stats.deferred());
        assertTrue(stats.elapsedNs() >= stats.compileNs());
        assertSame(compiled.get(0), depth.pipeline(sprite, true, SHADERS, false));
        assertSame(compiled.get(1), depth.pipeline(mesh, false, SHADERS, false));
        assertEquals("16392", compiled.get(0).getShaderDefines().values().get("LFX_PARTICLE_DECAL_RECEIVER"));
        assertEquals("16384", compiled.get(1).getShaderDefines().values().get("LFX_PARTICLE_DECAL_RECEIVER"));
        assertEquals(2, depth.prewarm(plan, SHADERS).hits());
        assertEquals(2, compiled.size());
        assertNotSame(compiled.get(0), depth.pipeline(sprite, false, SHADERS, false));
        assertEquals(3, compiled.size());
    }

    @Test
    void prioritizesObservedMaterialsAndSharesTheBudgetUntilInvalidation() {
        var first = base("instance_ribbon", "test/other");
        var hot = base("instance_mesh", "test/hot");
        var plan = new ParticleDecalDepth.Warmup();
        plan.add(first, false);
        plan.add(hot, true);
        var compiled = new ArrayList<LumenRenderPipeline>();
        var depth = new ParticleDecalDepth((pipeline, shaders) -> compiled.add(pipeline),
                1, Long.MAX_VALUE, Set.of("lumenfx:test/hot", "lumenfx:test/absent"));
        assertEquals(1, depth.prewarm(plan, SHADERS).deferred());
        assertEquals(hot.getVertexShader(), compiled.get(0).getVertexShader());
        var second = depth.prewarm(plan, SHADERS);
        assertEquals(1, second.hits());
        assertEquals(1, second.deferred());
        assertEquals(0, second.created());
        assertEquals(0L, second.compileNs());
        assertSame(compiled.get(0), depth.pipeline(hot, true, SHADERS, false));
        var cold = depth.pipeline(first, false, SHADERS, false);
        assertSame(cold, depth.pipeline(first, false, SHADERS, false));
        assertEquals(2, compiled.size());
        depth.close();
        assertEquals(1, depth.prewarm(plan, SHADERS).created());
        assertNotSame(compiled.get(0), depth.pipeline(hot, true, SHADERS, false));
        assertEquals(3, compiled.size());
    }

    @Test
    void zeroTimeBudgetNeverBlocksAnActualDraw() {
        var base = base("niagara_gpu_sprite", "test/cold");
        var plan = new ParticleDecalDepth.Warmup();
        plan.add(base, true);
        var depth = new ParticleDecalDepth((pipeline, shaders) -> true, 4, 0L, Set.of());
        assertEquals(1, depth.prewarm(plan, SHADERS).deferred());
        assertNotNull(depth.pipeline(base, true, SHADERS, false));
        assertEquals(1, depth.prewarm(plan, SHADERS).hits());
    }

    @Test
    void declaredPrioritiesMergeWithPropertyPriorityAndRespectBudget() {
        var cold = base("instance_mesh", "test/cold_a");
        var modHot = base("instance_mesh", "test/mod_hot");
        var propHot = base("instance_mesh", "test/prop_hot");
        var plan = new ParticleDecalDepth.Warmup();
        plan.add(cold, true);
        plan.add(modHot, true);
        plan.add(propHot, true);

        var compiled = new ArrayList<LumenRenderPipeline>();
        var depth = new ParticleDecalDepth((pipeline, shaders) -> compiled.add(pipeline),
                2, Long.MAX_VALUE, Set.of("lumenfx:test/prop_hot"));
        var stats = depth.prewarm(plan, SHADERS, java.util.List.of("lumenfx:test/mod_hot", "lumenfx:test/prop_hot"));
        assertEquals(2, stats.created());
        assertEquals(1, stats.deferred());
        assertSame(compiled.get(0), depth.pipeline(propHot, true, SHADERS, false));
        assertSame(compiled.get(1), depth.pipeline(modHot, true, SHADERS, false));
        assertNotNull(depth.pipeline(cold, true, SHADERS, false));
    }

    @Test
    void slicedReceiverOrderAndSharedLimitsMatchTheSynchronousPath() {
        var cold = base("instance_mesh", "test/cold");
        var mod = base("instance_sprite", "test/mod");
        var property = base("niagara_gpu_mesh", "test/property");
        var warmup = new ParticleDecalDepth.Warmup();
        warmup.add(cold, true);
        warmup.add(mod, false);
        warmup.add(property, true);
        warmup.add(mod, false);
        var order = new ArrayList<LumenRenderPipeline>();
        var depth = new ParticleDecalDepth((pipeline, shaders) -> order.add(pipeline),
                2, Long.MAX_VALUE, Set.of("lumenfx:test/property"));
        var tasks = new ArrayList<Runnable>();
        var reports = new ArrayList<ParticleDecalDepth.Stats>();
        depth.enqueuePrewarm(warmup, SHADERS, java.util.List.of("lumenfx:test/mod"), tasks::add, reports::add);
        assertEquals(3, tasks.size());
        assertTrue(order.isEmpty());
        tasks.forEach(Runnable::run);
        assertEquals(2, order.size());
        assertSame(order.get(0), depth.pipeline(property, true, SHADERS, false));
        assertSame(order.get(1), depth.pipeline(mod, false, SHADERS, false));
        assertEquals(1, reports.get(2).deferred());
        var full = depth.prewarm(warmup, SHADERS);
        assertEquals(0, full.created());
        assertEquals(2, full.hits());
        assertEquals(1, full.deferred());
        depth.close();
        assertEquals(2, depth.prewarm(warmup, SHADERS).created());
    }

    @Test
    void preparedMeshVariantsLeadWithinTheirPriorityTierOnly() {
        var property = base("prop", "test/prop");
        var propUnprepared = base("prop_external", "test/prop");
        var mesh = base("mesh", "test/hot");
        var meshUnprepared = base("mesh_external", "test/hot");
        var sharedGpu = base("gpu_sprite", "test/shared");
        var sharedCpu = base("cpu_sprite", "test/shared");
        var cold = base("cold", "test/cold");
        var coldUnprepared = base("cold_external", "test/cold");
        var last = base("last", "test/last");
        var plan = new ParticleDecalDepth.Warmup();
        plan.add(cold, false);
        plan.addUnpreparedMesh(coldUnprepared, false);
        plan.add(last, false);
        plan.add(mesh, false);
        plan.addUnpreparedMesh(meshUnprepared, false);
        plan.addUnpreparedMesh(meshUnprepared, false);
        plan.add(sharedGpu, true);
        plan.add(sharedCpu, true);
        plan.add(property, true);
        plan.addUnpreparedMesh(propUnprepared, true);
        var declared = java.util.List.of("lumenfx:test/hot", "lumenfx:test/shared", "lumenfx:test/prop");
        var expected = java.util.List.of(property, propUnprepared, mesh, sharedGpu, sharedCpu, meshUnprepared,
                cold, last, coldUnprepared);
        var compiled = new ArrayList<LumenRenderPipeline>();
        var depth = new ParticleDecalDepth((pipeline, shaders) -> compiled.add(pipeline),
                8, Long.MAX_VALUE, Set.of("lumenfx:test/prop"));
        var sync = depth.prewarm(plan, SHADERS, declared);
        assertEquals(8, sync.created());
        assertEquals(1, sync.deferred());
        assertEquals(expected.subList(0, 8).stream().map(LumenRenderPipeline::getVertexShader).toList(),
                compiled.stream().map(LumenRenderPipeline::getVertexShader).toList());
        assertNotNull(depth.pipeline(coldUnprepared, false, SHADERS));
        assertEquals(9, depth.prewarm(plan, SHADERS, declared).hits());

        depth.close();
        compiled.clear();
        var jobs = new ArrayList<Runnable>();
        var reports = new ArrayList<ParticleDecalDepth.Stats>();
        depth.enqueuePrewarm(plan, SHADERS, declared, jobs::add, reports::add);
        assertEquals(9, jobs.size());
        jobs.forEach(Runnable::run);
        assertEquals(expected.subList(0, 8).stream().map(LumenRenderPipeline::getVertexShader).toList(),
                compiled.stream().map(LumenRenderPipeline::getVertexShader).toList());
        assertEquals(1, reports.stream().mapToInt(ParticleDecalDepth.Stats::deferred).sum());
        var repeat = depth.prewarm(plan, SHADERS, declared);
        assertEquals(8, repeat.hits());
        assertEquals(1, repeat.deferred());
    }

    @Test
    void aDirectUseOfTheSameStatePromotesOnlyItsOwnReceptionMode() {
        var shared = base("mesh", "test/shared");
        var other = base("other", "test/other");
        var plan = new ParticleDecalDepth.Warmup();
        plan.addUnpreparedMesh(shared, false);
        plan.addUnpreparedMesh(shared, true);
        plan.add(shared, true);
        plan.addUnpreparedMesh(shared, true);
        plan.add(other, false);
        var compiled = new ArrayList<LumenRenderPipeline>();
        var depth = new ParticleDecalDepth((pipeline, shaders) -> compiled.add(pipeline),
                2, Long.MAX_VALUE, Set.of());
        assertEquals(1, depth.prewarm(plan, SHADERS).deferred());
        assertSame(compiled.get(0), depth.pipeline(shared, true, SHADERS));
        assertSame(compiled.get(1), depth.pipeline(other, false, SHADERS));
        assertNotSame(compiled.get(0), depth.pipeline(shared, false, SHADERS));
        assertEquals(3, compiled.size());
    }

    @Test
    void failedPrecompileNeverPoisonsTheCacheOrHidesDrawFailure() {
        var base = base("instance_mesh", "test/retry");
        var plan = new ParticleDecalDepth.Warmup();
        plan.add(base, false);
        var calls = new AtomicInteger();
        var depth = new ParticleDecalDepth((pipeline, shaders) -> calls.incrementAndGet() == 3,
                1, Long.MAX_VALUE, Set.of());
        var stats = depth.prewarm(plan, SHADERS);
        assertEquals(1, stats.failed());
        assertEquals(0, stats.created());
        assertThrows(IllegalStateException.class, () -> depth.pipeline(base, false, SHADERS, false));
        var retried = depth.pipeline(base, false, SHADERS, false);
        assertSame(retried, depth.pipeline(base, false, SHADERS, false));
        assertEquals(3, calls.get());
    }
}
