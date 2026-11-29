/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.lowdragmc.photon.Photon;
import com.lowdragmc.photon.client.gameobject.emitter.data.PhotonGpuChannels;
import com.lowdragmc.photon.client.shadergraph.PhotonShaderConstants;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import net.minecraft.resources.Identifier;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Photon's render pipelines, derived per state combination and cached.
 * <p>
 * Every layout names exactly what its shaders declare: Vulkan keeps unused declarations, so optional resources
 * sit behind a define set together with the layout entry. Colour targets use {@link #HDR_FORMAT}; depth is
 * reverse-Z.
 */
public final class PhotonPipelines {

    /** Colour format of Photon's draw targets; float so particle color remains unclamped while it blends. */
    public static final LumenGpuFormat HDR_FORMAT = LumenGpuFormat.RGBA16_FLOAT;

    /** Photon's texel buffers carry raw floats read with {@code texelFetch}. */
    public static final LumenGpuFormat TEXEL_FORMAT = LumenGpuFormat.RGBA32_FLOAT;

    /** Enables the mesh tangent attribute. Mirrored in {@code photon:particle.glsl}. */
    public static final String TANGENT_DEFINE = "PHOTON_TANGENT";

    /**
     * Compiles the depth fade in. A define rather than a uniform branch, since declaring {@code SamplerSceneDepth}
     * costs a scene depth copy that frame. Mirrored in {@code photon:soft_particle.glsl}.
     */
    public static final String SOFT_PARTICLE_DEFINE = "PHOTON_SOFT";

    /** A custom shader given forward-Z scene depth: the fade flips its own fragment's to match. Mirrored in
     *  {@code photon:soft_particle.glsl}. */
    public static final String LEGACY_DEPTH_DEFINE = "PHOTON_LEGACY_DEPTH";

    /** Poses models from the baked pose table. Mirrored in {@code photon:particle.glsl}. */
    public static final String VAT_DEFINE = "PHOTON_VAT";

    /** Declares the {@code PhotonData} records; set exactly when the layout carries the buffer. */
    public static final String DATA_DEFINE = "PHOTON_DATA";

    /** Declares {@code PhotonCustomData}; same contract as {@link #DATA_DEFINE}. */
    public static final String CUSTOM_DATA_DEFINE = "PHOTON_CUSTOM_DATA";

    /**
     * Compiles the dynamic lights into a fragment stage; {@code photon:lit_particle.glsl} declares nothing without
     * it. A variant for the reason the fade is one: the light buffers must be bound at every draw that declares
     * them. Mirrored in that file.
     */
    public static final String LIT_DEFINE = "PHOTON_LIT";

    /**
     * CPU geometry with per-particle records, read by {@code gl_VertexID} through the {@link #CPU_DATA_BLOCK}.
     * Mirrored in {@code photon:particle.glsl}.
     */
    public static final String CPU_DATA_DEFINE = "PHOTON_CPU_DATA";
    public static final String CPU_DATA_BLOCK = "PhotonCpuData";

    /** What a lit pipeline declares ({@code photon:dynamic_light.glsl}); bound by {@code DynamicLightRenderer}. */
    public static final String LIGHT_DATA = "PhotonLightData";
    public static final String CLUSTER_GRID = "PhotonClusterGrid";
    public static final String CLUSTER_INDICES = "PhotonClusterIndices";
    public static final String VISIBILITY_ATLAS = "PhotonVisibilityAtlas";
    public static final String LIGHTS_BLOCK = "PhotonLights";


    private static boolean usesSoftParticles(ParticlePipelineKey key) {
        return key.softParticles();
    }

    private static boolean usesLitParticles(ParticlePipelineKey key) {
        return key.litParticles();
    }

    /**
     * Pipeline state of a draw: MaterialSetting blend/cull/depth, topology, and the material's
     * soft-particle fade and dynamic lights. {@code blend} null = no blending.
     */
    public record ParticlePipelineKey(@Nullable LumenBlendFunction blend,
                                      boolean cull, boolean depthTest, boolean depthMask,
                                      LumenPrimitiveTopology mode, boolean softParticles,
                                      boolean litParticles) {
        public static final ParticlePipelineKey DEFAULT = new ParticlePipelineKey(
                LumenBlendFunction.TRANSLUCENT, true, true, false, LumenPrimitiveTopology.QUADS, false, false);

        public ParticlePipelineKey(@Nullable LumenBlendFunction blend, boolean cull, boolean depthTest,
                                   boolean depthMask, LumenPrimitiveTopology mode) {
            this(blend, cull, depthTest, depthMask, mode, false, false);
        }

        /** The fade and the lights are material properties, unlike the rest of the key. */
        public ParticlePipelineKey withSoftParticles(boolean soft) {
            return soft == softParticles ? this : new ParticlePipelineKey(
                    blend, cull, depthTest, depthMask, mode, soft, litParticles);
        }

        public ParticlePipelineKey withLitParticles(boolean lit) {
            return lit == litParticles ? this : new ParticlePipelineKey(
                    blend, cull, depthTest, depthMask, mode, softParticles, lit);
        }

        public ParticlePipelineKey withBlend(@Nullable LumenBlendFunction blend) {
            return new ParticlePipelineKey(blend, cull, depthTest, depthMask, mode, softParticles,
                    litParticles);
        }

        public ParticlePipelineKey withDepth(boolean depthTest, boolean depthMask) {
            return new ParticlePipelineKey(blend, cull, depthTest, depthMask, mode, softParticles,
                    litParticles);
        }
    }

    /** The records a CPU-geometry pipeline reads per particle ({@link #CPU_DATA_DEFINE}). */
    public record CpuData(boolean data, boolean customData) {
    }

    /** {@code BLOCK} plus a Normal; must match KilaGraph's {@code VertexFormatPresets.BLOCK}. */
    public static final LumenVertexFormat PARTICLE_FORMAT = LumenVertexFormat.builder(0)
            .addAttribute("Position", LumenGpuFormat.RGB32_FLOAT)
            .addAttribute("Color", LumenGpuFormat.RGBA8_UNORM)
            .addAttribute("UV0", LumenGpuFormat.RG32_FLOAT)
            .addAttribute("UV2", LumenGpuFormat.RG16_SINT)
            .addAttribute("Normal", LumenGpuFormat.RGBA8_SNORM)
            .build();

    private static final AtomicInteger VARIANT_ID = new AtomicInteger();

    static int nextVariantId() {
        return VARIANT_ID.getAndIncrement();
    }

    /** Pipelines that read the dynamic lights; the drain binds them for exactly these. */
    private static final Set<LumenRenderPipeline> LIT_PIPELINES = ConcurrentHashMap.newKeySet();

    public static boolean isLit(LumenRenderPipeline pipeline) {
        return LIT_PIPELINES.contains(pipeline);
    }

    public static LumenRenderPipeline markLit(LumenRenderPipeline pipeline) {
        LIT_PIPELINES.add(pipeline);
        return pipeline;
    }

    /**
     * Forget a pipeline nothing draws again: its marks, and the program the device compiled for it, which the
     * device otherwise keeps until the next resource reload. It must not be drawn afterwards. Render thread.
     */
    public static void release(LumenRenderPipeline pipeline) {
        LIT_PIPELINES.remove(pipeline);
        StackedDistortion.unmark(pipeline);
        PhotonPipelineReleases.release(pipeline);
        var reversed = REVERSED_WINDING.remove(pipeline);
        if (reversed != null && reversed != pipeline) PhotonPipelineReleases.release(reversed);
    }

    private static final Map<LumenRenderPipeline, LumenRenderPipeline> REVERSED_WINDING = new ConcurrentHashMap<>();

    /**
     * What the reversed-index back pass of a back-faces-first draw goes through: {@code pipeline} itself, unless its
     * fragment shader reads {@code gl_FrontFacing}, which that pass sees inverted.
     */
    public static LumenRenderPipeline reversedWinding(LumenRenderPipeline pipeline) {
        return REVERSED_WINDING.computeIfAbsent(pipeline, base -> {
            var fragment = PhotonShaderSources.reversedWinding(base.getFragmentShader());
            if (fragment == null) return base;
            var builder = base.toBuilder()
                    .withLocation(base.getLocation().withSuffix("/reversed_winding"))
                    .withFragmentShader(fragment);
            // toBuilder copies the colour targets but not how many are active, so build() would fall back to the default
            var targets = base.getColorTargetStates();
            for (int i = 0; i < targets.length; i++) {
                if (targets[i] != null) builder.withColorTargetState(i, targets[i]);
            }
            return builder.build();
        });
    }

    private PhotonPipelines() {
    }

    // ---- layout plumbing -------------------------------------------------------------------------

    /** Names {@code MATRICES_FOG_SNIPPET} already declares. */
    private static final Set<String> SNIPPET_NAMES = Set.of("Globals", "DynamicTransforms", "Projection", "Fog");

    /**
     * One pipeline's own bind group, deduplicated by name (GL rejects a name declared twice). Every Photon
     * pipeline declares through one, so a texel buffer always carries {@link #TEXEL_FORMAT}.
     */
    public static final class LayoutBuilder {
        private enum Kind {UNIFORM, TEXEL, SAMPLER}

        private record Entry(Kind kind, @Nullable LumenGpuFormat format) {
        }

        private final Map<String, Entry> entries = new LinkedHashMap<>();
        private final Set<String> reserved;

        LayoutBuilder(Set<String> reserved) {
            this.reserved = reserved;
        }

        /** For a pipeline without {@code MATRICES_FOG_SNIPPET}. */
        public static LayoutBuilder standalone() {
            return new LayoutBuilder(Set.of());
        }

        /** For a pipeline built on {@code MATRICES_FOG_SNIPPET}, whose blocks it already declares. */
        public static LayoutBuilder overSnippet() {
            return new LayoutBuilder(SNIPPET_NAMES);
        }

        public LayoutBuilder uniform(String name) {
            return add(name, new Entry(Kind.UNIFORM, null));
        }

        public LayoutBuilder texel(String name) {
            return add(name, new Entry(Kind.TEXEL, TEXEL_FORMAT));
        }

        public LayoutBuilder sampler(String name) {
            return add(name, new Entry(Kind.SAMPLER, null));
        }

        private LayoutBuilder add(String name, Entry entry) {
            if (reserved.contains(name)) {
                return this;
            }
            var previous = entries.putIfAbsent(name, entry);
            if (previous != null && !previous.equals(entry)) {
                throw new IllegalStateException("Photon pipeline declares " + name + " as both "
                        + previous.kind() + " and " + entry.kind());
            }
            return this;
        }

        public void applyTo(LumenRenderPipeline.Builder builder) {
            if (entries.isEmpty()) {
                return;
            }
            var layout = LumenBindGroupLayout.builder();
            entries.forEach((name, entry) -> {
                switch (entry.kind()) {
                    case UNIFORM -> layout.withUniform(name, LumenUniformType.UNIFORM_BUFFER);
                    case TEXEL -> layout.withUniform(name, LumenUniformType.TEXEL_BUFFER, entry.format());
                    case SAMPLER -> layout.withSampler(name);
                }
            });
            builder.withBindGroupLayout(layout.build());
        }
    }

    static LumenColorTargetState hdrTarget(@Nullable LumenBlendFunction blend) {
        return new LumenColorTargetState(Optional.ofNullable(blend), HDR_FORMAT, LumenColorTargetState.WRITE_ALL);
    }

    /** What {@code photon:lit_particle.glsl} reads under {@link #LIT_DEFINE}. Register the result with
     *  {@link #markLit}. */
    public static void declareLights(LumenRenderPipeline.Builder builder, LayoutBuilder layout) {
        builder.withShaderDefine(LIT_DEFINE);
        layout.texel(LIGHT_DATA).texel(CLUSTER_GRID).texel(CLUSTER_INDICES)
                .sampler(VISIBILITY_ATLAS).uniform(LIGHTS_BLOCK);
    }

    private static void applyLitParticles(LumenRenderPipeline.Builder builder, LayoutBuilder layout,
                                          ParticlePipelineKey key) {
        if (usesLitParticles(key)) {
            declareLights(builder, layout);
        }
    }

    /** What a {@link #CPU_DATA_DEFINE} vertex stage reads: the block, and the records the program uses. */
    public static void declareCpuData(LumenRenderPipeline.Builder builder, LayoutBuilder layout, CpuData cpu) {
        builder.withShaderDefine(CPU_DATA_DEFINE);
        layout.uniform(CPU_DATA_BLOCK);
        if (cpu.data()) {
            builder.withShaderDefine(DATA_DEFINE);
            layout.texel("PhotonData");
        }
        if (cpu.customData()) {
            builder.withShaderDefine(CUSTOM_DATA_DEFINE);
            layout.texel("PhotonCustomData");
        }
    }

    /** The emitter's half of a pipeline a material builds itself: {@code key}'s blend, depth and cull. */
    public static LumenRenderPipeline.Builder applyState(LumenRenderPipeline.Builder builder, ParticlePipelineKey key) {
        return builder.withColorTargetState(hdrTarget(key.blend()))
                .withDepthStencilState(depthState(key))
                .withCull(key.cull());
    }

    /**
     * The geometry half: {@link #PARTICLE_FORMAT} in {@code cpuMode} when {@code geometry} is null (with the records
     * when {@code cpu} is given), else the instanced stream and the side buffers its vertex stage reads.
     */
    public static void applyGeometry(LumenRenderPipeline.Builder builder, LayoutBuilder layout,
                                     @Nullable InstancedGeometryKey geometry, LumenPrimitiveTopology cpuMode,
                                     @Nullable CpuData cpu) {
        if (geometry == null) {
            builder.withVertexBinding(0, PARTICLE_FORMAT).withPrimitiveTopology(cpuMode);
            if (cpu != null) {
                declareCpuData(builder, layout, cpu);
            }
            return;
        }
        applyInstancedGeometry(builder, geometry.layout());
        applyInstanced(builder, layout, geometry.variant(), geometry.data(), geometry.customData());
    }

    /** Reverse-Z: nearer is greater. */
    static LumenDepthStencilState depthState(ParticlePipelineKey key) {
        return new LumenDepthStencilState(key.depthTest() ? LumenCompareOp.GREATER_THAN_OR_EQUAL : LumenCompareOp.ALWAYS_PASS,
                key.depthMask());
    }

    private static void applySoftParticles(LumenRenderPipeline.Builder builder, LayoutBuilder layout,
                                           ParticlePipelineKey key) {
        if (usesSoftParticles(key)) {
            builder.withShaderDefine(SOFT_PARTICLE_DEFINE);
            layout.sampler(PhotonShaderConstants.SCENE_DEPTH).uniform(PhotonEngineUniforms.UBO_NAME);
        }
    }

    private static LumenRenderPipeline track(LumenRenderPipeline pipeline, ParticlePipelineKey key) {
        if (usesLitParticles(key)) {
            LIT_PIPELINES.add(pipeline);
        }
        return pipeline;
    }

    /** Side buffers the variant's vertex stage reads; a VAT pose always reads the records. */
    private static void applyInstanced(LumenRenderPipeline.Builder builder, LayoutBuilder layout,
                                       InstancedVariant variant, boolean data, boolean customData) {
        variant.defines.forEach(builder::withShaderDefine);
        if (variant.usesPoints) {
            layout.texel("PhotonPoints");
        }
        if (variant.usesVat()) {
            layout.texel("PhotonVat").uniform(PhotonVatUniforms.UBO_NAME);
        }
        if (data || variant.usesVat()) {
            builder.withShaderDefine(DATA_DEFINE);
            layout.texel("PhotonData");
        }
        if (customData && variant.usesCustomData) {
            builder.withShaderDefine(CUSTOM_DATA_DEFINE);
            layout.texel("PhotonCustomData");
        }
    }

    private static void applyInstancedGeometry(LumenRenderPipeline.Builder builder, PhotonInstanceLayouts.Layout layout) {
        applyInstancedGeometry(builder, layout, Map.of());
    }

    /** {@code tailInputs}: attribute-tail location → the custom shader's input name. */
    private static void applyInstancedGeometry(LumenRenderPipeline.Builder builder, PhotonInstanceLayouts.Layout layout,
                                               Map<Integer, String> tailInputs) {
        builder.withVertexBinding(0, layout.baseFormat())
                .withVertexBinding(1, layout.instanceFormat(tailInputs))
                // base meshes use the shared quad indices or the ara tube's own
                .withPrimitiveTopology(LumenPrimitiveTopology.QUADS);
    }

    // ---- Photon's own particle programs -----------------------------------------------------------

    /** Fragment-stage selection restores the 1.21 three-program structure (hdr / pixel / sprite variants are
     *  separate fsh files sharing the PhotonMaterial block). */
    private record HdrPipelineKey(Identifier fragmentShader, ParticlePipelineKey key) {
    }

    private static final Map<HdrPipelineKey, LumenRenderPipeline> HDR_PARTICLE_VARIANTS = new ConcurrentHashMap<>();

    public static LumenRenderPipeline hdrParticle(ParticlePipelineKey key) {
        return hdrParticle(Photon.id("core/hdr_particle"), key);
    }

    /** The CPU-baked {@link #PARTICLE_FORMAT} geometry through one of Photon's own fragment stages. */
    public static LumenRenderPipeline hdrParticle(Identifier fragmentShader, ParticlePipelineKey key) {
        return HDR_PARTICLE_VARIANTS.computeIfAbsent(new HdrPipelineKey(fragmentShader, key), hk -> {
            var k = hk.key();
            var layout = new LayoutBuilder(SNIPPET_NAMES)
                    .sampler("Sampler0").sampler("Sampler2")
                    .uniform(PhotonMaterialUniforms.UBO_NAME);
            var builder = LumenRenderPipeline.builder(LumenRenderPipeline.MATRICES_FOG_SNIPPET)
                    // unique location per variant: it's the pipeline's identity in debug output/caches
                    .withLocation(Photon.id("pipeline/hdr_particle_" + VARIANT_ID.getAndIncrement()))
                    .withVertexShader(Photon.id("core/particle"))
                    .withFragmentShader(hk.fragmentShader())
                    .withVertexBinding(0, PARTICLE_FORMAT)
                    .withPrimitiveTopology(k.mode())
                    .withColorTargetState(hdrTarget(k.blend()))
                    .withDepthStencilState(depthState(k))
                    .withCull(k.cull());
            applySoftParticles(builder, layout, k);
            applyLitParticles(builder, layout, k);
            layout.applyTo(builder);
            return track(builder.build(), k);
        });
    }

    /** Instanced geometry families; the define selects the {@code getParticleData()} expansion. */
    public enum InstancedVariant {
        TILE(List.of("PARTICLE_INSTANCE"), false, true, true,
                PhotonGpuChannels.Kind.TILE, PhotonInstanceLayouts.TILE),
        MODEL(List.of("PARTICLE_MODEL_INSTANCE"), false, true, true,
                PhotonGpuChannels.Kind.TILE_MODEL, PhotonInstanceLayouts.MODEL),
        /** {@link #MODEL} with the mesh tangent; a variant because it changes the base vertex format. */
        MODEL_TANGENT(List.of("PARTICLE_MODEL_INSTANCE", TANGENT_DEFINE), false, true, true,
                PhotonGpuChannels.Kind.TILE_MODEL, PhotonInstanceLayouts.MODEL_TANGENT),
        /** {@link #MODEL} posed per particle from the baked pose table. */
        MODEL_VAT(List.of("PARTICLE_MODEL_INSTANCE", VAT_DEFINE), false, true, true,
                PhotonGpuChannels.Kind.TILE_MODEL, PhotonInstanceLayouts.MODEL),
        MODEL_VAT_TANGENT(List.of("PARTICLE_MODEL_INSTANCE", VAT_DEFINE, TANGENT_DEFINE), false, true, true,
                PhotonGpuChannels.Kind.TILE_MODEL, PhotonInstanceLayouts.MODEL_TANGENT),
        TRAIL(List.of("TRAIL_INSTANCE"), true, true, false,
                PhotonGpuChannels.Kind.TRAIL, PhotonInstanceLayouts.TRAIL),
        ARA(List.of("ARA_TRAIL_INSTANCE"), true, true, false,
                PhotonGpuChannels.Kind.ARA_TRAIL, PhotonInstanceLayouts.ARA),
        ARA_TUBE(List.of("ARA_TRAIL_TUBE_INSTANCE"), true, true, false,
                PhotonGpuChannels.Kind.ARA_TRAIL, PhotonInstanceLayouts.ARA_TUBE),
        BEAM(List.of("BEAM_INSTANCE"), false, true, true,
                PhotonGpuChannels.Kind.BEAM, PhotonInstanceLayouts.BEAM);

        public final List<String> defines;
        public final boolean usesPoints;
        /** Every kind: a trail/ara/beam instance carries its owner's record (one per segment/beam). */
        public final boolean usesCustomData;
        /** Records start with the position, so distance sorting can permute whole records. */
        public final boolean positionAtRecordHead;
        public final PhotonGpuChannels.Kind kind;
        /** At the variant's own stride, without an attribute tail. */
        public final PhotonInstanceLayouts.Layout layout;

        public boolean usesVat() {
            return defines.contains(VAT_DEFINE);
        }

        InstancedVariant(List<String> defines, boolean usesPoints, boolean usesCustomData,
                         boolean positionAtRecordHead, PhotonGpuChannels.Kind kind,
                         PhotonInstanceLayouts.Layout layout) {
            this.defines = defines;
            this.usesPoints = usesPoints;
            this.usesCustomData = usesCustomData;
            this.positionAtRecordHead = positionAtRecordHead;
            this.kind = kind;
            this.layout = layout;
        }
    }

    /** A variant at the stride the emitter wrote, plus whether the pass uploaded the data records. */
    public record InstancedGeometryKey(InstancedVariant variant, PhotonInstanceLayouts.Layout layout,
                                       boolean data, boolean customData) {
        public static InstancedGeometryKey of(InstancedVariant variant) {
            return new InstancedGeometryKey(variant, variant.layout, false, false);
        }
    }

    private record InstancedKey(InstancedGeometryKey geometry, Identifier fragmentShader, ParticlePipelineKey key) {
    }

    private static final Map<InstancedKey, LumenRenderPipeline> INSTANCED_VARIANTS = new ConcurrentHashMap<>();

    public static LumenRenderPipeline instancedHdrParticle(InstancedGeometryKey geometry, ParticlePipelineKey key) {
        return instancedHdrParticle(geometry, Photon.id("core/hdr_particle"), key);
    }

    public static LumenRenderPipeline instancedHdrParticle(InstancedGeometryKey geometry,
                                                      @Nullable Identifier fragmentShader,
                                                      ParticlePipelineKey key) {
        var fragment = fragmentShader != null ? fragmentShader : Photon.id("core/hdr_particle");
        return INSTANCED_VARIANTS.computeIfAbsent(new InstancedKey(geometry, fragment, key), ik -> {
            var k = ik.key();
            var g = ik.geometry();
            var layout = new LayoutBuilder(SNIPPET_NAMES)
                    .sampler("Sampler0").sampler("Sampler2")
                    .uniform(PhotonMaterialUniforms.UBO_NAME);
            var builder = LumenRenderPipeline.builder(LumenRenderPipeline.MATRICES_FOG_SNIPPET)
                    .withLocation(Photon.id("pipeline/hdr_particle_instanced_" + VARIANT_ID.getAndIncrement()))
                    .withVertexShader(Photon.id("core/particle"))
                    .withFragmentShader(ik.fragmentShader())
                    .withColorTargetState(hdrTarget(k.blend()))
                    .withDepthStencilState(depthState(k))
                    .withCull(k.cull());
            applyInstancedGeometry(builder, g.layout());
            applyInstanced(builder, layout, g.variant(), g.data(), g.customData());
            applySoftParticles(builder, layout, k);
            applyLitParticles(builder, layout, k);
            layout.applyTo(builder);
            return track(builder.build(), k);
        });
    }

    public static void register(Consumer<LumenRenderPipeline> registrar) {
        // precompile the common case; a registered pipeline that fails to compile crashes resource load
        registrar.accept(hdrParticle(ParticlePipelineKey.DEFAULT));
    }

    // ---- custom user shaders (user vsh + fsh, the 1.21 JSON is the metadata) ----------------------

    /** Only what affects compilation, so uniform edits and texture swaps never recompile. */
    public record CustomShaderKey(Identifier vertexShader,
                                  Identifier fragmentShader,
                                  Map<String, Float> defines,
                                  List<String> samplerNames,
                                  List<String> sceneSamplers,
                                  ParticlePipelineKey pipelineKey) {
    }

    private static LayoutBuilder customShaderLayout(CustomShaderKey key) {
        var layout = new LayoutBuilder(SNIPPET_NAMES)
                .sampler("Sampler0").sampler("Sampler2")
                .uniform(PhotonEngineUniforms.UBO_NAME)
                .uniform(PhotonCustomUniforms.UBO_NAME)
                .uniform(PhotonMaterialUniforms.UBO_NAME);
        key.samplerNames().forEach(layout::sampler);
        key.sceneSamplers().forEach(layout::sampler);
        return layout;
    }

    /**
     * A custom shader is lit when it imports {@code photon:lit_particle.glsl}, and fades when it imports
     * {@code photon:soft_particle.glsl} and lists the scene depth (see {@code CustomShaderMaterial}); the sampler
     * and the engine block are already in its layout, so the fade only adds its define.
     */
    private static void applyCustomVariants(LumenRenderPipeline.Builder builder, LayoutBuilder layout,
                                            CustomShaderKey key) {
        var pk = key.pipelineKey();
        if (usesSoftParticles(pk)) {
            builder.withShaderDefine(SOFT_PARTICLE_DEFINE);
        }
        applyLitParticles(builder, layout, pk);
    }

    /** The defines {@link #applyCustomVariants} adds, which the adapter must evaluate as the compiler will. */
    private static List<String> customVariantDefines(CustomShaderKey key) {
        var defines = new ArrayList<String>(2);
        if (usesSoftParticles(key.pipelineKey())) defines.add(SOFT_PARTICLE_DEFINE);
        if (usesLitParticles(key.pipelineKey())) defines.add(LIT_DEFINE);
        return defines;
    }

    /** The user's stages adapted to this geometry, under the defines the pipeline carries. */
    private static PhotonShaderSources.Adapted adaptCustomSources(CustomShaderKey key, int providedLocations,
                                                                  Set<Integer> tailLocations,
                                                                  Collection<String> extraDefines) {
        var defines = new HashSet<>(key.defines().keySet());
        defines.addAll(extraDefines);
        defines.addAll(customVariantDefines(key));
        return PhotonShaderSources.adapt(key.vertexShader(), key.fragmentShader(), providedLocations, tailLocations,
                defines);
    }

    private static void applyCustomState(LumenRenderPipeline.Builder builder, CustomShaderKey key,
                                         PhotonShaderSources.Adapted sources) {
        var pk = key.pipelineKey();
        builder.withVertexShader(sources.vertex())
                .withFragmentShader(sources.fragment())
                .withColorTargetState(hdrTarget(pk.blend()))
                .withDepthStencilState(depthState(pk))
                .withCull(pk.cull());
        key.defines().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(e -> builder.withShaderDefine(e.getKey(), e.getValue()));
    }

    private static final Map<CustomShaderKey, LumenRenderPipeline> CUSTOM_SHADER_VARIANTS = new ConcurrentHashMap<>();

    public static LumenRenderPipeline customShader(CustomShaderKey key) {
        return CUSTOM_SHADER_VARIANTS.computeIfAbsent(key, k -> {
            var builder = LumenRenderPipeline.builder(LumenRenderPipeline.MATRICES_FOG_SNIPPET)
                    .withLocation(Photon.id("pipeline/custom_shader_" + VARIANT_ID.getAndIncrement()))
                    .withVertexBinding(0, PARTICLE_FORMAT)
                    .withPrimitiveTopology(k.pipelineKey().mode());
            // no attribute tail on CPU geometry: tail inputs read the GL default, as on 26.1
            applyCustomState(builder, k, adaptCustomSources(k, PARTICLE_FORMAT.getElements().size(), Set.of(),
                    List.of()));
            var layout = customShaderLayout(k);
            applyCustomVariants(builder, layout, k);
            layout.applyTo(builder);
            return track(builder.build(), k.pipelineKey());
        });
    }

    private record InstancedCustomKey(InstancedGeometryKey geometry, CustomShaderKey key) {
    }

    private static final Map<InstancedCustomKey, LumenRenderPipeline> INSTANCED_CUSTOM_VARIANTS = new ConcurrentHashMap<>();

    /** Custom pipelines are built from adapted source text, so they must be rebuilt after a reload. */
    public static void onResourceReload() {
        for (var pipeline : CUSTOM_SHADER_VARIANTS.values()) forget(pipeline);
        for (var pipeline : INSTANCED_CUSTOM_VARIANTS.values()) forget(pipeline);
        CUSTOM_SHADER_VARIANTS.clear();
        INSTANCED_CUSTOM_VARIANTS.clear();
        // sources may have changed; release custom compiled pipelines on 26.3 RenderPearl as well
        REVERSED_WINDING.clear();
        PhotonShaderSources.clear();
        PhotonPipelineReleases.onResourceReload();
    }

    private static void forget(LumenRenderPipeline pipeline) {
        LIT_PIPELINES.remove(pipeline);
        StackedDistortion.unmark(pipeline);
    }

    public static LumenRenderPipeline instancedCustomShader(InstancedGeometryKey geometry, CustomShaderKey key) {
        return INSTANCED_CUSTOM_VARIANTS.computeIfAbsent(new InstancedCustomKey(geometry, key), ik -> {
            var k = ik.key();
            var g = ik.geometry();
            var builder = LumenRenderPipeline.builder(LumenRenderPipeline.MATRICES_FOG_SNIPPET)
                    .withLocation(Photon.id("pipeline/custom_instanced_" + VARIANT_ID.getAndIncrement()));
            // the defines applyInstanced adds, so the adapter evaluates the same branches
            var defines = new ArrayList<>(g.variant().defines);
            if (g.variant().usesVat()) defines.add(DATA_DEFINE);
            var sources = adaptCustomSources(k, g.layout().elementCount(), g.layout().tailLocations(), defines);
            applyInstancedGeometry(builder, g.layout(), sources.tailInputs());
            applyCustomState(builder, k, sources);
            var layout = customShaderLayout(k);
            // custom shaders read the attribute tail, not the records
            applyInstanced(builder, layout, g.variant(), false, false);
            applyCustomVariants(builder, layout, k);
            layout.applyTo(builder);
            return track(builder.build(), k.pipelineKey());
        });
    }
}
