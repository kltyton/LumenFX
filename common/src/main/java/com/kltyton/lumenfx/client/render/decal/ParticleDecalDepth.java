package com.kltyton.lumenfx.client.render.decal;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.diagnostic.MaterialTrace;
import com.kltyton.lumenfx.client.render.scene.surface.NativeMaterialResponse;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture.Surfaces;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.client.resource.PrewarmPriorityRegistry;
import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** Composes a native decal projection depth from real world coverage and opaque particle geometry. */
public final class ParticleDecalDepth implements AutoCloseable {
    private static final Logger LOGGER = LogUtils.getLogger();
    private record Variant(LumenRenderPipeline base, boolean receivesDecals) { }
    private static final AtomicLong NEXT = new AtomicLong();
    @FunctionalInterface
    interface Compiler {
        boolean compile(LumenRenderPipeline pipeline, LumenShaderSource shaders);
    }

    /** Collect only the actual HDR base states selected by the emitter dispatch. */
    public static final class Warmup {
        private final Set<Variant> candidates = new LinkedHashSet<>();
        private final Set<Variant> unpreparedMeshes = new LinkedHashSet<>();

        public void add(LumenRenderPipeline base, boolean receivesDecals) {
            var variant = new Variant(base, receivesDecals);
            candidates.add(variant);
            unpreparedMeshes.remove(variant);
        }

        /** A second GPUScene layout for external frames without the collector's compaction output. */
        public void addUnpreparedMesh(LumenRenderPipeline base, boolean receivesDecals) {
            var variant = new Variant(base, receivesDecals);
            if (candidates.add(variant)) unpreparedMeshes.add(variant);
        }
    }

    public record Stats(int created, int hits, int failed, int deferred, long compileNs, long elapsedNs) { }

    private final Compiler compiler;
    private final int limit;
    private final long budgetNs;
    private final Set<String> priority;
    private int attempts;
    private long spentNs, compileNs;
    private final Map<Variant, LumenRenderPipeline> pipelines = new HashMap<>();
    private @Nullable LumenTextureTarget geometry;
    private @Nullable OwnedColorTarget mask;

    public ParticleDecalDepth() {
        this((pipeline, shaders) -> LumenGpu.getDevice().precompilePipeline(pipeline, shaders).isValid(),
                Integer.getInteger("lumenfx.prewarm.decalDepth.limit", 128),
                TimeUnit.MILLISECONDS.toNanos(Long.getLong("lumenfx.prewarm.decalDepth.budgetMs", 5000L)),
                PrewarmPriorityRegistry.parsePropertyList(System.getProperty("lumenfx.prewarm.decalDepth.priority", "")));
    }

    ParticleDecalDepth(Compiler compiler, int limit, long budgetNs, Set<String> priority) {
        this.compiler = compiler;
        this.limit = Math.max(0, limit);
        this.budgetNs = Math.max(0L, budgetNs);
        this.priority = priority == null ? Set.of() : new LinkedHashSet<>(priority);
    }

    /** Limits are shared across full and targeted warmups until renderer invalidation.
     * A synchronous backend call already in progress cannot be interrupted. */
    public Stats prewarm(Warmup warmup, LumenShaderSource shaders) {
        return prewarm(warmup, shaders, Set.of());
    }

    /**
     * Prewarms receiver depth variants honoring both optional JVM property priorities and
     * merged per-namespace mod priorities while strictly respecting shared count and time budgets.
     */
    public Stats prewarm(Warmup warmup, LumenShaderSource shaders, Collection<String> declaredPriority) {
        long start = System.nanoTime(), previousCompileNs = compileNs;
        int created = 0, hits = 0, failed = 0, deferred = 0;
        var ordered = orderCandidates(warmup, declaredPriority);
        for (var variant : ordered) {
            if (pipelines.containsKey(variant)) {
                hits++;
                continue;
            }
            if (attempts >= limit || System.nanoTime() - start >= budgetNs - spentNs) {
                deferred++;
                continue;
            }
            attempts++;
            try {
                pipelines.put(variant, create(variant, shaders, true));
                created++;
            } catch (RuntimeException failure) {
                failed++;
                LOGGER.warn("Failed to prewarm decal depth for {} (base={}, receivesDecals={}), will retry on draw",
                        variant.base().getFragmentShader(), variant.base().getLocation(), variant.receivesDecals(), failure);
            }
        }
        long elapsedNs = System.nanoTime() - start;
        spentNs += elapsedNs;
        return new Stats(created, hits, failed, deferred, compileNs - previousCompileNs, elapsedNs);
    }

    private Set<Variant> orderCandidates(Warmup warmup, Collection<String> declaredPriority) {
        var ordered = new LinkedHashSet<Variant>(warmup.candidates.size());
        if (!priority.isEmpty() || (declaredPriority != null && !declaredPriority.isEmpty())) {
            var priorityOrder = new LinkedHashSet<String>(priority);
            if (declaredPriority != null) priorityOrder.addAll(declaredPriority);
            var byShader = new HashMap<String, List<Variant>>();
            for (var variant : warmup.candidates) {
                String shader = variant.base().getFragmentShader().toString();
                if (priorityOrder.contains(shader)) {
                    byShader.computeIfAbsent(shader, ignored -> new ArrayList<>(2)).add(variant);
                }
            }
            // Explicit JVM overrides retain their complete order. Within each subsequent tier,
            // cover the collector's actual draws before reserving capacity for external mesh layouts.
            var unprepared = new ArrayList<Variant>();
            for (String shader : priorityOrder) {
                var matched = byShader.get(shader);
                if (matched == null) continue;
                for (var variant : matched) {
                    if (!priority.contains(shader) && warmup.unpreparedMeshes.contains(variant)) unprepared.add(variant);
                    else ordered.add(variant);
                }
            }
            ordered.addAll(unprepared);
        }
        for (var variant : warmup.candidates) {
            if (!warmup.unpreparedMeshes.contains(variant)) ordered.add(variant);
        }
        ordered.addAll(warmup.unpreparedMeshes);
        return ordered;
    }

    /** Sort the complete receiver set once. Each slice charges only active work to the shared budget. */
    public void enqueuePrewarm(Warmup warmup, LumenShaderSource shaders, Collection<String> priority,
                               Consumer<Runnable> enqueue, Consumer<Stats> report) {
        for (var variant : orderCandidates(warmup, priority)) {
            var step = new Warmup();
            step.candidates.add(variant);
            enqueue.accept(() -> report.accept(prewarm(step, shaders)));
        }
    }

    public int prewarm(int width, int height) {
        LumenGpu.assertOnRenderThread();
        if (LumenGpu.tryGetDevice() == null || width <= 0 || height <= 0) return 0;
        if (geometry == null || geometry.width != width || geometry.height != height
                || mask == null || mask.width != width || mask.height != height) {
            resize(width, height);
            return 1;
        }
        return 0;
    }

    public LumenRenderPassDescriptor begin(LumenCommandEncoder encoder, LumenRenderTarget scene, Surfaces surfaces) {
        if (geometry == null || geometry.width != scene.width || geometry.height != scene.height) resize(scene.width, scene.height);
        var position = Objects.requireNonNull(geometry);
        var coverage = Objects.requireNonNull(mask);
        position.copyDepthFrom(scene);
        encoder.copyTextureToTexture(surfaces.positionDepth().texture(), position.getColorTexture(), 0, 0, 0, 0, 0, scene.width, scene.height);
        var response = Objects.requireNonNull(surfaces.materialResponse(), "Native decals require the world coverage mask");
        encoder.copyTextureToTexture(response.base().texture(), coverage.getColorTexture(), 0, 0, 0, 0, 0, scene.width, scene.height);
        return descriptor(scene);
    }

    public LumenRenderPassDescriptor descriptor(LumenRenderTarget scene) {
        var position = Objects.requireNonNull(geometry);
        var coverage = Objects.requireNonNull(mask);
        return LumenRenderPassDescriptor.create(() -> "LumenFX particle decal receiver depth")
                .withColorAttachment(scene.getColorTextureView()).withColorAttachment(position.getColorTextureView())
                .withColorAttachment(coverage.getColorTextureView()).withDepthAttachment(Objects.requireNonNull(position.getDepthTextureView()))
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, scene.width, scene.height));
    }

    public Surfaces projection(Surfaces world) {
        var response = Objects.requireNonNull(world.materialResponse());
        return new Surfaces(world.albedo(), world.normalAmbient(), Objects.requireNonNull(geometry).getColorTextureView(),
                world.width(), world.height(), new NativeMaterialResponse(Objects.requireNonNull(mask).getColorTextureView(),
                response.zero(), response.unit()));
    }

    public LumenRenderTarget depthTarget() { return Objects.requireNonNull(geometry); }

    public LumenRenderPipeline pipeline(LumenRenderPipeline base, boolean receivesDecals, LumenShaderSource shaders) {
        return pipeline(base, receivesDecals, shaders, false);
    }

    public LumenRenderPipeline pipeline(LumenRenderPipeline base, boolean receivesDecals, LumenShaderSource shaders,
                                        boolean prewarming) {
        var variant = new Variant(base, receivesDecals);
        var cached = pipelines.get(variant);
        if (cached != null) {
            if (MaterialTrace.ENABLED && !prewarming) MaterialTrace.depthHit(base.getFragmentShader());
            return cached;
        }
        var result = create(variant, shaders, prewarming);
        pipelines.put(variant, result);
        return result;
    }

    private LumenRenderPipeline create(Variant variant, LumenShaderSource shaders, boolean prewarming) {
        long start = System.nanoTime();
        var base = variant.base();
        var id = LumenFx.id("pipeline/particle_decal_depth/" + NEXT.getAndIncrement());
        var pipeline = base.toBuilder().withLocation(id).withFragmentShader(id)
                .withColorTargetState(0, new LumenColorTargetState(Optional.empty(), base.getColorTargetStates()[0].format(), 0))
                .withColorTargetState(1, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA32_FLOAT, LumenColorTargetState.WRITE_ALL))
                .withColorTargetState(2, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA16_FLOAT, LumenColorTargetState.WRITE_ALL))
                .withShaderDefine("LFX_PARTICLE_DECAL_RECEIVER", variant.receivesDecals() ? 16392 : 16384)
                .build();
        String original = Objects.requireNonNull(shaders.get(base.getFragmentShader(), LumenShaderType.FRAGMENT));
        int insertion = GlslSourceScanner.header(original).insertionIndex();
        String source = original.substring(0, insertion) + """

                layout(location=1) out vec4 lfxDecalReceiverDepth;
                layout(location=2) out vec4 lfxDecalReceiverMask;
                #define main lfxDecalReceiverMain
                """ + original.substring(insertion) + """

                #undef main
                void main() {
                    lfxDecalReceiverMain();
                    float depth = gl_FragCoord.z;
                #if LFX_MATERIAL_WRITES_DEPTH
                    depth = lfxMaterialDeviceZ;
                #elif LFX_NANITE_MATERIAL
                    depth = lfxNaniteGeometry.deviceDepth;
                #endif
                    lfxDecalReceiverDepth = vec4(0.0, 0.0, float(LFX_PARTICLE_DECAL_RECEIVER), depth);
                    lfxDecalReceiverMask = vec4(0.0, 0.0, 0.0, 1.0);
                }
                """;
        LumenShaderSource sourceSet = (shader, stage) ->
                shader.equals(id) && stage == LumenShaderType.FRAGMENT ? source : shaders.get(shader, stage);
        long compileStart = System.nanoTime();
        long compileEnd;
        boolean valid;
        try {
            valid = compiler.compile(pipeline, sourceSet);
        } finally {
            compileEnd = System.nanoTime();
            compileNs += compileEnd - compileStart;
        }
        if (!valid)
            throw new IllegalStateException("Particle decal receiver depth pipeline failed to compile: " + base.getLocation());
        if (MaterialTrace.ENABLED) MaterialTrace.depthCreated(base.getFragmentShader(), base.getLocation(), id,
                variant.receivesDecals(), prewarming, start, compileStart, compileEnd);
        return pipeline;
    }

    private void resize(int width, int height) {
        var nextMask = new OwnedColorTarget("LumenFX particle decal receiver mask", width, height, LumenGpuFormat.RGBA16_FLOAT);
        LumenTextureTarget next;
        try { next = new LumenTextureTarget("LumenFX particle decal receiver geometry", width, height, true, LumenGpuFormat.RGBA32_FLOAT); }
        catch (RuntimeException | Error failure) { nextMask.closeOnFailure(failure); throw failure; }
        releaseTargets();
        geometry = next;
        mask = nextMask;
    }

    private void releaseTargets() {
        if (geometry != null) { geometry.destroyBuffers(); geometry = null; }
        if (mask != null) { mask.close(); mask = null; }
    }

    @Override public void close() {
        releaseTargets();
        pipelines.clear();
        attempts = 0;
        spentNs = compileNs = 0;
    }
}
