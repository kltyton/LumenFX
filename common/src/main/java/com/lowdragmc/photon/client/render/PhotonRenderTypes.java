/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.lowdragmc.photon.Photon;
import net.minecraft.resources.Identifier;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The render-layer index the drain reads to draw Photon geometry manually: RenderType →
 * {@link PhotonDrawInfo}. It also holds the build/drop primitives for the PER-MATERIAL-OWNED custom
 * shaders (those RenderTypes are NOT cached here — {@code CustomShaderMaterial} owns them). The
 * shared, value-based factory for the standard HDR materials lives in the material layer, in
 * {@code MaterialRenderTypes}.
 */
public final class PhotonRenderTypes {

    /** What Photon needs to draw a render type itself; render types without one are not Photon's. */
    public record PhotonDrawInfo(Programs programs, Bindings bindings,
                                 @Nullable InstancedRecipe instanced) {

        public record Programs(LumenRenderPipeline main) {
        }

        /**
         * Everything a pass binds for this material; none of it comes from the RenderSetup.
         * {@code legacyDepth}: a custom shader written for forward-Z depth. {@code binder}: state the material
         * binds itself.
         */
        public record Bindings(Map<String, Identifier> textures,
                               List<String> sceneSamplers,
                               @Nullable PhotonCustomUniforms customUniforms,
                               @Nullable GraphSource graph,
                               boolean legacyDepth,
                               @Nullable MaterialBinder binder) {
            public Bindings(Map<String, Identifier> textures, List<String> sceneSamplers,
                            @Nullable PhotonCustomUniforms customUniforms, @Nullable GraphSource graph) {
                this(textures, sceneSamplers, customUniforms, graph, false, null);
            }

            public Bindings(Map<String, Identifier> textures, List<String> sceneSamplers,
                            @Nullable PhotonCustomUniforms customUniforms, @Nullable GraphSource graph,
                            boolean legacyDepth) {
                this(textures, sceneSamplers, customUniforms, graph, legacyDepth, null);
            }
        }

        /**
         * The recipe for re-deriving this material's pipeline against a GPU-instanced vertex stage —
         * the instanced variants are separate pipelines, not a bind-time choice (26.1 bakes the
         * {@code #define} and the vertex format into the pipeline). {@code null} = the material has no
         * instanced form and its emitter must take the CPU path.
         * <p>
         * The sources are mutually exclusive and checked in this order by
         * {@code Emitter.bakeInstancedGroup}: a shader graph (read from {@link Bindings#graph}),
         * a material that derives its own ({@link #source}), a custom user shader ({@link #customShaderKey}),
         * else Photon's own stage ({@link #hdrFragment}).
         */
        public record InstancedRecipe(PhotonPipelines.ParticlePipelineKey key,
                                      @Nullable Identifier hdrFragment,
                                      @Nullable PhotonPipelines.CustomShaderKey customShaderKey,
                                      @Nullable PipelineSource source) {
            public InstancedRecipe(PhotonPipelines.ParticlePipelineKey key, @Nullable Identifier hdrFragment,
                                   @Nullable PhotonPipelines.CustomShaderKey customShaderKey) {
                this(key, hdrFragment, customShaderKey, null);
            }
        }
    }

    /**
     * GPU state a material owns and binds itself (a live uniform block, textures it made, per-texture samplers).
     * Photon opens its own passes, so this is the material's way into them, as {@link GraphSource} is a graph's.
     */
    public interface MaterialBinder {
        /** Before any pass opens: upload and resolve everything illegal inside one. */
        void prepare();

        /** Inside the pass, after the pipeline is set. */
        void bind(LumenRenderPass pass);
    }

    /**
     * A material that builds its own pipelines (a KilaMaterial), so its instanced and CPU-records forms are its to
     * derive. {@code geometry} null is the CPU geometry; {@code cpuData} asks for the per-particle records bound
     * with it. Null when that program failed to compile: the group then draws on the CPU without records.
     */
    @FunctionalInterface
    public interface PipelineSource {
        @Nullable
        LumenRenderPipeline pipeline(@Nullable PhotonPipelines.InstancedGeometryKey geometry, boolean cpuData);
    }

    /**
     * A shader-graph material drawn through Photon's own pipeline (implemented in the KilaGraph compat layer when
     * KilaGraph is present).
     */
    public interface GraphSource {
        long usedChannelMask();

        boolean usesCustomData();

        LumenRenderPipeline pipeline(@Nullable PhotonPipelines.InstancedGeometryKey geometry,
                                     PhotonPipelines.ParticlePipelineKey key,
                                     @Nullable PhotonPipelines.CpuData cpu);

        void prepareUniforms();

        void bindCustomUniforms(LumenRenderPass pass);
    }

    private static final Map<PhotonRenderKey, PhotonDrawInfo> DRAW_INFO = new ConcurrentHashMap<>();

    /**
     * The material's pipeline over CPU geometry with the per-particle records bound ({@code PHOTON_CPU_DATA}), or
     * null when it has none: only a material that reads particle data has one, a shader graph or a KilaMaterial.
     */
    @Nullable
    public static LumenRenderPipeline cpuDataPipeline(PhotonDrawInfo info) {
        var graph = info.bindings().graph();
        var recipe = info.instanced();
        if (graph != null && recipe != null) {
            return graph.pipeline(null, recipe.key(),
                    new PhotonPipelines.CpuData(graph.usedChannelMask() != 0L, graph.usesCustomData()));
        }
        return recipe != null && recipe.source() != null ? recipe.source().pipeline(null, true) : null;
    }

    @Nullable
    public static PhotonDrawInfo drawInfo(PhotonRenderKey renderType) {
        return DRAW_INFO.get(renderType);
    }

    private PhotonRenderTypes() {
    }

    /** Register the DrawInfo for a freshly built render key. */
    public static void registerDrawInfo(PhotonRenderKey renderType, PhotonDrawInfo info) {
        DRAW_INFO.put(renderType, info);
    }

    private static final Set<Identifier> FAILED_CUSTOM_SHADERS = ConcurrentHashMap.newKeySet();

    /** The caller owns the result and must {@link #dropCustomShader} it; {@code liveTextures} is referenced live.
     *  Empty when the pipeline failed to compile. */
    public static Optional<PhotonRenderKey> createCustomShader(PhotonPipelines.CustomShaderKey key,
                                                          PhotonCustomUniforms uniforms,
                                                          Map<String, Identifier> liveTextures,
                                                          boolean legacyDepth) {
        if (FAILED_CUSTOM_SHADERS.contains(key.fragmentShader())) {
            return Optional.empty();
        }
        var pipeline = PhotonPipelines.customShader(key);
        if (!LumenGpu.getDevice().precompilePipeline(pipeline).isValid()) {
            if (FAILED_CUSTOM_SHADERS.add(key.fragmentShader())) {
                Photon.LOGGER.warn("custom shader pipeline failed to compile: {} (must be 26.2-format GLSL: "
                        + "uniform values in blocks, no loose uniforms)", key.fragmentShader());
            }
            return Optional.empty();
        }
        var renderType = new PhotonRenderKey("photon_custom_shader");
        DRAW_INFO.put(renderType, new PhotonDrawInfo(
                new PhotonDrawInfo.Programs(pipeline),
                new PhotonDrawInfo.Bindings(liveTextures, key.sceneSamplers(), uniforms, null, legacyDepth),
                new PhotonDrawInfo.InstancedRecipe(key.pipelineKey(), null, key)));
        return Optional.of(renderType);
    }

    public static PhotonRenderKey createMaterialOwned(String name, PhotonDrawInfo info, boolean lightmap) {
        var renderType = new PhotonRenderKey(name);
        DRAW_INFO.put(renderType, info);
        return renderType;
    }

    public static void dropCustomShader(PhotonRenderKey renderType) {
        DRAW_INFO.remove(renderType);
    }

    /** Let a fixed shader re-attempt compilation (called on the material's recompile). */
    public static void clearFailedCustomShader(Identifier fragmentShader) {
        FAILED_CUSTOM_SHADERS.remove(fragmentShader);
    }

    // ---- resource reload ------------------------------------------------------------------------

    private static final AtomicInteger RELOAD_GENERATION =
            new AtomicInteger();

    /** Bumped on every resource reload; a {@code CustomShaderMaterial} compares against it to drop
     *  stale JSON metadata + GPU state. The GLSL itself is recompiled by the engine on reload, but
     *  the Photon-side uniform LAYOUT is parsed from the shader JSON and must be re-read. */
    public static int reloadGeneration() {
        return RELOAD_GENERATION.get();
    }

    public static void onResourceReload() {
        RELOAD_GENERATION.incrementAndGet();
        FAILED_CUSTOM_SHADERS.clear();
        com.lowdragmc.photon.client.resource.PhotonProceduralTextures.clear();
        PhotonPipelines.onResourceReload();
    }
}
