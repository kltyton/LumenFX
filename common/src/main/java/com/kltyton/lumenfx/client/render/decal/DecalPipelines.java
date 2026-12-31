package com.kltyton.lumenfx.client.render.decal;

import com.kltyton.lumenfx.client.render.diagnostic.MaterialTrace;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.texture.NativeColorFormats;
import com.kltyton.lumenfx.client.render.texture.SpecularProfileBindings;
import com.kltyton.lumenfx.client.render.texture.virtual.MaterialVirtualTextureBindings;
import com.kltyton.lumenfx.client.resource.PrewarmPriorityRegistry;
import com.kltyton.lumenfx.client.resource.texture.TextureStorageFormat;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureStorage;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.render.decal.DecalMaterialSettings;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.client.render.scene.atmosphere.AtmosphereMaterialTextures;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.mojang.logging.LogUtils;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;

/** Source DBuffer, emissive and AO stages retain their distinct channel masks and blending. */
public final class DecalPipelines {
    private static final Logger LOGGER = LogUtils.getLogger();
    public enum Stage { DBUFFER, EMISSIVE, AMBIENT_OCCLUSION }
    private record Key(MaterialDefinition material, Stage stage, LumenGpuFormat format, boolean capturedSurface,
                       boolean customDepth, boolean customStencil, boolean normalReprojection) { }

    @FunctionalInterface
    interface Compiler {
        boolean compile(LumenRenderPipeline pipeline);
    }

    /** Collects the active DBuffer, emissive and AO stage keys matching {@link ParticleDecalRenderer} draws. */
    public static final class Warmup {
        private final Set<Key> candidates = new LinkedHashSet<>();

        public void add(MaterialDefinition material, LumenGpuFormat emissiveFormat, boolean capturedSurface,
                        boolean customDepth, boolean customStencil, boolean normalReprojection) {
            if (material == null) return;
            DecalMaterialSettings settings = material.decalSettings();
            if (settings == null) return;
            MaterialDefinition program = material.programDefinition();
            if (settings.writesDBuffer()) {
                candidates.add(new Key(program, Stage.DBUFFER, LumenGpuFormat.RGBA8_UNORM, capturedSurface,
                        customDepth, customStencil, normalReprojection));
            }
            if (settings.writes(DecalMaterialSettings.EMISSIVE)) {
                candidates.add(new Key(program, Stage.EMISSIVE, emissiveFormat, capturedSurface,
                        customDepth, customStencil, false));
            }
            if (settings.writes(DecalMaterialSettings.AMBIENT_OCCLUSION)) {
                candidates.add(new Key(program, Stage.AMBIENT_OCCLUSION, LumenGpuFormat.R8_UNORM, capturedSurface,
                        customDepth, customStencil, false));
            }
        }

        public boolean isEmpty() {
            return candidates.isEmpty();
        }
    }

    public record Stats(int created, int hits, int failed, int deferred, long compileNs, long elapsedNs) { }

    private static final AtomicLong NEXT = new AtomicLong();
    private final Compiler compiler;
    private final int limit;
    private final long budgetNs;
    private final Set<String> propertyPriority;
    private int attempts;
    private long spentNs, compileNs;
    private final Map<Key, LumenRenderPipeline> pipelines = new HashMap<>();

    public DecalPipelines() {
        this(pipeline -> LumenGpu.getDevice().precompilePipeline(pipeline).isValid(),
                Integer.getInteger("lumenfx.prewarm.decal.limit", 128),
                TimeUnit.MILLISECONDS.toNanos(Long.getLong("lumenfx.prewarm.decal.budgetMs", 5000L)),
                PrewarmPriorityRegistry.parsePropertyList(System.getProperty("lumenfx.prewarm.decal.priority", "")));
    }

    DecalPipelines(Compiler compiler, int limit, long budgetNs, Set<String> propertyPriority) {
        this.compiler = Objects.requireNonNull(compiler);
        this.limit = Math.max(0, limit);
        this.budgetNs = Math.max(0L, budgetNs);
        this.propertyPriority = propertyPriority == null ? Set.of() : new LinkedHashSet<>(propertyPriority);
    }

    public Stats prewarm(Warmup warmup) {
        return prewarm(warmup, Set.of());
    }

    /**
     * Precompiles decal stage pipelines within shared count and wall-clock budgets until {@link #clear()}.
     * Unwarmed or failed entries remain eligible for on-demand creation during {@link #get}.
     */
    public Stats prewarm(Warmup warmup, Collection<String> declaredPriority) {
        long start = System.nanoTime(), previousCompileNs = compileNs;
        int created = 0, hits = 0, failed = 0, deferred = 0;
        var ordered = orderCandidates(warmup.candidates, propertyPriority, declaredPriority);
        for (var key : ordered) {
            if (pipelines.containsKey(key)) {
                hits++;
                continue;
            }
            if (attempts >= limit || System.nanoTime() - start >= budgetNs - spentNs) {
                deferred++;
                continue;
            }
            attempts++;
            long compileStart = 0L;
            try {
                LumenRenderPipeline pipeline = create(key);
                compileStart = System.nanoTime();
                boolean valid;
                try {
                    valid = compiler.compile(pipeline);
                } finally {
                    long compileEnd = System.nanoTime();
                    compileNs += compileEnd - compileStart;
                    if (MaterialTrace.ENABLED) {
                        MaterialTrace.finish("decal.precompile", key.material().fragmentShader(), compileStart);
                    }
                }
                if (!valid) {
                    throw new IllegalStateException("Decal pipeline failed to precompile: " + pipeline.getLocation());
                }
                pipelines.put(key, pipeline);
                created++;
            } catch (RuntimeException failure) {
                failed++;
                LOGGER.warn("Failed to prewarm decal {} pipeline for {}, will retry on draw",
                        key.stage(), key.material().fragmentShader(), failure);
            }
        }
        long elapsedNs = System.nanoTime() - start;
        spentNs += elapsedNs;
        return new Stats(created, hits, failed, deferred, compileNs - previousCompileNs, elapsedNs);
    }

    /** Preserve global declaration priority, and share the same limits and cache with ordinary prewarm. */
    void enqueuePrewarm(Warmup warmup, Collection<String> priority,
                        Consumer<Runnable> enqueue, Consumer<Stats> report) {
        for (var key : orderCandidates(warmup.candidates, propertyPriority, priority)) {
            var step = new Warmup();
            step.candidates.add(key);
            enqueue.accept(() -> report.accept(prewarm(step)));
        }
    }

    private static LinkedHashSet<Key> orderCandidates(Set<Key> candidates,
                                                      Set<String> propertyPriority,
                                                      Collection<String> declaredPriority) {
        var ordered = new LinkedHashSet<Key>(candidates.size());
        if (!propertyPriority.isEmpty() || (declaredPriority != null && !declaredPriority.isEmpty())) {
            var priorityOrder = new LinkedHashSet<String>(propertyPriority);
            if (declaredPriority != null) priorityOrder.addAll(declaredPriority);
            var byShader = new HashMap<String, java.util.List<Key>>();
            for (var key : candidates) {
                String shader = key.material().fragmentShader().toString();
                if (priorityOrder.contains(shader)) {
                    byShader.computeIfAbsent(shader, ignored -> new java.util.ArrayList<>(3)).add(key);
                }
            }
            for (String shader : priorityOrder) {
                var matched = byShader.get(shader);
                if (matched != null) ordered.addAll(matched);
            }
        }
        ordered.addAll(candidates);
        return ordered;
    }

    public LumenRenderPipeline get(MaterialDefinition material, Stage stage, LumenGpuFormat format) {
        return get(material, stage, format, false);
    }

    public LumenRenderPipeline get(MaterialDefinition material, Stage stage, LumenGpuFormat format, boolean capturedSurface) {
        return get(material, stage, format, capturedSurface, false, false);
    }

    public LumenRenderPipeline get(MaterialDefinition material, Stage stage, LumenGpuFormat format, boolean capturedSurface,
                              boolean customDepth, boolean customStencil) {
        return get(material, stage, format, capturedSurface, customDepth, customStencil, false);
    }

    public LumenRenderPipeline get(MaterialDefinition material, Stage stage, LumenGpuFormat format, boolean capturedSurface,
                              boolean customDepth, boolean customStencil, boolean normalReprojection) {
        return pipelines.computeIfAbsent(new Key(material.programDefinition(), stage, format, capturedSurface,
                        customDepth, customStencil, normalReprojection),
                DecalPipelines::create);
    }

    private static LumenRenderPipeline create(Key key) {
        long traceStart = MaterialTrace.start(key.material().fragmentShader());
        MaterialDefinition material = key.material();
        DecalMaterialSettings settings = Objects.requireNonNull(material.decalSettings(), "Decal material has no domain settings");
        var bindings = LumenBindGroupLayout.builder().withUniform("DecalPrimitive", LumenUniformType.UNIFORM_BUFFER)
                .withUniform("EffectFrame", LumenUniformType.UNIFORM_BUFFER).withUniform("EffectView", LumenUniformType.UNIFORM_BUFFER)
                .withSampler("SceneDepthSampler");
        if (key.capturedSurface()) {
            bindings.withSampler("DecalSurfaceMask");
            if (key.stage() != Stage.DBUFFER) bindings.withSampler("DecalSceneNormal").withSampler("DecalSceneGeometry");
        }
        if (key.customDepth()) bindings.withSampler("DecalCustomDepth");
        if (key.customStencil()) bindings.withSampler("DecalCustomStencil");
        if (key.normalReprojection()) bindings.withUniform("DecalReprojectionView", LumenUniformType.UNIFORM_BUFFER)
                .withSampler("DecalPreviousNormal").withSampler("DecalEarlyVelocity");
        if (material.materialView() != 0) bindings.withUniform("MaterialView", LumenUniformType.UNIFORM_BUFFER);
        AtmosphereMaterialTextures.layout(bindings, material.materialView());
        if (material.instanceParameters().byteSize() != 0) bindings.withUniform("MaterialInstance", LumenUniformType.UNIFORM_BUFFER);
        for (var collection : material.materialCollections()) bindings.withUniform(collection.uniform(), LumenUniformType.UNIFORM_BUFFER);
        for (String sampler : new TreeSet<>(material.textures().keySet())) bindings.withSampler(sampler);
        MaterialVirtualTextureBindings.layout(bindings, material.virtualTextureReads(), material.virtualTextureFeedback());
        SpecularProfileBindings.layout(bindings, !material.specularProfiles().isEmpty());
        var builder = LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/decal/" + NEXT.getAndIncrement()))
                .withVertexShader(LumenFx.id("core/particle_decal")).withFragmentShader(material.fragmentShader())
                .withShaderDefine("LFX_DECAL_STAGE", key.stage().ordinal()).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withCull(false).withDepthStencilState(Optional.empty())
                .withBindGroupLayout(LumenBindGroupLayout.MATRICES_PROJECTION).withBindGroupLayout(bindings.build());
        if (key.capturedSurface()) builder.withShaderDefine("LFX_DECAL_CAPTURED_SURFACE");
        if (key.customDepth()) builder.withShaderDefine("LFX_DECAL_CUSTOM_DEPTH");
        if (key.customStencil()) builder.withShaderDefine("LFX_DECAL_CUSTOM_STENCIL");
        if (key.normalReprojection()) builder.withShaderDefine("LFX_DECAL_NORMAL_REPROJECTION");
        if (key.stage() == Stage.DBUFFER) {
            boolean premultiplied = settings.blend() == DecalMaterialSettings.Blend.ALPHA_COMPOSITE;
            var blend = new LumenBlendFunction(premultiplied ? LumenBlendFactor.ONE : LumenBlendFactor.SRC_ALPHA,
                    LumenBlendFactor.ONE_MINUS_SRC_ALPHA, LumenBlendFactor.ZERO, LumenBlendFactor.ONE_MINUS_SRC_ALPHA);
            int[] channels = { DecalMaterialSettings.BASE_COLOR, DecalMaterialSettings.NORMAL, DecalMaterialSettings.MATERIAL };
            for (int i = 0; i < channels.length; i++) builder.withColorTargetState(i,
                    new LumenColorTargetState(Optional.of(blend), LumenGpuFormat.RGBA8_UNORM, settings.writes(channels[i]) ? 15 : 0));
        } else {
            LumenBlendFunction blend = key.stage() == Stage.EMISSIVE
                    ? new LumenBlendFunction(LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE, LumenBlendFactor.ZERO, LumenBlendFactor.ONE)
                    : new LumenBlendFunction(LumenBlendFactor.DST_COLOR, LumenBlendFactor.ZERO, LumenBlendFactor.ZERO, LumenBlendFactor.ONE);
            builder.withColorTargetState(new LumenColorTargetState(Optional.of(blend), key.format(), key.stage() == Stage.EMISSIVE ? 7 : 1));
        }
        SpecularProfileBindings.define(builder, material.specularProfiles());
        LumenRenderPipeline pipeline = builder.build();
        if (key.stage() == Stage.DBUFFER) NativeColorFormats.register(pipeline,
                new NativeTextureStorage(TextureStorageFormat.BGRA8, true),
                new NativeTextureStorage(TextureStorageFormat.BGRA8, false),
                new NativeTextureStorage(TextureStorageFormat.BGRA8, false));
        MaterialTrace.finish("decal.state", key.material().fragmentShader(), traceStart);
        return pipeline;
    }

    public void clear() {
        pipelines.clear();
        attempts = 0;
        spentNs = compileNs = 0L;
    }
}
