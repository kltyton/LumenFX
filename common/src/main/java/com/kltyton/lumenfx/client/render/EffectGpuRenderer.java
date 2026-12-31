package com.kltyton.lumenfx.client.render;

import com.kltyton.lumenfx.client.render.compute.MaterialPrewarm;
import com.kltyton.lumenfx.client.render.diagnostic.MaterialTrace;
import com.kltyton.lumenfx.client.render.diagnostic.PixelTrace;
import com.kltyton.lumenfx.effect.render.mesh.MeshBatchGeometry;
import com.kltyton.lumenfx.effect.render.material.MaterialParametersOverride;

import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuDrawBatch;
import com.kltyton.lumenfx.client.render.light.subsurface.LegacySubsurfaceScattering;
import com.kltyton.lumenfx.client.render.texture.virtual.MaterialVirtualTextureBindings;
import com.kltyton.lumenfx.client.render.texture.SpecularProfileBindings;
import com.kltyton.lumenfx.client.render.texture.ToonProfileBindings;
import com.kltyton.lumenfx.client.render.scene.surface.adaptive.AdaptiveParticleBuffer;
import com.kltyton.lumenfx.client.render.scene.surface.adaptive.AdaptiveParticleReplayPipelines;
import com.kltyton.lumenfx.effect.render.material.VirtualTextureRead;
import com.kltyton.lumenfx.client.render.light.shadow.PointShadowSceneRenderer.VolumeShadow;
import com.kltyton.lumenfx.client.render.light.shadow.PointShadowSceneRenderer.ParticleCasters;
import com.kltyton.lumenfx.client.render.light.shadow.ShadowRasterViews;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowRenderer;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowCaster;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.ParticleShadowPipelines;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.ParticleShadowPipelines.Winding;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.SpotShadowCaster;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.PointShadowParticleView;
import com.kltyton.lumenfx.api.client.parameter.NiagaraPlatforms;
import com.kltyton.lumenfx.effect.niagara.scalability.NiagaraPlatformEnvironment;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.client.render.texture.ShadowDepthTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.effect.render.SpriteCoverage;
import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
import com.kltyton.lumenfx.client.render.scene.surface.OpaqueParticleSurfaces;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture.Surfaces;
import com.kltyton.lumenfx.client.render.decal.ParticleDecalDepth;
import com.kltyton.lumenfx.client.render.depth.OpaqueParticleDepthPass;
import com.kltyton.lumenfx.client.render.depth.ParticleCustomDepthPipelines;
import com.kltyton.lumenfx.client.render.depth.ParticleCustomDepthTargets;
import com.kltyton.lumenfx.client.render.depth.SceneDepthDefaults;
import com.kltyton.lumenfx.client.render.light.ParticleLightRenderer.PointDraw;
import com.kltyton.lumenfx.client.render.light.function.PointLightFunctionRenderer;
import com.kltyton.lumenfx.effect.render.light.scene.SceneDirectionalLight;
import com.kltyton.lumenfx.effect.render.light.scene.SceneIndirectLighting;
import com.kltyton.lumenfx.client.render.light.scene.SceneIndirectDiffuse;
import com.kltyton.lumenfx.client.render.light.scene.DeferredSkyLighting;
import com.kltyton.lumenfx.client.render.light.scene.DirectionalParticleLighting;
import com.kltyton.lumenfx.client.render.light.scene.LocalReflectionBindings;
import com.kltyton.lumenfx.client.render.light.ParticleLightRenderer;
import com.kltyton.lumenfx.client.render.light.scene.PointLightProjection;
import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.render.scene.material.MaterialPrimitiveFrame;
import com.kltyton.lumenfx.effect.render.light.ParticleLight;
import com.kltyton.lumenfx.effect.render.light.PrimitiveLighting;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.resource.texture.EffectTexture;
import com.kltyton.lumenfx.client.resource.texture.EffectTextures;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.effect.HighlightMapping;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.unity.UnityRendererBinding;
import com.kltyton.lumenfx.client.render.scene.material.MaterialInstanceUniforms;
import com.kltyton.lumenfx.client.render.scene.material.MaterialCollectionUniforms;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.effect.render.MaterialFog;
import com.kltyton.lumenfx.effect.render.TranslucencyPass;
import com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend;
import com.kltyton.lumenfx.client.render.material.blend.GammaParticleBlendTargets;
import com.kltyton.lumenfx.effect.render.vertex.VertexMaterialSettings;
import com.kltyton.lumenfx.effect.render.decal.DBufferTexture;
import com.kltyton.lumenfx.effect.render.fog.ExponentialHeightFog;
import com.kltyton.lumenfx.effect.render.fog.VolumetricFog;
import com.kltyton.lumenfx.client.render.scene.atmosphere.AerialPerspectiveBinding;
import com.kltyton.lumenfx.client.render.scene.atmosphere.AtmosphereMaterialLighting;
import com.kltyton.lumenfx.client.render.scene.atmosphere.AtmosphereMaterialTextures;
import com.kltyton.lumenfx.client.render.fog.HeightFogUniforms;
import com.kltyton.lumenfx.client.render.fog.FogView;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteFrame;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuRibbonFrame;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuMeshFrame;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraSceneInputs;
import com.kltyton.lumenfx.client.render.gpu.LumenFramePipeline;
import com.kltyton.lumenfx.client.render.gpu.LumenTranslucencyComposer;
import com.kltyton.lumenfx.client.render.mesh.MeshRendererUniforms;
import com.kltyton.lumenfx.client.render.mesh.MeshGeometryCache;
import com.kltyton.lumenfx.client.render.mesh.MeshDrawChunk;
import com.kltyton.lumenfx.client.render.mesh.nanite.NaniteMaterialGeometry;
import com.kltyton.lumenfx.client.render.mesh.nanite.NaniteWorldRenderer;
import com.kltyton.lumenfx.client.render.mesh.nanite.NaniteProgrammableRasterPipelines;
import com.kltyton.lumenfx.client.resource.texture.lighting.BlueNoiseTextures;
import com.kltyton.lumenfx.client.render.niagara.gpu.mesh.dynamic.NiagaraDynamicDrawGeometry;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import com.kltyton.lumenfx.client.render.motion.shader.MotionPipelineFactory;
import com.kltyton.lumenfx.client.render.translucency.TranslucencyLightingVolume;
import com.kltyton.lumenfx.client.render.translucency.TranslucencyLightingVolume.LocalLights;
import com.kltyton.lumenfx.client.render.translucency.TranslucencyLightingVolume.DirectionalLights;
import com.kltyton.lumenfx.client.render.light.forward.ForwardAtmosphereTransmittanceBinding;
import com.kltyton.lumenfx.client.render.light.forward.ForwardTranslucentLights;
import com.kltyton.lumenfx.client.render.light.forward.ForwardTranslucentLights.Features;
import com.kltyton.lumenfx.client.render.light.forward.ForwardTranslucentLights.LegacyEnergy;
import com.kltyton.lumenfx.client.render.light.forward.SurfaceTranslucencyEnvironment;
import com.kltyton.lumenfx.client.render.motion.shader.MotionShaderAdapter;
import com.kltyton.lumenfx.client.render.motion.shader.MotionShaderContractException;
import com.kltyton.lumenfx.client.render.temporal.geometry.ParticleMotionPassPlan;
import com.kltyton.lumenfx.client.render.temporal.geometry.ParticleMotionUniforms;
import com.kltyton.lumenfx.client.render.temporal.geometry.TranslucentMotionLogLayout;
import com.kltyton.lumenfx.client.render.temporal.geometry.TranslucentMotionReplayLog;
import com.kltyton.lumenfx.client.render.material.vertex.MaterialVertexShaders;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendEquation;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendOp;
import com.kltyton.lumenfx.effect.render.MaterialBlendOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.TreeMap;
import java.util.Comparator;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.api.client.VfxComponents;
import com.kltyton.lumenfx.api.client.parameter.RendererParameter;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.decal.DecalBuffers;
import com.kltyton.lumenfx.client.render.decal.DecalNormalHistory;
import com.kltyton.lumenfx.client.render.decal.DecalPipelines;
import com.kltyton.lumenfx.client.render.decal.NativeDecalMaterialResolver;
import com.kltyton.lumenfx.client.render.decal.ParticleDecalRenderer;
import com.kltyton.lumenfx.client.render.decal.ShaderpackDecalColorResolver;
import com.kltyton.lumenfx.client.render.mesh.MeshDrawSelection;
import com.kltyton.lumenfx.client.render.mesh.scene.MeshScenePrograms;
import com.kltyton.lumenfx.client.render.mesh.scene.MeshSceneView;
import com.kltyton.lumenfx.client.render.motion.MotionHistory;
import com.kltyton.lumenfx.client.render.niagara.ParticleMacroUV;
import com.kltyton.lumenfx.client.render.niagara.ParticleSceneDepth;
import com.kltyton.lumenfx.client.render.niagara.SpriteCutoutBuffers;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuMeshSorting;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteSorting;
import com.kltyton.lumenfx.client.render.scene.material.MaterialPrimitiveUniforms;
import com.kltyton.lumenfx.client.render.scene.material.MaterialViewUniforms;
import com.kltyton.lumenfx.client.render.scene.material.SceneColorCopy;
import com.kltyton.lumenfx.client.render.temporal.geometry.GeometryMotionRenderer;
import com.kltyton.lumenfx.client.render.texture.MaterialTextureBindings;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler;
import com.kltyton.lumenfx.compat.LumenCollections;
import com.kltyton.lumenfx.compat.LumenMath;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.scalability.NiagaraRibbonScalability;
import com.kltyton.lumenfx.effect.render.RibbonShapeGeometry;
import com.kltyton.lumenfx.effect.render.SpriteCutout;
import com.kltyton.lumenfx.effect.render.mesh.MeshRendererSettings;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.host.LumenMcCompat;
import com.mojang.logging.LogUtils;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;

/** Frame-owned instance uploads use the host's fenced transient allocator. */
public final class EffectGpuRenderer implements AutoCloseable {
    public enum Pass { SCENE, POINT_SHADOW, CUSTOM_DEPTH }
    private record ShadowPass(PointShadowParticleView view, ShadowDepthTarget target, ShadowRasterViews matrices,
                              int firstView, int endView) { }
    private record ShadowDraw(LumenGpuBufferSlice clip, @Nullable LumenGpuBufferSlice spotCaster, @Nullable LumenGpuBufferSlice directionalCaster) { }
    private record CustomDepthPass(ParticleCustomDepthTargets targets, Matrix4fc projection, boolean stencil) { }
    private record CustomDepthDraw(LumenRenderPipeline pipeline, @Nullable LumenGpuBufferSlice stencil) { }
    private final boolean pointShadow;
    private final boolean customDepth;
    private final boolean depthOnly;
    private final TranslucencyLightingVolume translucencyLighting = new TranslucencyLightingVolume();
    private TranslucencyLightingVolume.@Nullable Sample translucencyLightingSample;
    private SceneIndirectDiffuse.@Nullable Sample vertexTranslucencyIndirect;
    private final ForwardTranslucentLights forwardTranslucency = new ForwardTranslucentLights();
    private final DirectionalShadowRenderer directionalShadows = new DirectionalShadowRenderer();
    private final DirectionalShadowRenderer volumeDirectionalShadows =
            new DirectionalShadowRenderer(DirectionalShadowRenderer.VOLUME_CASCADE_LIMIT);
    private ForwardTranslucentLights.@Nullable Sample forwardTranslucencySample;
    private @Nullable SurfaceTranslucencyEnvironment surfaceTranslucencyEnvironment;
    private @Nullable AerialPerspectiveBinding aerialPerspective;
    private NiagaraSceneInputs.@Nullable Atmosphere materialAtmosphere;
    private final ParticleShadowPipelines shadowPipelines = new ParticleShadowPipelines();
    private final ParticleCustomDepthPipelines customDepthPipelines = new ParticleCustomDepthPipelines();
    private final SceneDepthDefaults sceneDepthDefaults = new SceneDepthDefaults();
    private @Nullable LumenGpuTextureView materialCustomDepth, materialCustomStencil;
    private @Nullable OwnedColorTarget blackMaterialScene, whiteMaterialScene;
    private static final NiagaraSceneInputs.Texture[] MATERIAL_DEFERRED_TEXTURES = {
            NiagaraSceneInputs.Texture.GBUFFER_A, NiagaraSceneInputs.Texture.GBUFFER_B, NiagaraSceneInputs.Texture.GBUFFER_C,
            NiagaraSceneInputs.Texture.SCENE_COLOR, NiagaraSceneInputs.Texture.SCREEN_SPACE_AO, NiagaraSceneInputs.Texture.GBUFFER_F,
            NiagaraSceneInputs.Texture.GBUFFER_D, NiagaraSceneInputs.Texture.PARTICLE_DIFFUSE,
            NiagaraSceneInputs.Texture.PARTICLE_F0, NiagaraSceneInputs.Texture.PARTICLE_SOURCE_MATERIAL
    };
    private static final String[] MATERIAL_DEFERRED_SAMPLERS = {
            "LfxMaterialGBufferA", "LfxMaterialGBufferB", "LfxMaterialGBufferC", "LfxMaterialRawSceneColor", "LfxMaterialSceneAO",
            "LfxMaterialGBufferF", "LfxMaterialGBufferD", "LfxMaterialParticleDiffuse",
            "LfxMaterialParticleF0", "LfxMaterialParticleSource"
    };
    private final LumenGpuTextureView[] materialDeferred = new LumenGpuTextureView[MATERIAL_DEFERRED_TEXTURES.length];
    private @Nullable OwnedColorTarget shadowSceneTexture;

    public EffectGpuRenderer() { this(Pass.SCENE); }
    public EffectGpuRenderer(Pass pass) {
        pointShadow = pass == Pass.POINT_SHADOW;
        customDepth = pass == Pass.CUSTOM_DEPTH;
        depthOnly = pointShadow || customDepth;
    }

    private final ParticleSceneDepth sceneDepth =
            new ParticleSceneDepth();
    private final SceneColorCopy isolatedSceneColor =
            new SceneColorCopy();
    private LumenGpuBufferSlice materialViewUniforms;
    private static final LumenVertexFormat SPRITES = LumenVertexFormat.builder(1)
            .addAttribute("Center", LumenGpuFormat.RGB32_FLOAT).addAttribute("SizeRotation", LumenGpuFormat.RGB32_FLOAT)
            .addAttribute("AtlasUV", LumenGpuFormat.RGBA32_FLOAT).addAttribute("Color", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("ParticleData", LumenGpuFormat.RGBA32_FLOAT).addAttribute("MaterialData", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("AtlasNextUV", LumenGpuFormat.RGBA32_FLOAT).addAttribute("SubUVControl", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("DynamicValid", LumenGpuFormat.R32_FLOAT)
            .addAttribute("SpriteVelocity", LumenGpuFormat.RGB32_FLOAT).addAttribute("SpriteFacing", LumenGpuFormat.RGB32_FLOAT)
            .addAttribute("SpriteAlignment", LumenGpuFormat.RGB32_FLOAT).addAttribute("SpriteConfig", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("SpritePivotBlend", LumenGpuFormat.RGB32_FLOAT)
            .addAttribute("SpriteSubImage", LumenGpuFormat.R32_FLOAT).build();
    private static final LumenVertexFormat RIBBONS = LumenVertexFormat.builder(1)
            .addAttribute("CenterA", LumenGpuFormat.RGB32_FLOAT).addAttribute("CenterB", LumenGpuFormat.RGB32_FLOAT)
            .addAttribute("OffsetA", LumenGpuFormat.RGB32_FLOAT).addAttribute("OffsetB", LumenGpuFormat.RGB32_FLOAT)
            .addAttribute("UvRanges", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("UvTransform", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("ColorA", LumenGpuFormat.RGBA32_FLOAT).addAttribute("ParticleA", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("CustomA", LumenGpuFormat.RGBA32_FLOAT).addAttribute("ColorB", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("ParticleB", LumenGpuFormat.RGBA32_FLOAT).addAttribute("CustomB", LumenGpuFormat.RGBA32_FLOAT)
            // Pack control, two UV ranges and the first center into three attributes, keeping the existing stream offsets.
            .addAttribute("RibbonControlVRange", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("RibbonVRange", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("RibbonVRangeCenterA", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("ParticleCenterB", LumenGpuFormat.RGB32_FLOAT).build();
    private static final LumenVertexFormat MESHES = LumenVertexFormat.builder(1)
            .addAttribute("Center", LumenGpuFormat.RGB32_FLOAT).addAttribute("Orientation", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("ScaleCamera", LumenGpuFormat.RGBA32_FLOAT).addAttribute("Velocity", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("Color", LumenGpuFormat.RGBA32_FLOAT).addAttribute("MaterialData", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("ParticleData", LumenGpuFormat.RGBA32_FLOAT).addAttribute("OwnerPositionScale", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("MeshOwnerRotation", LumenGpuFormat.RGBA32_FLOAT).build();
    private enum FogKind { HOST, EXPONENTIAL, VOLUMETRIC }

    private record SlabTreeLighting(boolean conserve, boolean preserve, boolean fuzz) {
        private static final SlabTreeLighting NONE = new SlabTreeLighting(false, false, false);

        static SlabTreeLighting forMaterial(MaterialDefinition material) {
            int features = material.particleLightingFeatures();
            if (material.adaptiveSubstrateWords() == 0 || (features & MaterialDefinition.SUBSTRATE_VOLUME) == 0)
                return NONE;
            var platform = NiagaraPlatforms.snapshot();
            return new SlabTreeLighting(
                    Objects.requireNonNull(platform.console("r.Shading.EnergyConservation")).bits() > 0,
                    Objects.requireNonNull(platform.console("r.Shading.EnergyPreservation")).bits() > 0,
                    (features & MaterialDefinition.SUBSTRATE_FUZZ) != 0);
        }

        boolean reflection() { return conserve || preserve; }
    }

    private record PipelineMaterial(Identifier fragmentShader, Set<String> samplers,
                                    MaterialDefinition.Blend blend, MaterialBlendOp blendOp, MaterialDepth depth, boolean cull, boolean hdr,
                                    MaterialFog fog, FogKind fogKind,
                                    int dynamicSlots, boolean ribbonParticleData, boolean depthProjection,
                                    boolean sceneDepth, boolean macroUV, int dbufferTextures, boolean receivesDecals, boolean sceneColor, int materialView,
                                    int sgUv4Mask, int customSceneTextures, int deferredSceneTextures,
                                    @Nullable VertexMaterialSettings vertexMaterial, boolean instanceParameters, List<String> materialCollections,
                                    List<VirtualTextureRead> virtualTextureReads, boolean virtualTextureFeedback,
                                    List<String> specularProfiles, List<String> toonProfiles, List<String> slabSubsurfaceProfiles,
                                    boolean adaptiveProfile, SlabTreeLighting slabTreeLighting,
                                    MaterialDefinition.TranslucencyVolume translucencyVolume, Features forwardFeatures,
                                    boolean singleLocalCapture, boolean usesAerialPerspective) {
        boolean usesTranslucencyVolume() { return translucencyVolume.usesVolume(); }
        boolean samplesTranslucencyPerPixel() { return translucencyVolume.samplesPerPixel(); }
        boolean usesForwardTranslucency() { return translucencyVolume == MaterialDefinition.TranslucencyVolume.SURFACE_PER_PIXEL; }
        boolean usesForwardAtmosphere() {
            return usesForwardTranslucency() && forwardFeatures.atmosphereTransmittance()
                    && fog.enabled() && fog.perPixel() && !sceneColor;
        }
        boolean usesSurfaceVolumeEnvironment() { return translucencyVolume == MaterialDefinition.TranslucencyVolume.SURFACE_VOLUME; }
        boolean usesVolumeIndirect() {
            return translucencyVolume.vertexMode() > 0 || translucencyVolume == MaterialDefinition.TranslucencyVolume.PIXEL;
        }

        static PipelineMaterial from(MaterialDefinition material, Features forwardFeatures, boolean hasAerialPerspective) {
            FogKind fog = material.renderSettings().fog() instanceof VolumetricFog ? FogKind.VOLUMETRIC
                    : material.renderSettings().fog() instanceof ExponentialHeightFog ? FogKind.EXPONENTIAL : FogKind.HOST;
            return new PipelineMaterial(material.fragmentShader(), Set.copyOf(material.textures().keySet()), material.blend(), material.blendOp(),
                    material.depth(), material.cull(), material.renderSettings().hdr(),
                    material.appliesBasePassFog() ? material.fog() : MaterialFog.NONE, fog,
                    material.dynamicSlots(), material.ribbonParticleData(), material.depthProjection(), material.sceneDepth(), material.macroUV(),
                    material.dbufferTextures(), material.receivesDecals(), material.sceneColor(), material.materialView(),
                    material.sgUv4Mask(), material.customSceneTextures(),
                    material.deferredSceneTextures(), material.vertexMaterial(),
                    material.instanceParameters().byteSize() != 0, material.materialCollections().stream().map(value -> value.uniform()).toList(),
                    material.virtualTextureReads(), material.virtualTextureFeedback(), material.specularProfiles(), material.toonProfiles(),
                    material.slabSubsurfaceProfiles(), (material.particleLightingFeatures() & MaterialDefinition.SUBSTRATE_DIFFUSION) != 0
                            && !material.slabSubsurfaceProfiles().isEmpty(), SlabTreeLighting.forMaterial(material),
                    material.translucencyVolume(), material.translucencyVolume().usesSurfaceEnvironment() || material.translucencyVolume().vertexMode() > 0
                            || material.translucencyVolume() == MaterialDefinition.TranslucencyVolume.PIXEL
                            ? forwardFeatures : Features.NONE,
                    material.translucencyVolume().usesSurfaceEnvironment() && forwardFeatures.localCaptures()
                            && !forwardFeatures.blendsLocalCaptures(material.highQualityForwardReflections()),
                    hasAerialPerspective && material.usesAerialPerspectiveFog());
        }
    }
    private record Key(PipelineMaterial material, EffectMesh.Kind kind, LumenGpuFormat format, boolean linearTarget,
                        boolean storesTransmission, boolean gpuSprite, boolean gpuRibbon, boolean disableCull, boolean cutout, boolean dbufferLookup,
                        boolean receivesDecals, boolean meshScene, boolean meshSceneCulling, boolean dynamicMesh,
                        boolean modulationOnly, boolean gammaTarget) {
        Key(MaterialDefinition material, EffectMesh.Kind kind, LumenGpuFormat format, boolean linearTarget,
             boolean storesTransmission, boolean gpuSprite, boolean gpuRibbon, boolean disableCull, boolean cutout, boolean dbufferLookup,
             boolean receivesDecals, Features forwardFeatures, boolean hasAerialPerspective) {
            this(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon, disableCull, cutout, dbufferLookup,
                    receivesDecals, false, false, false, forwardFeatures, hasAerialPerspective);
        }
        Key(MaterialDefinition material, EffectMesh.Kind kind, LumenGpuFormat format, boolean linearTarget,
             boolean storesTransmission, boolean gpuSprite, boolean gpuRibbon, boolean disableCull, boolean cutout, boolean dbufferLookup,
             boolean receivesDecals, boolean meshScene, boolean meshSceneCulling, boolean dynamicMesh, Features forwardFeatures,
             boolean hasAerialPerspective) {
            this(PipelineMaterial.from(material, forwardFeatures, hasAerialPerspective), kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon, disableCull, cutout,
                    dbufferLookup, receivesDecals, meshScene, meshSceneCulling, dynamicMesh, false, false);
        }

        Key modulation() {
            return new Key(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon, disableCull, cutout,
                    dbufferLookup, receivesDecals, meshScene, meshSceneCulling, dynamicMesh, true, false);
        }

        Key withDBuffer() {
            return new Key(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon, disableCull, cutout,
                    true, receivesDecals, meshScene, meshSceneCulling, dynamicMesh, modulationOnly, gammaTarget);
        }

        Key directlyTo(LumenGpuFormat colorFormat, boolean gamma) {
            return new Key(material, kind, colorFormat, !gamma, false, gpuSprite, gpuRibbon, disableCull, cutout,
                    dbufferLookup, receivesDecals, meshScene, meshSceneCulling, dynamicMesh, false, gamma);
        }
    }
    static final class Batch {
        EffectMesh.Key key;
        final List<EffectMesh> parts = new ArrayList<>();
        int bytes, instances, offset, uniformOffset;
        DrawState state;
        boolean worldSceneColor;
        @Nullable DrawState modulationState;
        double sortDistance;
        int sortLayer, sortPriority, sortQueue = 3000;
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        boolean hasBounds;
        float screenMinX, screenMinY, screenMaxX, screenMaxY;
        boolean screenFull;
        boolean commutativeAdditive;
        UnityRendererBinding.@Nullable Sorting unitySort;
        long unityInstanceId;
        NiagaraGpuSpriteFrame gpuSprite;
        NiagaraGpuRibbonFrame gpuRibbon;
        NiagaraGpuMeshFrame gpuMesh;
        @Nullable JsonGpuDrawBatch jsonGpu;
        @Nullable MaterialParametersOverride materialParameters;
        SpriteCutoutBuffers cutoutBuffers;
        List<? extends MeshDrawChunk> meshChunks = List.of();
        @Nullable Map<MeshDrawChunk, LumenGpuBuffer> reversedMeshIndices;
        LumenGpuBufferSlice meshUniforms;
        LumenGpuBufferSlice primitiveUniforms;
        @Nullable LumenGpuBufferSlice primitiveCapture;
        SceneIndirectDiffuse.@Nullable Sample opaqueIndirectDiffuse;
        SceneIndirectDiffuse.@Nullable Sample vertexTranslucencyIndirect;
        ForwardTranslucentLights.@Nullable Sample forwardTranslucencySample;
        @Nullable SurfaceTranslucencyEnvironment surfaceTranslucencyEnvironment;
        LumenGpuBufferSlice instanceUniforms;
        Map<String, LumenGpuBufferSlice> collectionUniforms = Map.of();
        LumenRenderPipeline motionPipeline;
        boolean motionZeroClear;
        @Nullable LumenGpuTextureView motionColorDepth;
        @Nullable Map<MeshDrawChunk, LumenGpuBufferSlice> meshCommands;
        List<NiagaraMaterialExtras.Chunk> extraChunks = List.of();
        MeshScenePrograms.Output meshScene;
        @Nullable Map<NiagaraMaterialExtras.Chunk, MeshScenePrograms.Output> meshSceneChunks;
        @Nullable LumenGpuFormat cachedFormat;
        boolean cachedLinearTarget;
        boolean cachedStoresTransmission;
        boolean cachedDBufferLookup;
        @Nullable Features cachedForwardFeatures;
        boolean cachedAerialPerspective;
        @Nullable DrawState cachedBaseState;
        @Nullable DrawState cachedDBufferState;
        @Nullable DrawState cachedModulationState;
        Batch(EffectMesh.Key key) { this.key = key; }
        Map<MeshDrawChunk, LumenGpuBuffer> reversedMeshIndicesMap() {
            if (reversedMeshIndices == null) reversedMeshIndices = new HashMap<>(2);
            return reversedMeshIndices;
        }
        LumenGpuBuffer reversedIndicesOrDefault(MeshDrawChunk chunk, LumenGpuBuffer fallback) {
            return reversedMeshIndices == null ? fallback : reversedMeshIndices.getOrDefault(chunk, fallback);
        }
        Map<MeshDrawChunk, LumenGpuBufferSlice> meshCommandsMap() {
            if (meshCommands == null) meshCommands = new HashMap<>(2);
            return meshCommands;
        }
        @Nullable LumenGpuBufferSlice meshCommand(MeshDrawChunk chunk) {
            return meshCommands == null ? null : meshCommands.get(chunk);
        }
        Map<NiagaraMaterialExtras.Chunk, MeshScenePrograms.Output> meshSceneChunksMap() {
            if (meshSceneChunks == null) meshSceneChunks = new HashMap<>(2);
            return meshSceneChunks;
        }
        MeshScenePrograms.@Nullable Output meshSceneChunk(NiagaraMaterialExtras.Chunk chunk) {
            return meshSceneChunks == null ? null : meshSceneChunks.get(chunk);
        }
        void reset() { parts.clear(); bytes = 0; instances = 0; minX = minY = minZ = Float.POSITIVE_INFINITY; maxX = maxY = maxZ = Float.NEGATIVE_INFINITY; hasBounds = false; screenFull = true; commutativeAdditive = false; gpuSprite = null; gpuRibbon = null; gpuMesh = null; jsonGpu = null; materialParameters = null; modulationState = null; primitiveCapture = null; opaqueIndirectDiffuse = null; vertexTranslucencyIndirect = null; forwardTranslucencySample = null; surfaceTranslucencyEnvironment = null; unitySort = null; unityInstanceId = 0; motionColorDepth = null; if (meshCommands != null) meshCommands.clear(); if (reversedMeshIndices != null) reversedMeshIndices.clear(); extraChunks = List.of(); meshScene = null; if (meshSceneChunks != null) meshSceneChunks.clear(); }
        void reuse(EffectMesh.Key nextKey) {
            var prev = this.key;
            if (prev != nextKey && (prev.material() != nextKey.material()
                    || prev.kind() != nextKey.kind()
                    || prev.disableCull() != nextKey.disableCull()
                    || prev.receivesDecals() != nextKey.receivesDecals()
                    || !Objects.equals(prev.cutout(), nextKey.cutout())
                    || prev.mesh() != nextKey.mesh())) {
                cachedBaseState = null;
                cachedDBufferState = null;
                cachedModulationState = null;
            }
            this.key = nextKey;
            reset();
        }
        void add(EffectMesh mesh) {
            if (parts.isEmpty()) materialParameters = mesh.materialParameters();
            parts.add(mesh);
            bytes = Math.addExact(bytes, mesh.byteSize());
            instances = Math.addExact(instances, mesh.instanceCount());
            if (mesh.hasBounds()) {
                if (mesh.minX() < minX) minX = mesh.minX();
                if (mesh.minY() < minY) minY = mesh.minY();
                if (mesh.minZ() < minZ) minZ = mesh.minZ();
                if (mesh.maxX() > maxX) maxX = mesh.maxX();
                if (mesh.maxY() > maxY) maxY = mesh.maxY();
                if (mesh.maxZ() > maxZ) maxZ = mesh.maxZ();
                hasBounds = true;
            }
            setSortOrder(mesh.depth(), mesh.materialPrimitive());
        }
        boolean niagaraTranslucent() {
            return key.material().blend().translucent()
                    && (gpuSprite != null || gpuRibbon != null || gpuMesh != null
                            || !parts.isEmpty() && LumenCollections.first(parts).niagaraRenderer());
        }
        boolean orderedMultiply() {
            return key.material().blend() == MaterialDefinition.Blend.MODULATE
                    && key.material().blendOp() == MaterialBlendOp.ADD
                    && !parts.isEmpty() && LumenCollections.first(parts).unityRenderer() != null;
        }
        void setSortOrder(double distanceKey, @Nullable MaterialPrimitiveFrame primitive) {
            if (jsonGpu != null) {
                sortLayer = 0;
                var b = key.material().blend();
                boolean isAdditive = b == MaterialDefinition.Blend.ADD
                        || b == MaterialDefinition.Blend.ADDITIVE
                        || b == MaterialDefinition.Blend.SOFT_ADDITIVE;
                sortQueue = isAdditive ? 3001 : 3000;
                sortPriority = jsonGpu.sortOrder();
                sortDistance = distanceKey;
                unitySort = null;
                unityInstanceId = 0;
                return;
            }
            boolean niagara = niagaraTranslucent();
            var sort = niagara && primitive != null ? primitive.translucencySort() : null;
            var mesh = parts.isEmpty() ? null : LumenCollections.first(parts);
            var unity = !niagara && key.material().blend().translucent() && mesh != null
                    ? mesh.unityRenderer() : null;
            unitySort = unity == null ? null : unity.sorting();
            unityInstanceId = unitySort != null && unitySort.grouped() && mesh != null ? mesh.unityInstanceId() : 0;
            if (unitySort != null) {
                var rootGroup = unitySort.rootGroup();
                sortLayer = rootGroup != null ? rootGroup.layer() : unitySort.layer();
                sortPriority = rootGroup != null ? rootGroup.order() : unitySort.order();
                sortQueue = unitySort.queue();
                sortDistance = rootGroup != null ? distanceKey : unitySort.applyDistanceBias(distanceKey);
            } else {
                sortLayer = 0;
                sortQueue = 3000;
                sortPriority = sort != null ? sort.priority() : niagara ? 0 : key.sortOrder();
                sortDistance = sort == null ? distanceKey : sort.adjustedDistanceKey(distanceKey);
            }
        }
        int rendererOrder() { return niagaraTranslucent() ? key.sortOrder() : 0; }
        long rendererSubmission() { return niagaraTranslucent() ? key.primitive() : 0; }
        boolean readsPartialDepth() {
            if (gpuSprite != null) return gpuSprite.readsPartialDepth();
            if (gpuRibbon != null) return gpuRibbon.readsPartialDepth();
            return gpuMesh != null && gpuMesh.readsPartialDepth();
        }
        boolean firstPerson() {
            return jsonGpu != null ? false
                    : gpuSprite != null ? gpuSprite.firstPerson() : gpuRibbon != null ? gpuRibbon.firstPerson()
                    : gpuMesh != null ? gpuMesh.firstPerson() : LumenCollections.first(parts).firstPerson();
        }
        int materialViewInputs() {
            return key.material().materialView(firstPerson());
        }
        boolean needsMaterialView() {
            var vertex = key.material().vertexMaterial();
            return key.material().materialView() != 0 || vertex != null && vertex.firstPersonInputs() != 0;
        }
        boolean needsMeshScene() {
            return key.mesh() != null && key.mesh().renderer().sceneTransforms()
                    != MeshRendererSettings.SceneTransforms.LEGACY;
        }
    }

    private static int compareUnityGroups(Batch a, Batch b) {
        var sortA = a.unitySort;
        var sortB = b.unitySort;
        boolean groupedA = sortA != null && sortA.grouped();
        boolean groupedB = sortB != null && sortB.grouped();
        if (groupedA != groupedB) return Boolean.compare(groupedA, groupedB);
        if (!groupedA) return 0;
        int instance = Long.compare(a.unityInstanceId, b.unityInstanceId);
        if (instance != 0) return instance;
        var groupsA = sortA.groups();
        var groupsB = sortB.groups();
        var rootA = LumenCollections.first(groupsA);
        var rootB = LumenCollections.first(groupsB);
        if (!rootA.id().equals(rootB.id()) || rootA.hierarchyOrder() != rootB.hierarchyOrder()) {
            int rootHierarchy = Integer.compare(rootA.hierarchyOrder(), rootB.hierarchyOrder());
            if (rootHierarchy != 0) return rootHierarchy;
            return rootA.id().compareTo(rootB.id());
        }
        int maxDepth = Math.max(groupsA.size(), groupsB.size());
        for (int depth = 1; depth <= maxDepth; depth++) {
            boolean hasGroupA = depth < groupsA.size();
            boolean hasGroupB = depth < groupsB.size();
            int layerA = hasGroupA ? groupsA.get(depth).layer() : sortA.layer();
            int layerB = hasGroupB ? groupsB.get(depth).layer() : sortB.layer();
            int layerCmp = Integer.compare(layerA, layerB);
            if (layerCmp != 0) return layerCmp;
            int orderA = hasGroupA ? groupsA.get(depth).order() : sortA.order();
            int orderB = hasGroupB ? groupsB.get(depth).order() : sortB.order();
            int orderCmp = Integer.compare(orderA, orderB);
            if (orderCmp != 0) return orderCmp;
            int hierarchyA = hasGroupA ? groupsA.get(depth).hierarchyOrder() : sortA.hierarchyOrder();
            int hierarchyB = hasGroupB ? groupsB.get(depth).hierarchyOrder() : sortB.hierarchyOrder();
            int hierarchyCmp = Integer.compare(hierarchyA, hierarchyB);
            if (hierarchyCmp != 0) return hierarchyCmp;
            if (hasGroupA != hasGroupB) return Boolean.compare(hasGroupA, hasGroupB);
            if (!hasGroupA) return 0;
            int groupIdCmp = groupsA.get(depth).id().compareTo(groupsB.get(depth).id());
            if (groupIdCmp != 0) return groupIdCmp;
        }
        return 0;
    }

    private static final Comparator<Batch> DRAW_ORDER =
            Comparator.<Batch>comparingInt(batch -> batch.key.material().translucencyPass().ordinal())
                    .thenComparingInt(batch -> batch.sortLayer)
                    .thenComparingInt(batch -> batch.sortPriority)
                    .thenComparingInt(batch -> batch.sortQueue)
                    .thenComparing(Comparator.comparingDouble((Batch batch) -> batch.sortDistance).reversed())
                    .thenComparing(EffectGpuRenderer::compareUnityGroups)
                    // Niagara's sort hint orders renderers submitted by one primitive, after the view's primitive sort.
                    .thenComparingInt(Batch::rendererOrder)
                    .thenComparingLong(Batch::rendererSubmission)
                    .thenComparingInt(batch -> batch.key.drawRun());

    static List<EffectMesh> sortMeshesForDraw(List<EffectMesh> meshes) {
        var ordered = new ArrayList<Batch>(meshes.size());
        for (EffectMesh mesh : meshes) {
            var batch = new Batch(mesh.key());
            batch.add(mesh);
            ordered.add(batch);
        }
        ordered.sort(DRAW_ORDER);
        var result = new ArrayList<EffectMesh>(ordered.size());
        for (Batch batch : ordered) {
            result.add(LumenCollections.first(batch.parts));
        }
        return result;
    }
    private static final class FastStateKey {
        MaterialDefinition material;
        EffectMesh.Kind kind;
        LumenGpuFormat format;
        int flags;
        Features forwardFeatures;
        int hash;

        FastStateKey() { }

        FastStateKey set(MaterialDefinition material, EffectMesh.Kind kind, LumenGpuFormat format, boolean linearTarget,
                         boolean storesTransmission, boolean gpuSprite, boolean gpuRibbon, boolean disableCull,
                         boolean cutout, boolean dbufferLookup, boolean receivesDecals, boolean meshScene,
                         boolean meshSceneCulling, boolean dynamicMesh, Features forwardFeatures, boolean hasAerialPerspective) {
            this.material = material;
            this.kind = kind;
            this.format = format;
            this.forwardFeatures = forwardFeatures;
            int f = (linearTarget ? 1 : 0)
                    | (storesTransmission ? 2 : 0)
                    | (gpuSprite ? 4 : 0)
                    | (gpuRibbon ? 8 : 0)
                    | (disableCull ? 16 : 0)
                    | (cutout ? 32 : 0)
                    | (dbufferLookup ? 64 : 0)
                    | (receivesDecals ? 128 : 0)
                    | (meshScene ? 256 : 0)
                    | (meshSceneCulling ? 512 : 0)
                    | (dynamicMesh ? 1024 : 0)
                    | (hasAerialPerspective ? 2048 : 0);
            this.flags = f;
            int h = System.identityHashCode(material);
            h = 31 * h + kind.ordinal();
            h = 31 * h + format.ordinal();
            h = 31 * h + f;
            h = 31 * h + forwardFeatures.hashCode();
            this.hash = h;
            return this;
        }

        FastStateKey copy() {
            var copy = new FastStateKey();
            copy.material = this.material;
            copy.kind = this.kind;
            copy.format = this.format;
            copy.flags = this.flags;
            copy.forwardFeatures = this.forwardFeatures;
            copy.hash = this.hash;
            return copy;
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object o) {
            return o instanceof FastStateKey other
                    && material == other.material
                    && kind == other.kind
                    && format == other.format
                    && flags == other.flags
                    && forwardFeatures.equals(other.forwardFeatures);
        }
    }

    private static final class UniformSlotKey {
        MaterialDefinition material;
        @Nullable MaterialParametersOverride materialParameters;
        boolean firstPerson;
        int widthSegments;
        SpriteCoverage coverage;
        int hash;

        UniformSlotKey() { }

        UniformSlotKey set(MaterialDefinition material,
                           @Nullable MaterialParametersOverride materialParameters,
                           boolean firstPerson, int widthSegments, SpriteCoverage coverage) {
            this.material = material;
            this.materialParameters = materialParameters;
            this.firstPerson = firstPerson;
            this.widthSegments = widthSegments;
            this.coverage = coverage;
            int h = System.identityHashCode(material);
            h = 31 * h + Objects.hashCode(materialParameters);
            h = 31 * h + (firstPerson ? 1 : 0);
            h = 31 * h + widthSegments;
            h = 31 * h + coverage.hashCode();
            this.hash = h;
            return this;
        }

        UniformSlotKey copy() {
            var copy = new UniformSlotKey();
            copy.material = this.material;
            copy.materialParameters = this.materialParameters;
            copy.firstPerson = this.firstPerson;
            copy.widthSegments = this.widthSegments;
            copy.coverage = this.coverage;
            copy.hash = this.hash;
            return copy;
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object o) {
            return o instanceof UniformSlotKey other
                    && material == other.material
                    && Objects.equals(materialParameters, other.materialParameters)
                    && firstPerson == other.firstPerson
                    && widthSegments == other.widthSegments
                    && coverage.equals(other.coverage);
        }
    }

    private static final class CoalesceKey {
        @Nullable DrawState state;
        MaterialDefinition material;
        @Nullable MaterialParametersOverride materialParameters;
        EffectMesh.Kind kind;
        int widthSegments;
        int drawRun;
        int extraFloatsPerInstance;
        int flags;
        SpriteCoverage coverage;
        @Nullable SpriteCutout cutout;
        @Nullable MeshBatchGeometry meshGeometry;
        @Nullable MaterialPrimitiveFrame materialPrimitive;
        @Nullable UnityRendererBinding unityRenderer;
        long unityInstanceId;
        int hash;

        CoalesceKey() { }

        CoalesceKey set(@Nullable DrawState state, EffectMesh.Key key,
                        @Nullable MaterialParametersOverride materialParameters,
                        boolean firstPerson, boolean orderedMultiply,
                        EffectMesh part, long unityInstanceId) {
            this.state = state;
            this.material = key.material();
            this.materialParameters = materialParameters;
            this.kind = key.kind();
            this.widthSegments = key.widthSegments();
            this.drawRun = key.drawRun();
            this.extraFloatsPerInstance = part.extraFloatsPerInstance();
            this.coverage = key.coverage();
            this.cutout = key.cutout();
            this.meshGeometry = key.mesh();
            this.materialPrimitive = part.materialPrimitive();
            this.unityRenderer = part.unityRenderer();
            this.unityInstanceId = unityInstanceId;
            int f = (key.disableCull() ? 1 : 0)
                    | (key.particleMotion() ? 2 : 0)
                    | (key.componentVelocity() ? 4 : 0)
                    | (key.receivesDecals() ? 8 : 0)
                    | (firstPerson ? 16 : 0)
                    | (orderedMultiply ? 32 : 0)
                    | (part.directionalRibbonBasis() ? 64 : 0)
                    | (part.needsMaterialBasis() ? 128 : 0)
                    | (part.niagaraRenderer() ? 256 : 0);
            this.flags = f;
            int h = System.identityHashCode(state);
            h = 31 * h + System.identityHashCode(this.material);
            h = 31 * h + Objects.hashCode(this.materialParameters);
            h = 31 * h + this.kind.ordinal();
            h = 31 * h + this.widthSegments;
            h = 31 * h + this.drawRun;
            h = 31 * h + this.extraFloatsPerInstance;
            h = 31 * h + f;
            h = 31 * h + this.coverage.hashCode();
            h = 31 * h + Objects.hashCode(this.cutout);
            h = 31 * h + Objects.hashCode(this.meshGeometry);
            h = 31 * h + Objects.hashCode(this.materialPrimitive);
            h = 31 * h + Objects.hashCode(this.unityRenderer);
            h = 31 * h + Long.hashCode(unityInstanceId);
            this.hash = h;
            return this;
        }

        CoalesceKey copy() {
            var copy = new CoalesceKey();
            copy.state = this.state;
            copy.material = this.material;
            copy.materialParameters = this.materialParameters;
            copy.kind = this.kind;
            copy.widthSegments = this.widthSegments;
            copy.drawRun = this.drawRun;
            copy.extraFloatsPerInstance = this.extraFloatsPerInstance;
            copy.flags = this.flags;
            copy.coverage = this.coverage;
            copy.cutout = this.cutout;
            copy.meshGeometry = this.meshGeometry;
            copy.materialPrimitive = this.materialPrimitive;
            copy.unityRenderer = this.unityRenderer;
            copy.unityInstanceId = this.unityInstanceId;
            copy.hash = this.hash;
            return copy;
        }

        @Override public int hashCode() { return hash; }

        @Override public boolean equals(Object o) {
            return o instanceof CoalesceKey other
                    && state == other.state
                    && material == other.material
                    && Objects.equals(materialParameters, other.materialParameters)
                    && kind == other.kind
                    && widthSegments == other.widthSegments
                    && drawRun == other.drawRun
                    && extraFloatsPerInstance == other.extraFloatsPerInstance
                    && flags == other.flags
                    && unityInstanceId == other.unityInstanceId
                    && coverage.equals(other.coverage)
                    && Objects.equals(cutout, other.cutout)
                    && Objects.equals(meshGeometry, other.meshGeometry)
                    && Objects.equals(materialPrimitive, other.materialPrimitive)
                    && Objects.equals(unityRenderer, other.unityRenderer);
        }
    }

    private static final int COALESCE_PASS_BUCKETS = 1 + TranslucencyPass.values().length;

    private static IntArrayList[] createPassBuckets() {
        var buckets = new IntArrayList[COALESCE_PASS_BUCKETS];
        for (int i = 0; i < buckets.length; i++) buckets[i] = new IntArrayList(32);
        return buckets;
    }

    private final Map<Key, DrawState> states = new HashMap<>();
    private final Map<FastStateKey, DrawState> fastStates = new HashMap<>();
    private final FastStateKey probeFastStateKey = new FastStateKey();
    private final Object2IntOpenHashMap<UniformSlotKey> frameUniformSlots = new Object2IntOpenHashMap<>();
    private final UniformSlotKey probeUniformSlotKey = new UniformSlotKey();
    private final List<Batch> uniqueUniformBatches = new ArrayList<>();
    private final List<Batch> coalescedDrawing = new ArrayList<>();
    private final Object2IntOpenHashMap<CoalesceKey> coalesceLastIndex = new Object2IntOpenHashMap<>();
    private final CoalesceKey probeCoalesceKey = new CoalesceKey();
    private final IntArrayList[] coalescePassAll = createPassBuckets();
    private final IntArrayList[] coalescePassBlockers = createPassBuckets();
    private final Map<Key, DrawState> naniteStates = new HashMap<>();
    private final NaniteProgrammableRasterPipelines naniteProgrammable = new NaniteProgrammableRasterPipelines();
    private final MaterialVertexShaders vertexMaterials = new MaterialVertexShaders(
            LumenGpu.defaultShaderSource());
    private final Map<SpriteCutout, SpriteCutoutBuffers> cutouts = new HashMap<>();
    private final MeshGeometryCache staticMeshes = new MeshGeometryCache();
    private final ParticleLightRenderer lights = new ParticleLightRenderer();
    private final DeferredSkyLighting deferredSkyLighting = new DeferredSkyLighting();
    private final DirectionalParticleLighting directionalParticleLighting = new DirectionalParticleLighting();
    private final LocalReflectionBindings localReflections = new LocalReflectionBindings();
    private @Nullable LumenGpuTextureView materialReflectionEnergy;
    private final OpaqueParticleSurfaces opaqueParticleSurfaces = new OpaqueParticleSurfaces();
    private final LegacySubsurfaceScattering subsurfaceScattering = new LegacySubsurfaceScattering();
    private final AdaptiveParticleReplayPipelines adaptiveParticleReplays = new AdaptiveParticleReplayPipelines();
    private final ParticleDecalDepth particleDecalDepth = new ParticleDecalDepth();
    private final PointLightFunctionRenderer pointFunctions = new PointLightFunctionRenderer();
    private final ParticleDecalRenderer decals =
            new ParticleDecalRenderer();
    private final NativeDecalMaterialResolver nativeDecalMaterials =
            new NativeDecalMaterialResolver();
    private final ShaderpackDecalColorResolver shaderpackDecalColors =
            new ShaderpackDecalColorResolver();
    private long maximumMeshTexels;
    private final Map<ExponentialHeightFog, LumenGpuBufferSlice> fogUniforms = new HashMap<>();
    private final FogView fogView = new FogView();
    private static final Identifier UNITY_PARTICLE_SHADER = LumenFx.id("core/unity_particle");
    private static final Identifier UNITY_PARTICLE_LIT_VERTEX = LumenFx.id("core/unity_particle_lit");
    private static final Vector4f UNIT_COLOR = new Vector4f(1, 1, 1, 1);

    private static SceneIndirectLighting materialIndirectLighting(MaterialDefinition material, boolean sceneTarget) {
        return sceneTarget ? material.renderSettings().indirectLighting() : SceneIndirectLighting.NONE;
    }

    private static SceneIndirectLighting resolveOpaqueIndirectLighting(EffectFrame frame, NaniteWorldRenderer.@Nullable Frame nanite,
                                                                       SceneIndirectLighting fallback) {
        for (var mesh : frame.meshes()) {
            var mat = mesh.key().material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE && !mat.renderSettings().indirectLighting().equals(SceneIndirectLighting.NONE))
                return mat.renderSettings().indirectLighting();
        }
        for (var sprite : frame.gpuSprites()) {
            var mat = sprite.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE && !mat.renderSettings().indirectLighting().equals(SceneIndirectLighting.NONE))
                return mat.renderSettings().indirectLighting();
        }
        for (var ribbon : frame.gpuRibbons()) {
            var mat = ribbon.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE && !mat.renderSettings().indirectLighting().equals(SceneIndirectLighting.NONE))
                return mat.renderSettings().indirectLighting();
        }
        for (var mesh : frame.gpuMeshes()) {
            var mat = mesh.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE && !mat.renderSettings().indirectLighting().equals(SceneIndirectLighting.NONE))
                return mat.renderSettings().indirectLighting();
        }
        if (nanite != null) {
            for (var surface : nanite.surfaces()) {
                var mat = surface.material();
                if (surface.drawsInMainPass() && mat.blend() == MaterialDefinition.Blend.OPAQUE
                        && !mat.renderSettings().indirectLighting().equals(SceneIndirectLighting.NONE))
                    return mat.renderSettings().indirectLighting();
            }
        }
        return fallback;
    }

    private static boolean hasOpaqueIndirectLighting(EffectFrame frame, NaniteWorldRenderer.@Nullable Frame nanite,
                                                     SceneIndirectLighting fallback, NiagaraPlatformEnvironment platform) {
        if (SceneIndirectDiffuse.hasOpaqueBasePassLighting(fallback, platform)) return true;
        for (var mesh : frame.meshes()) {
            var mat = mesh.key().material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE
                    && SceneIndirectDiffuse.hasOpaqueBasePassLighting(mat.renderSettings().indirectLighting(), platform))
                return true;
        }
        for (var sprite : frame.gpuSprites()) {
            var mat = sprite.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE
                    && SceneIndirectDiffuse.hasOpaqueBasePassLighting(mat.renderSettings().indirectLighting(), platform))
                return true;
        }
        for (var ribbon : frame.gpuRibbons()) {
            var mat = ribbon.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE
                    && SceneIndirectDiffuse.hasOpaqueBasePassLighting(mat.renderSettings().indirectLighting(), platform))
                return true;
        }
        for (var mesh : frame.gpuMeshes()) {
            var mat = mesh.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE
                    && SceneIndirectDiffuse.hasOpaqueBasePassLighting(mat.renderSettings().indirectLighting(), platform))
                return true;
        }
        if (nanite != null) {
            for (var surface : nanite.surfaces()) {
                if (surface.drawsInMainPass() && surface.material().blend() == MaterialDefinition.Blend.OPAQUE
                        && SceneIndirectDiffuse.hasOpaqueBasePassLighting(surface.material().renderSettings().indirectLighting(), platform))
                    return true;
            }
        }
        return false;
    }

    private static boolean hasOpaqueDeferredSkyLighting(EffectFrame frame, NaniteWorldRenderer.@Nullable Frame nanite,
                                                        SceneIndirectLighting fallback) {
        if (DeferredSkyLighting.active(fallback)) return true;
        for (var mesh : frame.meshes()) {
            var mat = mesh.key().material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE
                    && DeferredSkyLighting.active(mat.renderSettings().indirectLighting()))
                return true;
        }
        for (var sprite : frame.gpuSprites()) {
            var mat = sprite.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE
                    && DeferredSkyLighting.active(mat.renderSettings().indirectLighting()))
                return true;
        }
        for (var ribbon : frame.gpuRibbons()) {
            var mat = ribbon.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE
                    && DeferredSkyLighting.active(mat.renderSettings().indirectLighting()))
                return true;
        }
        for (var mesh : frame.gpuMeshes()) {
            var mat = mesh.material();
            if (mat.blend() == MaterialDefinition.Blend.OPAQUE
                    && DeferredSkyLighting.active(mat.renderSettings().indirectLighting()))
                return true;
        }
        if (nanite != null) {
            for (var surface : nanite.surfaces()) {
                if (surface.drawsInMainPass() && surface.material().blend() == MaterialDefinition.Blend.OPAQUE
                        && DeferredSkyLighting.active(surface.material().renderSettings().indirectLighting()))
                    return true;
            }
        }
        return false;
    }

    private static boolean isSeparateLayerSafe(MaterialDefinition material) {
        if (material.blend() == MaterialDefinition.Blend.OPAQUE) return false;
        if (material.blend() == MaterialDefinition.Blend.MODULATE || material.blend() == MaterialDefinition.Blend.HOLDOUT) return true;
        boolean dualSource = (material.blend() == MaterialDefinition.Blend.COLORED_TRANSMITTANCE
                || material.blend() == MaterialDefinition.Blend.SOFT_ADDITIVE
                    && material.blendOp() == MaterialBlendOp.ADD
                    && material.fragmentShader().equals(UNITY_PARTICLE_SHADER)
                    && material.translucencyPass() != TranslucencyPass.AFTER_MOTION_BLUR)
                && ParticleDualSourceBlend.supported(LumenGpu.getDevice());
        if (dualSource) return material.blendOp() == MaterialBlendOp.ADD;
        if (material.blend() == MaterialDefinition.Blend.COLORED_TRANSMITTANCE)
            return LumenTranslucencyComposer.supportsOffscreenLayer(authoredBlend(MaterialDefinition.Blend.PREMULTIPLIED, material.blendOp()).orElse(null));
        return LumenTranslucencyComposer.supportsOffscreenLayer(authoredBlend(material.blend(), material.blendOp()).orElse(null));
    }

    private static Optional<LumenBlendFunction> authoredBlend(MaterialDefinition.Blend mode, MaterialBlendOp op) {
        LumenBlendOp gpuOp = op.gpu();
        if (mode == MaterialDefinition.Blend.OPAQUE) return Optional.empty();
        if (gpuOp == LumenBlendOp.ADD) {
            return switch (mode) {
                case ADD -> Optional.of(LumenBlendFunction.ADDITIVE);
                case ADDITIVE -> Optional.of(LumenBlendFunction.LIGHTNING);
                case SOFT_ADDITIVE -> Optional.of(new LumenBlendFunction(LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_COLOR,
                        LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA));
                case ALPHA -> Optional.of(LumenBlendFunction.TRANSLUCENT);
                case PREMULTIPLIED, COLORED_TRANSMITTANCE -> Optional.of(LumenBlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA);
                case HOLDOUT -> Optional.of(new LumenBlendFunction(LumenBlendFactor.ZERO, LumenBlendFactor.ONE_MINUS_SRC_ALPHA,
                        LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA));
                case MODULATE -> Optional.of(new LumenBlendFunction(LumenBlendFactor.DST_COLOR, LumenBlendFactor.ZERO));
                case OPAQUE -> Optional.empty();
            };
        }
        return switch (mode) {
            case ADD -> Optional.of(blendWithOp(LumenBlendFactor.ONE, LumenBlendFactor.ONE, LumenBlendFactor.ONE, LumenBlendFactor.ONE, gpuOp));
            case ADDITIVE -> Optional.of(blendWithOp(LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE, LumenBlendFactor.ONE, LumenBlendFactor.ONE, gpuOp));
            case SOFT_ADDITIVE -> Optional.of(blendWithOp(LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_COLOR,
                    LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA, gpuOp));
            case ALPHA -> Optional.of(blendWithOp(LumenBlendFactor.SRC_ALPHA, LumenBlendFactor.ONE_MINUS_SRC_ALPHA,
                    LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA, gpuOp));
            case PREMULTIPLIED, COLORED_TRANSMITTANCE -> Optional.of(blendWithOp(LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA,
                    LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA, gpuOp));
            case HOLDOUT -> Optional.of(blendWithOp(LumenBlendFactor.ZERO, LumenBlendFactor.ONE_MINUS_SRC_ALPHA,
                    LumenBlendFactor.ONE, LumenBlendFactor.ONE_MINUS_SRC_ALPHA, gpuOp));
            case MODULATE -> Optional.of(blendWithOp(LumenBlendFactor.DST_COLOR, LumenBlendFactor.ZERO,
                    LumenBlendFactor.ZERO, LumenBlendFactor.ONE, gpuOp));
            case OPAQUE -> Optional.empty();
        };
    }

    private static LumenBlendFunction blendWithOp(LumenBlendFactor srcRgb, LumenBlendFactor dstRgb,
                                             LumenBlendFactor srcAlpha, LumenBlendFactor dstAlpha, LumenBlendOp op) {
        return new LumenBlendFunction(new LumenBlendEquation(srcRgb, dstRgb, op),
                new LumenBlendEquation(srcAlpha, dstAlpha, LumenBlendOp.ADD));
    }
    private static final Vector3f ZERO_VEC3 = new Vector3f();
    private static final Matrix4f IDENTITY_MATRIX = new Matrix4f();
    private final Map<EffectMesh.Key, Batch> batches = new LinkedHashMap<>();
    private final List<Batch> uniqueBatchPool = new ArrayList<>();
    private int uniqueBatchPoolUsed;
    private final List<Batch> drawing = new ArrayList<>();
    private final Map<MaterialDefinition, LumenGpuBufferSlice> instanceParameters = new IdentityHashMap<>();
    private final Map<Integer, LumenGpuBufferSlice> captureSelections = new HashMap<>();
    private final List<Batch> opaqueBatches = new ArrayList<>();
    private final List<Batch> translucentBatches = new ArrayList<>();
    private final List<Batch> receiverBatches = new ArrayList<>();
    private final List<Batch> stageBatches = new ArrayList<>();
    private final List<Batch> modulationBatches = new ArrayList<>();
    private final List<Batch> orderedBeforeDof = new ArrayList<>();
    private final GammaParticleBlendTargets gammaBlendTargets = new GammaParticleBlendTargets();
    private final List<Batch> motionBatches = new ArrayList<>();
    private final List<Batch> motionOpaque = new ArrayList<>();
    private final List<Batch> motionTranslucent = new ArrayList<>();
    private final Vector3f scratchRight = new Vector3f(), scratchUp = new Vector3f();
    private final Matrix4f scratchDepthProjection = new Matrix4f(), scratchMacroProjection = new Matrix4f(),
            scratchCoalesceProj = new Matrix4f(), scratchCoalesceViewProj = new Matrix4f(),
            scratchTranslucencyProjection = new Matrix4f(), scratchDynamicModelView = new Matrix4f(),
            scratchUnjitteredProjection = new Matrix4f(), scratchVolumeView = new Matrix4f(),
            scratchMaterialProjection = new Matrix4f(), scratchDecalProjection = new Matrix4f(),
            scratchLightProjection = new Matrix4f();
    private final List<Batch> depthAwareGroup = new ArrayList<>();
    private static final Logger LOGGER = LogUtils.getLogger();
    private long releaseEpoch;
    private long generation = Long.MIN_VALUE;
    private @Nullable Object generationDevice;
    private boolean sceneHasDecals;
    private long prewarmedGeneration = Long.MIN_VALUE;
    private @Nullable Object prewarmedDevice;
    private static final Object PREWARM_FRAME_IDENTITY = new Object();
    private final Set<LumenRenderPipeline> precompiledPipelines = new HashSet<>();
    private final Map<ParticlePipelineKey, LumenRenderPipeline> linkedParticlePipelines = new HashMap<>();
    private @Nullable MaterialPrewarm activeMaterialReload;
    private boolean prewarming;
    private boolean prewarmDryRun;
    private int nextPipeline;
    private final NiagaraMaterialExtras materialExtras = new NiagaraMaterialExtras();
    private final VertexStreamRing vertexStreamRing = new VertexStreamRing();
    private MotionShaderAdapter motionShaders;
    private LumenGpuBufferSlice motionUniforms;
    private @Nullable LumenGpuTexture opaqueMotionDepthTexture;
    private @Nullable LumenGpuTextureView opaqueMotionDepthView;
    private boolean motionHistoryValid;
    private double frameMotionRealTime = Double.NaN, frameMotionEngineTime = Double.NaN;
    private boolean frameMotionProjectionKnown;
    private boolean frameMotionMatricesKnown;
    private boolean frameMotionFirstPersonKnown;

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target) {
        requireClientThread();
        draw(frame, modelView, camera, target, LumenMcCompat.mainCameraPosition());
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target, Vec3 cameraWorldPosition) {
        draw(frame, modelView, camera, target, cameraWorldPosition, true);
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs) {
        draw(frame, modelView, camera, target, cameraWorldPosition, sceneOutputs, null);
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters) {
        draw(frame, modelView, camera, target, cameraWorldPosition, sceneOutputs, particleCasters, NiagaraSceneInputs.EMPTY);
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters,
                     NiagaraSceneInputs sceneInputs) {
        draw(frame, modelView, camera, target, cameraWorldPosition, sceneOutputs, particleCasters, sceneInputs, null);
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters,
                     NiagaraSceneInputs sceneInputs, @Nullable Supplier<NiagaraSceneInputs> afterBaseDepth) {
        draw(frame, modelView, camera, target, cameraWorldPosition, sceneOutputs, particleCasters, sceneInputs,
                afterBaseDepth, frame.usesTranslucencyVolume());
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters,
                     NiagaraSceneInputs sceneInputs, @Nullable Supplier<NiagaraSceneInputs> afterBaseDepth, boolean usesTranslucencyVolume) {
        draw(frame, modelView, camera, target, cameraWorldPosition, sceneOutputs, particleCasters, sceneInputs, afterBaseDepth,
                usesTranslucencyVolume, frame.usesForwardTranslucency());
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters,
                     NiagaraSceneInputs sceneInputs, @Nullable Supplier<NiagaraSceneInputs> afterBaseDepth,
                     boolean usesTranslucencyVolume, boolean usesForwardTranslucency) {
        draw(frame, modelView, camera, target, cameraWorldPosition, sceneOutputs, particleCasters, sceneInputs,
                afterBaseDepth, usesTranslucencyVolume, usesForwardTranslucency, null);
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters,
                     NiagaraSceneInputs sceneInputs, @Nullable Supplier<NiagaraSceneInputs> afterBaseDepth,
                     boolean usesTranslucencyVolume, boolean usesForwardTranslucency,
                     DirectionalShadowRenderer.@Nullable ParticleCasters directionalCasters) {
        draw(frame, modelView, camera, target, cameraWorldPosition, sceneOutputs, particleCasters, sceneInputs,
                afterBaseDepth, usesTranslucencyVolume, usesForwardTranslucency, directionalCasters, null);
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters,
                     NiagaraSceneInputs sceneInputs, @Nullable Supplier<NiagaraSceneInputs> afterBaseDepth,
                     boolean usesTranslucencyVolume, boolean usesForwardTranslucency,
                     DirectionalShadowRenderer.@Nullable ParticleCasters directionalCasters, NaniteWorldRenderer.@Nullable Frame nanite) {
        draw(frame, modelView, camera, target, cameraWorldPosition, sceneOutputs, particleCasters, sceneInputs,
                afterBaseDepth, usesTranslucencyVolume, usesForwardTranslucency, directionalCasters, nanite, false);
    }

    public void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                     Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters,
                     NiagaraSceneInputs sceneInputs, @Nullable Supplier<NiagaraSceneInputs> afterBaseDepth,
                     boolean usesTranslucencyVolume, boolean usesForwardTranslucency,
                     DirectionalShadowRenderer.@Nullable ParticleCasters directionalCasters, NaniteWorldRenderer.@Nullable Frame nanite,
                     boolean splitOpaqueDepth) {
        draw(frame.mainPassGeometry(), modelView, camera, target, cameraWorldPosition, sceneOutputs, particleCasters, sceneInputs,
                afterBaseDepth, null, null, usesTranslucencyVolume, usesForwardTranslucency, directionalCasters, nanite, splitOpaqueDepth);
    }

    public void drawParticleShadow(EffectFrame frame, PointShadowParticleView view, LumenRenderTarget scene,
                                    ShadowDepthTarget target, ShadowRasterViews matrices, int firstView, int endView,
                                    NiagaraSceneInputs sceneInputs) {
        withProjection(view.projection(), () -> draw(frame, view.modelView(), view.orientation(), scene, view.camera(), false,
                null, sceneInputs, null, new ShadowPass(view, target, matrices, firstView, endView), null, false, false, null, null, false));
    }

    public void drawNaniteShadows(NaniteWorldRenderer.Frame frame, PointShadowParticleView view, LumenRenderTarget scene,
                                  ShadowDepthTarget target, ShadowRasterViews matrices, int firstView, int endView,
                                  NiagaraSceneInputs.@Nullable Atmosphere atmosphere) {
        withProjection(view.projection(), () -> {
            materialAtmosphere = atmosphere;
            int customSceneTextures = 0;
            int deferredSceneTextures = 0;
            for (var surface : frame.surfaces()) {
                customSceneTextures |= surface.material().customSceneTextures();
                deferredSceneTextures |= surface.material().deferredSceneTextures();
            }
            bindMaterialCustomTextures(NiagaraSceneInputs.EMPTY, scene, customSceneTextures, false);
            bindMaterialDeferredTextures(NiagaraSceneInputs.EMPTY, scene, deferredSceneTextures);
            var encoder = LumenGpu.getDevice().createCommandEncoder();
            var transform = LumenGpu.getDynamicUniforms().writeTransform(scratchDynamicModelView.set(view.modelView()),
                    UNIT_COLOR, ZERO_VEC3, IDENTITY_MATRIX);
            var sampler = LumenGpu.getSamplerCache().getRepeat(LumenFilterMode.LINEAR, true);
            frame.drawShadows(encoder, view, matrices, target, firstView, endView,
                    rasterNaniteMaterials(encoder, LumenGpuFormat.R8_UNORM, false, false, sampler, transform));
        });
    }

    public void drawCustomDepth(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, Vec3 cameraWorld, LumenRenderTarget scene,
                                Matrix4fc projection, ParticleCustomDepthTargets targets, NiagaraSceneInputs sceneInputs,
                                boolean stencil, NaniteWorldRenderer.@Nullable Frame nanite) {
        withProjection(projection, () -> draw(frame, modelView, camera, scene, cameraWorld, false,
                null, sceneInputs, null, null, new CustomDepthPass(targets, projection, stencil), false, false, null, nanite, false));
    }

    private static void withProjection(Matrix4fc matrix, Runnable draw) {
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice projection;
        try (var mapped = encoder.transientMemory().allocateGpuMapped(64, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            matrix.get(0, mapped.data().order(ByteOrder.nativeOrder()));
            projection = mapped.slice();
        }
        var oldProjection = Objects.requireNonNull(LumenGpu.getProjectionMatrixBuffer());
        var oldType = LumenGpu.getProjectionType();
        LumenGpu.setProjectionMatrix(projection, matrix.m33() < 1 ? LumenProjectionType.PERSPECTIVE : LumenProjectionType.ORTHOGRAPHIC);
        try { draw.run(); }
        finally { LumenGpu.setProjectionMatrix(oldProjection, oldType); }
    }

    private void draw(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                      Vec3 cameraWorldPosition, boolean sceneOutputs, @Nullable ParticleCasters particleCasters,
                      NiagaraSceneInputs sceneInputs, @Nullable Supplier<NiagaraSceneInputs> afterBaseDepth,
                      @Nullable ShadowPass shadowPass, @Nullable CustomDepthPass customPass,
                      boolean usesTranslucencyVolume, boolean usesForwardTranslucency,
                      DirectionalShadowRenderer.@Nullable ParticleCasters directionalCasters,
                      NaniteWorldRenderer.@Nullable Frame nanite, boolean splitOpaqueDepth) {
        requireClientThread();
        translucencyLightingSample = null;
        vertexTranslucencyIndirect = null;
        forwardTranslucencySample = null;
        surfaceTranslucencyEnvironment = null;
        aerialPerspective = null;
        if (pointShadow != (shadowPass != null) || customDepth != (customPass != null))
            throw new IllegalArgumentException("Renderer pass does not match its buffer ownership");
        selectGeneration(frame.generation());
        staticMeshes.reap();
        fogUniforms.clear();
        var worldCapture = WorldHdrCapture.INSTANCE;
        boolean sceneTarget = !depthOnly && worldCapture.composing() && target == worldCapture.linearTarget();
        boolean sceneFog = sceneTarget && worldCapture.usesVolumeSceneLighting();
        var platform = NiagaraPlatforms.snapshot();
        var volumeSettings = usesTranslucencyVolume ? TranslucencyLightingVolume.Settings.read(platform) : null;
        boolean translucentLocalLights = sceneTarget && volumeSettings != null && volumeSettings.enabled();
        boolean forwardLightFunctions = sceneTarget && usesForwardTranslucency
                && ForwardTranslucentLights.lightFunctionsEnabled(platform);
        boolean forwardLocalShadows = sceneTarget && usesForwardTranslucency;
        var indirect = sceneTarget ? resolveOpaqueIndirectLighting(frame, nanite, worldCapture.sceneIndirectLighting())
                : SceneIndirectLighting.NONE;
        var atmosphere = sceneInputs.atmosphere();
        materialAtmosphere = atmosphere;
        boolean hasAerialPerspective = !depthOnly && atmosphere != null && atmosphere.aerialPerspective() != null;
        boolean hasForwardAtmosphere = ForwardAtmosphereTransmittanceBinding.available(atmosphere);
        if (sceneOutputs) pointFunctions.clearVolumeShadows(sceneTarget && !frame.pointLights().isEmpty()
                && (!frame.volumes().isEmpty() || sceneFog || translucentLocalLights || forwardLocalShadows));
        var surfaces = sceneTarget ? worldCapture.sceneSurfaces() : null;
        boolean nativeDecals = sceneOutputs && sceneTarget && worldCapture.shaderpackFrame() == null && !frame.decals().isEmpty();
        boolean deferredDecals = nativeDecals && frame.hasOpaqueDepthWriters();
        boolean opaqueDirectional = sceneTarget && sceneOutputs && frame.hasOpaqueDepthWriters()
                && !frame.directionalLights().isEmpty();
        if (sceneTarget && sceneOutputs) {
            worldCapture.sceneLights(frame.lights(), frame.pointLights(), frame.directionalLights());
            worldCapture.translucencyLocalLights(LocalLights.EMPTY);
            if ((usesForwardTranslucency || translucentLocalLights || sceneFog || opaqueDirectional)
                    && !frame.directionalLights().isEmpty()) {
                worldCapture.ensureLinearDepth();
                var unjittered = scratchUnjitteredProjection;
                worldCapture.copyUnjitteredProjection(unjittered);
                var main = SceneDirectionalLight.selectForward(frame.directionalLights());
                boolean shadowMain = main != null && (opaqueDirectional || usesForwardTranslucency && main.affectsTranslucency()
                        || sceneFog && main.volumetricScattering() > 0 && main.castVolumetricShadow());
                float near = worldCapture.nearClipCm();
                var forwardShadows = directionalShadows.prepare(platform, shadowMain ? main : null, target, unjittered,
                        modelView, cameraWorldPosition, near, directionalCasters);
                worldCapture.forwardDirectionalShadows(forwardShadows);
                if (translucentLocalLights) {
                    boolean injectShadows = Objects.requireNonNull(
                            platform.console("r.TranslucencyLightingVolume.InjectDirectionalLightCSM")).bits() > 0;
                    var volumeView = scratchVolumeView.set(modelView);
                    worldCapture.translucencyDirectionalLights(new DirectionalLights(frame.directionalLights(), Map.of(), light -> {
                        if (injectShadows && light == main && shadowMain && (forwardShadows == null || forwardShadows.allCascades()))
                            return forwardShadows;
                        return volumeDirectionalShadows.prepare(platform, light, target, unjittered,
                                volumeView, cameraWorldPosition, near, directionalCasters, injectShadows);
                    }));
                }
            }
        }
        if (sceneOutputs && !frame.decals().isEmpty()) {
            if (!sceneTarget)
                throw new IllegalArgumentException("Decal rendering requires a captured scene projection and depth");
            if (deferredDecals) worldCapture.sceneDecals(null);
            else prepareSceneDecals(frame, modelView, camera, target, cameraWorldPosition, surfaces, null, sceneInputs);
        } else if (sceneTarget && sceneOutputs) {
            decals.resetScene();
            worldCapture.sceneDecals(null);
        }
        boolean sceneLighting = sceneOutputs && sceneTarget && (!frame.lights().isEmpty() || !frame.pointLights().isEmpty());
        boolean sceneLightFunctions = sceneOutputs && sceneTarget
                && PointLightFunctionRenderer.hasDirectionalFunctions(frame, sceneFog, translucentLocalLights, forwardLightFunctions);
        boolean decalNormalReprojection = sceneOutputs && sceneTarget && worldCapture.decalNormalReprojection();
        boolean captureGBuffer = sceneOutputs && sceneTarget && worldCapture.capturesNiagaraGBuffer();
        boolean captureSubsurface = sceneOutputs && sceneTarget && worldCapture.capturesSubsurfaceHistory();
        boolean opaqueIndirect = sceneOutputs && sceneTarget && hasOpaqueIndirectLighting(frame, nanite, indirect, platform);
        boolean deferredSky = sceneOutputs && sceneTarget && hasOpaqueDeferredSkyLighting(frame, nanite, indirect);
        boolean nativeSurfaceCapture = worldCapture.shaderpackFrame() == null && surfaces != null;
        boolean externalParticleGBuffer = worldCapture.shaderpackFrame() != null && captureGBuffer;
        var opaqueRequirements = ((sceneLighting || nativeDecals || decalNormalReprojection || captureGBuffer
                || captureSubsurface || opaqueIndirect || deferredSky) && nativeSurfaceCapture)
                || externalParticleGBuffer || opaqueDirectional
                ? frame.opaqueSurfaceRequirements() : null;
        if (opaqueRequirements != null && nanite != null) for (var surface : nanite.surfaces())
            if (surface.drawsInMainPass() && EffectFrame.writesOpaqueDepth(surface.material()))
                opaqueRequirements = opaqueRequirements.include(surface.material(), surface.primitive());
        boolean captureParticleMaterials = opaqueRequirements != null
                && (decalNormalReprojection || captureGBuffer || captureSubsurface || opaqueRequirements.defaultLit()
                    || opaqueRequirements.contactCasters() && !frame.pointLights().isEmpty());
        boolean lateLighting = nativeSurfaceCapture && (sceneLighting && (captureParticleMaterials || nativeDecals || afterBaseDepth != null)
                || deferredSky && captureParticleMaterials && Objects.requireNonNull(opaqueRequirements).defaultLit());
        if ((sceneLighting || sceneLightFunctions) && !lateLighting)
            drawSceneLights(frame, modelView, camera, target, cameraWorldPosition, surfaces, null, 1, particleCasters,
                    translucentLocalLights, forwardLightFunctions, forwardLocalShadows, sceneInputs);
        if (nanite == null && frame.meshes().isEmpty() && frame.gpuSprites().isEmpty() && frame.gpuRibbons().isEmpty()
                && frame.gpuMeshes().isEmpty() && frame.jsonGpuBatches().isEmpty()) {
            batches.clear(); drawing.clear();
            if (sceneOutputs && sceneTarget) finishSceneDecals(target, modelView, surfaces, null, sceneInputs, afterBaseDepth);
            if (lateLighting) drawSceneLights(frame, modelView, camera, target, cameraWorldPosition, surfaces, null, 1, particleCasters,
                    translucentLocalLights, forwardLightFunctions, forwardLocalShadows, sceneInputs);
            return;
        }
        for (var existing : batches.values()) existing.reset();
        uniqueBatchPoolUsed = 0;
        drawing.clear();
        for (var mesh : frame.meshes()) {
            var meshKey = mesh.key();
            Batch batch;
            if (meshKey.primitive() == EffectMeshBuilder.SHARED_OPAQUE_PRIMITIVE) {
                batch = batches.computeIfAbsent(meshKey, Batch::new);
                if (batch.instances == 0) drawing.add(batch);
            } else {
                if (uniqueBatchPoolUsed < uniqueBatchPool.size()) {
                    batch = uniqueBatchPool.get(uniqueBatchPoolUsed++);
                    batch.reuse(meshKey);
                } else {
                    batch = new Batch(meshKey);
                    uniqueBatchPool.add(batch);
                    uniqueBatchPoolUsed++;
                }
                drawing.add(batch);
            }
            batch.add(mesh);
        }
        int bytes = 0;
        var minecraft = Minecraft.getInstance();
        var capture = WorldHdrCapture.INSTANCE;
        boolean separate = sceneTarget;
        LumenGpuFormat format = depthOnly ? LumenGpuFormat.R8_UNORM : target.getColorTexture().getFormat();
        boolean linearTarget = !depthOnly && capture.composing();
        boolean opaqueDepthChanged = nanite != null && nanite.surfaces().stream()
                .anyMatch(surface -> surface.drawsInMainPass() && EffectFrame.writesOpaqueDepth(surface.material()));
        int kept = 0;
        for (int i = 0, n = drawing.size(); i < n; i++) {
            var batch = drawing.get(i);
            var material = batch.key.material();
            boolean storesTransmission = separate && isSeparateLayerSafe(material);
            boolean dbufferLookup = hasDBuffer(material, separate, batch.key.receivesDecals());
            var batchForwardFeatures = depthOnly ? Features.NONE
                    : ForwardTranslucentLights.features(platform, materialIndirectLighting(material, sceneTarget), hasForwardAtmosphere);
            if (prewarmDryRun && !depthOnly && !sceneTarget) {
                boolean dynamicMesh = batch.key.mesh() != null && batch.key.mesh().geometry() instanceof NiagaraDynamicDrawGeometry;
                var cachedDryRun = findCachedDryRunState(material, batch.key.kind(), format, false, false,
                        batch.key.disableCull(), batch.key.cutout() != null, batch.key.receivesDecals(),
                        batch.needsMeshScene(), false, dynamicMesh);
                if (cachedDryRun == null) continue;
                batch.state = cachedDryRun;
            } else if (batch.cachedBaseState != null && batch.cachedFormat == format && batch.cachedLinearTarget == linearTarget
                    && batch.cachedStoresTransmission == storesTransmission && batch.cachedDBufferLookup == dbufferLookup
                    && batch.cachedAerialPerspective == hasAerialPerspective
                    && Objects.equals(batch.cachedForwardFeatures, batchForwardFeatures)) {
                batch.state = batch.cachedBaseState;
            } else {
                boolean dynamicMesh = batch.key.mesh() != null && batch.key.mesh().geometry() instanceof NiagaraDynamicDrawGeometry;
                batch.state = resolveDrawState(material, batch.key.kind(), format, linearTarget, storesTransmission,
                        false, false, batch.key.disableCull(), batch.key.cutout() != null, dbufferLookup,
                        batch.key.receivesDecals(), batch.needsMeshScene(), false, dynamicMesh,
                        batchForwardFeatures, hasAerialPerspective);
                batch.cachedFormat = format;
                batch.cachedLinearTarget = linearTarget;
                batch.cachedStoresTransmission = storesTransmission;
                batch.cachedDBufferLookup = dbufferLookup;
                batch.cachedForwardFeatures = batchForwardFeatures;
                batch.cachedAerialPerspective = hasAerialPerspective;
                batch.cachedBaseState = batch.state;
                batch.cachedDBufferState = null;
                batch.cachedModulationState = null;
            }
            batch.offset = bytes;
            bytes = Math.addExact(bytes, batch.bytes);
            opaqueDepthChanged |= EffectFrame.writesOpaqueDepth(material);
            drawing.set(kept++, batch);
        }
        if (kept < drawing.size()) {
            drawing.subList(kept, drawing.size()).clear();
        }
        for (var sprite : frame.gpuSprites()) {
            DrawState dryRunState = null;
            if (prewarmDryRun && !depthOnly && !sceneTarget) {
                dryRunState = findCachedDryRunState(sprite.material(), EffectMesh.Kind.SPRITE, format,
                        true, false, false, sprite.cutout() != null, sprite.receivesDecals(), false, false, false);
                if (dryRunState == null) continue;
            }
            var key = new EffectMesh.Key(sprite.material(), EffectMesh.Kind.SPRITE, 1, sprite.sortOrder(), 0, sprite.coverage(), false,
                    sprite.cutout(), null, false, true, sprite.receivesDecals());
            var batch = acquirePooledBatch(key);
            batch.gpuSprite = sprite;
            batch.setSortOrder(sprite.depth(), sprite.materialPrimitive());
            opaqueDepthChanged |= EffectFrame.writesOpaqueDepth(sprite.material());
            if (dryRunState != null) {
                batch.state = dryRunState;
            } else {
                var batchForwardFeatures = depthOnly ? Features.NONE
                        : ForwardTranslucentLights.features(platform, materialIndirectLighting(sprite.material(), sceneTarget), hasForwardAtmosphere);
                batch.state = resolveDrawState(sprite.material(), EffectMesh.Kind.SPRITE, format, linearTarget,
                        separate && isSeparateLayerSafe(sprite.material()), true, false, false, sprite.cutout() != null,
                        hasDBuffer(sprite.material(), separate, sprite.receivesDecals()), sprite.receivesDecals(),
                        false, false, false, batchForwardFeatures, hasAerialPerspective);
            }
            drawing.add(batch);
        }
        for (var ribbon : frame.gpuRibbons()) {
            DrawState dryRunState = null;
            if (prewarmDryRun && !depthOnly && !sceneTarget) {
                dryRunState = findCachedDryRunState(ribbon.material(), EffectMesh.Kind.RIBBON, format,
                        false, true, ribbon.disableCull(), false, ribbon.receivesDecals(), false, false, false);
                if (dryRunState == null) continue;
            }
            var key = new EffectMesh.Key(ribbon.material(), EffectMesh.Kind.RIBBON, 1, ribbon.sortOrder(), 0, ribbon.coverage(),
                    false, null, null, false, true, ribbon.receivesDecals());
            var batch = acquirePooledBatch(key);
            batch.gpuRibbon = ribbon;
            batch.setSortOrder(ribbon.depth(), ribbon.materialPrimitive());
            opaqueDepthChanged |= EffectFrame.writesOpaqueDepth(ribbon.material());
            if (dryRunState != null) {
                batch.state = dryRunState;
            } else {
                var batchForwardFeatures = depthOnly ? Features.NONE
                        : ForwardTranslucentLights.features(platform, materialIndirectLighting(ribbon.material(), sceneTarget), hasForwardAtmosphere);
                batch.state = resolveDrawState(ribbon.material(), EffectMesh.Kind.RIBBON, format, linearTarget,
                        separate && isSeparateLayerSafe(ribbon.material()), false, true, ribbon.disableCull(), false,
                        hasDBuffer(ribbon.material(), separate, ribbon.receivesDecals()), ribbon.receivesDecals(),
                        false, false, false, batchForwardFeatures, hasAerialPerspective);
            }
            drawing.add(batch);
        }
        for (var mesh : frame.gpuMeshes()) {
            var key = new EffectMesh.Key(mesh.material(), EffectMesh.Kind.MESH, 1, mesh.sortOrder(), 0,
                    SpriteCoverage.DISABLED, false, null, mesh.geometry(), false, true, mesh.receivesDecals());
            boolean meshNeedsScene = key.mesh() != null && key.mesh().renderer().sceneTransforms() != MeshRendererSettings.SceneTransforms.LEGACY;
            boolean dynamicMesh = mesh.geometry().geometry() instanceof NiagaraDynamicDrawGeometry;
            DrawState dryRunState = null;
            if (prewarmDryRun && !depthOnly && !sceneTarget) {
                dryRunState = findCachedDryRunState(mesh.material(), EffectMesh.Kind.MESH, format,
                        true, false, false, false, mesh.receivesDecals(), meshNeedsScene,
                        mesh.preparedScene() != null, dynamicMesh);
                if (dryRunState == null) continue;
            }
            var batch = acquirePooledBatch(key);
            batch.gpuMesh = mesh;
            batch.setSortOrder(mesh.depth(), mesh.materialPrimitive());
            opaqueDepthChanged |= EffectFrame.writesOpaqueDepth(mesh.material());
            if (dryRunState != null) {
                batch.state = dryRunState;
            } else {
                var batchForwardFeatures = depthOnly ? Features.NONE
                        : ForwardTranslucentLights.features(platform, materialIndirectLighting(mesh.material(), sceneTarget), hasForwardAtmosphere);
                batch.state = resolveDrawState(mesh.material(), EffectMesh.Kind.MESH, format, linearTarget,
                        separate && isSeparateLayerSafe(mesh.material()), true, false, false, false,
                        hasDBuffer(mesh.material(), separate, mesh.receivesDecals()), mesh.receivesDecals(),
                        batch.needsMeshScene(), mesh.preparedScene() != null,
                        dynamicMesh, batchForwardFeatures, hasAerialPerspective);
            }
            drawing.add(batch);
        }
        for (var jb : frame.jsonGpuBatches()) {
            var material = jb.material();
            DrawState dryRunState = null;
            if (prewarmDryRun && !depthOnly && !sceneTarget) {
                dryRunState = findCachedDryRunState(material, jb.kind(), format,
                        false, false, false, false, jb.receivesDecals(), false, false, false);
                if (dryRunState == null) continue;
            }
            var key = jb.meshKey();
            var batch = acquirePooledBatch(key);
            batch.jsonGpu = jb;
            batch.materialParameters = jb.materialParameters();
            batch.setSortOrder(jb.sortDistance(), null);
            opaqueDepthChanged |= EffectFrame.writesOpaqueDepth(material);
            if (dryRunState != null) {
                batch.state = dryRunState;
            } else {
                boolean storesTransmission = separate && isSeparateLayerSafe(material);
                boolean dbufferLookup = hasDBuffer(material, separate, jb.receivesDecals());
                var batchForwardFeatures = depthOnly ? Features.NONE
                        : ForwardTranslucentLights.features(platform, materialIndirectLighting(material, sceneTarget), hasForwardAtmosphere);
                if (batch.cachedBaseState != null && batch.cachedFormat == format && batch.cachedLinearTarget == linearTarget
                        && batch.cachedStoresTransmission == storesTransmission && batch.cachedDBufferLookup == dbufferLookup
                        && batch.cachedAerialPerspective == hasAerialPerspective
                        && Objects.equals(batch.cachedForwardFeatures, batchForwardFeatures)) {
                    batch.state = batch.cachedBaseState;
                } else {
                    batch.state = resolveDrawState(material, jb.kind(), format, linearTarget,
                            storesTransmission, false, false, false, false,
                            dbufferLookup, jb.receivesDecals(),
                            false, false, false, batchForwardFeatures, hasAerialPerspective);
                    batch.cachedFormat = format;
                    batch.cachedLinearTarget = linearTarget;
                    batch.cachedStoresTransmission = storesTransmission;
                    batch.cachedDBufferLookup = dbufferLookup;
                    batch.cachedForwardFeatures = batchForwardFeatures;
                    batch.cachedAerialPerspective = hasAerialPerspective;
                    batch.cachedBaseState = batch.state;
                    batch.cachedDBufferState = null;
                    batch.cachedModulationState = null;
                }
            }
            drawing.add(batch);
        }
        if (drawing.isEmpty() && nanite == null) {
            if (deferredDecals) prepareSceneDecals(frame, modelView, camera, target, cameraWorldPosition, surfaces, null, sceneInputs);
            if (sceneOutputs && sceneTarget) finishSceneDecals(target, modelView, surfaces, null, sceneInputs, afterBaseDepth);
            if (lateLighting) drawSceneLights(frame, modelView, camera, target, cameraWorldPosition, surfaces, null, 1, particleCasters,
                    translucentLocalLights, forwardLightFunctions, forwardLocalShadows, sceneInputs);
            return;
        }
        int materialViewInputs = 0;
        int customSceneTextures = 0;
        int deferredSceneTextures = 0;
        boolean needsMaterialView = false;
        boolean needsAerialPerspective = false;
        boolean needsReflectionEnergy = false;
        boolean needsHeightFog = false;
        boolean needsMeshScene = false;
        boolean hasExtraCpuData = false;
        boolean needsMacroDepthView = false;
        boolean needsDepthProjection = false;
        boolean needsMacroUv = false;
        boolean needsSceneDepth = false;
        boolean needsSceneColor = false;
        for (int i = 0, n = drawing.size(); i < n; i++) {
            var batch = drawing.get(i);
            var material = batch.key.material();
            materialViewInputs |= batch.materialViewInputs();
            customSceneTextures |= material.customSceneTextures();
            deferredSceneTextures |= material.deferredSceneTextures();
            if (batch.needsMaterialView()) needsMaterialView = true;
            if (batch.state.key.material().usesAerialPerspective()) needsAerialPerspective = true;
            if (batch.state.reflectionEnergy()) needsReflectionEnergy = true;
            if (!depthOnly && hasHeightFog(material)) needsHeightFog = true;
            if (batch.needsMeshScene()) needsMeshScene = true;
            if (NiagaraMaterialExtras.needsExtraCpuData(batch)) {
                hasExtraCpuData = true;
            }
            if (material.depthProjection()) {
                needsDepthProjection = true;
                if (material.macroUV()) needsMacroDepthView = true;
            }
            if (material.macroUV()) needsMacroUv = true;
            if (material.sceneDepth()) needsSceneDepth = true;
            // An isolated dry run can borrow the world's transmission pipeline. Its color input
            // still comes from the target captured by this draw, never from another pass.
            batch.worldSceneColor = sceneTarget && batch.state.storesTransmission;
            if (material.sceneColor()) needsSceneColor = true;
        }
        if (nanite != null) for (var surface : nanite.surfaces()) {
            var surfaceMat = surface.material();
            customSceneTextures |= surfaceMat.customSceneTextures();
            deferredSceneTextures |= surfaceMat.deferredSceneTextures();
            if (!needsReflectionEnergy && SlabTreeLighting.forMaterial(surfaceMat).reflection()) needsReflectionEnergy = true;
            if (!depthOnly && !needsHeightFog && hasHeightFog(surfaceMat)) needsHeightFog = true;
            if (!needsSceneDepth && surfaceMat.sceneDepth()) needsSceneDepth = true;
            if (!needsSceneColor && surfaceMat.sceneColor()) needsSceneColor = true;
        }
        bindMaterialCustomTextures(sceneInputs, target, customSceneTextures, sceneOutputs && sceneTarget);
        bindMaterialDeferredTextures(sceneInputs, target, deferredSceneTextures);
        materialViewUniforms = needsMaterialView
                ? MaterialViewUniforms.write(LumenGpu.getDevice().createCommandEncoder(),
                        materialViewInputs, cameraWorldPosition, modelView, camera, pointShadow,
                        (materialViewInputs & AtmosphereMaterialLighting.VIEW_INPUT) == 0 ? null
                                : AtmosphereMaterialLighting.resolve(atmosphere, frame.directionalLights(), platform)) : null;
        drawing.sort(DRAW_ORDER);
        if (!batches.isEmpty()) batches.values().removeIf(batch -> batch.instances == 0);
        if (!depthOnly && drawing.size() > 1 && !frame.meshes().isEmpty()) {
            Matrix4f coalesceViewProj = null;
            if (shadowPass != null) {
                coalesceViewProj = scratchCoalesceViewProj.set(shadowPass.view().projection()).mul(modelView);
            } else if (customPass != null) {
                coalesceViewProj = scratchCoalesceViewProj.set(customPass.projection()).mul(modelView);
            } else {
                scratchCoalesceProj.zero();
                capture.copyProjectionIfAvailable(scratchCoalesceProj);
                if (scratchCoalesceProj.m00() != 0f || scratchCoalesceProj.m11() != 0f) {
                    coalesceViewProj = scratchCoalesceViewProj.set(scratchCoalesceProj).mul(modelView);
                }
            }
            coalesceSortedBatches(false, coalesceViewProj);
        }
        int sortedOffset = 0;
        for (int i = 0, n = drawing.size(); i < n; i++) {
            var batch = drawing.get(i);
            batch.offset = sortedOffset;
            sortedOffset = Math.addExact(sortedOffset, batch.bytes);
        }
        bytes = sortedOffset;
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        if (hasAerialPerspective && needsAerialPerspective) {
            var volume = Objects.requireNonNull(Objects.requireNonNull(atmosphere).aerialPerspective());
            aerialPerspective = AerialPerspectiveBinding.prepare(encoder, volume);
        }
        materialReflectionEnergy = lights.prepareReflectionEnergy(encoder, needsReflectionEnergy);
        instanceParameters.clear();
        var collectionFrame = MaterialCollectionUniforms.INSTANCE.frame(encoder, Minecraft.getInstance().level);
        for (var batch : drawing) {
            var vertex = batch.key.material().vertexMaterial();
            MaterialDefinition material = batch.key.material();
            if (!instanceParameters.containsKey(material)) instanceParameters.put(material,
                    MaterialInstanceUniforms.write(encoder, material));
            batch.instanceUniforms = instanceParameters.get(material);
            batch.collectionUniforms = collectionFrame.prepare(material);
            batch.primitiveUniforms = null;
            if (vertex != null && vertex.primitiveMatrices()) {
                var primitiveFrame = materialPrimitive(batch);
                var meshBounds = batch.key.mesh() == null ? null : batch.key.mesh().sourceBounds();
                batch.primitiveUniforms = MaterialPrimitiveUniforms.write(encoder,
                        Objects.requireNonNull(primitiveFrame, "Material primitive transforms require the component render-frame poses"),
                        meshBounds);
            }
        }
        motionUniforms = frame.motionView() != null && capture.particleMotionActive()
                ? ParticleMotionUniforms.write(encoder, frame.motionView(), frame.deltaTime(), materialViewInputs) : null;
        motionHistoryValid = frame.motionView() != null && frame.motionView().historyValid();
        frameMotionRealTime = frame.motionView() == null ? Double.NaN : frame.motionView().previous().realTime();
        frameMotionEngineTime = frame.motionView() == null ? Double.NaN : frame.motionView().previous().engineTime();
        frameMotionProjectionKnown = frame.motionView() != null && frame.motionView().previous().projection() != null;
        frameMotionMatricesKnown = frame.motionView() != null && frame.motionView().previous().modelView() != null;
        frameMotionFirstPersonKnown = frame.motionView() != null && frame.motionView().previous().firstPerson() != null;
        for (var batch : drawing) batch.cutoutBuffers = batch.key.cutout() == null ? null
                : cutouts.computeIfAbsent(batch.key.cutout(), value -> new SpriteCutoutBuffers(encoder, value));
        var dynamicDraws = new IdentityHashMap<NiagaraDynamicDrawGeometry, List<? extends MeshDrawChunk>>();
        for (var batch : drawing) if (batch.key.mesh() != null) {
            var geometry = batch.key.mesh().geometry();
            if (geometry instanceof NiagaraDynamicDrawGeometry dynamic) {
                batch.meshChunks = dynamicDraws.computeIfAbsent(dynamic, value -> value.prepare(encoder));
            } else {
                var source = (StaticMeshGeometry) geometry;
                var chunks = staticMeshes.get(encoder, source, meshTexelLimit()).chunks();
                batch.meshChunks = chunks;
                if (batch.key.mesh().reversedIndices()) {
                    var section = geometry.sections().get(batch.key.mesh().section());
                    for (var chunk : chunks) if (chunk.section().equals(section))
                        batch.reversedMeshIndicesMap().put(chunk, chunk.reversedIndices(encoder, source));
                }
            }
            batch.meshUniforms = MeshRendererUniforms.write(encoder, batch.key.mesh());
            if (batch.gpuMesh != null) {
                var section = batch.key.mesh().geometry().sections().get(batch.key.mesh().section());
                for (var chunk : batch.meshChunks) if (chunk.section().equals(section)) {
                    var command = batch.gpuMesh.command(encoder, chunk.indexCount());
                    if (command != null) batch.meshCommandsMap().put(chunk, command);
                }
            }
        }
        if (!depthOnly && needsHeightFog) {
            fogView.prepare(modelView, cameraWorldPosition);
            for (int i = 0, n = drawing.size(); i < n; i++) prepareHeightFog(encoder, drawing.get(i).key.material());
            if (nanite != null) for (var surface : nanite.surfaces()) prepareHeightFog(encoder, surface.material());
        }
        LumenGpuBufferSlice vertices = null;
        var meshScenePrograms = needsMeshScene
                ? VfxEngine.INSTANCE.meshScenePrograms() : null;
        if (meshScenePrograms != null) meshScenePrograms.beginDraw();
        if (bytes > 0) {
            vertexStreamRing.beginDraw(prewarming ? PREWARM_FRAME_IDENTITY : frame, encoder);
            vertices = vertexStreamRing.upload(encoder, bytes, meshScenePrograms != null, drawing);
        }
        if (hasExtraCpuData) {
            materialExtras.beginFrame();
            materialExtras.prepareAll(encoder, drawing);
        }
        if (meshScenePrograms != null) {
            var sceneView = new MeshSceneView(camera, cameraWorldPosition,
                    frame.motionView(), frame.deltaTime());
            for (int i = 0, n = drawing.size(); i < n; i++) {
                var batch = drawing.get(i);
                if (!batch.needsMeshScene()) continue;
                if (batch.gpuMesh != null)
                    batch.meshScene = batch.gpuMesh.preparedScene() != null ? batch.gpuMesh.preparedScene()
                            : meshScenePrograms.prepareGpu(encoder, batch.gpuMesh, batch.meshUniforms, sceneView,
                                    MeshDrawSelection.needsPreviousPayload(batch.key.material()));
                else for (var chunk : batch.extraChunks)
                    batch.meshSceneChunksMap().put(chunk, meshScenePrograms.prepareCpu(encoder, batch.key.mesh(),
                            batch.meshUniforms, sceneView, vertices, batch.offset / Float.BYTES, chunk.buffer(),
                            chunk.firstInstance(), chunk.instances(), chunk.source().extraFloatsPerInstance(),
                            MeshDrawSelection.needsPreviousPayload(batch.key.material()), chunk.source().emitterScene()));
            }
        }
        LumenGpuBuffer gpuIndices = null;
        LumenIndexType gpuIndexType = null;
        if (!frame.gpuSprites().isEmpty()) {
            var sequential = LumenGpu.getSequentialBuffer(LumenPrimitiveTopology.TRIANGLES);
            gpuIndices = sequential.getBuffer(6);
            gpuIndexType = sequential.type();
        }
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        int viewBytes = needsMacroDepthView ? 80 : 64;
        int block = ((viewBytes + alignment - 1) / alignment) * alignment;
        LumenGpuBufferSlice uniforms;
        Vector3f right = camera.transform(scratchRight.set(1, 0, 0)), up = camera.transform(scratchUp.set(0, 1, 0));
        float materialMipBias = pointShadow ? 0 : capture.materialViewMipBias();
        float resolutionFraction = pointShadow ? 1 : capture.materialResolutionFraction();
        boolean perspective = LumenGpu.getProjectionType() == LumenProjectionType.PERSPECTIVE;
        int viewportWidth = shadowPass == null ? target.width : shadowPass.target().size();
        int viewportHeight = shadowPass == null ? target.height : shadowPass.target().size();
        float[] depthTransform = null;
        Matrix4f macroProjection = null;
        if (needsDepthProjection) {
            Matrix4f projection = scratchDepthProjection;
            if (shadowPass != null) projection.set(shadowPass.view().projection());
            else if (customPass != null) projection.set(customPass.projection());
            else capture.copyCameraProjection(projection);
            depthTransform = ParticleSceneDepth.depthTransform(
                    projection, LumenGpu.getDevice().getDeviceInfo().isZZeroToOne());
            if (PixelTrace.ENABLED && !prewarming && shadowPass == null && customPass == null)
                PixelTrace.depthTransform(depthTransform);
        }
        if (needsMacroUv) {
            macroProjection = scratchMacroProjection;
            if (shadowPass != null) macroProjection.set(shadowPass.view().projection());
            else if (customPass != null) macroProjection.set(customPass.projection());
            else capture.copyProjection(macroProjection);
        }
        if (drawing.isEmpty()) uniforms = null;
        else {
            frameUniformSlots.clear();
            frameUniformSlots.defaultReturnValue(-1);
            uniqueUniformBatches.clear();
            for (int i = 0, n = drawing.size(); i < n; i++) {
                var batch = drawing.get(i);
                var material = batch.key.material();
                if (material.macroUV()) {
                    batch.uniformOffset = uniqueUniformBatches.size() * block * 2;
                    uniqueUniformBatches.add(batch);
                } else {
                    probeUniformSlotKey.set(material, batch.materialParameters, batch.firstPerson(), batch.key.widthSegments(), batch.key.coverage());
                    int existing = frameUniformSlots.getInt(probeUniformSlotKey);
                    if (existing >= 0) {
                        batch.uniformOffset = existing;
                    } else {
                        int offset = uniqueUniformBatches.size() * block * 2;
                        frameUniformSlots.put(probeUniformSlotKey.copy(), offset);
                        batch.uniformOffset = offset;
                        uniqueUniformBatches.add(batch);
                    }
                }
            }
            boolean isGlDevice = LumenGpu.getDevice().isOpenGl();
            try (var mapped = encoder.transientMemory().allocateGpuMapped((long) block * 2 * uniqueUniformBatches.size(), alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
                var data = mapped.data().order(ByteOrder.nativeOrder());
                for (int i = 0, n = uniqueUniformBatches.size(); i < n; i++) {
                    var batch = uniqueUniformBatches.get(i);
                    data.position(batch.uniformOffset);
                    data.putFloat((float) frame.time()).putFloat(materialMipBias).putFloat((float) frame.realTime()).putFloat((float) frame.engineTime());
                    if (batch.materialParameters != null) {
                        batch.materialParameters.write(data);
                    } else {
                        batch.key.material().writeParameters(data);
                    }
                    data.putFloat(frame.deltaTime()).putFloat(resolutionFraction).putFloat(1.0f / resolutionFraction).putFloat(batch.firstPerson() ? 1 : 0);
                    data.position(batch.uniformOffset + block);
                    data.putFloat(right.x).putFloat(right.y).putFloat(right.z)
                            .putFloat(isGlDevice ? 1 : 0);
                    data.putFloat(up.x).putFloat(up.y).putFloat(up.z).putFloat(1f / viewportHeight);
                    var coverage = perspective ? batch.key.coverage().forMaterial(batch.key.material()) : SpriteCoverage.DISABLED;
                    data.putFloat(batch.key.widthSegments()).putFloat(coverage.channels() | (coverage.enabled() ? 16 : 0))
                            .putFloat(coverage.blend()).putFloat(1f / viewportWidth);
                    if (batch.key.material().macroUV()) {
                        if (batch.key.kind() == EffectMesh.Kind.MESH) data.putFloat(.5f).putFloat(.5f).putFloat(0).putFloat(0);
                        else {
                            if (batch.key.kind() != EffectMesh.Kind.SPRITE) throw new IllegalStateException("Macro UV data requires a sprite or mesh renderer");
                            Vec3 actorPosition = batch.gpuSprite == null ? batch.parts.get(0).actorPosition() : batch.gpuSprite.actorPosition();
                            double radius = batch.gpuSprite == null ? batch.parts.get(0).macroUVRadius() : batch.gpuSprite.macroUVRadius();
                            for (float component : ParticleMacroUV.calculate(
                                    actorPosition, cameraWorldPosition, radius, modelView, macroProjection, isGlDevice)) data.putFloat(component);
                        }
                    }
                    if (batch.key.material().depthProjection()) for (float component : depthTransform) data.putFloat(component);
                }
                uniforms = mapped.slice();
            }
            frameUniformSlots.clear();
            uniqueUniformBatches.clear();
        }
        instanceParameters.clear();
        var transform = LumenGpu.getDynamicUniforms().writeTransform(scratchDynamicModelView.set(modelView), UNIT_COLOR, ZERO_VEC3, IDENTITY_MATRIX);
        var legacySampler = LumenGpu.getSamplerCache().getRepeat(LumenFilterMode.LINEAR, true);
        if (shadowPass != null) {
            drawShadowFaces(encoder, shadowPass, vertices, uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType);
            return;
        }
        if (customPass != null) {
            if (needsSceneDepth) sceneDepth.capture(encoder, target);
            if (needsSceneColor) isolatedSceneColor.capture(encoder, target, !capture.composing());
            drawCustomDepthPass(encoder, customPass, target, sceneInputs, vertices, uniforms, block, transform,
                    legacySampler, minecraft, gpuIndices, gpuIndexType, nanite);
            return;
        }
        if (!separate) {
            opaqueBatches.clear();
            translucentBatches.clear();
            boolean translucentNeedsSceneColor = false;
            for (int i = 0, n = drawing.size(); i < n; i++) {
                var batch = drawing.get(i);
                var material = batch.key.material();
                if (material.blend() == MaterialDefinition.Blend.OPAQUE) opaqueBatches.add(batch);
                else {
                    translucentBatches.add(batch);
                    if (material.sceneColor()) translucentNeedsSceneColor = true;
                }
            }
            if (!opaqueBatches.isEmpty()) drawDepthAware(encoder, "LumenFX opaque instances", target, opaqueBatches,
                    vertices, uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType);
            if (nanite != null) drawNanite(encoder, nanite, target, linearTarget, false, null, null, legacySampler, transform,
                    NaniteWorldRenderer.Surface::drawsInMainPass, true);
            if (translucentNeedsSceneColor)
                isolatedSceneColor.capture(encoder, target, !capture.composing());
            prepareTranslucencyLighting(encoder, frame, capture, modelView, cameraWorldPosition, volumeSettings, sceneTarget,
                    viewportWidth, viewportHeight, platform, atmosphere);
            if (!translucentBatches.isEmpty()) drawDepthAware(encoder, "LumenFX translucent instances", target, translucentBatches,
                    vertices, uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType);
            opaqueBatches.clear();
            translucentBatches.clear();
            return;
        }

        opaqueBatches.clear();
        for (int i = 0, n = drawing.size(); i < n; i++) {
            var batch = drawing.get(i);
            if (batch.key.material().blend() == MaterialDefinition.Blend.OPAQUE) opaqueBatches.add(batch);
        }
        final List<Batch> opaque = opaqueBatches;
        Surfaces particleProjection = null;
        if (deferredDecals) {
            capture.ensureLinearDepth();
            var world = Objects.requireNonNull(surfaces, "Particle decals require captured scene surfaces");
            receiverBatches.clear();
            boolean receiverNeedsSceneDepth = false;
            for (int i = 0, n = opaque.size(); i < n; i++) {
                var batch = opaque.get(i);
                if (EffectFrame.writesOpaqueDepth(batch.key.material())) {
                    receiverBatches.add(batch);
                    if (batch.key.material().sceneDepth()) receiverNeedsSceneDepth = true;
                }
            }
            if (receiverNeedsSceneDepth) sceneDepth.capture(encoder, target);
            particleDecalDepth.begin(encoder, target, world);
            drawDecalReceiverGroups(encoder, target, receiverBatches, vertices, uniforms, block, transform,
                    legacySampler, minecraft, gpuIndices, gpuIndexType, decalNormalReprojection);
            if (nanite != null) drawNaniteDecalDepth(encoder, nanite, target, linearTarget, legacySampler, transform, decalNormalReprojection);
            receiverBatches.clear();
            particleProjection = particleDecalDepth.projection(world);
            prepareSceneDecals(frame, modelView, camera, target, cameraWorldPosition, world, particleProjection, sceneInputs);
            for (int i = 0, n = opaque.size(); i < n; i++) {
                var batch = opaque.get(i);
                if (hasDBuffer(batch.key.material(), true, batch.key.receivesDecals())) {
                    if (batch.cachedDBufferState == null)
                        batch.cachedDBufferState = states.computeIfAbsent(batch.state.key.withDBuffer(), this::createState);
                    batch.state = batch.cachedDBufferState;
                }
            }
        }
        boolean hasOpaqueSurfaceWriters = false;
        for (int i = 0, n = opaque.size(); i < n; i++) {
            if (writesOpaqueSurface(opaque.get(i).key.material())) {
                hasOpaqueSurfaceWriters = true;
                break;
            }
        }
        if (!hasOpaqueSurfaceWriters && nanite != null) {
            for (var surface : nanite.surfaces()) {
                if (surface.drawsInMainPass() && writesOpaqueSurface(surface.material())) {
                    hasOpaqueSurfaceWriters = true;
                    break;
                }
            }
        }
        var defaultOpaqueIndirectSample = captureParticleMaterials && nativeSurfaceCapture && hasOpaqueSurfaceWriters
                && opaqueIndirect && opaqueRequirements.defaultLit()
                && SceneIndirectDiffuse.hasOpaqueBasePassLighting(indirect, platform)
                ? SceneIndirectDiffuse.prepare(encoder, indirect, platform, cameraWorldPosition, alignment, false,
                        LumenGpu.getDevice().isOpenGl() ? target.height : 0) : null;
        boolean captureAnisotropy = captureParticleMaterials && hasOpaqueSurfaceWriters
                && Objects.requireNonNull(opaqueRequirements).anisotropic()
                && Objects.requireNonNull(NiagaraPlatforms.snapshot().console("r.AnisotropicMaterials")).bits() != 0;
        var particleSurfaces = captureParticleMaterials && hasOpaqueSurfaceWriters
                ? (surfaces != null
                    ? opaqueParticleSurfaces.begin(encoder, target, surfaces,
                        captureGBuffer || Objects.requireNonNull(opaqueRequirements).customData()
                                || deferredSky && DeferredSkyLighting.hasReflection(indirect),
                        captureAnisotropy,
                        opaqueRequirements.customData(), opaqueRequirements.particleLightingFeatures(),
                        opaqueRequirements.adaptiveSubstrateWords(), defaultOpaqueIndirectSample)
                    : opaqueParticleSurfaces.beginStandalone(encoder, target, true,
                        captureAnisotropy,
                        opaqueRequirements.customData(), opaqueRequirements.particleLightingFeatures())) : null;
        Map<SceneIndirectLighting, SceneIndirectDiffuse.@Nullable Sample> opaqueIndirectCache = null;
        if (particleSurfaces != null && nativeSurfaceCapture && opaqueIndirect && opaqueRequirements.defaultLit()) {
            opaqueIndirectCache = new HashMap<>();
            opaqueIndirectCache.put(indirect, defaultOpaqueIndirectSample);
            int glHeight = LumenGpu.getDevice().isOpenGl() ? target.height : 0;
            for (int i = 0, n = opaque.size(); i < n; i++) {
                var batch = opaque.get(i);
                var material = batch.key.material();
                if (!writesOpaqueSurface(material) || !OpaqueParticleSurfaces.acceptsIndirectDiffuse(material)) {
                    batch.opaqueIndirectDiffuse = null;
                    continue;
                }
                var batchIndirect = materialIndirectLighting(material, sceneTarget);
                if (opaqueIndirectCache.containsKey(batchIndirect)) {
                    batch.opaqueIndirectDiffuse = opaqueIndirectCache.get(batchIndirect);
                } else {
                    var sample = SceneIndirectDiffuse.hasOpaqueBasePassLighting(batchIndirect, platform)
                            ? SceneIndirectDiffuse.prepare(encoder, batchIndirect, platform, cameraWorldPosition, alignment, false, glHeight)
                            : null;
                    opaqueIndirectCache.put(batchIndirect, sample);
                    batch.opaqueIndirectDiffuse = sample;
                }
            }
            if (nanite != null) {
                for (var surface : nanite.surfaces()) {
                    var material = surface.material();
                    if (!surface.drawsInMainPass() || !OpaqueParticleSurfaces.acceptsIndirectDiffuse(material)) continue;
                    var surfaceIndirect = materialIndirectLighting(material, sceneTarget);
                    if (!opaqueIndirectCache.containsKey(surfaceIndirect)) {
                        var sample = SceneIndirectDiffuse.hasOpaqueBasePassLighting(surfaceIndirect, platform)
                                ? SceneIndirectDiffuse.prepare(encoder, surfaceIndirect, platform, cameraWorldPosition, alignment, false, glHeight)
                                : null;
                        opaqueIndirectCache.put(surfaceIndirect, sample);
                    }
                }
            }
        }
        final Map<SceneIndirectLighting, SceneIndirectDiffuse.@Nullable Sample> naniteOpaqueIndirect = opaqueIndirectCache;
        boolean secondDepth = false;
        if (splitOpaqueDepth && nanite != null) {
            for (var surface : nanite.surfaces()) {
                if (surface.readsPartialDepth()) {
                    secondDepth = true;
                    break;
                }
            }
        }
        final boolean naniteSecondDepth = secondDepth;
        var instanceVertices = vertices;
        var spriteIndices = gpuIndices;
        var spriteIndexType = gpuIndexType;
        if (!opaque.isEmpty() || nanite != null) {
            capture.ensureLinearDepth();
        }
        OpaqueParticleDepthPass.draw(opaque, splitOpaqueDepth, Batch::readsPartialDepth, naniteSecondDepth,
                (stageList, secondary, finishMeshes) -> {
                    if (!stageList.isEmpty())
                        drawDepthAware(encoder, secondary ? "LumenFX secondary opaque instances" : "LumenFX opaque instances",
                                target, stageList, instanceVertices, uniforms, block, transform, legacySampler, minecraft,
                                spriteIndices, spriteIndexType, false, particleSurfaces);
                    if (nanite != null && (!secondary || naniteSecondDepth))
                        drawNanite(encoder, nanite, target, linearTarget, true, particleSurfaces, naniteOpaqueIndirect, legacySampler, transform,
                                surface -> surface.drawsInMainPass() && (!splitOpaqueDepth || surface.readsPartialDepth() == secondary),
                                finishMeshes);
                },
                () -> capture.capturePartialDepth(encoder, target));
        opaqueBatches.clear();
        if (opaqueDepthChanged) capture.noteOpaqueParticleDepthWrite();
        if (captureGBuffer && particleSurfaces != null) worldCapture.particleGBuffer(particleSurfaces);
        if (opaqueDirectional && particleSurfaces != null && opaqueRequirements.defaultLit()) {
            var projection = scratchLightProjection;
            worldCapture.copyProjection(projection);
            var unjittered = scratchUnjitteredProjection;
            worldCapture.copyUnjitteredProjection(unjittered);
            var main = SceneDirectionalLight.selectForward(frame.directionalLights());
            for (var light : frame.directionalLights()) {
                if (light.lightingChannels() == 0) continue;
                var shadows = light == main ? worldCapture.forwardDirectionalShadows()
                        : volumeDirectionalShadows.prepare(platform, light, target, unjittered, modelView,
                                cameraWorldPosition, worldCapture.nearClipCm(), directionalCasters);
                directionalParticleLighting.draw(encoder, target, particleSurfaces, projection, modelView, light, shadows, linearTarget);
            }
        }
        if (sceneOutputs && sceneTarget) {
            var postBase = finishSceneDecals(target, modelView, surfaces, particleProjection, sceneInputs, afterBaseDepth);
            if (customSceneTextures != 0)
                bindMaterialCustomTextures(postBase, target, customSceneTextures, false);
        }
        if (lateLighting)
            drawSceneLights(frame, modelView, camera, target, cameraWorldPosition, surfaces,
                    particleSurfaces,
                    particleSurfaces == null ? 1 : 1 | Objects.requireNonNull(opaqueRequirements).lightChannels(), particleCasters,
                    translucentLocalLights, forwardLightFunctions, forwardLocalShadows, sceneInputs);

        prepareTranslucencyLighting(encoder, frame, capture, modelView, cameraWorldPosition, volumeSettings, sceneTarget,
                viewportWidth, viewportHeight, platform, atmosphere);

        boolean orderedBeforeDofNeeded = drawing.stream().anyMatch(batch -> gammaBatch(batch.key.material()));
        translucentBatches.clear();
        boolean sceneBlendDepthChanged = false;
        for (int i = 0, n = drawing.size(); i < n; i++) {
            var batch = drawing.get(i);
            var material = batch.key.material();
            if (material.blend() != MaterialDefinition.Blend.OPAQUE && !isSeparateLayerSafe(material)
                    && !(orderedBeforeDofNeeded && material.translucencyPass() == TranslucencyPass.BEFORE_DOF)) {
                translucentBatches.add(batch);
                sceneBlendDepthChanged |= material.depth().write()
                        && material.depth().compare() != MaterialDepth.Compare.DISABLED
                        && material.depth().compare() != MaterialDepth.Compare.NEVER;
            }
        }
        if (!translucentBatches.isEmpty()) {
            capture.ensureLinearDepth();
            drawDepthAware(encoder, "LumenFX scene-blend translucency", target, translucentBatches, vertices,
                    uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType);
            translucentBatches.clear();
            if (sceneBlendDepthChanged) {
                opaqueDepthChanged = true;
                capture.noteOpaqueParticleDepthWrite();
            }
        }

        if (orderedBeforeDofNeeded) {
            capture.ensureLinearDepth();
            if (drawOrderedBeforeDof(encoder, target, vertices, uniforms, block, transform,
                    legacySampler, minecraft, gpuIndices, gpuIndexType)) {
                opaqueDepthChanged = true;
                capture.noteOpaqueParticleDepthWrite();
            }
        }
        boolean sceneDepthChanged = opaqueDepthChanged;
        if (needsSceneColor)
            capture.prepareMaterialSceneColor();
        boolean motionCaptureActive = motionUniforms != null && capture.particleMotionTargets() != null;
        boolean localHighlightAllowed = capture.canApplyLocalHighlightMapping();
        for (TranslucencyPass stage : TranslucencyPass.values()) {
            if (orderedBeforeDofNeeded && stage == TranslucencyPass.BEFORE_DOF) continue;
            stageBatches.clear();
            modulationBatches.clear();
            boolean stageDepthChanged = false;
            boolean modulationDepthChanged = false;
            boolean stageWritesAnyDepth = false;
            boolean orderedMultiply = false;
            Map<HighlightMapping, LocalStageGroup> localGroups = null;
            for (int i = 0, n = drawing.size(); i < n; i++) {
                var batch = drawing.get(i);
                var material = batch.key.material();
                if (material.blend() == MaterialDefinition.Blend.OPAQUE || !isSeparateLayerSafe(material)
                        || material.translucencyPass() != stage) continue;
                var localMapping = localHighlightAllowed ? material.renderSettings().highlightMapping() : HighlightMapping.OFF;
                boolean writesDepth = material.depth().write()
                        && material.depth().compare() != MaterialDepth.Compare.DISABLED
                        && material.depth().compare() != MaterialDepth.Compare.NEVER;
                if (localMapping.enabled()) {
                    if (localGroups == null) localGroups = new LinkedHashMap<>(2);
                    var group = localGroups.computeIfAbsent(localMapping, k -> new LocalStageGroup());
                    if (material.depth().write()) group.writesAnyDepth = true;
                    if (material.blend() == MaterialDefinition.Blend.MODULATE) {
                        group.modulationBatches.add(batch);
                        if (batch.orderedMultiply()) {
                            group.stageBatches.add(batch);
                            group.orderedMultiply = true;
                            group.stageDepthChanged |= writesDepth;
                        } else if (writesDepth) group.modulationDepthChanged = true;
                    } else {
                        group.stageBatches.add(batch);
                        if (writesDepth) group.stageDepthChanged = true;
                        if (stage != TranslucencyPass.AFTER_MOTION_BLUR && batch.state.dualSource) {
                            if (batch.cachedModulationState == null)
                                batch.cachedModulationState = states.computeIfAbsent(batch.state.key.modulation(), this::createState);
                            batch.modulationState = batch.cachedModulationState;
                            group.modulationBatches.add(batch);
                        }
                    }
                    continue;
                }
                if (material.depth().write()) stageWritesAnyDepth = true;
                if (material.blend() == MaterialDefinition.Blend.MODULATE) {
                    modulationBatches.add(batch);
                    if (batch.orderedMultiply()) {
                        // Multiply applies to the accumulated transparent RGB as well as to the background.
                        stageBatches.add(batch);
                        orderedMultiply = true;
                        stageDepthChanged |= writesDepth;
                    } else if (writesDepth) modulationDepthChanged = true;
                } else {
                    stageBatches.add(batch);
                    if (writesDepth) stageDepthChanged = true;
                    if (stage != TranslucencyPass.AFTER_MOTION_BLUR && batch.state.dualSource) {
                        if (batch.cachedModulationState == null)
                            batch.cachedModulationState = states.computeIfAbsent(batch.state.key.modulation(), this::createState);
                        batch.modulationState = batch.cachedModulationState;
                        modulationBatches.add(batch);
                    }
                }
            }
            if (!stageBatches.isEmpty() || !modulationBatches.isEmpty()) {
                for (int i = 0, n = stageBatches.size(); i < n; i++) prepareVolumeFog(capture, stageBatches.get(i).key.material());
                for (int i = 0, n = modulationBatches.size(); i < n; i++) prepareVolumeFog(capture, modulationBatches.get(i).key.material());
                boolean needsOwnedDepth = stageWritesAnyDepth
                        || !modulationBatches.isEmpty() || motionCaptureActive;
                var passTarget = capture.beginTranslucencyTarget(sceneDepthChanged, stageDepthChanged || modulationDepthChanged,
                        needsOwnedDepth, stage);
                LumenRenderTarget stageTarget = passTarget.colorTarget();
                LumenGpuTextureView readOnlyDepth = passTarget.readOnlyDepth();
                if (orderedMultiply && (stageDepthChanged || modulationDepthChanged)) {
                    drawTranslucencyWithDepth(encoder, stage, stageTarget, stageBatches, null, vertices, uniforms, block, transform,
                            legacySampler, minecraft, gpuIndices, gpuIndexType);
                    modulationBatches.removeIf(Batch::orderedMultiply);
                } else if (!stageBatches.isEmpty()) {
                    drawDepthAware(encoder, "LumenFX " + stage + " instances", stageTarget, stageBatches, vertices,
                            uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType,
                            false, null, readOnlyDepth);
                }
                if (!modulationBatches.isEmpty()) {
                    LumenRenderTarget modulationTarget = capture.beginTranslucencyModulation(stage, stageTarget);
                    drawDepthAware(encoder, "LumenFX " + stage + " modulation", modulationTarget, modulationBatches, vertices,
                            uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType, true);
                    if (modulationDepthChanged) stageTarget.copyDepthFrom(modulationTarget);
                    stageDepthChanged |= modulationDepthChanged;
                }
                if (stageDepthChanged) capture.noteTranslucencyDepthWrite(stageTarget);
                sceneDepthChanged = stageDepthChanged;
                stageBatches.clear();
                modulationBatches.clear();
            }
            if (localGroups != null) {
                for (var entry : localGroups.entrySet()) {
                    var mapping = entry.getKey();
                    var group = entry.getValue();
                    if (group.stageBatches.isEmpty() && group.modulationBatches.isEmpty()) continue;
                    for (int i = 0, n = group.stageBatches.size(); i < n; i++) prepareVolumeFog(capture, group.stageBatches.get(i).key.material());
                    for (int i = 0, n = group.modulationBatches.size(); i < n; i++) prepareVolumeFog(capture, group.modulationBatches.get(i).key.material());
                    boolean needsOwnedDepth = group.writesAnyDepth
                            || !group.modulationBatches.isEmpty() || motionCaptureActive;
                    var passTarget = capture.beginLocalHighlightTarget(sceneDepthChanged,
                            group.stageDepthChanged || group.modulationDepthChanged, needsOwnedDepth, stage, mapping);
                    LumenRenderTarget stageTarget = passTarget.colorTarget();
                    LumenGpuTextureView readOnlyDepth = passTarget.readOnlyDepth();
                    if (group.orderedMultiply && (group.stageDepthChanged || group.modulationDepthChanged)) {
                        drawTranslucencyWithDepth(encoder, stage, stageTarget, group.stageBatches, mapping, vertices, uniforms, block, transform,
                                legacySampler, minecraft, gpuIndices, gpuIndexType);
                        group.modulationBatches.removeIf(Batch::orderedMultiply);
                    } else if (!group.stageBatches.isEmpty()) {
                        drawDepthAware(encoder, "LumenFX " + stage + " local highlight instances", stageTarget, group.stageBatches, vertices,
                                uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType,
                                false, null, readOnlyDepth);
                    }
                    if (!group.modulationBatches.isEmpty()) {
                        LumenRenderTarget modulationTarget = capture.beginLocalHighlightModulation(stage, mapping, stageTarget);
                        drawDepthAware(encoder, "LumenFX " + stage + " local highlight modulation", modulationTarget, group.modulationBatches, vertices,
                                uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType, true);
                        if (group.modulationDepthChanged) stageTarget.copyDepthFrom(modulationTarget);
                        group.stageDepthChanged |= group.modulationDepthChanged;
                    }
                    if (group.stageDepthChanged) capture.noteLocalTranslucencyDepthWrite(stage, stageTarget);
                    sceneDepthChanged |= group.stageDepthChanged;
                }
            }
        }
    }

    private static boolean gammaBatch(MaterialDefinition material) {
        return material.blend().translucent() && material.translucencyPass() == TranslucencyPass.BEFORE_DOF
                && material.renderSettings().blendColorSpace() == RenderSettings.BlendColorSpace.UNITY_GAMMA;
    }

    private boolean drawOrderedBeforeDof(LumenCommandEncoder encoder, LumenRenderTarget linear, LumenGpuBufferSlice vertices,
                                         LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
                                         LumenGpuSampler sampler, Minecraft minecraft, LumenGpuBuffer indices, LumenIndexType indexType) {
        var capture = WorldHdrCapture.INSTANCE;
        boolean needsColorInput = false;
        for (var batch : drawing) {
            var material = batch.key.material();
            if (!material.blend().translucent() || material.translucencyPass() != TranslucencyPass.BEFORE_DOF) continue;
            orderedBeforeDof.add(batch);
            needsColorInput |= material.sceneColor();
        }
        try {
            if (needsColorInput) isolatedSceneColor.capture(encoder, linear, false);
            boolean writesDepth = false;
            int begin = 0;
            while (begin < orderedBeforeDof.size()) {
                var material = orderedBeforeDof.get(begin).key.material();
                boolean gamma = gammaBatch(material);
                boolean floating = gamma && material.renderSettings().hdr();
                int end = begin + 1;
                while (end < orderedBeforeDof.size()) {
                    var next = orderedBeforeDof.get(end).key.material();
                    if (gamma != gammaBatch(next) || (gamma && floating != next.renderSettings().hdr())) break;
                    end++;
                }
                var run = orderedBeforeDof.subList(begin, end);
                var destination = gamma ? gammaBlendTargets.begin(linear, floating) : linear;
                LumenGpuFormat format = destination.getColorTexture().getFormat();
                var original = new ArrayList<DrawState>(run.size());
                boolean runWritesDepth = false;
                try {
                    for (var batch : run) {
                        var m = batch.key.material();
                        prepareVolumeFog(capture, m);
                        runWritesDepth |= ParticleMotionPassPlan.writesTranslucentColorDepth(m);
                        original.add(batch.state);
                        batch.state = states.computeIfAbsent(batch.state.key.directlyTo(format, gamma), this::createState);
                    }
                    drawDepthAware(encoder, gamma ? "LumenFX Gamma particle run" : "LumenFX linear particle run",
                            destination, run, vertices, uniforms, block, transform, sampler, minecraft, indices, indexType);
                } finally {
                    for (int i = 0; i < original.size(); i++) run.get(i).state = original.get(i);
                }
                if (gamma) gammaBlendTargets.composite(destination, linear, runWritesDepth);
                writesDepth |= runWritesDepth;
                begin = end;
            }
            return writesDepth;
        } finally {
            orderedBeforeDof.clear();
        }
    }

    private static final class LocalStageGroup {
        final List<Batch> stageBatches = new ArrayList<>();
        final List<Batch> modulationBatches = new ArrayList<>();
        boolean stageDepthChanged;
        boolean modulationDepthChanged;
        boolean writesAnyDepth;
        boolean orderedMultiply;
    }

    private void drawTranslucencyWithDepth(LumenCommandEncoder encoder, TranslucencyPass stage, LumenRenderTarget stageTarget,
                                           List<Batch> batches, @Nullable HighlightMapping localHighlightMapping,
                                           LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
                                           LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer indices, LumenIndexType indexType) {
        var capture = WorldHdrCapture.INSTANCE;
        String label = "LumenFX " + stage + (localHighlightMapping != null ? " local highlight instances" : " instances");
        String modulationLabel = "LumenFX " + stage + (localHighlightMapping != null ? " local highlight modulation" : " modulation");
        int first = 0;
        for (int i = 0; i < batches.size(); i++) {
            var batch = batches.get(i);
            if (!batch.orderedMultiply()) continue;
            if (i > first)
                drawDepthAware(encoder, label, stageTarget, batches.subList(first, i), vertices, uniforms, block,
                        transform, legacySampler, minecraft, indices, indexType);
            // Both draws of Multiply must start with the depth at its position in the sorted stream.
            var modulationTarget = localHighlightMapping != null
                    ? capture.beginLocalHighlightModulation(stage, localHighlightMapping, stageTarget)
                    : capture.beginTranslucencyModulation(stage, stageTarget);
            drawDepthAware(encoder, modulationLabel, modulationTarget, List.of(batch), vertices, uniforms, block,
                    transform, legacySampler, minecraft, indices, indexType, true);
            first = i;
        }
        drawDepthAware(encoder, label, stageTarget, batches.subList(first, batches.size()), vertices, uniforms,
                block, transform, legacySampler, minecraft, indices, indexType);
    }

    private void prepareTranslucencyLighting(LumenCommandEncoder encoder, EffectFrame frame, WorldHdrCapture capture,
                                             Matrix4fc view, Vec3 camera, TranslucencyLightingVolume.@Nullable Settings settings,
                                             boolean sceneTarget, int viewportWidth, int viewportHeight,
                                             NiagaraPlatformEnvironment platform, NiagaraSceneInputs.@Nullable Atmosphere atmosphere) {
        boolean volume = false;
        boolean forward = false;
        boolean surfaceVolume = false;
        boolean hasBlendedCaptureMat = false;
        boolean usesVolumeIndirect = false;
        boolean perPixel = false;
        for (int i = 0, n = drawing.size(); i < n; i++) {
            var batch = drawing.get(i);
            var material = batch.key.material();
            if (material.usesTranslucencyVolume()) volume = true;
            if (material.usesForwardTranslucency()) forward = true;
            if (material.translucencyVolume() == MaterialDefinition.TranslucencyVolume.SURFACE_VOLUME) surfaceVolume = true;
            var stateMat = batch.state.key.material();
            if (stateMat.translucencyVolume().usesSurfaceEnvironment() && !stateMat.singleLocalCapture()) hasBlendedCaptureMat = true;
            if (material.usesVolumeIndirect()) usesVolumeIndirect = true;
            if (material.samplesTranslucencyPerPixel()) perPixel = true;
        }
        if (!volume && !forward) return;
        var materialProjection = scratchMaterialProjection;
        capture.copyProjection(materialProjection);
        var shaderpack = capture.shaderpackFrame();
        var sceneLights = sceneTarget ? capture.sceneLights() : frame.lights();
        float exposure = capture.eyeAdaptationExposure();
        boolean glViewport = LumenGpu.getDevice().isOpenGl();
        if (forward || surfaceVolume) {
            int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
            var components = sceneTarget ? capture.sceneComponentLights() : frame.pointLights();
            var directional = sceneTarget ? capture.sceneDirectionalLights() : frame.directionalLights();
            var envCache = new HashMap<SceneIndirectLighting, SurfaceTranslucencyEnvironment>();
            var forwardCache = new HashMap<SceneIndirectLighting, ForwardTranslucentLights.Sample>();
            for (int i = 0, n = drawing.size(); i < n; i++) {
                var batch = drawing.get(i);
                var material = batch.key.material();
                boolean batchForward = material.usesForwardTranslucency();
                boolean batchSurfaceVolume = material.translucencyVolume() == MaterialDefinition.TranslucencyVolume.SURFACE_VOLUME;
                if (!batchForward && !batchSurfaceVolume) continue;
                var batchIndirect = materialIndirectLighting(material, sceneTarget);
                var captures = batchIndirect.reflectionCaptures();
                var env = envCache.get(batchIndirect);
                if (env == null) {
                    boolean batchBlendedCaptures = captures != null && hasBlendedCaptureMat;
                    var reflectionCaptures = localReflections.prepare(encoder, captures, platform, camera, alignment,
                            capture.renderFrameSequence());
                    var lightingGrid = (forward || batchBlendedCaptures) ? forwardTranslucency.prepareGrid(platform, sceneLights, components,
                            materialProjection, view, camera, viewportWidth, viewportHeight, capture.nearClipCm(), captures) : null;
                    var reflectionGrid = !batchBlendedCaptures || lightingGrid == null ? null
                            : forwardTranslucency.prepareReflections(encoder, lightingGrid, view, glViewport);
                    env = SurfaceTranslucencyEnvironment.prepare(encoder, batchIndirect, platform, camera, alignment,
                            reflectionCaptures, reflectionGrid);
                    envCache.put(batchIndirect, env);
                    if (forward) {
                        var fwd = forwardTranslucency.prepare(encoder, platform, sceneLights,
                                Objects.requireNonNull(lightingGrid), directional, view, camera, exposure, glViewport,
                                sceneTarget ? capture.forwardLightFunctions() : null, sceneTarget ? capture.forwardDirectionalShadows() : null,
                                defaultMaterialSceneTexture(true), sceneTarget ? pointFunctions.volumeShadows() : Map.of(),
                                env, atmosphere);
                        forwardCache.put(batchIndirect, fwd);
                    }
                }
                batch.surfaceTranslucencyEnvironment = env;
                if (batchForward) batch.forwardTranslucencySample = forwardCache.get(batchIndirect);
                if (captures != null && batch.state.key.material().singleLocalCapture()) {
                    var primitive = materialPrimitive(batch);
                    Vec3 origin = primitive == null ? null : primitive.sourceBoundsOrigin();
                    if (origin == null && primitive != null) {
                        Vec3 position = primitive.current().position();
                        origin = new Vec3(position.x * 100, position.z * 100, position.y * 100);
                    }
                    int index = origin == null ? -1 : captures.closestTo(origin);
                    batch.primitiveCapture = SurfaceTranslucencyEnvironment.primitiveCapture(encoder, alignment, index);
                }
            }
            surfaceTranslucencyEnvironment = envCache.isEmpty() ? null : envCache.values().iterator().next();
            forwardTranslucencySample = forwardCache.isEmpty() ? null : forwardCache.values().iterator().next();
        }
        if (!volume) return;
        if (usesVolumeIndirect) {
            int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
            var indirectCache = new HashMap<SceneIndirectLighting, SceneIndirectDiffuse.Sample>();
            for (int i = 0, n = drawing.size(); i < n; i++) {
                var batch = drawing.get(i);
                if (!batch.key.material().usesVolumeIndirect()) continue;
                var batchIndirect = materialIndirectLighting(batch.key.material(), sceneTarget);
                batch.vertexTranslucencyIndirect = indirectCache.computeIfAbsent(batchIndirect, key ->
                        SceneIndirectDiffuse.prepare(encoder, key, platform, camera, alignment, true,
                                glViewport ? viewportHeight : 0));
            }
            vertexTranslucencyIndirect = indirectCache.isEmpty() ? null : indirectCache.values().iterator().next();
        }
        var projection = scratchTranslucencyProjection;
        capture.copyUnjitteredProjection(projection);
        var localLights = sceneTarget ? capture.translucencyLocalLights() : new LocalLights(frame.pointLights(), Map.of(), null, Map.of());
        var directionalLights = sceneTarget ? capture.translucencyDirectionalLights()
                : new DirectionalLights(frame.directionalLights(), Map.of(), light -> null);
        if (sceneLights.isEmpty() && localLights.lights().isEmpty() && directionalLights.lights().isEmpty()) {
            var mc = Minecraft.getInstance();
            if (mc != null && mc.level != null) {
                directionalLights = TranslucencyLightingVolume.hostWorldFallbackLights(mc.level);
            }
        }
        var history = sceneTarget ? capture.translucencyViewHistory(Minecraft.getInstance().isPaused()) : null;
        translucencyLightingSample = translucencyLighting.prepare(encoder, view, projection, materialProjection, camera,
                Objects.requireNonNull(settings), sceneLights, localLights, directionalLights, defaultMaterialSceneTexture(true),
                exposure, history,
                perPixel, history == null ? 0 : history.frame(), glViewport ? viewportHeight : 0);
    }

    private void prepareSceneDecals(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                                    Vec3 cameraWorldPosition, @Nullable Surfaces world, @Nullable Surfaces particleProjection,
                                    NiagaraSceneInputs sceneInputs) {
        var capture = WorldHdrCapture.INSTANCE;
        if (capture.composing() && target == capture.linearTarget()) capture.ensureLinearDepth();
        var projection = scratchDecalProjection;
        capture.copyProjection(projection);
        var surfaces = capture.shaderpackFrame() == null
                ? Objects.requireNonNull(world, "Native decals require captured scene surfaces") : null;
        var projectionDepth = particleProjection == null ? target.getDepthTextureView()
                : particleDecalDepth.depthTarget().getDepthTextureView();
        var projected = decals.prepare(frame, projection, modelView, camera, target, cameraWorldPosition,
                capture.nearClipCm(), 1, capture.materialViewMipBias(), capture.materialResolutionFraction(),
                particleProjection != null ? particleProjection : surfaces, surfaces, sceneInputs, capture.decalNormalInput(projectionDepth));
        capture.sceneDecals(projected);
        if (projected != null) {
            if (surfaces != null)
                nativeDecalMaterials.resolve(Objects.requireNonNull(capture.nativeEncodedScene()), surfaces, projected, target,
                        modelView, particleProjection == null ? null : particleProjection.positionDepth());
            else resolveShaderpackDecalColor(capture, target, projected, null);
        }
    }

    private NiagaraSceneInputs finishSceneDecals(LumenRenderTarget target, Matrix4fc modelView, @Nullable Surfaces world,
                                                @Nullable Surfaces particleProjection, NiagaraSceneInputs beforeBase,
                                                @Nullable Supplier<NiagaraSceneInputs> afterBaseDepth) {
        var inputs = afterBaseDepth == null ? beforeBase : afterBaseDepth.get();
        var ambient = decals.drawAfterBasePass(target, inputs);
        var capture = WorldHdrCapture.INSTANCE;
        capture.sceneDecalAo(ambient);
        var projected = capture.sceneDecals();
        if (ambient != null && projected != null) {
            if (capture.shaderpackFrame() != null)
                resolveShaderpackDecalColor(capture, target, projected, ambient);
            else if (world != null)
                nativeDecalMaterials.resolveAmbient(Objects.requireNonNull(capture.nativeEncodedScene()), world,
                        projected, target, modelView, particleProjection == null ? null : particleProjection.positionDepth(), ambient);
        }
        return inputs;
    }

    private void resolveShaderpackDecalColor(WorldHdrCapture capture, LumenRenderTarget target,
                                            DecalBuffers.Frame projected,
                                            @Nullable LumenGpuTextureView ambient) {
        var frame = capture.shaderpackFrame();
        if (frame == null || frame.materialSurfaces() == null) return;
        var encoded = Objects.requireNonNull(capture.shaderpackEncodedScene());
        shaderpackDecalColors.resolve(target, encoded, frame.materialSurfaces(), projected, frame.colourEncoding(), ambient);
    }

    private void bindMaterialCustomTextures(NiagaraSceneInputs scene, LumenRenderTarget target, int mask, boolean basePass) {
        var textures = basePass && !scene.customDepthBeforeBasePass() ? NiagaraSceneInputs.EMPTY.textures() : scene.textures();
        materialCustomDepth = null;
        materialCustomStencil = null;
        if ((mask & 1) != 0) {
            var depth = textures.get(NiagaraSceneInputs.Texture.CUSTOM_DEPTH);
            materialCustomDepth = depth == null ? sceneDepthDefaults.depth(LumenGpuFormat.D32_FLOAT) : requireMaterialViewport(depth, target);
        }
        if ((mask & 2) != 0) {
            var stencil = textures.get(NiagaraSceneInputs.Texture.CUSTOM_STENCIL);
            materialCustomStencil = stencil == null ? sceneDepthDefaults.stencil() : requireMaterialViewport(stencil, target);
        }
    }

    private static LumenGpuTextureView requireMaterialViewport(LumenGpuTextureView input, LumenRenderTarget target) {
        if (input.getWidth(0) != target.width || input.getHeight(0) != target.height)
            throw new IllegalArgumentException("Particle material scene input and render viewport dimensions differ");
        return input;
    }

    private void bindMaterialDeferredTextures(NiagaraSceneInputs scene, LumenRenderTarget target, int mask) {
        for (int slot = 0; slot < MATERIAL_DEFERRED_TEXTURES.length; slot++) {
            materialDeferred[slot] = null;
            if ((mask & 1 << slot) == 0) continue;
            var field = MATERIAL_DEFERRED_TEXTURES[slot];
            var input = scene.textures().get(field);
            materialDeferred[slot] = input == null ? defaultMaterialSceneTexture(field == NiagaraSceneInputs.Texture.SCREEN_SPACE_AO)
                    : requireMaterialViewport(input, target);
        }
    }

    private LumenGpuTextureView defaultMaterialSceneTexture(boolean white) {
        var texture = white ? whiteMaterialScene : blackMaterialScene;
        if (texture == null) {
            texture = new OwnedColorTarget("LumenFX unbound material scene texture", 1, 1, LumenGpuFormat.RGBA8_UNORM);
            try {
                LumenGpu.getDevice().createCommandEncoder().clearColorTexture(texture.getColorTexture(), new Vector4f(white ? 1f : 0f));
            } catch (RuntimeException | Error failure) {
                texture.closeOnFailure(failure);
                throw failure;
            }
            if (white) whiteMaterialScene = texture;
            else blackMaterialScene = texture;
        }
        return texture.getColorTextureView();
    }

    private void drawSceneLights(EffectFrame frame, Matrix4fc modelView, Quaternionf camera, LumenRenderTarget target,
                                 Vec3 cameraWorldPosition, @Nullable Surfaces surfaces, OpaqueParticleSurfaces.@Nullable Frame opaqueMaterials,
                                 int receiverChannels, @Nullable ParticleCasters particleCasters, boolean translucentLocalLights,
                                 boolean forwardLightFunctions, boolean forwardLocalShadows, NiagaraSceneInputs sceneInputs) {
        var capture = WorldHdrCapture.INSTANCE;
        if (capture.composing() && target == capture.linearTarget()) capture.ensureLinearDepth();
        var projection = scratchLightProjection;
        capture.copyProjection(projection);
        var shaderpack = capture.shaderpackFrame();
        boolean sceneFog = capture.usesVolumeSceneLighting();
        boolean directionalFunction = PointLightFunctionRenderer.hasDirectionalFunctions(frame, sceneFog, translucentLocalLights, forwardLightFunctions);
        var lightProjection = frame.pointLights().isEmpty() && !directionalFunction ? null
                : new PointLightProjection(projection, modelView, cameraWorldPosition, target.width, target.height,
                        LumenGpu.getDevice().getDeviceInfo().isZZeroToOne());
        var pointFrame = lightProjection == null ? frame
                : frame.withPointLights(frame.pointLights().stream().filter(light -> lightProjection.visible(light, receiverChannels)
                        || (sceneFog && light.data().volumetricScattering() > 0
                            || (translucentLocalLights || forwardLightFunctions || forwardLocalShadows)
                                && light.data().shader().affectsTranslucency())
                            && lightProjection.visibleBounds(light)).toList());
        var shaderpackMaterial = shaderpack == null || (frame.lights().isEmpty() && lightProjection == null)
                ? null : capture.resolveShaderpackSurfaces(shaderpack, projection);
        List<PointDraw> points = lightProjection == null ? List.of()
                : pointFunctions.prepare(pointFrame, lightProjection, projection, modelView, camera, cameraWorldPosition, target,
                        capture.materialViewMipBias(), capture.materialResolutionFraction(),
                        shaderpack == null ? surfaces : null, shaderpackMaterial,
                        capture.sceneDecals(), particleCasters, opaqueMaterials, sceneFog, translucentLocalLights,
                        forwardLightFunctions, forwardLocalShadows, sceneInputs.atmosphere()).stream()
                        .filter(draw -> lightProjection.visible(draw.light(), receiverChannels)).toList();
        try {
            if (shaderpack != null) {
                if (shaderpackMaterial != null) {
                    var surfaceEncoding = shaderpackMaterial.surfaceEncoding() != null
                            ? shaderpackMaterial.surfaceEncoding() : shaderpack.colourEncoding();
                    int encoding = surfaceEncoding.orDefaultForFormat(true).shaderCode();
                    float exposure = capture.eyeAdaptationExposure();
                    lights.draw(frame.lights(), shaderpackMaterial, target, projection, modelView,
                            cameraWorldPosition, exposure, 1, encoding);
                    if (lightProjection != null) lights.drawPoints(points, shaderpackMaterial, target, projection, modelView,
                            lightProjection.viewToSourceWorld(), cameraWorldPosition, exposure, 1, encoding);
                }
            } else if (surfaces != null) {
                var particleLighting = opaqueMaterials == null ? null : opaqueMaterials.f0Roughness();
                var anisotropy = opaqueMaterials == null ? null : opaqueMaterials.tangentAnisotropy();
                var platform = NiagaraPlatforms.snapshot();
                var encoder = LumenGpu.getDevice().createCommandEncoder();
                var ao = sceneInputs.textures().get(NiagaraSceneInputs.Texture.SCREEN_SPACE_AO);
                if (ao != null) requireMaterialViewport(ao, target);
                else ao = capture.sceneDecalAo();
                if (capture.canApplyLocalHighlightMapping()
                        && target == capture.linearTarget()
                        && hasLocalHighlightLights(frame.lights())) {
                    List<ParticleLight> plainLights = null;
                    Map<HighlightMapping, List<ParticleLight>> mappedLights = new LinkedHashMap<>(2);
                    for (var light : frame.lights()) {
                        var mapping = light.highlightMapping();
                        if (mapping.enabled()) {
                            mappedLights.computeIfAbsent(mapping, k -> new ArrayList<>(4)).add(light);
                        } else {
                            if (plainLights == null) plainLights = new ArrayList<>(4);
                            plainLights.add(light);
                        }
                    }
                    if (plainLights != null && !plainLights.isEmpty()) {
                        lights.draw(plainLights, surfaces, target, projection, modelView, cameraWorldPosition, 1, 1, 1,
                                capture.sceneDecals(), particleLighting, anisotropy, opaqueMaterials, ao);
                    }
                    var sceneDepth = target.getDepthTextureView();
                    for (var entry : mappedLights.entrySet()) {
                        var lightLayer = capture.beginLocalHighlightLightTarget();
                        lights.drawToLayer(entry.getValue(), surfaces, lightLayer, sceneDepth,
                                projection, modelView, cameraWorldPosition, 1, 1, 1,
                                capture.sceneDecals(), particleLighting, anisotropy, opaqueMaterials, ao);
                        capture.finishLocalHighlightLightTarget(lightLayer, entry.getKey());
                    }
                } else {
                    lights.draw(frame.lights(), surfaces, target, projection, modelView, cameraWorldPosition, 1, 1, 1,
                            capture.sceneDecals(), particleLighting, anisotropy, opaqueMaterials, ao);
                }
                if (lightProjection != null) lights.drawPoints(points, surfaces, target, projection, modelView,
                        lightProjection.viewToSourceWorld(), cameraWorldPosition, 1, 1, 1,
                        capture.sceneDecals(), particleLighting, anisotropy, opaqueMaterials, ao);
                if (opaqueMaterials != null) {
                    var indirect = resolveOpaqueIndirectLighting(frame, null, capture.sceneIndirectLighting());
                    var reflectionCaptures = localReflections.prepare(encoder, indirect.reflectionCaptures(), platform, cameraWorldPosition,
                            LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment(), capture.renderFrameSequence());
                    deferredSkyLighting.draw(encoder, target, opaqueMaterials, projection, modelView,
                            indirect, platform, ao, lights, reflectionCaptures);
                }
                if (opaqueMaterials != null && opaqueMaterials.subsurfaceDiffuse() != null)
                    subsurfaceScattering.resolve(encoder, target, opaqueMaterials,
                            projection, modelView, cameraWorldPosition);
            }
            pointFunctions.renderVolumeCasters();
            if (sceneFog) capture.fogLocalLights(pointFrame.pointLights().stream()
                    .filter(light -> light.data().volumetricScattering() > 0).toList(),
                    pointFunctions.volumeShadows(), pointFunctions.atlasFrame(), pointFunctions.fogDirectionalMaterial());
            if (translucentLocalLights) capture.translucencyLocalLights(new LocalLights(pointFrame.pointLights(),
                    pointFunctions.volumeShadows(), pointFunctions.translucencyAtlasFrame(), pointFunctions.translucencyFunctions()));
            if (translucentLocalLights) capture.translucencyDirectionalLights(
                    capture.translucencyDirectionalLights().withMaterials(pointFunctions.directionalVolumeFunctions()));
            if (forwardLightFunctions) capture.forwardLightFunctions(pointFunctions.forwardAtlasFrame());
        } finally { pointFunctions.endFrame(); }
    }

    private static boolean hasLocalHighlightLights(List<ParticleLight> lights) {
        for (int i = 0, n = lights.size(); i < n; i++) {
            if (lights.get(i).highlightMapping().enabled()) return true;
        }
        return false;
    }

    private static boolean hasDBuffer(MaterialDefinition material, boolean sceneTarget, boolean receivesDecals) {
        return receivesDecals && sceneTarget && material.receivesDecals() && material.dbufferTextures() != 0
                && WorldHdrCapture.INSTANCE.sceneDecals() != null;
    }

    /**
     * Pre-allocates viewport-sized auxiliary render targets (gamma blend, decal depth, opaque particle surfaces)
     * during engine prewarm so first active combat frames do not stall on texture/FBO creation.
     */
    public void prewarmRenderTargets(long resourceGeneration, int width, int height,
                                     boolean needsGammaBlend, boolean needsDecalDepth,
                                     boolean needsOpaqueSurfaces, boolean needsStandaloneOpaque,
                                     boolean needsMaterialLighting, boolean needsSubsurface) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        if (LumenGpu.tryGetDevice() == null) return;
        // Select the new generation before allocating targets, or prewarmEffects will discard them.
        selectGeneration(resourceGeneration);
        sceneHasDecals = needsDecalDepth;
        prewarmRenderTargets(width, height, needsGammaBlend, needsDecalDepth, needsOpaqueSurfaces,
                needsStandaloneOpaque, needsMaterialLighting, needsSubsurface);
    }

    public void prewarmRenderTargets(int width, int height,
                                     boolean needsGammaBlend,
                                     boolean needsDecalDepth,
                                     boolean needsOpaqueSurfaces,
                                     boolean needsStandaloneOpaque,
                                     boolean needsMaterialLighting,
                                     boolean needsSubsurface) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        if (width <= 0 || height <= 0 || LumenGpu.tryGetDevice() == null) return;
        if (needsGammaBlend) {
            gammaBlendTargets.prewarm(width, height);
        }
        if (needsDecalDepth) {
            particleDecalDepth.prewarm(width, height);
            decals.prewarmTargets(width, height);
            if (!WorldHdrCapture.INSTANCE.externalSceneOwner()) {
                nativeDecalMaterials.prewarm(width, height,
                        LumenGpuFormat.RGBA16_FLOAT, LumenGpuFormat.RGBA16_FLOAT, LumenGpuFormat.RGBA16_FLOAT);
            }
        }
        if (needsOpaqueSurfaces) {
            opaqueParticleSurfaces.prewarm(width, height, needsStandaloneOpaque, needsMaterialLighting, needsSubsurface);
        }
    }

    /** Runs a prewarm-only dry-run block without emitting runtime lazy-state compilation warnings. */
    public void runDuringPrewarm(Runnable action) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        boolean previous = prewarming;
        prewarming = true;
        try {
            action.run();
        } finally {
            prewarming = previous;
        }
    }

    /**
     * Runs an isolated execution dry-run reusing already-precompiled graphics pipelines instead of
     * compiling non-scene isolated variants that real HDR composition will never bind.
     */
    public void runPrewarmDryRun(Runnable action) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        boolean previousPrewarming = prewarming;
        boolean previousDryRun = prewarmDryRun;
        prewarming = true;
        prewarmDryRun = true;
        try {
            action.run();
        } finally {
            prewarming = previousPrewarming;
            prewarmDryRun = previousDryRun;
        }
    }

    private @Nullable DrawState findCachedDryRunState(MaterialDefinition material, EffectMesh.Kind kind,
                                                      LumenGpuFormat format, boolean gpuSprite, boolean gpuRibbon,
                                                      boolean disableCull, boolean cutout, boolean receivesDecals,
                                                      boolean meshScene, boolean meshSceneCulling, boolean dynamicMesh) {
        if (format == LumenGpuFormat.RGBA16_FLOAT) {
            var hdrState = lookupCompatibleDryRunState(material, kind, format, true, isSeparateLayerSafe(material),
                    gpuSprite, gpuRibbon, disableCull, cutout, receivesDecals, meshScene, meshSceneCulling, dynamicMesh);
            if (hdrState != null) return hdrState;
        }
        return lookupCompatibleDryRunState(material, kind, format, false, false,
                gpuSprite, gpuRibbon, disableCull, cutout, receivesDecals, meshScene, meshSceneCulling, dynamicMesh);
    }

    private @Nullable DrawState lookupCompatibleDryRunState(MaterialDefinition material, EffectMesh.Kind kind,
                                                            LumenGpuFormat format, boolean linearTarget,
                                                            boolean storesTransmission, boolean gpuSprite, boolean gpuRibbon,
                                                            boolean disableCull, boolean cutout, boolean receivesDecals,
                                                            boolean meshScene, boolean meshSceneCulling, boolean dynamicMesh) {
        var probe = probeFastStateKey.set(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon,
                disableCull, cutout, false, receivesDecals, meshScene, meshSceneCulling, dynamicMesh, Features.NONE, false);
        var state = fastStates.get(probe);
        if (state == null) {
            state = states.get(new Key(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon,
                    disableCull, cutout, false, receivesDecals, meshScene, meshSceneCulling, dynamicMesh, Features.NONE, false));
        }
        if (state == null || state.dualSource || state.key.material().usesTranslucencyVolume()
                || state.key.material().usesForwardTranslucency()) {
            return null;
        }
        return state;
    }

    private Batch acquirePooledBatch(EffectMesh.Key key) {
        if (uniqueBatchPoolUsed < uniqueBatchPool.size()) {
            Batch batch = uniqueBatchPool.get(uniqueBatchPoolUsed++);
            batch.reuse(key);
            return batch;
        }
        Batch batch = new Batch(key);
        uniqueBatchPool.add(batch);
        uniqueBatchPoolUsed++;
        return batch;
    }

    private DrawState createState(Key key) {
        long startNs = prewarming ? 0L : System.nanoTime();
        long traceStart = MaterialTrace.start(key.material().fragmentShader());
        var state = new DrawState(key, nextPipeline++, vertexMaterials, pointShadow, customDepth, false);
        MaterialTrace.finish("particle.state", key.material().fragmentShader(), traceStart);
        if (!prewarming) {
            double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
            LOGGER.info("LumenFX pipeline bind [particle]: lazy state {} (shader={}, kind={}, format={}, transmission={}, gpuSprite={}, gpuRibbon={}) in {} ms",
                    state.pipeline.getLocation(), key.material().fragmentShader(), key.kind(), key.format(),
                    key.storesTransmission(), key.gpuSprite(), key.gpuRibbon(),
                    String.format(Locale.ROOT, "%.2f", elapsedMs));
        }
        return state;
    }

    private record PrewarmNiagaraBinding(NiagaraDefinition.Emitter emitter,
                                         NiagaraDefinition.Renderer renderer,
                                         boolean gpuSimulated) { }

    private record PrewarmDispatchKey(MaterialDefinition material,
                                      EffectMesh.Kind kind,
                                      boolean prewarmCpuSprite,
                                      boolean prewarmGpuSprite,
                                      boolean gpuRibbon,
                                      boolean prewarmCpuRibbonFallback,
                                      boolean disableCull,
                                      boolean cutout,
                                      boolean receivesDecals,
                                      boolean effectAlwaysLinear,
                                      boolean effectHasGammaBeforeDof,
                                      boolean meshScene,
                                      boolean prewarmMeshSceneCulling,
                                      boolean collectDecalDepth) { }

    private record PrewarmStats(int compiled,
                                int failed,
                                int prewarmedMeshes,
                                int totalStaticMeshes,
                                boolean hasParticleLights,
                                boolean hasComponentLights) { }

    private static boolean isPrewarmableGeometryMaterial(@Nullable MaterialDefinition material) {
        return material != null
                && !material.lightFunction()
                && material.runtimeVirtualTextureOutputs() == 0
                && material.decalSettings() == null;
    }

    private static void addPrewarmMaterial(Set<MaterialDefinition> out, @Nullable MaterialDefinition material) {
        if (isPrewarmableGeometryMaterial(material)) {
            out.add(material);
        }
    }

    private static void addPrewarmMaterialKey(Set<MaterialDefinition> out, EffectDefinition effect, @Nullable String key) {
        if (key != null && !key.isEmpty()) {
            addPrewarmMaterial(out, effect.materials().get(key));
        }
    }

    private static void addPrewarmMaterialBinding(Set<MaterialDefinition> out,
                                                  EffectDefinition effect,
                                                  MeshRendererSettings.@Nullable MaterialBinding binding) {
        if (binding == null) return;
        addPrewarmMaterialKey(out, effect, binding.material());
        addPrewarmMaterialKey(out, effect, binding.defaultMaterial());
        String userParam = binding.userParameter();
        if (userParam != null && !userParam.isEmpty()) {
            var param = RendererParameter.named(effect.rendererObjects(), userParam);
            addPrewarmMaterial(out, RendererParameter.material(param, binding.materialVariant()));
        }
    }

    private static void addStaticMeshAssetMaterials(Set<MaterialDefinition> out, @Nullable StaticMeshAsset asset) {
        if (asset == null) return;
        for (var slot : asset.materials()) {
            addPrewarmMaterial(out, slot.material());
        }
        addPrewarmMaterial(out, asset.fallbackMaterial());
    }

    private static void addPrewarmMeshEntryMaterials(Set<MaterialDefinition> out,
                                                     EffectDefinition effect,
                                                     MeshRendererSettings.Entry entry) {
        addStaticMeshAssetMaterials(out, entry.asset());
        String assetBinding = entry.assetBinding();
        if (assetBinding != null && !assetBinding.isEmpty()) {
            var param = RendererParameter.named(effect.rendererObjects(), assetBinding);
            if (param instanceof RendererParameter.Mesh meshParam) {
                addStaticMeshAssetMaterials(out, meshParam.value());
            }
        }
        for (var materialBinding : entry.materials()) {
            addPrewarmMaterialBinding(out, effect, materialBinding);
        }
    }

    private static void collectStaticMeshAssetGeometries(@Nullable StaticMeshAsset asset,
                                                         Set<StaticMeshGeometry> out) {
        if (asset == null) return;
        for (var lod : asset.lods()) {
            var geom = lod.geometry();
            if (geom != null) out.add(geom);
        }
    }

    /** Collects all deduplicated geometry materials referenced by an emitter (base, overrides, mesh entries, remaps). */
    static Set<MaterialDefinition> collectEmitterMaterials(EffectDefinition effect, EmitterDefinition emitter) {
        return collectEmitterMaterials(effect, emitter, null);
    }

    /** Collects all deduplicated geometry materials referenced by an emitter and optional Niagara renderer binding. */
    static Set<MaterialDefinition> collectEmitterMaterials(EffectDefinition effect,
                                                           EmitterDefinition emitter,
                                                           NiagaraDefinition.@Nullable Renderer niagaraRenderer) {
        var materials = new LinkedHashSet<MaterialDefinition>();
        addPrewarmMaterialKey(materials, effect, emitter.material());
        if (niagaraRenderer != null && niagaraRenderer.surfaceMaterialBinding() != null) {
            var surfaceBinding = niagaraRenderer.surfaceMaterialBinding();
            var param = RendererParameter.named(effect.rendererObjects(), surfaceBinding.parameter());
            addPrewarmMaterial(materials, RendererParameter.material(param, surfaceBinding.variant()));
        }
        var meshSettings = emitter.meshSettings();
        if (meshSettings != null) {
            for (var overrideBinding : meshSettings.overrideMaterials()) {
                addPrewarmMaterialBinding(materials, effect, overrideBinding);
            }
            for (var entry : meshSettings.entries()) {
                addPrewarmMeshEntryMaterials(materials, effect, entry);
            }
            if (meshSettings.meshArray() != null) {
                for (var list : meshSettings.meshArray().values().values()) {
                    for (var entry : list) {
                        addPrewarmMeshEntryMaterials(materials, effect, entry);
                    }
                }
            }
            String meshesBinding = meshSettings.meshesBinding();
            if (meshesBinding != null && !meshesBinding.isEmpty()) {
                var param = RendererParameter.named(effect.rendererObjects(), meshesBinding);
                if (param instanceof RendererParameter.Meshes meshesParam) {
                    for (var entry : meshesParam.values()) {
                        addPrewarmMeshEntryMaterials(materials, effect, entry);
                    }
                }
            }
            for (String dynamicMatKey : meshSettings.dynamicMaterials().values()) {
                addPrewarmMaterialKey(materials, effect, dynamicMatKey);
            }
            for (String remappedMatKey : meshSettings.materialRemap().values()) {
                addPrewarmMaterialKey(materials, effect, remappedMatKey);
            }
        }
        return materials;
    }

    private static EffectMesh.@Nullable Kind prewarmEmitterKind(EmitterDefinition emitter) {
        return switch (emitter.renderer()) {
            case SPRITE -> EffectMesh.Kind.SPRITE;
            case MESH -> EffectMesh.Kind.MESH;
            case RIBBON, BEAM -> EffectMesh.Kind.RIBBON;
            default -> null;
        };
    }

    private static boolean hasDecalRenderers(Collection<EffectDefinition> definitions) {
        for (var effect : definitions) {
            for (var emitter : effect.emitters()) {
                if (emitter.renderer() == EmitterDefinition.Renderer.DECAL) {
                    return true;
                }
            }
            if (effect.niagara() != null) {
                for (var ne : effect.niagara().emitters()) {
                    for (var nr : ne.renderers()) {
                        var component = nr.component();
                        if (component != null
                                && (VfxComponents.sceneOutputs(component.sourceClass()) & 2) != 0) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static Map<String, PrewarmNiagaraBinding> buildPrewarmNiagaraBindings(EffectDefinition effect,
                                                                                   boolean[] sceneFlags) {
        var niagara = effect.niagara();
        if (niagara == null || niagara.emitters().isEmpty()) {
            return Map.of();
        }
        var niagaraByRenderer = new HashMap<String, PrewarmNiagaraBinding>(niagara.emitters().size() * 2);
        for (var ne : niagara.emitters()) {
            var sim = ne.simulation();
            boolean gpuSim = sim instanceof NiagaraDefinition.GpuSimulation
                    || sim instanceof NiagaraDefinition.StatelessSimulation stateless
                            && stateless.target().equals("GPUComputeSim");
            for (var nr : ne.renderers()) {
                niagaraByRenderer.put(nr.name(), new PrewarmNiagaraBinding(ne, nr, gpuSim));
                var component = nr.component();
                if (component != null) {
                    int outputs = VfxComponents.sceneOutputs(component.sourceClass());
                    if ((outputs & 1) != 0) sceneFlags[0] = true;
                    if ((outputs & 2) != 0) sceneFlags[1] = true;
                }
            }
        }
        return niagaraByRenderer;
    }

    private static boolean effectHasGammaBeforeDof(EffectDefinition effect) {
        for (var mat : effect.materials().values()) {
            if (gammaBatch(mat)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Precompiles graphics pipelines for all loaded effect emitter materials on the render thread
     * per device and resource generation, reusing the exact runtime dispatch predicates and
     * {@link Key}/{@link DrawState} cache consumed by {@link #drawBatches} and {@link ParticleLightRenderer}.
     */
    public int prewarmEffects(long resourceGeneration,
                              Collection<EffectDefinition> definitions) {
        return prewarmEffects(resourceGeneration, definitions, false, false, null);
    }

    public int prewarmEffects(long resourceGeneration,
                              Collection<EffectDefinition> definitions,
                              boolean computeSortingAvailable, boolean computeRibbonsAvailable,
                              @Nullable Predicate<EffectDefinition> requiresLinearTarget) {
        return prewarmEffects(resourceGeneration, definitions, computeSortingAvailable, computeRibbonsAvailable,
                requiresLinearTarget, Set.of(), Set.of());
    }

    public int prewarmEffects(long resourceGeneration,
                              Collection<EffectDefinition> definitions,
                              boolean computeSortingAvailable, boolean computeRibbonsAvailable,
                              @Nullable Predicate<EffectDefinition> requiresLinearTarget,
                              Collection<String> decalDepthPriorities,
                              Collection<String> decalPriorities) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        Object deviceId = device.nativeHandle();
        if (prewarmedGeneration == resourceGeneration && prewarmedDevice == deviceId) return 0;
        selectGeneration(resourceGeneration);
        if (definitions.isEmpty()) {
            prewarmedGeneration = resourceGeneration;
            prewarmedDevice = deviceId;
            return 0;
        }
        long startNs = System.nanoTime();
        PrewarmStats stats = prewarmDefinitionsInternal(device, resourceGeneration, definitions,
                computeSortingAvailable, computeRibbonsAvailable, requiresLinearTarget, true,
                decalDepthPriorities, decalPriorities, null, false);
        prewarmedGeneration = resourceGeneration;
        prewarmedDevice = deviceId;
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        LOGGER.info("LumenFX pipeline prewarm [particle]: precompiled {} pipelines (states={}, failed={}, meshes={}/{}, effects={}, computeSort={}, computeRibbon={}, lights={}/{}, generation={}, backend={}) in {} ms",
                stats.compiled(), states.size(), stats.failed(), stats.prewarmedMeshes(), stats.totalStaticMeshes(),
                definitions.size(), computeSortingAvailable, computeRibbonsAvailable,
                stats.hasParticleLights(), stats.hasComponentLights(), resourceGeneration,
                device.getDeviceInfo().backendName(), String.format(Locale.ROOT, "%.2f", elapsedMs));
        return stats.compiled();
    }

    /**
     * Precompiles graphics pipelines, samplers, cutouts, and static meshes for a targeted subset of loaded
     * effect definitions without advancing the full-generation prewarm latch.
     */
    public int prewarmEffectDefinitions(long resourceGeneration,
                                        Collection<EffectDefinition> definitions,
                                        boolean computeSortingAvailable, boolean computeRibbonsAvailable,
                                        @Nullable Predicate<EffectDefinition> requiresLinearTarget) {
        return prewarmEffectDefinitions(resourceGeneration, definitions, computeSortingAvailable,
                computeRibbonsAvailable, requiresLinearTarget, Set.of(), Set.of());
    }

    public int prewarmEffectDefinitions(long resourceGeneration,
                                        Collection<EffectDefinition> definitions,
                                        boolean computeSortingAvailable, boolean computeRibbonsAvailable,
                                        @Nullable Predicate<EffectDefinition> requiresLinearTarget,
                                        Collection<String> decalDepthPriorities,
                                        Collection<String> decalPriorities) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null || definitions == null || definitions.isEmpty()) return 0;
        selectGeneration(resourceGeneration);
        return prewarmDefinitionsInternal(device, resourceGeneration, definitions,
                computeSortingAvailable, computeRibbonsAvailable, requiresLinearTarget, false,
                decalDepthPriorities, decalPriorities, null, false).compiled();
    }

    /**
     * Precompiles graphics pipelines and sampler caches for a single named material key within a loaded effect
     * without advancing the full-generation prewarm latch.
     */
    public boolean prewarmEffectMaterial(long resourceGeneration,
                                         EffectDefinition effect,
                                         String materialKey,
                                         boolean computeSortingAvailable, boolean computeRibbonsAvailable,
                                         @Nullable Predicate<EffectDefinition> requiresLinearTarget) {
        return prewarmEffectMaterial(resourceGeneration, effect, materialKey, computeSortingAvailable,
                computeRibbonsAvailable, requiresLinearTarget, Set.of(), Set.of());
    }

    public boolean prewarmEffectMaterial(long resourceGeneration,
                                         EffectDefinition effect,
                                         String materialKey,
                                         boolean computeSortingAvailable, boolean computeRibbonsAvailable,
                                         @Nullable Predicate<EffectDefinition> requiresLinearTarget,
                                         Collection<String> decalDepthPriorities,
                                         Collection<String> decalPriorities) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null || effect == null || materialKey == null || materialKey.isEmpty()) return false;
        var targetMaterial = effect.materials().get(materialKey);
        if (targetMaterial == null) return false;
        selectGeneration(resourceGeneration);
        var mainTarget = LumenGpu.mainRenderTarget();
        LumenGpuFormat mainFormat = mainTarget != null && mainTarget.getColorTexture() != null
                ? mainTarget.getColorTexture().getFormat() : LumenGpuFormat.RGBA8_UNORM;
        LumenGpuFormat hdrFormat = LumenGpuFormat.RGBA16_FLOAT;
        boolean externalSceneOwner = WorldHdrCapture.INSTANCE.externalSceneOwner();
        if (targetMaterial.decalSettings() != null) {
            boolean previousPrewarming = prewarming;
            prewarming = true;
            try {
                var decalWarmup = new DecalPipelines.Warmup();
                collectDecalWarmup(decalWarmup, targetMaterial, externalSceneOwner ? mainFormat : hdrFormat, !externalSceneOwner);
                var decalStats = prewarmDecalPipelines(decalWarmup, decalPriorities);
                MaterialTextureBindings.prewarmSamplers(targetMaterial);
                return decalStats.created() > 0 || decalStats.hits() > 0;
            } finally {
                prewarming = previousPrewarming;
            }
        }
        if (!isPrewarmableGeometryMaterial(targetMaterial)) {
            MaterialTextureBindings.prewarmSamplers(targetMaterial);
            return true;
        }
        var platform = NiagaraPlatforms.snapshot();
        boolean[] sceneFlags = new boolean[] { false, hasDecalRenderers(List.of(effect)) };
        var niagaraByRenderer = buildPrewarmNiagaraBindings(effect, sceneFlags);
        boolean hasDecals = sceneFlags[1];
        var receivers = receiverWarmup(hasDecals, externalSceneOwner);
        boolean receivesDecals = effect.receivesDecals();
        boolean effectAlwaysLinear = !externalSceneOwner
                && requiresLinearTarget != null && requiresLinearTarget.test(effect);
        boolean hasGammaBeforeDof = effectHasGammaBeforeDof(effect);
        var seenDispatches = new HashSet<PrewarmDispatchKey>();
        var prewarmCutouts = new LinkedHashSet<SpriteCutout>();
        var geometryEmitters = new ArrayList<EmitterDefinition>();
        int compiled = 0;
        boolean matchedAnyEmitter = false;
        boolean previousPrewarming = prewarming;
        prewarming = true;
        try {
            for (var emitter : effect.emitters()) {
                var kind = prewarmEmitterKind(emitter);
                if (kind == null) continue;
                geometryEmitters.add(emitter);
                var binding = niagaraByRenderer.get(emitter.name());
                var emitterMaterials = collectEmitterMaterials(effect, emitter, binding != null ? binding.renderer() : null);
                if (!emitterMaterials.contains(targetMaterial)) continue;
                matchedAnyEmitter = true;
                if (kind == EffectMesh.Kind.SPRITE && emitter.spriteCutout() != null) {
                    prewarmCutouts.add(emitter.spriteCutout());
                }
                try {
                    compiled += precompileMaterialForEmitter(device, seenDispatches, platform,
                            mainFormat, hdrFormat, hasDecals, receivesDecals, effectAlwaysLinear, hasGammaBeforeDof,
                            computeSortingAvailable, computeRibbonsAvailable, emitter, kind, binding, targetMaterial, receivers, null);
                } catch (RuntimeException ex) {
                    LOGGER.debug("Skipped targeted material prewarm for {} ({}): {}",
                            targetMaterial.fragmentShader(), kind, ex.getMessage());
                }
            }
            if (!matchedAnyEmitter) {
                if (!geometryEmitters.isEmpty()) {
                    for (var emitter : geometryEmitters) {
                        var kind = prewarmEmitterKind(emitter);
                        if (kind == null) continue;
                        var binding = niagaraByRenderer.get(emitter.name());
                        try {
                            compiled += precompileMaterialForEmitter(device, seenDispatches, platform,
                                    mainFormat, hdrFormat, hasDecals, receivesDecals, effectAlwaysLinear, hasGammaBeforeDof,
                                    computeSortingAvailable, computeRibbonsAvailable, emitter, kind, binding, targetMaterial, null, null);
                        } catch (RuntimeException ex) {
                            LOGGER.debug("Skipped targeted fallback material prewarm for {} ({}): {}",
                                    targetMaterial.fragmentShader(), kind, ex.getMessage());
                        }
                    }
                } else {
                    for (var kind : new EffectMesh.Kind[] { EffectMesh.Kind.SPRITE, EffectMesh.Kind.MESH }) {
                        try {
                            compiled += precompileMaterialDispatch(device, seenDispatches, platform,
                                    mainFormat, hdrFormat, hasDecals, receivesDecals, effectAlwaysLinear, hasGammaBeforeDof,
                                    targetMaterial, kind, true, false, false, false, false, false, false, false, null);
                        } catch (RuntimeException ex) {
                            LOGGER.debug("Skipped standalone material prewarm for {} ({}): {}",
                                    targetMaterial.fragmentShader(), kind, ex.getMessage());
                        }
                    }
                }
            }
            if (receivers != null) compiled += prewarmReceivers(receivers, decalDepthPriorities).created();
            if (targetMaterial.translucencyVolume().usesVolume()) {
                translucencyLighting.prewarm(false, false, true);
            }
            MaterialTextureBindings.prewarmSamplers(targetMaterial);
            if (!prewarmCutouts.isEmpty()) {
                var cutoutEncoder = device.createCommandEncoder();
                for (var cutoutDef : prewarmCutouts) {
                    cutouts.computeIfAbsent(cutoutDef,
                            value -> new SpriteCutoutBuffers(cutoutEncoder, value));
                }
            }
        } finally {
            prewarming = previousPrewarming;
        }
        return compiled > 0;
    }

    private ParticleDecalDepth.@Nullable Warmup receiverWarmup(boolean hasDecals, boolean externalSceneOwner) {
        return !depthOnly && !externalSceneOwner && (sceneHasDecals || hasDecals)
                ? new ParticleDecalDepth.Warmup() : null;
    }

    private ParticleDecalDepth.Stats prewarmReceivers(ParticleDecalDepth.Warmup receivers,
                                                      Collection<String> declaredPriorities) {
        var stats = particleDecalDepth.prewarm(receivers, vertexMaterials, declaredPriorities);
        LOGGER.info("LumenFX pipeline prewarm [decalDepth]: generation={} created={} hits={} failed={} deferred={} compileNs={} elapsedNs={}",
                generation, stats.created(), stats.hits(), stats.failed(), stats.deferred(), stats.compileNs(), stats.elapsedNs());
        return stats;
    }

    private static void collectDecalWarmup(DecalPipelines.Warmup warmup,
                                           @Nullable MaterialDefinition material,
                                           LumenGpuFormat emissiveFormat,
                                           boolean capturedSurface) {
        if (material == null || material.decalSettings() == null) return;
        warmup.add(material, emissiveFormat, capturedSurface, false, false, false);
        if (capturedSurface && DecalNormalHistory.enabled()) {
            warmup.add(material, emissiveFormat, true, false, false, true);
        }
    }

    private DecalPipelines.Stats prewarmDecalPipelines(DecalPipelines.Warmup warmup,
                                                       Collection<String> declaredPriorities) {
        var stats = decals.prewarmPipelines(warmup, declaredPriorities);
        LOGGER.info("LumenFX pipeline prewarm [decal]: generation={} created={} hits={} failed={} deferred={} compileNs={} elapsedNs={}",
                generation, stats.created(), stats.hits(), stats.failed(), stats.deferred(), stats.compileNs(), stats.elapsedNs());
        return stats;
    }

    /**
     * Record only material and receiver compilation. This does not publish a completed
     * generation. The first world frame validates the live target and all other subsystems.
     */
    public CompletableFuture<Void> prewarmReloadMaterials(Executor render, long resourceGeneration,
                                                         Collection<EffectDefinition> definitions,
                                                         boolean computeSortingAvailable, boolean computeRibbonsAvailable,
                                                         @Nullable Predicate<EffectDefinition> requiresLinearTarget,
                                                         boolean needsDecalDepth,
                                                         Collection<String> decalDepthPriorities,
                                                         Collection<String> decalPriorities) {
        return prewarmReloadMaterials(render, resourceGeneration, definitions, computeSortingAvailable,
                computeRibbonsAvailable, requiresLinearTarget, needsDecalDepth, decalDepthPriorities, decalPriorities,
                Set.of());
    }

    public CompletableFuture<Void> prewarmReloadMaterials(Executor render, long resourceGeneration,
                                                         Collection<EffectDefinition> definitions,
                                                         boolean computeSortingAvailable, boolean computeRibbonsAvailable,
                                                         @Nullable Predicate<EffectDefinition> requiresLinearTarget,
                                                         boolean needsDecalDepth,
                                                         Collection<String> decalDepthPriorities,
                                                         Collection<String> decalPriorities,
                                                         Set<Identifier> opaqueGBufferShaders) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.getDevice();
        if (definitions.isEmpty() || !device.supportsMaterialReloadPrewarm()) {
            return CompletableFuture.completedFuture(null);
        }
        selectGeneration(resourceGeneration);
        Object deviceId = device.nativeHandle();
        long epoch = releaseEpoch;
        var work = new MaterialPrewarm(resourceGeneration, () -> {
            LumenGpu.assertOnRenderThread();
            var current = LumenGpu.tryGetDevice();
            return current != null && current.nativeHandle() == deviceId && generationDevice == deviceId
                    && generation == resourceGeneration && epoch == releaseEpoch;
        }, this::runDuringPrewarm);
        prewarmDefinitionsInternal(device, resourceGeneration, definitions, computeSortingAvailable,
                computeRibbonsAvailable, requiresLinearTarget, false, decalDepthPriorities, decalPriorities,
                work, needsDecalDepth);
        scheduleOpaqueGBuffer(device, definitions, opaqueGBufferShaders, work);
        return work.run(render, device.openMaterialLinks());
    }

    private void scheduleOpaqueGBuffer(LumenGpuDevice device, Collection<EffectDefinition> definitions,
                                       Set<Identifier> opaqueGBufferShaders, MaterialPrewarm work) {
        if (!depthOnly && !opaqueGBufferShaders.isEmpty() && device.getDeviceInfo().limits().maxColorAttachments() >= 6) {
            var shaders = List.copyOf(opaqueGBufferShaders);
            work.add(() -> enqueueOpaqueGBuffer(definitions, shaders, work));
        }
    }

    /** Use only successful base links. Frame-specific attachment layouts stay on the normal draw path. */
    private void enqueueOpaqueGBuffer(Collection<EffectDefinition> definitions, List<Identifier> shaders,
                                      MaterialPrewarm work) {
        var requested = new LinkedHashMap<Identifier, Map<PipelineMaterial, MaterialDefinition>>();
        for (var id : shaders) requested.put(id, new HashMap<>());
        for (var effect : definitions) {
            if (!PrimitiveLighting.DEFAULT.equals(effect.primitiveLighting())) continue;
            for (var material : effect.materials().values()) {
                var candidates = requested.get(material.fragmentShader());
                if (candidates == null || !writesOpaqueSurface(material) || material.defaultLitSurface()
                        || material.dbufferTextures() != 0 || material.subsurfaceProfile() != null
                        || material.particleLightingFeatures() != 0 || material.customSurfaceData()
                        || material.anisotropicSurface() || material.adaptiveSubstrateWords() != 0) continue;
                candidates.putIfAbsent(PipelineMaterial.from(material, Features.NONE, false), material);
            }
        }
        var bases = new HashMap<Identifier, List<DrawState>>();
        for (var state : states.values()) {
            var key = state.key;
            if (!key.linearTarget() || key.format() != LumenGpuFormat.RGBA16_FLOAT || key.dbufferLookup()
                    || key.modulationOnly() || key.gammaTarget() || key.dynamicMesh()
                    || key.gpuSprite() && key.meshScene() && !key.meshSceneCulling()) continue;
            var shader = key.material().fragmentShader();
            var candidates = requested.get(shader);
            if (candidates == null || !candidates.containsKey(key.material())
                    || !precompiledPipelines.contains(state.pipeline)) continue;
            bases.computeIfAbsent(shader, ignored -> new ArrayList<>()).add(state);
        }
        for (var id : shaders) {
            var selected = bases.get(id);
            if (selected == null) continue;
            selected.sort(Comparator.comparingInt(state -> state.pipeline.getSortKey()));
            for (var state : selected) {
                var material = Objects.requireNonNull(requested.get(id).get(state.key.material()));
                work.add(() -> {
                    long start = MaterialTrace.start(id);
                    try {
                        boolean created = opaqueParticleSurfaces.prewarmUnlitGBuffer(state.pipeline, material, vertexMaterials);
                        work.count(created ? 1 : 0, 0);
                    } catch (RuntimeException failure) {
                        work.count(0, 1);
                        LOGGER.warn("Failed to prewarm opaque GBuffer material {}, draw will retry", id, failure);
                    } finally {
                        MaterialTrace.finish("particle.surface.precompile", id, start);
                    }
                });
            }
        }
    }

    private PrewarmStats prewarmDefinitionsInternal(LumenGpuDevice device,
                                                    long resourceGeneration,
                                                    Collection<EffectDefinition> definitions,
                                                    boolean computeSortingAvailable,
                                                    boolean computeRibbonsAvailable,
                                                    @Nullable Predicate<EffectDefinition> requiresLinearTarget,
                                                    boolean warmSharedSubsystems,
                                                    Collection<String> decalDepthPriorities,
                                                    Collection<String> decalPriorities,
                                                    @Nullable MaterialPrewarm reload, boolean needsDecalDepth) {
        var mainTarget = LumenGpu.mainRenderTarget();
        LumenGpuFormat mainFormat = mainTarget != null && mainTarget.getColorTexture() != null
                ? mainTarget.getColorTexture().getFormat() : LumenGpuFormat.RGBA8_UNORM;
        LumenGpuFormat hdrFormat = LumenGpuFormat.RGBA16_FLOAT;
        boolean externalSceneOwner = WorldHdrCapture.INSTANCE.externalSceneOwner();
        LumenGpuFormat decalEmissiveFormat = externalSceneOwner ? mainFormat : hdrFormat;
        boolean decalCapturedSurface = !externalSceneOwner;
        var platform = NiagaraPlatforms.snapshot();
        int compiled = 0;
        int failed = 0;
        boolean hasParticleLights = false;
        boolean[] sceneFlags = new boolean[] { false, hasDecalRenderers(definitions) };
        if (warmSharedSubsystems) sceneHasDecals |= sceneFlags[1];
        var receivers = receiverWarmup(sceneFlags[1] || needsDecalDepth, externalSceneOwner);
        var decalWarmup = !depthOnly ? new DecalPipelines.Warmup() : null;
        boolean hasTranslucencyVolume = false;
        var prewarmStaticMeshes = new LinkedHashSet<StaticMeshGeometry>();
        var prewarmCutouts = new LinkedHashSet<SpriteCutout>();
        var prewarmMaterials = new LinkedHashSet<MaterialDefinition>();
        int prewarmedMeshes = 0;
        var seenDispatches = new HashSet<PrewarmDispatchKey>();
        boolean previousPrewarming = prewarming;
        prewarming = true;
        try {
            for (var effect : definitions) {
                var niagara = effect.niagara();
                var niagaraByRenderer = buildPrewarmNiagaraBindings(effect, sceneFlags);
                for (var unityBinding : effect.unityRenderers().values()) {
                    if (unityBinding.lights() != null) hasParticleLights = true;
                }
                for (var param : effect.rendererObjects().values()) {
                    if (param instanceof RendererParameter.Mesh meshParam) {
                        collectStaticMeshAssetGeometries(meshParam.value(), prewarmStaticMeshes);
                    } else if (param instanceof RendererParameter.Meshes meshesParam) {
                        for (var entry : meshesParam.values()) {
                            collectStaticMeshAssetGeometries(entry.asset(), prewarmStaticMeshes);
                        }
                    }
                }
                if (niagara != null) {
                    for (var asset : niagara.staticMeshInputs().values()) {
                        collectStaticMeshAssetGeometries(asset, prewarmStaticMeshes);
                    }
                    for (var asset : niagara.skeletalMeshInputs().values()) {
                        if (asset == null) continue;
                        var resident = asset.resident();
                        for (int lodIndex = 0; lodIndex < asset.lods().size(); lodIndex++) {
                            var lod = resident.get(asset, lodIndex);
                            var geom = lod != null ? lod.geometry() : null;
                            if (geom != null) prewarmStaticMeshes.add(geom);
                        }
                    }
                }
                boolean receivesDecals = effect.receivesDecals();
                boolean effectAlwaysLinear = !externalSceneOwner
                        && requiresLinearTarget != null && requiresLinearTarget.test(effect);
                boolean hasGammaBeforeDof = effectHasGammaBeforeDof(effect);
                var warmedEffectMaterials = new HashSet<MaterialDefinition>();
                var meshEmitters = new ArrayList<EmitterDefinition>();
                var otherGeometryEmitters = new ArrayList<EmitterDefinition>();
                for (var emitter : effect.emitters()) {
                    if (emitter.renderer() == EmitterDefinition.Renderer.LIGHT) {
                        hasParticleLights = true;
                        continue;
                    }
                    if (emitter.renderer() == EmitterDefinition.Renderer.DECAL) {
                        sceneFlags[1] = true;
                        var decalMat = effect.materials().get(emitter.material());
                        if (decalMat != null && decalMat.decalSettings() != null) {
                            prewarmMaterials.add(decalMat);
                            if (decalWarmup != null) {
                                collectDecalWarmup(decalWarmup, decalMat, decalEmissiveFormat, decalCapturedSurface);
                            }
                        }
                        continue;
                    }
                    EffectMesh.Kind kind = prewarmEmitterKind(emitter);
                    if (kind == null) continue;
                    if (kind == EffectMesh.Kind.MESH) {
                        meshEmitters.add(emitter);
                        var meshSettings = emitter.meshSettings();
                        if (meshSettings != null) {
                            for (var entry : meshSettings.entries()) {
                                collectStaticMeshAssetGeometries(entry.asset(), prewarmStaticMeshes);
                            }
                            if (meshSettings.meshArray() != null) {
                                for (var list : meshSettings.meshArray().values().values()) {
                                    for (var entry : list) {
                                        collectStaticMeshAssetGeometries(entry.asset(), prewarmStaticMeshes);
                                    }
                                }
                            }
                        }
                    } else {
                        otherGeometryEmitters.add(emitter);
                    }
                    if (kind == EffectMesh.Kind.SPRITE && emitter.spriteCutout() != null) {
                        prewarmCutouts.add(emitter.spriteCutout());
                    }
                    var binding = niagaraByRenderer.get(emitter.name());
                    var emitterMaterials = collectEmitterMaterials(effect, emitter,
                            binding != null ? binding.renderer() : null);
                    for (var material : emitterMaterials) {
                        prewarmMaterials.add(material);
                        warmedEffectMaterials.add(material);
                        if (material.translucencyVolume().usesVolume()) hasTranslucencyVolume = true;
                        try {
                            compiled += precompileMaterialForEmitter(device, seenDispatches, platform,
                                    mainFormat, hdrFormat, sceneFlags[1], receivesDecals, effectAlwaysLinear,
                                    hasGammaBeforeDof, computeSortingAvailable, computeRibbonsAvailable,
                                    emitter, kind, binding, material, receivers, reload);
                        } catch (RuntimeException ex) {
                            failed++;
                            LOGGER.debug("Skipped particle pipeline prewarm for {} ({}): {}",
                                    material.fragmentShader(), kind, ex.getMessage());
                        }
                    }
                }
                for (var material : effect.materials().values()) {
                    if (material.decalSettings() != null) {
                        sceneFlags[1] = true;
                        prewarmMaterials.add(material);
                        if (decalWarmup != null) {
                            collectDecalWarmup(decalWarmup, material, decalEmissiveFormat, decalCapturedSurface);
                        }
                    }
                }
                var fallbackEmitters = !meshEmitters.isEmpty() ? meshEmitters : otherGeometryEmitters;
                if (!fallbackEmitters.isEmpty()) {
                    for (var material : effect.materials().values()) {
                        if (!isPrewarmableGeometryMaterial(material) || !warmedEffectMaterials.add(material)) {
                            continue;
                        }
                        prewarmMaterials.add(material);
                        if (material.translucencyVolume().usesVolume()) hasTranslucencyVolume = true;
                        for (var emitter : fallbackEmitters) {
                            var kind = prewarmEmitterKind(emitter);
                            if (kind == null) continue;
                            var binding = niagaraByRenderer.get(emitter.name());
                            try {
                                compiled += precompileMaterialForEmitter(device, seenDispatches,
                                        platform, mainFormat, hdrFormat, sceneFlags[1], receivesDecals,
                                        effectAlwaysLinear, hasGammaBeforeDof, computeSortingAvailable,
                                        computeRibbonsAvailable, emitter, kind, binding, material, null, reload);
                            } catch (RuntimeException ex) {
                                failed++;
                                LOGGER.debug("Skipped override material pipeline prewarm for {} ({}): {}",
                                        material.fragmentShader(), kind, ex.getMessage());
                            }
                        }
                    }
                }
            }
            if (reload != null) {
                // Receiver candidates are populated by the preceding material jobs, not by this traversal.
                reload.finishBaseLinks();
                if ((decalWarmup != null && !decalWarmup.isEmpty()) || receivers != null) {
                    reload.add(() -> {
                        if (decalWarmup != null && !decalWarmup.isEmpty()) {
                            decals.enqueuePrewarm(decalWarmup, decalPriorities, reload::add,
                                    stats -> reload.decal(false, stats.created(), stats.hits(), stats.failed(),
                                            stats.deferred(), stats.compileNs(), stats.elapsedNs()));
                        }
                        if (receivers != null) {
                            particleDecalDepth.enqueuePrewarm(receivers, vertexMaterials, decalDepthPriorities, reload::add,
                                    stats -> reload.decal(true, stats.created(), stats.hits(), stats.failed(),
                                            stats.deferred(), stats.compileNs(), stats.elapsedNs()));
                        }
                    });
                }
                return new PrewarmStats(compiled, failed, prewarmedMeshes, prewarmStaticMeshes.size(),
                        hasParticleLights, sceneFlags[0]);
            }
            if (decalWarmup != null && !decalWarmup.isEmpty()) {
                var decalStats = prewarmDecalPipelines(decalWarmup, decalPriorities);
                compiled += decalStats.created();
                failed += decalStats.failed();
            }
            if (receivers != null) {
                var depthStats = prewarmReceivers(receivers, decalDepthPriorities);
                compiled += depthStats.created();
                failed += depthStats.failed();
            }
            boolean hasComponentLights = sceneFlags[0];
            boolean hasDecals = sceneFlags[1];
            if (warmSharedSubsystems && !externalSceneOwner && (hasParticleLights || hasComponentLights)) {
                // Even unlit opaque particles can populate the native G-buffer. Their F0/roughness
                // attachment selects a different lighting program from an empty world surface.
                boolean nativeParticleSurface = hasParticleLights && prewarmMaterials.stream()
                        .anyMatch(EffectGpuRenderer::plainOpaqueLightReceiver);
                compiled += lights.prewarm(resourceGeneration, hdrFormat, 1,
                        hasParticleLights, hasComponentLights, hasDecals, nativeParticleSurface);
            }
            if (hasTranslucencyVolume || hasParticleLights || hasComponentLights) {
                compiled += translucencyLighting.prewarm(hasParticleLights, hasComponentLights, hasTranslucencyVolume);
            }
            if (warmSharedSubsystems) {
                compiled += isolatedSceneColor.prewarm();
            }
            if (!definitions.isEmpty()) {
                vertexStreamRing.prewarm();
                materialExtras.prewarm();
            }
            for (var mat : prewarmMaterials) {
                MaterialTextureBindings.prewarmSamplers(mat);
            }
            if (!prewarmCutouts.isEmpty()) {
                var cutoutEncoder = device.createCommandEncoder();
                for (var cutoutDef : prewarmCutouts) {
                    cutouts.computeIfAbsent(cutoutDef,
                            value -> new SpriteCutoutBuffers(cutoutEncoder, value));
                }
            }
            if (!prewarmStaticMeshes.isEmpty()) {
                var meshEncoder = device.createCommandEncoder();
                long texelLimit = meshTexelLimit();
                for (var geom : prewarmStaticMeshes) {
                    try {
                        prewarmedMeshes += staticMeshes.prepare(meshEncoder, List.of(geom), texelLimit);
                    } catch (RuntimeException ex) {
                        LOGGER.debug("Skipped static mesh buffer prewarm (sections={}, texels={}): {}",
                                geom.sections().size(), geom.vertexTexels(), ex.getMessage());
                    }
                }
            }
            return new PrewarmStats(compiled, failed, prewarmedMeshes, prewarmStaticMeshes.size(),
                    hasParticleLights, hasComponentLights);
        } finally {
            prewarming = previousPrewarming;
        }
    }

    private int precompileMaterialForEmitter(LumenGpuDevice device,
                                             Set<PrewarmDispatchKey> seenDispatches,
                                             NiagaraPlatformEnvironment platform,
                                             LumenGpuFormat mainFormat,
                                             LumenGpuFormat hdrFormat,
                                             boolean hasDecals,
                                             boolean receivesDecals,
                                             boolean effectAlwaysLinear,
                                             boolean effectHasGammaBeforeDof,
                                             boolean computeSortingAvailable,
                                             boolean computeRibbonsAvailable,
                                             EmitterDefinition emitter,
                                             EffectMesh.Kind kind,
                                             @Nullable PrewarmNiagaraBinding binding,
                                             MaterialDefinition material,
                                             ParticleDecalDepth.@Nullable Warmup receivers,
                                             @Nullable MaterialPrewarm reload) {
        if (reload != null) {
            var candidates = receivers;
            reload.add(() -> {
                var previous = activeMaterialReload;
                activeMaterialReload = reload;
                try {
                    int count = precompileMaterialForEmitter(device, seenDispatches, platform, mainFormat, hdrFormat,
                            hasDecals, receivesDecals, effectAlwaysLinear, effectHasGammaBeforeDof,
                            computeSortingAvailable, computeRibbonsAvailable, emitter, kind, binding, material,
                            candidates, null);
                    reload.count(count, 0);
                } catch (RuntimeException failure) {
                    reload.count(0, 1);
                    LOGGER.warn("Failed to prewarm reload material {} ({}), will retry during full prewarm",
                            material.fragmentShader(), kind, failure);
                } finally {
                    activeMaterialReload = previous;
                }
            });
            return 0;
        }
        // Only bound opaque depth writers participate. Non-receivers still occlude the decal.
        if (receivers != null && !EffectFrame.writesOpaqueDepth(material)) receivers = null;
        if (receivers != null && kind == EffectMesh.Kind.MESH && emitter.meshSettings() != null
                && emitter.meshSettings().nanite() != null && NaniteWorldRenderer.eligibleMaterial(material, platform)) {
            var state = naniteState(material, hdrFormat, true, false, receivesDecals);
            receivers.add(state.pipeline, receivesDecals && material.receivesDecals());
        }
        boolean gpuSimulated = binding != null && binding.gpuSimulated();
        boolean cutout = kind == EffectMesh.Kind.SPRITE && emitter.spriteCutout() != null;
        boolean meshScene = kind == EffectMesh.Kind.MESH && emitter.meshSettings() != null
                && emitter.meshSettings().sceneTransforms()
                        != MeshRendererSettings.SceneTransforms.LEGACY;
        boolean gpuRibbon = false;
        boolean prewarmCpuRibbonFallback = false;
        boolean disableCull = false;
        boolean prewarmCpuSprite = false;
        boolean prewarmGpuSprite = false;
        boolean prewarmMeshSceneCulling = false;
        if (kind == EffectMesh.Kind.SPRITE) {
            if (gpuSimulated) {
                prewarmGpuSprite = true;
            } else if (binding != null && computeSortingAvailable) {
                var mode = NiagaraGpuSpriteSorting.cpuDispatchMode(
                        binding.emitter(), binding.renderer(), emitter, material, platform);
                prewarmCpuSprite = mode != NiagaraGpuSpriteSorting.CpuDispatchMode.GPU_ALWAYS;
                prewarmGpuSprite = mode != NiagaraGpuSpriteSorting.CpuDispatchMode.CPU_ONLY;
            } else {
                prewarmCpuSprite = true;
            }
        } else if (kind == EffectMesh.Kind.MESH) {
            if (gpuSimulated) {
                prewarmGpuSprite = true;
                prewarmMeshSceneCulling = meshScene;
            } else if (binding != null && (meshScene || computeSortingAvailable)) {
                var mode = NiagaraGpuMeshSorting.cpuDispatchMode(
                        binding.emitter(), binding.renderer(), emitter, material, platform);
                prewarmCpuSprite = mode != NiagaraGpuSpriteSorting.CpuDispatchMode.GPU_ALWAYS;
                prewarmGpuSprite = mode != NiagaraGpuSpriteSorting.CpuDispatchMode.CPU_ONLY;
                prewarmMeshSceneCulling = prewarmGpuSprite && meshScene;
            } else if (meshScene) {
                prewarmGpuSprite = true;
                prewarmMeshSceneCulling = true;
            } else {
                prewarmCpuSprite = true;
            }
        } else {
            var ribbonSettings = emitter.renderer() == EmitterDefinition.Renderer.RIBBON
                    ? emitter.ribbonSettings() : null;
            boolean computeRibbon = binding != null && !gpuSimulated && computeRibbonsAvailable
                    && ribbonSettings != null
                    && NiagaraRibbonScalability.useGpuForCpuRibbon(
                            ribbonSettings, platform);
            gpuRibbon = gpuSimulated || computeRibbon;
            prewarmCpuRibbonFallback = computeRibbon;
            disableCull = !gpuRibbon && ribbonSettings != null
                    && RibbonShapeGeometry.from(
                            ribbonSettings.shape()).disableBackfaceCulling();
            prewarmCpuSprite = true;
        }
        return precompileMaterialDispatch(device, seenDispatches, platform,
                mainFormat, hdrFormat, hasDecals, receivesDecals, effectAlwaysLinear, effectHasGammaBeforeDof,
                material, kind, prewarmCpuSprite, prewarmGpuSprite, gpuRibbon, prewarmCpuRibbonFallback,
                disableCull, cutout, meshScene, prewarmMeshSceneCulling, receivers);
    }

    private int precompileMaterialDispatch(LumenGpuDevice device,
                                           Set<PrewarmDispatchKey> seenDispatches,
                                           NiagaraPlatformEnvironment platform,
                                           LumenGpuFormat mainFormat,
                                           LumenGpuFormat hdrFormat,
                                           boolean hasDecals,
                                           boolean receivesDecals,
                                           boolean effectAlwaysLinear,
                                           boolean effectHasGammaBeforeDof,
                                           MaterialDefinition material,
                                           EffectMesh.Kind kind,
                                           boolean prewarmCpuSprite,
                                           boolean prewarmGpuSprite,
                                           boolean gpuRibbon,
                                           boolean prewarmCpuRibbonFallback,
                                           boolean disableCull,
                                           boolean cutout,
                                           boolean meshScene,
                                           boolean prewarmMeshSceneCulling,
                                           ParticleDecalDepth.@Nullable Warmup receivers) {
        var dispatchKey = new PrewarmDispatchKey(material, kind, prewarmCpuSprite, prewarmGpuSprite,
                gpuRibbon, prewarmCpuRibbonFallback, disableCull, cutout, receivesDecals, effectAlwaysLinear,
                effectHasGammaBeforeDof, meshScene, prewarmMeshSceneCulling, receivers != null);
        if (!seenDispatches.add(dispatchKey)) return 0;
        boolean storesTransmission = isSeparateLayerSafe(material);
        var forwardFeatures = ForwardTranslucentLights.features(platform,
                materialIndirectLighting(material, true), false);
        boolean prewarmSdr = !material.renderSettings().hdr() && mainFormat != hdrFormat && !effectAlwaysLinear;
        boolean prewarmDBuffer = hasDecals && receivesDecals && material.receivesDecals()
                && material.dbufferTextures() != 0;
        boolean prewarmOrderedBeforeDof = effectHasGammaBeforeDof && material.blend().translucent()
                && material.translucencyPass() == TranslucencyPass.BEFORE_DOF;
        boolean orderedGamma = prewarmOrderedBeforeDof && gammaBatch(material);
        LumenGpuFormat orderedFormat = orderedGamma
                ? (material.renderSettings().hdr() ? LumenGpuFormat.RGBA16_FLOAT : LumenGpuFormat.RGBA8_UNORM)
                : hdrFormat;
        int compiled = 0;
        if (prewarmCpuSprite) {
            compiled += precompileDrawStateWithVariants(device, material, kind, hdrFormat, true,
                    storesTransmission, false, gpuRibbon, disableCull, cutout, prewarmDBuffer, receivesDecals,
                    meshScene, false, false, forwardFeatures, false, prewarmOrderedBeforeDof, orderedFormat, orderedGamma, receivers);
            if (prewarmCpuRibbonFallback) {
                compiled += precompileDrawStateWithVariants(device, material, kind, hdrFormat, true,
                        storesTransmission, false, false, disableCull, cutout, prewarmDBuffer, receivesDecals,
                        meshScene, false, false, forwardFeatures, false, prewarmOrderedBeforeDof, orderedFormat, orderedGamma, receivers);
            }
            if (prewarmSdr) {
                compiled += precompileDrawState(device, material, kind, mainFormat, false,
                        false, false, gpuRibbon, disableCull, cutout, false, receivesDecals,
                        meshScene, false, false, Features.NONE, false);
                if (prewarmCpuRibbonFallback) {
                    compiled += precompileDrawState(device, material, kind, mainFormat, false,
                            false, false, false, disableCull, cutout, false, receivesDecals,
                            meshScene, false, false, Features.NONE, false);
                }
            }
        }
        if (prewarmGpuSprite) {
            compiled += precompileDrawStateWithVariants(device, material, kind, hdrFormat, true,
                    storesTransmission, true, false, false, cutout, prewarmDBuffer, receivesDecals,
                    meshScene, prewarmMeshSceneCulling, false, forwardFeatures, false,
                    prewarmOrderedBeforeDof, orderedFormat, orderedGamma, receivers);
            if (prewarmMeshSceneCulling) {
                compiled += precompileDrawStateWithVariants(device, material, kind, hdrFormat, true,
                        storesTransmission, true, false, false, cutout, prewarmDBuffer, receivesDecals,
                        meshScene, false, false, forwardFeatures, false,
                        prewarmOrderedBeforeDof, orderedFormat, orderedGamma, receivers);
            }
            if (prewarmSdr) {
                compiled += precompileDrawState(device, material, kind, mainFormat, false,
                        false, true, false, false, cutout, false, receivesDecals,
                        meshScene, prewarmMeshSceneCulling, false, Features.NONE, false);
                if (prewarmMeshSceneCulling) {
                    compiled += precompileDrawState(device, material, kind, mainFormat, false,
                            false, true, false, false, cutout, false, receivesDecals,
                            meshScene, false, false, Features.NONE, false);
                }
            }
        }
        return compiled;
    }

    private int precompileDrawStateWithVariants(LumenGpuDevice device,
                                                MaterialDefinition material, EffectMesh.Kind kind, LumenGpuFormat format,
                                                boolean linearTarget, boolean storesTransmission, boolean gpuSprite, boolean gpuRibbon,
                                                boolean disableCull, boolean cutout, boolean prewarmDBuffer, boolean receivesDecals,
                                                boolean meshScene, boolean meshSceneCulling, boolean dynamicMesh,
                                                Features forwardFeatures, boolean hasAerialPerspective,
                                                boolean prewarmOrderedBeforeDof, LumenGpuFormat orderedFormat, boolean orderedGamma,
                                                ParticleDecalDepth.@Nullable Warmup receivers) {
        var state = resolveDrawState(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon,
                disableCull, cutout, false, receivesDecals, meshScene, meshSceneCulling, dynamicMesh,
                forwardFeatures, hasAerialPerspective);
        int count = precompileResolvedState(device, material, state);
        // Receiver depth is drawn before the DBuffer lookup and any ordered/modulation variants.
        if (receivers != null) {
            boolean receives = receivesDecals && material.receivesDecals();
            // NiagaraGpuMeshCollector attaches preparedScene to every non-legacy GPU mesh.
            if (kind == EffectMesh.Kind.MESH && gpuSprite && meshScene && !meshSceneCulling) {
                receivers.addUnpreparedMesh(state.pipeline, receives);
            } else {
                receivers.add(state.pipeline, receives);
            }
        }
        if (storesTransmission && material.translucencyPass() != TranslucencyPass.AFTER_MOTION_BLUR && state.dualSource) {
            var modState = states.computeIfAbsent(state.key.modulation(), this::createState);
            count += precompileResolvedState(device, material, modState);
        }
        if (prewarmDBuffer) {
            var dbState = states.computeIfAbsent(state.key.withDBuffer(), this::createState);
            count += precompileResolvedState(device, material, dbState);
        }
        if (prewarmOrderedBeforeDof) {
            var orderedState = states.computeIfAbsent(state.key.directlyTo(orderedFormat, orderedGamma), this::createState);
            count += precompileResolvedState(device, material, orderedState);
        }
        return count;
    }

    private int precompileResolvedState(LumenGpuDevice device,
                                        MaterialDefinition material, DrawState state) {
        int count = 0;
        if (!precompiledPipelines.contains(state.pipeline)) {
            // Both GL and Vulkan cache by logical pipeline identity. Reuse only successful links with the
            // same final program and layout. Custom vertex programs have already linked in DrawState.
            var key = material.vertexMaterial() == null && device.supportsMaterialReloadPrewarm()
                    ? ParticlePipelineKey.of(state.pipeline, vertexMaterials) : null;
            var linked = key == null ? null : linkedParticlePipelines.get(key);
            var reload = activeMaterialReload;
            if (linked != null) {
                state.boundPipeline = linked;
                if (reload != null) reload.sharedLink();
            } else if (key != null && reload != null && !MotionHistory.INSTANCE.isEnabled()
                    && reload.submit(key, state.pipeline, ready -> {
                        if (!precompiledPipelines.add(state.pipeline)) return;
                        state.boundPipeline = ready;
                        linkedParticlePipelines.put(key, ready);
                        reload.count(1, 0);
                        if (ready != state.pipeline) reload.sharedLink();
                    })) {
                // The callback accounts for logical pipelines only after a successful GL link.
                return 0;
            } else {
                long compileStart = MaterialTrace.start(material.fragmentShader());
                var compiled = material.vertexMaterial() == null
                        ? device.precompilePipeline(state.pipeline)
                        : device.precompilePipeline(state.pipeline, vertexMaterials);
                MaterialTrace.finish("particle.precompile", material.fragmentShader(), compileStart);
                if (compiled == null || !compiled.isValid()) {
                    throw new IllegalStateException("Invalid particle pipeline: " + state.pipeline.getLocation());
                }
                if (key != null) linkedParticlePipelines.put(key, state.pipeline);
            }
            // Count newly ready logical pipelines for prewarmEffectMaterial, including shared links.
            precompiledPipelines.add(state.pipeline);
            count = 1;
        }
        // Motion is a per-frame request. The reload overlay may have had no world yet.
        if (!depthOnly && !state.key.modulationOnly() && !state.motionPrewarmed
                && MotionHistory.INSTANCE.isEnabled()) {
            count += prewarmStateMotionPipelines(device, material, state);
        }
        return count;
    }

    private int prewarmStateMotionPipelines(LumenGpuDevice device,
                                            MaterialDefinition material, DrawState state) {
        if (motionShaders == null) motionShaders = new MotionShaderAdapter(vertexMaterials);
        int compiled = 0;
        boolean opaque = material.blend() == MaterialDefinition.Blend.OPAQUE;
        boolean hardwareLog = TranslucentMotionReplayLog.supportsHardwareLog(device);
        try {
            state.motionPrewarmed = true;
            if (opaque) {
                if (!EffectFrame.writesOpaqueDepth(material)) return 0;
                if (material.writesVelocity()) {
                    state.motion(motionShaders, material, false, false, nextPipeline++);
                    compiled++;
                }
                state.motionZeroOpaque(motionShaders, material, false, nextPipeline++);
                compiled++;
            } else if (material.writesVelocity()) {
                boolean needsColorGuard = ParticleMotionPassPlan.colorDepthCompareCode(material.depth().compare())
                        != MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE;
                state.motion(motionShaders, material, false, needsColorGuard, nextPipeline++);
                compiled++;
                if (hardwareLog) {
                    state.motionTranslucentLog(motionShaders, true, nextPipeline++);
                    compiled++;
                }
            } else if (hardwareLog && ParticleMotionPassPlan.writesTranslucentColorDepth(material)) {
                state.motionTranslucentLog(motionShaders, false, nextPipeline++);
                compiled++;
            }
        } catch (RuntimeException ex) {
            state.motionPrewarmed = false;
            LOGGER.debug("Skipped motion pipeline prewarm for {} ({}): {}",
                    material.fragmentShader(), state.key.kind(), ex.getMessage());
        }
        return compiled;
    }

    private int precompileDrawState(LumenGpuDevice device,
                                    MaterialDefinition material, EffectMesh.Kind kind, LumenGpuFormat format,
                                    boolean linearTarget, boolean storesTransmission, boolean gpuSprite, boolean gpuRibbon,
                                    boolean disableCull, boolean cutout, boolean dbufferLookup, boolean receivesDecals,
                                    boolean meshScene, boolean meshSceneCulling, boolean dynamicMesh,
                                    Features forwardFeatures, boolean hasAerialPerspective) {
        var state = resolveDrawState(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon,
                disableCull, cutout, dbufferLookup, receivesDecals, meshScene, meshSceneCulling, dynamicMesh,
                forwardFeatures, hasAerialPerspective);
        return precompileResolvedState(device, material, state);
    }

    private DrawState naniteState(MaterialDefinition material, LumenGpuFormat format, boolean linearTarget,
                                  boolean dbufferLookup, boolean receivesDecals) {
        var key = new Key(material, EffectMesh.Kind.MESH, format, linearTarget, false, false, false,
                true, false, dbufferLookup, receivesDecals, Features.NONE, false);
        return naniteStates.computeIfAbsent(key,
                value -> new DrawState(value, nextPipeline++, vertexMaterials, pointShadow, customDepth, true));
    }

    private void drawNanite(LumenCommandEncoder encoder, NaniteWorldRenderer.Frame frame, LumenRenderTarget target, boolean linearTarget,
                            boolean sceneTarget, OpaqueParticleSurfaces.@Nullable Frame surfaces,
                            @Nullable Map<SceneIndirectLighting, SceneIndirectDiffuse.@Nullable Sample> opaqueIndirectSamples,
                            LumenGpuSampler sampler, LumenGpuBufferSlice transform, Predicate<NaniteWorldRenderer.Surface> accepts,
                            boolean commitHistory) {
        var depth = target.getDepthTextureView();
        if (depth == null) return;
        if (frame.surfaces().stream().filter(accepts).anyMatch(surface -> surface.material().sceneDepth())) sceneDepth.capture(encoder, target);
        if (frame.surfaces().stream().filter(accepts).anyMatch(surface -> surface.material().sceneColor()))
            isolatedSceneColor.capture(encoder, target, !WorldHdrCapture.INSTANCE.composing());

        var format = target.getColorTexture().getFormat();
        frame.draw(encoder, depth, accepts, commitHistory,
                rasterNaniteMaterials(encoder, format, linearTarget, sceneTarget, sampler, transform), (surface, bindings) -> {
            var material = surface.material();
            boolean dbuffer = hasDBuffer(material, sceneTarget, surface.receivesDecals());
            var state = naniteState(material, format, linearTarget, dbuffer, surface.receivesDecals());
            var pipeline = state.pipeline;
            var surfaceFrame = surfaces != null && writesOpaqueSurface(material) ? surfaces : null;
            boolean substrate = surfaceFrame != null && (material.particleLightingFeatures() & MaterialDefinition.SUBSTRATE_SURFACE_PACKING) != 0;
            SceneIndirectDiffuse.@Nullable Sample surfaceIndirect = surfaceFrame != null && opaqueIndirectSamples != null
                    && OpaqueParticleSurfaces.acceptsIndirectDiffuse(material)
                    ? opaqueIndirectSamples.get(materialIndirectLighting(material, sceneTarget))
                    : null;
            if (surfaceFrame != null) {
                if (surfaceFrame.adaptive() != null) for (var replay : surfaceFrame.adaptive().replays()) {
                    AdaptiveParticleBuffer.copyDepth(encoder, target, replay);
                    var variant = adaptiveParticleReplays.get(pipeline, material, replay, surfaceFrame.bottomNormal(),
                            surfaceFrame.tangentAnisotropy() != null, vertexMaterials);
                    try (var pass = encoder.createRenderPass(replay.descriptor())) {
                        resolveNaniteMaterial(pass, variant, state, material, bindings, sampler, transform,
                                substrate && material.adaptiveSubstrateWords() != 0 ? surfaceFrame : null, null);
                    }
                }
                String profile = material.subsurfaceProfile();
                int profileIndex = profile == null ? -1 : VfxEngine.INSTANCE.subsurfaceProfileIndex(profile);
                pipeline = opaqueParticleSurfaces.pipeline(pipeline, material,
                        surface.primitive() == null ? PrimitiveLighting.DEFAULT : surface.primitive().lighting(),
                        surfaceFrame, surfaceIndirect, surface.firstPerson(), profileIndex, vertexMaterials);
            }
            String label = "LumenFX Nanite material";
            try (var pass = surfaceFrame == null ? encoder.createRenderPass(() -> label, target.getColorTextureView(),
                    Optional.empty(), depth, OptionalDouble.empty()) : encoder.createRenderPass(surfaceFrame.pass(target, label))) {
                resolveNaniteMaterial(pass, pipeline, state, material, bindings, sampler, transform, substrate ? surfaceFrame : null,
                        surfaceIndirect);
            }
            drawNaniteMotion(encoder, depth, state, material, bindings, sampler, transform, frame.motionValid());
        });
    }

    private void drawNaniteDecalDepth(LumenCommandEncoder encoder, NaniteWorldRenderer.Frame frame, LumenRenderTarget target,
                                      boolean linearTarget, LumenGpuSampler sampler, LumenGpuBufferSlice transform, boolean writeMotion) {
        if (frame.surfaces().stream().anyMatch(surface -> surface.material().sceneDepth())) sceneDepth.capture(encoder, target);
        if (frame.surfaces().stream().anyMatch(surface -> surface.material().sceneColor()))
            isolatedSceneColor.capture(encoder, target, !WorldHdrCapture.INSTANCE.composing());
        var depth = Objects.requireNonNull(particleDecalDepth.depthTarget().getDepthTextureView());
        var format = target.getColorTexture().getFormat();
        frame.drawDepth(encoder, depth, null, false,
                surface -> surface.drawsInMainPass() && EffectFrame.writesOpaqueDepth(surface.material()),
                rasterNaniteMaterials(encoder, format, linearTarget, false, sampler, transform), (surface, bindings) -> {
            var material = surface.material();
            var state = naniteState(material, format, linearTarget, false, surface.receivesDecals());
            var pipeline = particleDecalDepth.pipeline(state.pipeline, surface.receivesDecals() && material.receivesDecals(),
                    vertexMaterials, prewarming);
            try (var pass = encoder.createRenderPass(particleDecalDepth.descriptor(target))) {
                resolveNaniteMaterial(pass, pipeline, state, material, bindings, sampler, transform, null, null);
            }
            if (writeMotion) drawNaniteMotion(encoder, depth, state, material, bindings, sampler, transform, frame.motionValid());
        });
    }

    private NaniteWorldRenderer.RasterResolve rasterNaniteMaterials(LumenCommandEncoder encoder, LumenGpuFormat format,
            boolean linearTarget, boolean sceneTarget, LumenGpuSampler sampler, LumenGpuBufferSlice transform) {
        return new NaniteWorldRenderer.RasterResolve() {
            @Override public void draw(NaniteWorldRenderer.Surface surface, LumenRenderPassDescriptor target,
                    NaniteWorldRenderer.SurfaceBindings bindings, LumenGpuBufferSlice command, boolean topDown) {
                var material = surface.material();
                boolean dbuffer = hasDBuffer(material, sceneTarget, surface.receivesDecals());
                var state = naniteState(material, format, linearTarget, dbuffer, surface.receivesDecals());
                boolean dither = Objects.requireNonNull(material.naniteSource()).ditherOpacityMask();
                var pipeline = naniteProgrammable.get(state.pipeline, topDown, dither, vertexMaterials);
                try (var pass = encoder.createRenderPass(target)) {
                    bindNaniteMaterial(pass, pipeline, state, material, bindings, sampler, transform, null, null);
                    if (dither) pass.bindTexture(NaniteProgrammableRasterPipelines.BLUE_NOISE, BlueNoiseTextures.scalarActive(),
                            LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
                    pass.drawIndirect(command, 1);
                }
            }

            @Override public boolean bindSampled(ComputeBindings.Builder bindings, ShaderBinding.SampledTexture binding) {
                String name = binding.name();
                LumenGpuTextureView view = switch (name) {
                    case NaniteProgrammableRasterPipelines.BLUE_NOISE -> BlueNoiseTextures.scalarActive();
                    case "SceneDepthSampler" -> naniteSceneDepth();
                    case "LfxSceneColor" -> naniteSceneColor();
                    case "LfxMaterialCustomDepth" -> Objects.requireNonNull(materialCustomDepth);
                    case "LfxMaterialCustomStencil" -> Objects.requireNonNull(materialCustomStencil);
                    default -> null;
                };
                if (view == null) for (int slot = 0; slot < MATERIAL_DEFERRED_SAMPLERS.length; slot++) {
                    if (!MATERIAL_DEFERRED_SAMPLERS[slot].equals(name)) continue;
                    view = Objects.requireNonNull(materialDeferred[slot]);
                    break;
                }
                if (view == null) return false;
                bindings.texture(name, view, LumenGpu.getSamplerCache().getClampToEdge(
                        name.equals("LfxSceneColor") ? LumenFilterMode.LINEAR : LumenFilterMode.NEAREST));
                return true;
            }
        };
    }

    private void drawNaniteMotion(LumenCommandEncoder encoder, LumenGpuTextureView depth, DrawState state, MaterialDefinition material,
                                  NaniteWorldRenderer.SurfaceBindings bindings, LumenGpuSampler sampler, LumenGpuBufferSlice transform,
                                  boolean historyValid) {
        var capture = WorldHdrCapture.INSTANCE;
        var targets = capture.particleMotionTargets();
        if (targets == null || !material.writesVelocity()) return;
        if (motionShaders == null) motionShaders = new MotionShaderAdapter(vertexMaterials);
        var pipeline = state.naniteMotionPipeline;
        if (pipeline == null) pipeline = state.naniteMotion(motionShaders, nextPipeline++);
        var descriptor = LumenRenderPassDescriptor.create(() -> "LumenFX Nanite velocity coverage")
                .withColorAttachment(targets.previousNdc()).withColorAttachment(targets.depthCoverage())
                .withColorAttachment(Objects.requireNonNull(targets.motionOffset()))
                .withDepthAttachment(depth).withRenderArea(new LumenRenderPass.RenderArea(0, 0, targets.width(), targets.height()));
        try (var pass = encoder.createRenderPass(descriptor)) {
            resolveNaniteMaterial(pass, pipeline, state, material, bindings, sampler, transform, null, null);
        }
        capture.recordParticleMotionHistory(historyValid);
    }

    private void resolveNaniteMaterial(LumenRenderPass pass, LumenRenderPipeline pipeline, DrawState state, MaterialDefinition material,
                                       NaniteWorldRenderer.SurfaceBindings bindings, LumenGpuSampler sampler, LumenGpuBufferSlice transform,
                                       OpaqueParticleSurfaces.@Nullable Frame substrate,
                                       SceneIndirectDiffuse.@Nullable Sample indirect) {
        bindNaniteMaterial(pass, pipeline, state, material, bindings, sampler, transform, substrate, indirect);
        pass.draw(3, 1, 0, 0);
    }

    private void bindNaniteMaterial(LumenRenderPass pass, LumenRenderPipeline pipeline, DrawState state, MaterialDefinition material,
                                    NaniteWorldRenderer.SurfaceBindings bindings, LumenGpuSampler sampler, LumenGpuBufferSlice transform,
                                    OpaqueParticleSurfaces.@Nullable Frame substrate,
                                    SceneIndirectDiffuse.@Nullable Sample indirect) {
        pass.setPipeline(pipeline);
        LumenGpu.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", transform);
        bindOpaqueIndirect(pass, material, indirect);
        if (substrate != null) pass.setUniform("LfxSubstratePacking", Objects.requireNonNull(substrate.substratePacking()));
        bindings.bind(pass);
        bindMaterialFog(pass, material);
        if (material.sceneDepth())
            pass.bindTexture("SceneDepthSampler", naniteSceneDepth(), LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
        if (material.sceneColor())
            pass.bindTexture("LfxSceneColor", naniteSceneColor(), LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR));
        bindMaterialSceneBuffers(pass, material, state.dbufferLookup);
        bindMaterialTextures(pass, material, state, sampler);
    }

    private LumenGpuTextureView naniteSceneDepth() {
        return pointShadow ? sceneDepthDefaults.depth(LumenGpuFormat.D32_FLOAT) : sceneDepth.view();
    }

    private static void bindOpaqueIndirect(LumenRenderPass pass, MaterialDefinition material,
                                           SceneIndirectDiffuse.@Nullable Sample indirect) {
        if (indirect == null) return;
        indirect.bind(pass);
        if ((material.particleLightingFeatures() & MaterialDefinition.SUBSTRATE_TOON) != 0) ToonProfileBindings.bind(pass);
    }

    private LumenGpuTextureView naniteSceneColor() {
        return pointShadow ? defaultMaterialSceneTexture(false) : isolatedSceneColor.view();
    }

    private static void prepareVolumeFog(WorldHdrCapture scene, MaterialDefinition material) {
        if (material.appliesBasePassFog() && material.renderSettings().fog() instanceof VolumetricFog fog)
            scene.prepareSceneFog(fog);
    }

    private static boolean hasHeightFog(MaterialDefinition material) {
        return material.appliesBasePassFog() && material.renderSettings().fog() instanceof ExponentialHeightFog;
    }

    private void prepareHeightFog(LumenCommandEncoder encoder, MaterialDefinition material) {
        if (material.appliesBasePassFog() && material.renderSettings().fog() instanceof ExponentialHeightFog sourceFog)
            fogUniforms.computeIfAbsent(sourceFog, fog -> HeightFogUniforms.write(encoder, fog, fogView));
    }

    private void bindMaterialFog(LumenRenderPass pass, MaterialDefinition material) {
        if (!depthOnly && material.appliesBasePassFog()) {
            if (material.renderSettings().fog() instanceof VolumetricFog sourceVolume) {
                var volume = WorldHdrCapture.INSTANCE.volumeFrame(sourceVolume);
                pass.setUniform("ExponentialFog", volume.heightUniforms());
                pass.setUniform("FogVolume", volume.uniforms());
                pass.bindTexture("FogVolumeSampler", volume.integrated(),
                        LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR));
            } else if (material.renderSettings().fog() instanceof ExponentialHeightFog sourceFog)
                pass.setUniform("ExponentialFog", fogUniforms.get(sourceFog));
            else pass.setUniform("Fog", WorldHdrCapture.INSTANCE.worldFog());
        }
    }

    private void bindMaterialSceneBuffers(LumenRenderPass pass, MaterialDefinition material, boolean dbufferLookup) {
        AtmosphereMaterialTextures.bind(pass, material.materialView(), materialAtmosphere);
        int customSceneTextures = material.customSceneTextures();
        if ((customSceneTextures & 1) != 0)
            pass.bindTexture("LfxMaterialCustomDepth", Objects.requireNonNull(materialCustomDepth),
                    LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
        if ((customSceneTextures & 2) != 0)
            pass.bindTexture("LfxMaterialCustomStencil", Objects.requireNonNull(materialCustomStencil),
                    LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
        for (int slot = 0; slot < MATERIAL_DEFERRED_TEXTURES.length; slot++) {
            if ((material.deferredSceneTextures() & 1 << slot) == 0) continue;
            pass.bindTexture(MATERIAL_DEFERRED_SAMPLERS[slot], Objects.requireNonNull(materialDeferred[slot]),
                    LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
        }
        if (dbufferLookup) {
            var buffers = Objects.requireNonNull(WorldHdrCapture.INSTANCE.sceneDecals(), "Material DBuffer inputs are no longer available for this scene");
            var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
            for (var texture : DBufferTexture.ALL) if ((material.dbufferTextures() & texture.mask()) != 0)
                pass.bindTexture(texture.sampler(), buffers.texture(texture), sampler);
        }
    }

    private void bindMaterialTextures(LumenRenderPass pass, MaterialDefinition material, DrawState state, LumenGpuSampler sampler) {
        MaterialTextureBindings.bind(pass, material, sampler,
                pointShadow ? 0f : WorldHdrCapture.INSTANCE.materialViewMipBias());
        SpecularProfileBindings.bind(pass, !material.specularProfiles().isEmpty());
        if (state.key.material().adaptiveProfile()) ParticleLightRenderer.bindSubsurfaceProfiles(pass);
        if (state.reflectionEnergy()) ParticleLightRenderer.bindReflectionEnergy(pass, materialReflectionEnergy);
        if (state.slabTreeLighting.fuzz()) ParticleLightRenderer.bindSheenLtc(pass);
    }

    private void drawShadowFaces(LumenCommandEncoder encoder, ShadowPass shadow, LumenGpuBufferSlice vertices,
                                 LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform, LumenGpuSampler sampler,
                                 Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType) {
        if (shadowSceneTexture == null && drawing.stream().anyMatch(batch -> batch.key.material().sceneDepth() || batch.key.material().sceneColor())) {
            var next = new OwnedColorTarget("LumenFX point shadow unbound scene texture", 1, 1, LumenGpuFormat.RGBA8_UNORM);
            try { encoder.clearColorTexture(next.getColorTexture(), new Vector4f()); }
            catch (RuntimeException | Error failure) { next.closeOnFailure(failure); throw failure; }
            shadowSceneTexture = next;
        }
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        int stride = Math.multiplyExact(LumenMath.ceilDiv(64, alignment), alignment);
        LumenGpuBufferSlice clips;
        try (var mapped = encoder.transientMemory().allocateGpuMapped((long) stride * (shadow.endView() - shadow.firstView()), alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            var data = mapped.data().order(ByteOrder.nativeOrder());
            for (int face = shadow.firstView(); face < shadow.endView(); face++)
                shadow.view().clip(shadow.matrices(), face).get((face - shadow.firstView()) * stride, data);
            clips = mapped.slice();
        }
        var spotCaster = SpotShadowCaster.uniform(encoder, shadow.matrices());
        for (int face = shadow.firstView(); face < shadow.endView(); face++) {
            int layer = face;
            var directionalCaster = DirectionalShadowCaster.uniform(encoder, shadow.matrices(), face);
            try (var pass = encoder.createRenderPass(shadow.target().descriptor(layer, () -> "LumenFX particle shadow view " + layer))) {
                drawBatches(pass, drawing, vertices, uniforms, block, transform, sampler, minecraft, gpuIndices, gpuIndexType,
                        false, false, null, new ShadowDraw(clips.slice((long) (layer - shadow.firstView()) * stride, 64),
                                spotCaster, directionalCaster), false, null);
            }
        }
    }

    private void drawCustomDepthPass(LumenCommandEncoder encoder, CustomDepthPass custom, LumenRenderTarget scene, NiagaraSceneInputs inputs,
                                    LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
                                    LumenGpuSampler sampler, Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
                                    NaniteWorldRenderer.@Nullable Frame nanite) {
        var descriptor = custom.targets().begin(encoder, scene, inputs, custom.stencil());
        Map<Integer, LumenGpuBufferSlice> references = new HashMap<>();
        if (custom.stencil()) {
            int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
            for (var batch : drawing) {
                int value = Objects.requireNonNull(materialPrimitive(batch)).customDepthStencil().stencil();
                if (references.containsKey(value)) continue;
                try (var mapped = encoder.transientMemory().allocateGpuMapped(16, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
                    mapped.data().order(ByteOrder.nativeOrder()).putInt(value).putInt(0).putInt(0).putInt(0);
                    references.put(value, mapped.slice());
                }
            }
        }
        try (var pass = encoder.createRenderPass(descriptor)) {
            for (var batch : drawing) {
                var primitive = Objects.requireNonNull(materialPrimitive(batch));
                var source = primitive.customDepthStencil();
                var pose = primitive.current();
                boolean reverseCull = batch.state.pipeline.isCull() && mirroredComponent(batch, pose);
                int mask = custom.stencil() ? source.writeMask().bits() : 0;
                var reference = references.get(source.stencil());
                var group = List.of(batch);
                if (mask != 0 && source.writeMask().ignoresDepth()) {
                    var stencil = customDepthPipelines.get(batch.state.pipeline, true, false, mask, reverseCull, vertexMaterials);
                    drawBatches(pass, group, vertices, uniforms, block, transform, sampler, minecraft, gpuIndices, gpuIndexType,
                            false, false, null, null, false, new CustomDepthDraw(stencil, reference));
                    mask = 0;
                }
                var depth = customDepthPipelines.get(batch.state.pipeline, custom.stencil(), true, mask, reverseCull, vertexMaterials);
                drawBatches(pass, group, vertices, uniforms, block, transform, sampler, minecraft, gpuIndices, gpuIndexType,
                        false, false, null, null, false, new CustomDepthDraw(depth, mask == 0 ? null : reference));
            }
        }
        if (nanite != null) {
            if (custom.stencil()) drawNaniteCustomDepth(encoder, custom, nanite, transform, sampler, true);
            drawNaniteCustomDepth(encoder, custom, nanite, transform, sampler, false);
        }
        custom.targets().resolveStencil(encoder);
    }

    private void drawNaniteCustomDepth(LumenCommandEncoder encoder, CustomDepthPass custom, NaniteWorldRenderer.Frame nanite,
                                       LumenGpuBufferSlice transform, LumenGpuSampler sampler, boolean stencilOnly) {
        nanite.drawDepth(encoder, custom.targets().depth(), custom.projection(), stencilOnly, surface ->
                surface.writesCustomDepth() && (!stencilOnly || Objects.requireNonNull(surface.primitive())
                        .customDepthStencil().writeMask().ignoresDepth()),
                rasterNaniteMaterials(encoder, LumenGpuFormat.R8_UNORM, false, false, sampler, transform), (surface, bindings) -> {
            var material = surface.material();
            var source = Objects.requireNonNull(surface.primitive()).customDepthStencil();
            int mask = custom.stencil() && stencilOnly == source.writeMask().ignoresDepth() ? source.writeMask().bits() : 0;
            LumenGpuBufferSlice reference = null;
            if (mask != 0) {
                int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
                try (var mapped = encoder.transientMemory().allocateGpuMapped(16, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
                    mapped.data().order(ByteOrder.nativeOrder()).putInt(source.stencil()).putInt(0).putInt(0).putInt(0);
                    reference = mapped.slice();
                }
            }
            var state = naniteState(material, LumenGpuFormat.R8_UNORM, false, false, surface.receivesDecals());
            var pipeline = customDepthPipelines.get(state.pipeline, custom.stencil(), !stencilOnly, mask, false, vertexMaterials);
            try (var pass = encoder.createRenderPass(custom.targets().descriptor("LumenFX Nanite custom depth"))) {
                bindNaniteMaterial(pass, pipeline, state, material, bindings, sampler, transform, null, null);
                if (reference != null) pass.setUniform("CustomStencilPrimitive", reference);
                pass.draw(3, 1, 0, 0);
            }
        });
    }

    private void drawDepthAware(LumenCommandEncoder encoder, String label, LumenRenderTarget target, List<Batch> batches,
                                LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
                                LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType) {
        drawDepthAware(encoder, label, target, batches, vertices, uniforms, block, transform, legacySampler, minecraft,
                gpuIndices, gpuIndexType, false);
    }

    private void drawDepthAware(LumenCommandEncoder encoder, String label, LumenRenderTarget target, List<Batch> batches,
                                LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
                                LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
                                boolean modulation) {
        drawDepthAware(encoder, label, target, batches, vertices, uniforms, block, transform, legacySampler, minecraft,
                gpuIndices, gpuIndexType, modulation, null);
    }

    static boolean plainOpaqueLightReceiver(MaterialDefinition material) {
        return writesOpaqueSurface(material) && material.decalSettings() == null
                && !material.anisotropicSurface() && !material.customSurfaceData()
                && material.particleLightingFeatures() == 0 && material.adaptiveSubstrateWords() == 0;
    }

    static boolean writesOpaqueSurface(MaterialDefinition material) {
        return EffectFrame.writesOpaqueDepth(material);
    }

    static boolean requiresOpaqueMotionDepthReplay(MaterialDefinition material) {
        return ParticleMotionPassPlan.requiresOpaqueMotionDepthReplay(material);
    }

    static LumenDepthStencilState motionDepthStencilState(MaterialDefinition material, boolean opaqueDepthReplay) {
        boolean translucent = material.blend() != MaterialDefinition.Blend.OPAQUE;
        if (translucent || opaqueDepthReplay) {
            return new LumenDepthStencilState(depthCompare(material.depth().compare()), true);
        }
        return new LumenDepthStencilState(LumenCompareOp.EQUAL, false);
    }

    private static boolean hasMotionPayload(Batch batch) {
        return batch.key.kind() == EffectMesh.Kind.MESH || batch.key.particleMotion()
                || batch.gpuSprite != null || batch.gpuRibbon != null;
    }

    private void drawDecalReceiverGroups(LumenCommandEncoder encoder, LumenRenderTarget target, List<Batch> batches,
                                         LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block,
                                         LumenGpuBufferSlice transform, LumenGpuSampler legacySampler, Minecraft minecraft,
                                         LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType, boolean writeMotion) {
        if (batches.isEmpty()) return;
        boolean motionActive = writeMotion && motionUniforms != null && WorldHdrCapture.INSTANCE.particleMotionTargets() != null;
        var decalDepthTarget = particleDecalDepth.depthTarget();
        ParticleMotionPassPlan.runDecalReceivers(batches, depthAwareGroup, motionActive,
                batch -> batch.key.material(), EffectGpuRenderer::hasMotionPayload,
                (group, snapshotPrePassDepth) -> {
                    LumenGpuTextureView opaqueMotionDepth = null;
                    if (snapshotPrePassDepth) {
                        var targets = WorldHdrCapture.INSTANCE.particleMotionTargets();
                        if (targets != null && decalDepthTarget.getDepthTexture() != null
                                && decalDepthTarget.width == targets.width()
                                && decalDepthTarget.height == targets.height()) {
                            opaqueMotionDepth = snapshotOpaqueMotionDepth(encoder, decalDepthTarget);
                        }
                    }
                    try (var pass = encoder.createRenderPass(particleDecalDepth.descriptor(target))) {
                        drawBatches(pass, group, vertices, uniforms, block, transform, legacySampler, minecraft,
                                gpuIndices, gpuIndexType, false, false, null, null, true, null);
                    }
                    if (motionActive) {
                        drawMotion(encoder, decalDepthTarget, group, vertices, uniforms, block, transform,
                                legacySampler, minecraft, gpuIndices, gpuIndexType, opaqueMotionDepth, null);
                    }
                });
    }

    private @Nullable LumenGpuTextureView snapshotOpaqueMotionDepth(LumenCommandEncoder encoder, LumenRenderTarget target) {
        var source = target.getDepthTexture();
        if (source == null) return null;
        if (opaqueMotionDepthTexture == null
                || opaqueMotionDepthTexture.getWidth(0) != target.width
                || opaqueMotionDepthTexture.getHeight(0) != target.height
                || opaqueMotionDepthTexture.getFormat() != source.getFormat()) {
            if (opaqueMotionDepthView != null) { opaqueMotionDepthView.close(); opaqueMotionDepthView = null; }
            if (opaqueMotionDepthTexture != null) { opaqueMotionDepthTexture.close(); opaqueMotionDepthTexture = null; }
            opaqueMotionDepthTexture = LumenGpu.getDevice().createTexture("LumenFX opaque motion replay depth",
                    LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING,
                    source.getFormat(), target.width, target.height, 1, 1);
            try {
                opaqueMotionDepthView = LumenGpu.getDevice().createTextureView(opaqueMotionDepthTexture);
            } catch (RuntimeException | Error error) {
                opaqueMotionDepthTexture.close();
                opaqueMotionDepthTexture = null;
                throw error;
            }
        }
        WorldHdrCapture.INSTANCE.copyDepth(encoder, source, opaqueMotionDepthTexture);
        return opaqueMotionDepthView;
    }

    private void drawDepthAware(LumenCommandEncoder encoder, String label, LumenRenderTarget target, List<Batch> batches,
                                LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
                                LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
                                boolean modulation, OpaqueParticleSurfaces.@Nullable Frame particleSurfaces) {
        drawDepthAware(encoder, label, target, batches, vertices, uniforms, block, transform,
                legacySampler, minecraft, gpuIndices, gpuIndexType, modulation, particleSurfaces, null);
    }

    private void drawDepthAware(LumenCommandEncoder encoder, String label, LumenRenderTarget target, List<Batch> batches,
                                LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
                                LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
                                boolean modulation, OpaqueParticleSurfaces.@Nullable Frame particleSurfaces,
                                @Nullable LumenGpuTextureView readOnlyDepth) {
        boolean uniformSurfaceCapture = particleSurfaces == null
                || batches.stream().allMatch(batch -> writesOpaqueSurface(batch.key.material()));
        boolean needsGrouping = !uniformSurfaceCapture;
        if (!needsGrouping) {
            boolean sawTranslucentVel = false;
            boolean sawTranslucentDepthSync = false;
            for (int i = 0, n = batches.size(); i < n; i++) {
                var batch = batches.get(i);
                var material = batch.key.material();
                if (material.sceneDepth() || requiresOpaqueMotionDepthReplay(material)) {
                    needsGrouping = true;
                    break;
                }
                boolean writesColorDepth = !modulation || batch.modulationState == null && !batch.orderedMultiply();
                boolean motionEligible = writesColorDepth && hasMotionPayload(batch);
                boolean batchVel = ParticleMotionPassPlan.isTranslucentVelocityBatch(material, motionEligible);
                boolean batchDepthSync = ParticleMotionPassPlan.isTranslucentDepthSyncBatch(
                        material, writesColorDepth, motionEligible);
                if (ParticleMotionPassPlan.isolatesTranslucentVelocityDepthWriter(material, writesColorDepth, motionEligible)
                        || ParticleMotionPassPlan.splitsTranslucentGroup(
                                sawTranslucentVel, sawTranslucentDepthSync, batchVel, batchDepthSync)) {
                    needsGrouping = true;
                    break;
                }
                sawTranslucentVel |= batchVel;
                sawTranslucentDepthSync |= batchDepthSync;
            }
        }
        if (!needsGrouping) {
            drawGroup(encoder, label, target, batches, vertices, uniforms, block, transform,
                    legacySampler, minecraft, gpuIndices, gpuIndexType, modulation, particleSurfaces, readOnlyDepth);
            return;
        }
        List<Batch> group = depthAwareGroup;
        group.clear();
        boolean depthDirty = true;
        boolean groupWritesSurface = false;
        boolean groupHasTranslucentVel = false;
        boolean groupHasTranslucentDepthSync = false;
        try {
            for (Batch batch : batches) {
                var material = batch.key.material();
                boolean batchWritesSurface = particleSurfaces != null && writesOpaqueSurface(material);
                boolean strictMotionReplay = requiresOpaqueMotionDepthReplay(material);
                boolean writesColorDepth = !modulation || batch.modulationState == null && !batch.orderedMultiply();
                boolean motionEligible = writesColorDepth && hasMotionPayload(batch);
                boolean batchVel = ParticleMotionPassPlan.isTranslucentVelocityBatch(material, motionEligible);
                boolean batchDepthSync = ParticleMotionPassPlan.isTranslucentDepthSyncBatch(
                        material, writesColorDepth, motionEligible);
                boolean isolateTranslucentVelDepth = ParticleMotionPassPlan.isolatesTranslucentVelocityDepthWriter(
                        material, writesColorDepth, motionEligible);
                boolean translucentMotionTransition = isolateTranslucentVelDepth
                        || ParticleMotionPassPlan.splitsTranslucentGroup(
                                groupHasTranslucentVel, groupHasTranslucentDepthSync, batchVel, batchDepthSync);
                if (!group.isEmpty() && (batchWritesSurface != groupWritesSurface
                        || strictMotionReplay || translucentMotionTransition)) {
                    drawGroup(encoder, label, target, group, vertices, uniforms, block, transform,
                            legacySampler, minecraft, gpuIndices, gpuIndexType, modulation,
                            groupWritesSurface ? particleSurfaces : null, readOnlyDepth);
                    group.clear();
                    groupHasTranslucentVel = false;
                    groupHasTranslucentDepthSync = false;
                }
                if (material.sceneDepth() && depthDirty) {
                    if (!group.isEmpty()) {
                        drawGroup(encoder, label, target, group, vertices, uniforms, block, transform,
                                legacySampler, minecraft, gpuIndices, gpuIndexType, modulation,
                                groupWritesSurface ? particleSurfaces : null, readOnlyDepth);
                        group.clear();
                        groupHasTranslucentVel = false;
                        groupHasTranslucentDepthSync = false;
                    }
                    if (readOnlyDepth != null) {
                        sceneDepth.captureReadOnly(encoder, readOnlyDepth, WorldHdrCapture.INSTANCE.renderFrameSequence());
                    } else {
                        sceneDepth.capture(encoder, target);
                    }
                    depthDirty = false;
                }
                if (PixelTrace.ENABLED && !prewarming && material.sceneDepth()
                        && MaterialTrace.matches(material.fragmentShader())) {
                    PixelTrace.sceneDepth(sceneDepth.view());
                }
                if (group.isEmpty()) groupWritesSurface = batchWritesSurface;
                group.add(batch);
                if (writesColorDepth && material.depth().write()
                        && material.depth().compare() != MaterialDepth.Compare.DISABLED
                        && material.depth().compare() != MaterialDepth.Compare.NEVER) {
                    depthDirty = true;
                }
                groupHasTranslucentVel |= batchVel;
                groupHasTranslucentDepthSync |= batchDepthSync;
                if (strictMotionReplay || isolateTranslucentVelDepth) {
                    drawGroup(encoder, label, target, group, vertices, uniforms, block, transform,
                            legacySampler, minecraft, gpuIndices, gpuIndexType, modulation,
                            groupWritesSurface ? particleSurfaces : null, readOnlyDepth);
                    group.clear();
                    groupHasTranslucentVel = false;
                    groupHasTranslucentDepthSync = false;
                }
            }
            if (!group.isEmpty()) drawGroup(encoder, label, target, group, vertices, uniforms, block, transform,
                    legacySampler, minecraft, gpuIndices, gpuIndexType, modulation,
                    groupWritesSurface ? particleSurfaces : null, readOnlyDepth);
        } finally {
            group.clear();
        }
    }

    private void drawGroup(LumenCommandEncoder encoder, String label, LumenRenderTarget target, List<Batch> batches,
                           LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
                           LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
                           boolean modulation, OpaqueParticleSurfaces.@Nullable Frame particleSurfaces,
                           @Nullable LumenGpuTextureView readOnlyDepth) {
        var clip = LumenFramePipeline.ViewportClip.intersectTarget(target.width, target.height);
        if (!clip.isVisible()) return;
        var capture = WorldHdrCapture.INSTANCE;
        var motionTargets = capture.particleMotionTargets();
        boolean motionActive = motionUniforms != null && motionTargets != null;
        LumenGpuTextureView[] opaqueMotionDepthHolder = new LumenGpuTextureView[1];
        ParticleMotionPassPlan.runRasterGroup(batches, motionActive,
                batch -> batch.key.material(),
                batch -> (!modulation || batch.modulationState == null && !batch.orderedMultiply()) && hasMotionPayload(batch),
                batch -> !modulation || batch.modulationState == null && !batch.orderedMultiply(),
                () -> {
                    if (motionTargets != null && target.getDepthTexture() != null
                            && target.width == motionTargets.width() && target.height == motionTargets.height()) {
                        opaqueMotionDepthHolder[0] = snapshotOpaqueMotionDepth(encoder, target);
                    }
                },
                () -> {
                    if (motionTargets != null && target.getDepthTexture() != null
                            && target.width == motionTargets.width() && target.height == motionTargets.height()) {
                        capture.particleMotionDepth(encoder, target);
                    }
                },
                () -> {
                    if (motionTargets != null && capture.hasParticleMotionDepth() && target.getDepthTexture() != null
                            && target.width == motionTargets.width() && target.height == motionTargets.height()) {
                        capture.snapshotTranslucentMotionPreColorDepth(encoder, target);
                    }
                },
                () -> {
                    if (particleSurfaces != null && particleSurfaces.adaptive() != null) {
                        for (var replay : particleSurfaces.adaptive().replays()) {
                            AdaptiveParticleBuffer.copyDepth(encoder, target, replay);
                            try (var pass = clip.openPass(encoder, replay.descriptor())) {
                                drawBatches(pass, batches, vertices, uniforms, block, transform, legacySampler, minecraft,
                                        gpuIndices, gpuIndexType, false, modulation, particleSurfaces, null, false, null, replay);
                            }
                        }
                    }
                    var gammaCoverage = gammaBlendTargets.coverage(target);
                    LumenGpuTextureView depthView = readOnlyDepth != null ? readOnlyDepth : target.getDepthTextureView();
                    if (PixelTrace.TRACE_BATCHES && !prewarming && particleSurfaces == null && gammaCoverage == null) {
                        // A texture copy must be outside a render pass. Preserve order, depth and
                        // destination color, splitting only around the requested translucent batches.
                        int first = 0;
                        for (int i = 0; i < batches.size(); i++) {
                            var shader = batches.get(i).key.material().fragmentShader();
                            if (!PixelTrace.selectsBatch(shader)) continue;
                            if (first < i) {
                                try (var pass = clip.openPass(encoder, label, target.getColorTextureView(), depthView)) {
                                    drawBatches(pass, batches.subList(first, i), vertices, uniforms, block, transform,
                                            legacySampler, minecraft, gpuIndices, gpuIndexType, false, modulation, null);
                                }
                            }
                            var layer = target.getColorTextureView().texture();
                            var trace = PixelTrace.beginBatch(shader, layer);
                            try (var pass = clip.openPass(encoder, label, target.getColorTextureView(), depthView)) {
                                drawBatches(pass, batches.subList(i, i + 1), vertices, uniforms, block, transform,
                                        legacySampler, minecraft, gpuIndices, gpuIndexType, false, modulation, null);
                            }
                            PixelTrace.endBatch(trace, layer);
                            first = i + 1;
                        }
                        if (first != 0) {
                            if (first < batches.size()) {
                                try (var pass = clip.openPass(encoder, label, target.getColorTextureView(), depthView)) {
                                    drawBatches(pass, batches.subList(first, batches.size()), vertices, uniforms, block,
                                            transform, legacySampler, minecraft, gpuIndices, gpuIndexType, false, modulation, null);
                                }
                            }
                            return;
                        }
                    }
                    try (LumenRenderPass pass = gammaCoverage != null
                            ? clip.openPass(encoder, LumenRenderPassDescriptor.create(() -> label)
                                    .withColorAttachment(target.getColorTextureView()).withColorAttachment(gammaCoverage)
                                    .withDepthAttachment(depthView)
                                    .withRenderArea(new LumenRenderPass.RenderArea(0, 0, target.width, target.height)))
                            : particleSurfaces == null
                                ? clip.openPass(encoder, label, target.getColorTextureView(), depthView)
                                : clip.openPass(encoder, particleSurfaces.pass(target, label))) {
                        drawBatches(pass, batches, vertices, uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType,
                                false, modulation, particleSurfaces);
                    }
                },
                allowsFartherDepthWrite -> {
                    // Handled in exact per-fragment submission order inside drawMotion via TranslucentMotionReplayLog.
                },
                ignoredReplay -> {
                    try {
                        List<Batch> filteredMotionBatches = batches;
                        if (modulation) {
                            motionBatches.clear();
                            for (int i = 0, n = batches.size(); i < n; i++) {
                                var batch = batches.get(i);
                                if (batch.modulationState == null && !batch.orderedMultiply()) motionBatches.add(batch);
                            }
                            filteredMotionBatches = motionBatches;
                        }
                        drawMotion(encoder, target, filteredMotionBatches, vertices, uniforms, block, transform, legacySampler,
                                minecraft, gpuIndices, gpuIndexType, opaqueMotionDepthHolder[0], clip.toScissorState());
                    } finally {
                        motionBatches.clear();
                        capture.clearTranslucentMotionPreColorDepth();
                    }
                });
    }

    private void drawMotion(LumenCommandEncoder encoder, LumenRenderTarget target, List<Batch> batches, LumenGpuBufferSlice vertices,
                            LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform, LumenGpuSampler sampler,
                            Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
                            @Nullable LumenGpuTextureView opaqueMotionDepth, @Nullable LumenScissorState scissor) {
        var capture = WorldHdrCapture.INSTANCE;
        var targets = capture.particleMotionTargets();
        if (motionUniforms == null || targets == null) return;
        motionOpaque.clear();
        motionTranslucent.clear();
        boolean opaqueHasRealMotion = false;
        boolean translucentHasRealMotion = false;
        boolean translucentHasDepthWriter = false;
        for (int i = 0, n = batches.size(); i < n; i++) {
            var batch = batches.get(i);
            var material = batch.key.material();
            if (material.blend() == MaterialDefinition.Blend.OPAQUE) continue;
            if (hasMotionPayload(batch) && material.writesVelocity()) {
                translucentHasRealMotion = true;
            }
            if (ParticleMotionPassPlan.writesTranslucentColorDepth(material)) {
                translucentHasDepthWriter = true;
            }
        }
        boolean translucentDirect = translucentHasRealMotion && !translucentHasDepthWriter;
        boolean translucentOrderedReplay = translucentHasDepthWriter && (translucentHasRealMotion || capture.hasParticleMotionDepth());
        boolean translucentHardwareLog = translucentOrderedReplay
                && TranslucentMotionReplayLog.supportsHardwareLog(LumenGpu.getDevice());
        List<TranslucentMotionReplayLog.DrawSpec> translucentLogSpecs = null;
        try {
            for (int i = 0, n = batches.size(); i < n; i++) {
                var batch = batches.get(i);
                var material = batch.key.material();
                boolean opaque = material.blend() == MaterialDefinition.Blend.OPAQUE;
                boolean realMotion = hasMotionPayload(batch) && material.writesVelocity();
                batch.motionColorDepth = null;
                if (opaque) {
                    if (!EffectFrame.writesOpaqueDepth(material)) continue;
                    if (motionShaders == null) motionShaders = new MotionShaderAdapter(vertexMaterials);
                    boolean opaqueReplay = opaqueMotionDepth != null;
                    if (realMotion) {
                        validateVertexMotionContracts(batch, material);
                        batch.motionZeroClear = false;
                        batch.motionPipeline = batch.state.motion(motionShaders, material, opaqueReplay, false, nextPipeline++);
                        opaqueHasRealMotion = true;
                    } else {
                        batch.motionZeroClear = true;
                        batch.motionPipeline = batch.state.motionZeroOpaque(motionShaders, material, opaqueReplay, nextPipeline++);
                    }
                    motionOpaque.add(batch);
                } else if (translucentDirect) {
                    if (!realMotion) continue;
                    if (motionShaders == null) motionShaders = new MotionShaderAdapter(vertexMaterials);
                    validateVertexMotionContracts(batch, material);
                    batch.motionZeroClear = false;
                    boolean needsColorGuard = ParticleMotionPassPlan.colorDepthCompareCode(material.depth().compare())
                            != MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE;
                    batch.motionColorDepth = needsColorGuard ? capture.translucentMotionPreColorDepth() : null;
                    batch.motionPipeline = batch.state.motion(motionShaders, material, false, batch.motionColorDepth != null, nextPipeline++);
                    motionTranslucent.add(batch);
                } else if (translucentOrderedReplay) {
                    boolean writesDepth = ParticleMotionPassPlan.writesTranslucentColorDepth(material);
                    if (!realMotion && !writesDepth) continue;
                    if (motionShaders == null) motionShaders = new MotionShaderAdapter(vertexMaterials);
                    if (realMotion) {
                        validateVertexMotionContracts(batch, material);
                        batch.motionZeroClear = false;
                    } else {
                        batch.motionZeroClear = true;
                    }
                    if (translucentHardwareLog) {
                        batch.motionPipeline = batch.state.motionTranslucentLog(motionShaders, realMotion, nextPipeline++);
                        if (translucentLogSpecs == null) translucentLogSpecs = new ArrayList<>();
                        appendTranslucentLogDrawSpecs(batch, new TranslucentMotionReplayLog.DrawSpec(
                                material.depth().compare(), writesDepth, realMotion,
                                realMotion && material.velocityFromDepth()), translucentLogSpecs);
                    }
                    motionTranslucent.add(batch);
                }
            }
            for (int g = 0; g < 2; g++) {
                var group = g == 0 ? motionOpaque : motionTranslucent;
                if (group.isEmpty()) continue;
                var depth = g == 0
                        ? (opaqueMotionDepth != null ? opaqueMotionDepth : target.getDepthTextureView())
                        : capture.particleMotionDepth(encoder, target);
                if (depth == null || target.width != targets.width() || target.height != targets.height()) {
                    throw new IllegalStateException("Particle velocity and world coverage must share the current depth viewport");
                }
                if (g == 1 && translucentOrderedReplay) {
                    if (translucentHardwareLog && translucentLogSpecs != null && !translucentLogSpecs.isEmpty()) {
                        long maxPrimitives = computeMaxTranslucentPrimitives(group);
                        boolean handled = capture.executeTranslucentMotionLog(encoder, target, targets, scissor,
                                translucentLogSpecs, maxPrimitives,
                                (pass, cursor) -> drawBatches(pass, group, vertices, uniforms, block, transform, sampler,
                                        minecraft, gpuIndices, gpuIndexType, true, false, null, null, false, null, null, cursor),
                                singlePixelScissor -> drawTranslucentStepReplay(encoder, target, targets, group, vertices,
                                        uniforms, block, transform, sampler, minecraft, gpuIndices, gpuIndexType, singlePixelScissor));
                        if (!handled) {
                            drawTranslucentStepReplay(encoder, target, targets, group, vertices, uniforms, block, transform,
                                    sampler, minecraft, gpuIndices, gpuIndexType, scissor);
                        }
                    } else {
                        drawTranslucentStepReplay(encoder, target, targets, group, vertices, uniforms, block, transform,
                                sampler, minecraft, gpuIndices, gpuIndexType, scissor);
                    }
                    if (translucentHasRealMotion) capture.recordParticleMotionHistory(motionHistoryValid);
                    continue;
                }
                String passLabel = g == 0
                        ? "LumenFX particle velocity coverage"
                        : "LumenFX translucent particle velocity";
                var descriptor = LumenRenderPassDescriptor.create(() -> passLabel)
                        .withColorAttachment(targets.previousNdc()).withColorAttachment(targets.depthCoverage())
                        .withDepthAttachment(depth).withRenderArea(new LumenRenderPass.RenderArea(0, 0, targets.width(), targets.height()));
                if (g == 0) {
                    descriptor.withColorAttachment(Objects.requireNonNull(targets.motionOffset()));
                }
                try (var pass = LumenFramePipeline.ViewportClip.fromScissor(scissor).openPass(encoder, descriptor)) {
                    drawBatches(pass, group, vertices, uniforms, block, transform, sampler, minecraft, gpuIndices, gpuIndexType, true, false, null);
                }
                if (g == 0 ? opaqueHasRealMotion : translucentHasRealMotion) {
                    capture.recordParticleMotionHistory(motionHistoryValid);
                }
            }
        } finally {
            motionOpaque.clear();
            motionTranslucent.clear();
        }
    }

    private static long computeMaxTranslucentPrimitives(List<Batch> batches) {
        long total = 0L;
        for (int i = 0, n = batches.size(); i < n; i++) {
            var batch = batches.get(i);
            long batchPrimitives = 0L;
            if (batch.key.kind() == EffectMesh.Kind.MESH) {
                var section = batch.key.mesh().geometry().sections().get(batch.key.mesh().section());
                for (var geometry : batch.meshChunks) {
                    if (!geometry.section().equals(section)) continue;
                    long trisPerInstance = Math.max(1L, geometry.indexCount() / 3L);
                    long instanceUpperBound;
                    if (batch.gpuMesh != null) {
                        var command = batch.meshCommand(geometry);
                        instanceUpperBound = command == null
                                ? 1L
                                : Math.max(1L, batch.gpuMesh.particles().current().stride());
                    } else {
                        instanceUpperBound = Math.max(0L, batch.instances);
                    }
                    batchPrimitives = saturatingAdd(batchPrimitives, saturatingMultiply(trisPerInstance, instanceUpperBound));
                }
            } else if (batch.gpuRibbon != null) {
                batchPrimitives = Math.max(1L, batch.gpuRibbon.indices().size() / (3L * Integer.BYTES));
            } else if (batch.gpuSprite != null) {
                long trisPerInstance = batch.key.cutout() == null ? 2L : Math.max(1L, batch.key.cutout().indexCount() / 3L);
                long instanceUpperBound = batch.gpuSprite.command() == null
                        ? 1L
                        : Math.max(1L, batch.gpuSprite.maxInstances());
                batchPrimitives = saturatingMultiply(trisPerInstance, instanceUpperBound);
            } else if (batch.jsonGpu != null) {
                long trisPerInstance = batch.key.kind() == EffectMesh.Kind.RIBBON
                        ? Math.max(1L, batch.key.widthSegments() * 2L) : 2L;
                batchPrimitives = saturatingMultiply(trisPerInstance, Math.max(1L, batch.jsonGpu.maxInstances()));
            } else if (batch.key.kind() == EffectMesh.Kind.RIBBON) {
                batchPrimitives = saturatingMultiply(Math.max(1L, batch.key.widthSegments() * 2L), Math.max(0L, batch.instances));
            } else {
                long trisPerInstance = batch.key.cutout() == null ? 2L : Math.max(1L, batch.key.cutout().indexCount() / 3L);
                batchPrimitives = saturatingMultiply(trisPerInstance, Math.max(0L, batch.instances));
            }
            total = saturatingAdd(total, batchPrimitives);
        }
        return Math.max(1L, total);
    }

    private static long saturatingAdd(long a, long b) {
        if (a > Long.MAX_VALUE - b) return Long.MAX_VALUE;
        return a + b;
    }

    private static long saturatingMultiply(long a, long b) {
        if (a <= 0L || b <= 0L) return 0L;
        if (a > Long.MAX_VALUE / b) return Long.MAX_VALUE;
        return a * b;
    }

    private void drawTranslucentStepReplay(
            LumenCommandEncoder encoder, LumenRenderTarget target,
            GeometryMotionRenderer.CoverageTargets targets,
            List<Batch> group, LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
            LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
            @Nullable LumenScissorState scissor) {
        var capture = WorldHdrCapture.INSTANCE;
        capture.beginTranslucentStepReplay(encoder, target);
        for (int i = 0, n = group.size(); i < n; i++) {
            var batch = group.get(i);
            var material = batch.key.material();
            boolean realMotion = !batch.motionZeroClear;
            boolean writesDepth = ParticleMotionPassPlan.writesTranslucentColorDepth(material);
            MaterialDepth.Compare compare = material.depth().compare();
            if (batch.key.kind() == EffectMesh.Kind.MESH) {
                var section = batch.key.mesh().geometry().sections().get(batch.key.mesh().section());
                for (var geometry : batch.meshChunks) {
                    if (!geometry.section().equals(section)) continue;
                    int triCount = geometry.indexCount() / 3;
                    if (triCount <= 0) continue;
                    LumenGpuBuffer indices = batch.reversedIndicesOrDefault(geometry, geometry.indices());
                    if (batch.gpuMesh != null) {
                        var command = batch.meshCommand(geometry);
                        boolean indirect = command != null;
                        LumenRenderPipeline stepPipeline = batch.state.motionTranslucentStep(
                                motionShaders, material, realMotion, writesDepth, indirect, nextPipeline++);
                        int maxInstances = indirect ? Math.max(1, batch.gpuMesh.particles().current().stride()) : 1;
                        int cmdOffsetUints = indirect ? Math.toIntExact(command.offset() / Integer.BYTES) : 0;
                        LumenGpuBufferSlice indirectBufSlice = indirect
                                ? new LumenGpuBufferSlice(command.buffer(), 0, command.buffer().size()) : null;
                        for (int inst = 0; inst < maxInstances; inst++) {
                            final int currentInst = inst;
                            for (int tri = 0; tri < triCount; tri++) {
                                final int firstIndex = tri * 3;
                                capture.runTranslucentStepPrimitive(encoder, target, targets, compare, writesDepth,
                                        currentInst, cmdOffsetUints, indirect, scissor, (pass, stepBase) -> {
                                            pass.setPipeline(stepPipeline);
                                            pass.setUniform(TranslucentMotionLogLayout.STEP_BASE_UNIFORM, stepBase);
                                            if (indirectBufSlice != null) {
                                                pass.setUniform(TranslucentMotionLogLayout.STEP_INDIRECT_UNIFORM, indirectBufSlice);
                                            }
                                            bindBatchCommonResources(pass, batch, batch.state, vertices, uniforms, block, transform,
                                                    legacySampler, gpuIndices, gpuIndexType, true, null, null, null, null, false);
                                            pass.setUniform("NiagaraMeshData", batch.meshUniforms);
                                            if (batch.meshScene != null) bindMeshScene(pass, batch.meshScene);
                                            pass.setUniform("NiagaraMeshVertices", geometry.vertices());
                                            pass.setUniform("NiagaraMeshInfo", geometry.info().slice());
                                            pass.setIndexBuffer(indices, LumenIndexType.INT);
                                            pass.drawIndexed(3, 1, firstIndex, 0, 0);
                                        });
                            }
                        }
                    } else if (batch.extraChunks.isEmpty()) {
                        LumenRenderPipeline stepPipeline = batch.state.motionTranslucentStep(
                                motionShaders, material, realMotion, writesDepth, false, nextPipeline++);
                        int stride = EffectMesh.Kind.MESH.floatsPerInstance() * Float.BYTES;
                        for (int inst = 0; inst < batch.instances; inst++) {
                            final int currentInst = inst;
                            LumenGpuBufferSlice instSlice = vertices.slice(batch.offset + (long) currentInst * stride, stride);
                            for (int tri = 0; tri < triCount; tri++) {
                                final int firstIndex = tri * 3;
                                capture.runTranslucentStepPrimitive(encoder, target, targets, compare, writesDepth,
                                        currentInst, 0, false, scissor, (pass, stepBase) -> {
                                            pass.setPipeline(stepPipeline);
                                            pass.setUniform(TranslucentMotionLogLayout.STEP_BASE_UNIFORM, stepBase);
                                            bindBatchCommonResources(pass, batch, batch.state, vertices, uniforms, block, transform,
                                                    legacySampler, gpuIndices, gpuIndexType, true, null, null, null, null, false);
                                            pass.setVertexBuffer(0, instSlice);
                                            pass.setUniform("NiagaraMeshData", batch.meshUniforms);
                                            if (batch.meshScene != null) bindMeshScene(pass, batch.meshScene);
                                            pass.setUniform("NiagaraMeshVertices", geometry.vertices());
                                            pass.setUniform("NiagaraMeshInfo", geometry.info().slice());
                                            pass.setIndexBuffer(indices, LumenIndexType.INT);
                                            pass.drawIndexed(3, 1, firstIndex, 0, 0);
                                        });
                            }
                        }
                    } else {
                        LumenRenderPipeline stepPipeline = batch.state.motionTranslucentStep(
                                motionShaders, material, realMotion, writesDepth, false, nextPipeline++);
                        int stride = EffectMesh.Kind.MESH.floatsPerInstance() * Float.BYTES;
                        for (var chunk : batch.extraChunks) {
                            for (int localInst = 0; localInst < chunk.instances(); localInst++) {
                                final int currentLocal = localInst;
                                LumenGpuBufferSlice instSlice = vertices.slice(
                                        batch.offset + (long) (chunk.firstInstance() + currentLocal) * stride, stride);
                                for (int tri = 0; tri < triCount; tri++) {
                                    final int firstIndex = tri * 3;
                                    capture.runTranslucentStepPrimitive(encoder, target, targets, compare, writesDepth,
                                            currentLocal, 0, false, scissor, (pass, stepBase) -> {
                                                pass.setPipeline(stepPipeline);
                                                pass.setUniform(TranslucentMotionLogLayout.STEP_BASE_UNIFORM, stepBase);
                                                bindBatchCommonResources(pass, batch, batch.state, vertices, uniforms, block, transform,
                                                        legacySampler, gpuIndices, gpuIndexType, true, null, null, null, null, false);
                                                pass.setUniform("NiagaraMeshData", batch.meshUniforms);
                                                if (batch.meshScene != null) bindMeshScene(pass, batch.meshScene);
                                                if (batch.needsMeshScene()) bindMeshScene(pass, batch.meshSceneChunk(chunk));
                                                pass.setVertexBuffer(0, instSlice);
                                                if (realMotion || batch.state.extraBindings) {
                                                    pass.setUniform("NiagaraExtraData", chunk.buffer());
                                                    pass.setUniform("NiagaraExtraInfo", chunk.info());
                                                }
                                                pass.setUniform("NiagaraMeshVertices", geometry.vertices());
                                                pass.setUniform("NiagaraMeshInfo", geometry.info().slice());
                                                pass.setIndexBuffer(indices, LumenIndexType.INT);
                                                pass.drawIndexed(3, 1, firstIndex, 0, 0);
                                            });
                                }
                            }
                        }
                    }
                }
            } else if (batch.gpuRibbon != null) {
                LumenRenderPipeline stepPipeline = batch.state.motionTranslucentStep(
                        motionShaders, material, realMotion, writesDepth, false, nextPipeline++);
                int maxTris = (int) Math.min(Integer.MAX_VALUE / 3L,
                        batch.gpuRibbon.indices().size() / (3L * Integer.BYTES));
                int drawOffsetUints = Math.toIntExact(batch.gpuRibbon.drawArguments().offset() / Integer.BYTES);
                for (int tri = 0; tri < maxTris; tri++) {
                    final int firstIndex = tri * 3;
                    capture.runTranslucentStepPrimitive(encoder, target, targets, compare, writesDepth,
                            firstIndex, drawOffsetUints, true, scissor, (pass, stepBase) -> {
                                pass.setPipeline(stepPipeline);
                                pass.setUniform(TranslucentMotionLogLayout.STEP_BASE_UNIFORM, stepBase);
                                bindBatchCommonResources(pass, batch, batch.state, vertices, uniforms, block, transform,
                                        legacySampler, gpuIndices, gpuIndexType, true, null, null, null, null, false);
                                pass.drawIndexed(3, 1, firstIndex, 0, 0);
                            });
                }
            } else if (batch.gpuSprite != null) {
                var command = batch.gpuSprite.command();
                boolean indirect = command != null;
                LumenRenderPipeline stepPipeline = batch.state.motionTranslucentStep(
                        motionShaders, material, realMotion, writesDepth, indirect, nextPipeline++);
                int indexCount = batch.key.cutout() == null ? 6 : batch.key.cutout().indexCount();
                int triCount = indexCount / 3;
                int maxInstances = indirect ? Math.max(1, batch.gpuSprite.maxInstances()) : 1;
                int cmdOffsetUints = indirect ? Math.toIntExact(command.offset() / Integer.BYTES) : 0;
                LumenGpuBufferSlice indirectBufSlice = indirect
                        ? new LumenGpuBufferSlice(command.buffer(), 0, command.buffer().size()) : null;
                for (int inst = 0; inst < maxInstances; inst++) {
                    final int currentInst = inst;
                    for (int tri = 0; tri < triCount; tri++) {
                        final int firstIndex = tri * 3;
                        capture.runTranslucentStepPrimitive(encoder, target, targets, compare, writesDepth,
                                currentInst, cmdOffsetUints, indirect, scissor, (pass, stepBase) -> {
                                    pass.setPipeline(stepPipeline);
                                    pass.setUniform(TranslucentMotionLogLayout.STEP_BASE_UNIFORM, stepBase);
                                    if (indirectBufSlice != null) {
                                        pass.setUniform(TranslucentMotionLogLayout.STEP_INDIRECT_UNIFORM, indirectBufSlice);
                                    }
                                    bindBatchCommonResources(pass, batch, batch.state, vertices, uniforms, block, transform,
                                            legacySampler, gpuIndices, gpuIndexType, true, null, null, null, null, false);
                                    pass.drawIndexed(3, 1, firstIndex, 0, 0);
                                });
                    }
                }
            } else {
                LumenRenderPipeline stepPipeline = batch.state.motionTranslucentStep(
                        motionShaders, material, realMotion, writesDepth, false, nextPipeline++);
                int stride = batch.key.kind().floatsPerInstance() * Float.BYTES;
                boolean ribbon = batch.key.kind() == EffectMesh.Kind.RIBBON;
                int triCount = ribbon
                        ? batch.key.widthSegments() * 2
                        : (batch.cutoutBuffers == null ? 2 : batch.key.cutout().indexCount() / 3);
                if (batch.extraChunks.isEmpty()) {
                    for (int inst = 0; inst < batch.instances; inst++) {
                        final int currentInst = inst;
                        LumenGpuBufferSlice instSlice = vertices.slice(batch.offset + (long) currentInst * stride, stride);
                        for (int tri = 0; tri < triCount; tri++) {
                            final int first = tri * 3;
                            capture.runTranslucentStepPrimitive(encoder, target, targets, compare, writesDepth,
                                    currentInst, 0, false, scissor, (pass, stepBase) -> {
                                        pass.setPipeline(stepPipeline);
                                        pass.setUniform(TranslucentMotionLogLayout.STEP_BASE_UNIFORM, stepBase);
                                        bindBatchCommonResources(pass, batch, batch.state, vertices, uniforms, block, transform,
                                                legacySampler, gpuIndices, gpuIndexType, true, null, null, null, null, false);
                                        pass.setVertexBuffer(0, instSlice);
                                        if (ribbon || batch.cutoutBuffers == null) pass.draw(3, 1, first, 0);
                                        else pass.drawIndexed(3, 1, first, 0, 0);
                                    });
                        }
                    }
                } else {
                    for (var chunk : batch.extraChunks) {
                        for (int localInst = 0; localInst < chunk.instances(); localInst++) {
                            final int currentLocal = localInst;
                            LumenGpuBufferSlice instSlice = vertices.slice(
                                    batch.offset + (long) (chunk.firstInstance() + currentLocal) * stride, stride);
                            for (int tri = 0; tri < triCount; tri++) {
                                final int first = tri * 3;
                                capture.runTranslucentStepPrimitive(encoder, target, targets, compare, writesDepth,
                                        currentLocal, 0, false, scissor, (pass, stepBase) -> {
                                            pass.setPipeline(stepPipeline);
                                            pass.setUniform(TranslucentMotionLogLayout.STEP_BASE_UNIFORM, stepBase);
                                            bindBatchCommonResources(pass, batch, batch.state, vertices, uniforms, block, transform,
                                                    legacySampler, gpuIndices, gpuIndexType, true, null, null, null, null, false);
                                            pass.setVertexBuffer(0, instSlice);
                                            if (realMotion || batch.state.extraBindings) {
                                                pass.setUniform("NiagaraExtraData", chunk.buffer());
                                                pass.setUniform("NiagaraExtraInfo", chunk.info());
                                            }
                                            if (ribbon || batch.cutoutBuffers == null) pass.draw(3, 1, first, 0);
                                            else pass.drawIndexed(3, 1, first, 0, 0);
                                        });
                            }
                        }
                    }
                }
            }
        }
    }

    private static void appendTranslucentLogDrawSpecs(Batch batch, TranslucentMotionReplayLog.DrawSpec spec,
                                                      List<TranslucentMotionReplayLog.DrawSpec> out) {
        if (batch.key.kind() == EffectMesh.Kind.MESH) {
            var section = batch.key.mesh().geometry().sections().get(batch.key.mesh().section());
            for (var geometry : batch.meshChunks) {
                if (!geometry.section().equals(section)) continue;
                if (batch.gpuMesh != null || batch.extraChunks.isEmpty()) {
                    out.add(spec);
                } else {
                    for (int c = 0, cn = batch.extraChunks.size(); c < cn; c++) out.add(spec);
                }
            }
        } else if (batch.gpuRibbon != null) {
            out.add(spec);
        } else if (batch.gpuSprite == null && !batch.extraChunks.isEmpty()) {
            for (int c = 0, cn = batch.extraChunks.size(); c < cn; c++) out.add(spec);
        } else {
            out.add(spec);
        }
    }

    private void validateVertexMotionContracts(Batch batch, MaterialDefinition material) {
        var vertex = material.vertexMaterial();
        if (vertex == null) return;
        int root = batch.firstPerson() ? vertex.firstPersonInputs() : 0;
        boolean wpo = vertex.worldPositionOffset();
        if ((wpo && vertex.previousClock() || (root & 256) != 0)
                && (!Double.isFinite(frameMotionRealTime) || !Double.isFinite(frameMotionEngineTime)))
            throw new MotionShaderContractException("Vertex material motion requires the captured previous render-frame clocks");
        if ((wpo && vertex.previousView() || (root & 512) != 0) && !frameMotionProjectionKnown)
            throw new MotionShaderContractException("Vertex material motion requires the captured previous render projection");
        if ((wpo && vertex.previousMatrices() || (root & 1024) != 0) && !frameMotionMatricesKnown)
            throw new MotionShaderContractException("Vertex material motion requires the captured previous model-view matrix");
        if ((wpo && vertex.previousFirstPerson() || (root & 2048) != 0) && !frameMotionFirstPersonKnown)
            throw new MotionShaderContractException("Vertex material motion requires the captured previous first-person view parameters");
    }

    private void drawBatches(
            final LumenRenderPass pass,
            final List<Batch> batches,
            final LumenGpuBufferSlice vertices,
            final LumenGpuBufferSlice uniforms,
            final int block,
            final LumenGpuBufferSlice transform,
            final LumenGpuSampler legacySampler,
            final Minecraft minecraft,
            final LumenGpuBuffer gpuIndices,
            final LumenIndexType gpuIndexType,
            final boolean motion,
            final boolean modulation,
            final OpaqueParticleSurfaces.@Nullable Frame particleSurfaces
    ) {
        drawBatches(pass, batches, vertices, uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType,
                motion, modulation, particleSurfaces, null, false, null);
    }

    private void drawBatches(LumenRenderPass pass, List<Batch> batches, LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block,
                             LumenGpuBufferSlice transform, LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices,
                             LumenIndexType gpuIndexType, boolean motion, boolean modulation,
                             OpaqueParticleSurfaces.@Nullable Frame particleSurfaces,
                             @Nullable ShadowDraw shadow, boolean decalDepth, @Nullable CustomDepthDraw customDepthDraw) {
        drawBatches(pass, batches, vertices, uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType,
                motion, modulation, particleSurfaces, shadow, decalDepth, customDepthDraw, null);
    }

    private void drawBatches(LumenRenderPass pass, List<Batch> batches, LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block,
                             LumenGpuBufferSlice transform, LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices,
                             LumenIndexType gpuIndexType, boolean motion, boolean modulation,
                             OpaqueParticleSurfaces.@Nullable Frame particleSurfaces,
                             @Nullable ShadowDraw shadow, boolean decalDepth, @Nullable CustomDepthDraw customDepthDraw,
                             AdaptiveParticleBuffer.@Nullable Replay adaptiveReplay) {
        drawBatches(pass, batches, vertices, uniforms, block, transform, legacySampler, minecraft, gpuIndices, gpuIndexType,
                motion, modulation, particleSurfaces, shadow, decalDepth, customDepthDraw, adaptiveReplay, null);
    }

    private void drawBatches(LumenRenderPass pass, List<Batch> batches, LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block,
                             LumenGpuBufferSlice transform, LumenGpuSampler legacySampler, Minecraft minecraft, LumenGpuBuffer gpuIndices,
                             LumenIndexType gpuIndexType, boolean motion, boolean modulation,
                             OpaqueParticleSurfaces.@Nullable Frame particleSurfaces,
                             @Nullable ShadowDraw shadow, boolean decalDepth, @Nullable CustomDepthDraw customDepthDraw,
                             AdaptiveParticleBuffer.@Nullable Replay adaptiveReplay,
                             TranslucentMotionReplayLog.@Nullable DrawCursor motionLogCursor) {
        if (batches.isEmpty()) return;
        LumenGpu.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", transform);
        LumenRenderPipeline lastPipeline = null;
        MaterialDefinition lastMaterial = null;
        DrawState lastDrawState = null;
        int lastUniformOffset = Integer.MIN_VALUE;
        for (int bi = 0, bn = batches.size(); bi < bn; bi++) {
            Batch batch = batches.get(bi);
            long traceStart = MaterialTrace.ENABLED ? MaterialTrace.start(batch.key.material().fragmentShader()) : 0;
            boolean directionalRibbonBasis = shadow != null && shadow.directionalCaster() != null && !batch.parts.isEmpty()
                    && LumenCollections.first(batch.parts).directionalRibbonBasis();
            var drawState = modulation && batch.modulationState != null ? batch.modulationState : batch.state;
            var pipeline = motion ? batch.motionPipeline : drawState.pipeline;
            if (customDepthDraw != null) pipeline = customDepthDraw.pipeline();
            if (decalDepth) pipeline = particleDecalDepth.pipeline(pipeline,
                    batch.key.receivesDecals() && batch.key.material().receivesDecals(), vertexMaterials, prewarming);
            boolean substrate = particleSurfaces != null && (batch.key.material().particleLightingFeatures()
                    & MaterialDefinition.SUBSTRATE_SURFACE_PACKING) != 0;
            if (adaptiveReplay != null) {
                var surfaces = Objects.requireNonNull(particleSurfaces);
                pipeline = adaptiveParticleReplays.get(pipeline, batch.key.material(), adaptiveReplay,
                        surfaces.bottomNormal(), surfaces.tangentAnisotropy() != null, vertexMaterials);
            } else if (particleSurfaces != null) {
                var primitive = materialPrimitive(batch);
                String profile = batch.key.material().subsurfaceProfile();
                int profileIndex = profile == null ? -1 : VfxEngine.INSTANCE.subsurfaceProfileIndex(profile);
                pipeline = opaqueParticleSurfaces.pipeline(pipeline, batch.key.material(),
                        primitive == null ? PrimitiveLighting.DEFAULT : primitive.lighting(),
                        particleSurfaces, batch.opaqueIndirectDiffuse, primitive != null && primitive.firstPerson(), profileIndex, vertexMaterials);
            }
            if (shadow != null) {
                Winding winding = Winding.BOTH;
                if (batch.key.material().cull() && !batch.state.key.disableCull()) {
                    var primitive = Objects.requireNonNull(materialPrimitive(batch), "Shadow winding requires the component pose");
                    var pose = primitive.current();
                    boolean mirrored = mirroredComponent(batch, pose);
                    winding = mirrored ? Winding.FRONT : Winding.BACK;
                }
                pipeline = shadowPipelines.get(pipeline, winding, shadow.spotCaster() != null, shadow.directionalCaster() != null,
                        directionalRibbonBasis, batch.state.extraBindings, vertexMaterials);
            }
            long resolved = traceStart != 0 ? System.nanoTime() : 0;
            // Keep original IDs for derived passes and traces, and independent material bindings below.
            var boundPipeline = pipeline == drawState.pipeline ? drawState.boundPipeline : pipeline;
            boolean switched = boundPipeline != lastPipeline;
            if (switched) {
                pass.setPipeline(boundPipeline);
                lastPipeline = boundPipeline;
            }
            long bound = traceStart != 0 ? System.nanoTime() : 0;
            if (motion && motionLogCursor != null) {
                pass.setUniform(TranslucentMotionLogLayout.NAME, motionLogCursor.logBuffer());
            }
            if (motion && batch.motionColorDepth != null) {
                pass.bindTexture(MotionShaderAdapter.COLOR_DEPTH_SAMPLER, batch.motionColorDepth,
                        LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
            }
            MaterialDefinition mat = batch.key.material();
            boolean sameMaterialAndState = mat == lastMaterial && drawState == lastDrawState;
            boolean sameUniformSlot = sameMaterialAndState && batch.uniformOffset == lastUniformOffset;
            bindBatchCommonResources(pass, batch, drawState, vertices, uniforms, block, transform, legacySampler,
                    gpuIndices, gpuIndexType, motion, particleSurfaces, shadow, customDepthDraw, adaptiveReplay, substrate,
                    sameMaterialAndState, sameUniformSlot);
            lastMaterial = mat;
            lastDrawState = drawState;
            lastUniformOffset = batch.uniformOffset;
            boolean activeMotion = motion && !batch.motionZeroClear;
            long ready = traceStart != 0 ? System.nanoTime() : 0;
            if (batch.key.kind() == EffectMesh.Kind.MESH) drawMesh(pass, batch, vertices, activeMotion, motionLogCursor);
            else if (batch.gpuRibbon != null) {
                if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                pass.drawIndexedIndirect(batch.gpuRibbon.drawArguments(), 1);
            } else if (batch.jsonGpu != null) {
                if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                pass.drawIndirect(batch.jsonGpu.drawCommand(), 1);
            } else if (batch.gpuSprite == null && batch.extraChunks.isEmpty()) {
                if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                if (batch.cutoutBuffers == null)
                    pass.draw(batch.key.kind() == EffectMesh.Kind.SPRITE ? 6 : batch.key.widthSegments() * 6, batch.instances, 0, 0);
                else pass.drawIndexed(batch.key.cutout().indexCount(), batch.instances, 0, 0, 0);
            }
            else if (batch.gpuSprite == null) {
                int stride = batch.key.kind().floatsPerInstance() * Float.BYTES;
                for (var chunk : batch.extraChunks) {
                    pass.setVertexBuffer(0, vertices.slice(batch.offset + (long) chunk.firstInstance() * stride,
                            (long) chunk.instances() * stride));
                    if (activeMotion || batch.state.extraBindings || directionalRibbonBasis) {
                        pass.setUniform("NiagaraExtraData", chunk.buffer());
                        pass.setUniform("NiagaraExtraInfo", chunk.info());
                    }
                    if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                    if (batch.cutoutBuffers == null)
                        pass.draw(batch.key.kind() == EffectMesh.Kind.SPRITE ? 6 : batch.key.widthSegments() * 6,
                                chunk.instances(), 0, 0);
                    else pass.drawIndexed(batch.key.cutout().indexCount(), chunk.instances(), 0, 0, 0);
                }
            }
            else if (batch.gpuSprite.command() == null) {
                if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                pass.drawIndexed(batch.key.cutout() == null ? 6 : batch.key.cutout().indexCount(), 1, 0, 0, 0);
            } else {
                if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                pass.drawIndexedIndirect(batch.gpuSprite.command(), 1);
            }
            if (traceStart != 0) {
                String phase = prewarming ? "prewarm" : motion ? "motion" : modulation ? "modulation"
                        : shadow != null ? "shadow" : decalDepth ? "decalDepth" : customDepthDraw != null ? "customDepth"
                        : particleSurfaces != null ? "surface" : "particle";
                MaterialTrace.draw(mat.fragmentShader(), pipeline.getLocation(), phase, batch.instances,
                        traceStart, resolved, bound, ready, switched);
                if (PixelTrace.ENABLED && !prewarming && !motion && shadow == null
                        && !decalDepth && customDepthDraw == null) PixelTrace.markDraw();
            }
        }
    }

    private void bindBatchCommonResources(
            LumenRenderPass pass, Batch batch, DrawState drawState,
            LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
            LumenGpuSampler legacySampler, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
            boolean motion, OpaqueParticleSurfaces.@Nullable Frame particleSurfaces,
            @Nullable ShadowDraw shadow, @Nullable CustomDepthDraw customDepthDraw,
            AdaptiveParticleBuffer.@Nullable Replay adaptiveReplay, boolean substrate) {
        LumenGpu.bindDefaultUniforms(pass);
        pass.setUniform("DynamicTransforms", transform);
        bindBatchCommonResources(pass, batch, drawState, vertices, uniforms, block, transform, legacySampler,
                gpuIndices, gpuIndexType, motion, particleSurfaces, shadow, customDepthDraw, adaptiveReplay, substrate,
                false, false);
    }

    private void bindBatchCommonResources(
            LumenRenderPass pass, Batch batch, DrawState drawState,
            LumenGpuBufferSlice vertices, LumenGpuBufferSlice uniforms, int block, LumenGpuBufferSlice transform,
            LumenGpuSampler legacySampler, LumenGpuBuffer gpuIndices, LumenIndexType gpuIndexType,
            boolean motion, OpaqueParticleSurfaces.@Nullable Frame particleSurfaces,
            @Nullable ShadowDraw shadow, @Nullable CustomDepthDraw customDepthDraw,
            AdaptiveParticleBuffer.@Nullable Replay adaptiveReplay, boolean substrate,
            boolean sameMaterialAndState, boolean sameUniformSlot) {
        var capture = WorldHdrCapture.INSTANCE;
        if (adaptiveReplay == null && particleSurfaces != null)
            bindOpaqueIndirect(pass, batch.key.material(), batch.opaqueIndirectDiffuse);
        if (substrate && (adaptiveReplay == null || batch.key.material().adaptiveSubstrateWords() != 0))
            pass.setUniform("LfxSubstratePacking",
                    Objects.requireNonNull(Objects.requireNonNull(particleSurfaces).substratePacking()));
        if (customDepthDraw != null && customDepthDraw.stencil() != null)
            pass.setUniform("CustomStencilPrimitive", customDepthDraw.stencil());
        if (shadow != null) {
            pass.setUniform("ParticlePointShadowClip", shadow.clip());
            if (shadow.spotCaster() != null) pass.setUniform(SpotShadowCaster.UNIFORM, shadow.spotCaster());
            if (shadow.directionalCaster() != null) pass.setUniform(DirectionalShadowCaster.UNIFORM, shadow.directionalCaster());
        }
        if (motion && !batch.motionZeroClear) {
            pass.setUniform("ParticleMotionView", motionUniforms);
        }
        if (!depthOnly && batch.key.material().usesTranslucencyVolume())
            Objects.requireNonNull(translucencyLightingSample)
                    .bind(pass, batch.key.material().samplesTranslucencyPerPixel());
        if (!depthOnly && batch.key.material().usesVolumeIndirect())
            Objects.requireNonNull(batch.vertexTranslucencyIndirect != null
                    ? batch.vertexTranslucencyIndirect : vertexTranslucencyIndirect).bind(pass);
        if (!depthOnly && batch.key.material().usesForwardTranslucency()) {
            var primitive = materialPrimitive(batch);
            int channels = (primitive == null ? PrimitiveLighting.DEFAULT : primitive.lighting()).channels();
            Objects.requireNonNull(batch.forwardTranslucencySample != null
                    ? batch.forwardTranslucencySample : forwardTranslucencySample).bind(pass, channels, batch.primitiveCapture,
                    batch.state.key.material().usesForwardAtmosphere());
        }
        if (!depthOnly && batch.key.material().translucencyVolume() == MaterialDefinition.TranslucencyVolume.SURFACE_VOLUME)
            Objects.requireNonNull(batch.surfaceTranslucencyEnvironment != null
                    ? batch.surfaceTranslucencyEnvironment : surfaceTranslucencyEnvironment).bind(pass, batch.primitiveCapture);
        if (!sameMaterialAndState) bindMaterialFog(pass, batch.key.material());
        if (batch.state.key.material().usesAerialPerspective()) Objects.requireNonNull(aerialPerspective).bind(pass);
        if (!sameUniformSlot) {
            pass.setUniform("EffectFrame", uniforms.slice(batch.uniformOffset, 48));
            pass.setUniform("EffectView", uniforms.slice(batch.uniformOffset + block,
                    48 + (batch.key.material().macroUV() ? 16 : 0) + (batch.key.material().depthProjection() ? 16 : 0)));
        }
        if (!sameMaterialAndState) {
            if (batch.instanceUniforms != null) pass.setUniform("MaterialInstance", batch.instanceUniforms);
            MaterialCollectionUniforms.bind(pass, batch.collectionUniforms);
            if (batch.needsMaterialView()) pass.setUniform("MaterialView", Objects.requireNonNull(materialViewUniforms));
        }
        if (batch.primitiveUniforms != null) pass.setUniform("MaterialPrimitive", batch.primitiveUniforms);
        if (!sameMaterialAndState) {
            if (batch.key.material().sceneDepth())
                pass.bindTexture("SceneDepthSampler", shadow == null ? sceneDepth.view()
                        : Objects.requireNonNull(shadowSceneTexture).getColorTextureView(), LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
            if (batch.key.material().sceneColor())
                pass.bindTexture("LfxSceneColor", shadow != null ? Objects.requireNonNull(shadowSceneTexture).getColorTextureView()
                                : batch.worldSceneColor ? capture.materialSceneColor() : isolatedSceneColor.view(),
                        LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR));
            bindMaterialSceneBuffers(pass, batch.key.material(), batch.state.dbufferLookup);
        }
        if (batch.gpuMesh != null) {
            pass.setVertexBuffer(0, null);
            pass.setUniform("NiagaraParticleData", batch.gpuMesh.uniforms());
            pass.setUniform("NiagaraFloatData", batch.gpuMesh.floatData());
            pass.setUniform("NiagaraHalfData", batch.gpuMesh.halfData());
            var sortedBuffer = batch.gpuMesh.sortedIndices();
            pass.setUniform("NiagaraSortedIndices", new LumenGpuBufferSlice(sortedBuffer, 0, sortedBuffer.size()));
        } else if (batch.gpuRibbon != null) {
            var ribbon = batch.gpuRibbon;
            pass.setVertexBuffer(0, null);
            pass.setUniform("NiagaraRibbonData", ribbon.uniforms());
            pass.setUniform("NiagaraFloatData", ribbon.floatData());
            pass.setUniform("NiagaraHalfData", ribbon.halfData());
            pass.setUniform("NiagaraRibbonSorted", ribbon.sorted());
            pass.setUniform("NiagaraRibbonGroups", ribbon.groups());
            pass.setUniform("NiagaraRibbonPacked", ribbon.packed());
            pass.setUniform("NiagaraRibbonTangents", ribbon.tangents());
            pass.setUniform("NiagaraRibbonIndirect", ribbon.indirect());
            pass.setUniform("NiagaraRibbonSlice", ribbon.sliceVertices());
            pass.setIndexBuffer(ribbon.indices(), LumenIndexType.INT);
        } else if (batch.jsonGpu != null) {
            pass.setVertexBuffer(0, batch.jsonGpu.vertexBuffer());
        } else if (batch.gpuSprite == null) {
            if (batch.extraChunks.isEmpty()) pass.setVertexBuffer(0, vertices.slice(batch.offset, batch.bytes));
        } else {
            pass.setVertexBuffer(0, null);
            pass.setUniform("NiagaraParticleData", batch.gpuSprite.uniforms());
            pass.setUniform("NiagaraFloatData", batch.gpuSprite.floatData());
            pass.setUniform("NiagaraHalfData", batch.gpuSprite.halfData());
            pass.setUniform("NiagaraSortedIndices", batch.gpuSprite.sortedIndices());
            pass.setIndexBuffer(gpuIndices, gpuIndexType);
        }
        if (!sameMaterialAndState) bindMaterialTextures(pass, batch.key.material(), drawState, legacySampler);
        if (batch.cutoutBuffers != null) {
            pass.setUniform("SpriteCutoutUVs", batch.cutoutBuffers.coordinates());
            pass.setUniform("SpriteCutoutData", batch.cutoutBuffers.info().slice());
            pass.setIndexBuffer(batch.cutoutBuffers.indices(), LumenIndexType.INT);
        }
    }

    private static void drawMesh(LumenRenderPass pass, Batch batch, LumenGpuBufferSlice vertices, boolean motion,
                                 TranslucentMotionReplayLog.@Nullable DrawCursor motionLogCursor) {
        pass.setUniform("NiagaraMeshData", batch.meshUniforms);
        if (batch.meshScene != null) bindMeshScene(pass, batch.meshScene);
        var section = batch.key.mesh().geometry().sections().get(batch.key.mesh().section());
        for (var geometry : batch.meshChunks) {
            if (!geometry.section().equals(section)) continue;
            pass.setUniform("NiagaraMeshVertices", geometry.vertices());
            pass.setUniform("NiagaraMeshInfo", geometry.info().slice());
            pass.setIndexBuffer(batch.reversedIndicesOrDefault(geometry, geometry.indices()), LumenIndexType.INT);
            if (batch.gpuMesh != null) {
                if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                var command = batch.meshCommand(geometry);
                if (command == null) pass.drawIndexed(geometry.indexCount(), 1, 0, 0, 0);
                else pass.drawIndexedIndirect(command, 1);
            } else if (batch.extraChunks.isEmpty()) {
                if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                pass.drawIndexed(geometry.indexCount(), batch.instances, 0, 0, 0);
            } else {
                int stride = EffectMesh.Kind.MESH.floatsPerInstance() * Float.BYTES;
                for (var chunk : batch.extraChunks) {
                    if (batch.needsMeshScene()) bindMeshScene(pass, batch.meshSceneChunk(chunk));
                    pass.setVertexBuffer(0, vertices.slice(batch.offset + (long)chunk.firstInstance() * stride,
                            (long)chunk.instances() * stride));
                    if (motion || batch.state.extraBindings) {
                        pass.setUniform("NiagaraExtraData", chunk.buffer());
                        pass.setUniform("NiagaraExtraInfo", chunk.info());
                    }
                    if (motionLogCursor != null) motionLogCursor.bindNext(pass);
                    pass.drawIndexed(geometry.indexCount(), chunk.instances(), 0, 0, 0);
                }
            }
        }
    }

    private static boolean mirroredComponent(Batch batch, Pose pose) {
        // Unity's index selection already includes the owner determinant in local space.
        return (batch.key.mesh() == null || !batch.key.mesh().instanceWinding())
                && (double) pose.scaleX() * pose.scaleY() * pose.scaleZ() < 0;
    }

    private static @Nullable MaterialPrimitiveFrame materialPrimitive(Batch batch) {
        return batch.jsonGpu != null ? null
                : batch.gpuSprite != null ? batch.gpuSprite.materialPrimitive()
                : batch.gpuRibbon != null ? batch.gpuRibbon.materialPrimitive()
                : batch.gpuMesh != null ? batch.gpuMesh.materialPrimitive() : LumenCollections.first(batch.parts).materialPrimitive();
    }

    private static void bindMeshScene(LumenRenderPass pass, MeshScenePrograms.Output output) {
        var buffer = output.transforms().buffer();
        pass.setUniform("NiagaraMeshSceneTransforms", new LumenGpuBufferSlice(buffer, 0, buffer.size()));
        pass.setUniform("NiagaraMeshSceneInfo", output.info());
    }

    private static final class DrawState {
        final LumenRenderPipeline pipeline;
        LumenRenderPipeline boundPipeline;
        final boolean extraBindings;
        final boolean gpu;
        final boolean dbufferLookup;
        final boolean storesTransmission;
        final Key key;
        final boolean dualSource;
        final SlabTreeLighting slabTreeLighting;
        final LegacyEnergy forwardEnergy;
        boolean motionPrewarmed;
        final Map<MotionKey, LumenRenderPipeline> motionPipelines = new HashMap<>();
        final Map<LumenDepthStencilState, LumenRenderPipeline> motionZeroOpaquePipelines = new HashMap<>();
        final Map<Boolean, LumenRenderPipeline> motionTranslucentLogPipelines = new HashMap<>();
        final Map<TranslucentStepKey, LumenRenderPipeline> motionTranslucentStepPipelines = new HashMap<>();
        private @Nullable LumenRenderPipeline naniteMotionPipeline;
        private record MotionKey(boolean translucent, boolean fromDepth, LumenCompareOp depthCompare,
                                 boolean writeDepth, int colorDepthCompare, boolean colorReplay) { }
        private record TranslucentStepKey(boolean hasVelocity, boolean fromDepth, LumenCompareOp depthCompare,
                                          boolean writeDepth, boolean indirectGuard) { }

        boolean reflectionEnergy() { return slabTreeLighting.reflection() || forwardEnergy.needsTable(); }

        LumenRenderPipeline naniteMotion(MotionShaderAdapter adapter, int index) {
            if (naniteMotionPipeline == null) {
                var set = adapter.naniteCoverage(pipeline);
                var result = MotionPipelineFactory.coverage(pipeline, set, LumenFx.id("pipeline/motion/nanite/" + index), null, true);
                if (!LumenGpu.getDevice().precompilePipeline(result, set.source()).isValid())
                    throw new MotionShaderContractException("Nanite velocity pipeline failed to compile: " + result.getLocation());
                naniteMotionPipeline = result;
            }
            return naniteMotionPipeline;
        }

        LumenRenderPipeline motionZeroOpaque(MotionShaderAdapter adapter, MaterialDefinition material,
                                        boolean opaqueDepthReplay, int index) {
            var depthState = motionDepthStencilState(material, opaqueDepthReplay);
            return motionZeroOpaquePipelines.computeIfAbsent(depthState, ignored -> {
                var set = adapter.zeroOpaqueCoverage(pipeline);
                var result = MotionPipelineFactory.zeroOpaqueCoverage(pipeline, set,
                        LumenFx.id("pipeline/motion/particle_zero/" + index), depthState);
                if (!LumenGpu.getDevice().precompilePipeline(result, set.source()).isValid())
                    throw new MotionShaderContractException("Particle zero-velocity pipeline failed to compile: " + result.getLocation());
                return result;
            });
        }

        LumenRenderPipeline motionTranslucentLog(MotionShaderAdapter adapter, boolean hasVelocity, int index) {
            return motionTranslucentLogPipelines.computeIfAbsent(hasVelocity, ignored -> {
                var set = adapter.translucentMotionLog(pipeline, hasVelocity);
                var extra = LumenBindGroupLayout.builder();
                TranslucentMotionLogLayout.addCaptureBindings(extra);
                if (hasVelocity) {
                    extra.withUniform("ParticleMotionView", LumenUniformType.UNIFORM_BUFFER);
                    if (!gpu && !extraBindings) {
                        extra.withUniform("NiagaraExtraInfo", LumenUniformType.UNIFORM_BUFFER)
                                .withUniform("NiagaraExtraData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT);
                    }
                }
                var result = MotionPipelineFactory.translucentMotionLog(pipeline, set,
                        LumenFx.id("pipeline/motion/particle_translucent_log/" + index), extra.build(), hasVelocity);
                if (!LumenGpu.getDevice().precompilePipeline(result, set.source()).isValid())
                    throw new MotionShaderContractException("Translucent motion log pipeline failed to compile: " + result.getLocation());
                return result;
            });
        }

        LumenRenderPipeline motionTranslucentStep(MotionShaderAdapter adapter, MaterialDefinition material,
                                             boolean hasVelocity, boolean writesDepth, boolean indirectGuard, int index) {
            var depthState = new LumenDepthStencilState(depthCompare(material.depth().compare()), writesDepth);
            var key = new TranslucentStepKey(hasVelocity, hasVelocity && material.velocityFromDepth(),
                    depthState.depthTest(), depthState.writeDepth(), indirectGuard);
            return motionTranslucentStepPipelines.computeIfAbsent(key, ignored -> {
                var set = adapter.translucentStepCapture(pipeline, key.fromDepth(), hasVelocity, indirectGuard);
                var extra = LumenBindGroupLayout.builder()
                        .withUniform(TranslucentMotionLogLayout.STEP_BASE_UNIFORM, LumenUniformType.UNIFORM_BUFFER);
                if (indirectGuard) {
                    extra.withUniform(TranslucentMotionLogLayout.STEP_INDIRECT_UNIFORM, LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT);
                }
                if (hasVelocity) {
                    extra.withUniform("ParticleMotionView", LumenUniformType.UNIFORM_BUFFER);
                    if (!gpu && !extraBindings) {
                        extra.withUniform("NiagaraExtraInfo", LumenUniformType.UNIFORM_BUFFER)
                                .withUniform("NiagaraExtraData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT);
                    }
                }
                var result = MotionPipelineFactory.translucentStepCapture(pipeline, set,
                        LumenFx.id("pipeline/motion/particle_translucent_step/" + index),
                        extra.build(), depthState, hasVelocity, indirectGuard);
                if (!LumenGpu.getDevice().precompilePipeline(result, set.source()).isValid())
                    throw new MotionShaderContractException("Translucent step motion pipeline failed to compile: " + result.getLocation());
                return result;
            });
        }

        LumenRenderPipeline motion(MotionShaderAdapter adapter, MaterialDefinition material, boolean opaqueDepthReplay,
                              boolean useColorDepthGuard, int index) {
            boolean translucent = material.blend() != MaterialDefinition.Blend.OPAQUE;
            var depthState = motionDepthStencilState(material, opaqueDepthReplay);
            boolean colorReplay = translucent && !useColorDepthGuard
                    && ParticleMotionPassPlan.usesTranslucentColorReplay(material);
            int colorDepthCompare = translucent && useColorDepthGuard
                    ? ParticleMotionPassPlan.colorDepthCompareCode(material.depth().compare())
                    : MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE;
            var key = new MotionKey(translucent, translucent && material.velocityFromDepth(),
                    depthState.depthTest(), depthState.writeDepth(), colorDepthCompare, colorReplay);
            return motionPipelines.computeIfAbsent(key, ignored -> {
                var set = adapter.particleCoverage(pipeline, key.fromDepth(), !translucent, colorDepthCompare, colorReplay);
                var extra = LumenBindGroupLayout.builder().withUniform("ParticleMotionView", LumenUniformType.UNIFORM_BUFFER);
                if (colorDepthCompare != MotionShaderAdapter.COLOR_DEPTH_COMPARE_NONE) {
                    extra.withSampler(MotionShaderAdapter.COLOR_DEPTH_SAMPLER);
                }
                if (!gpu && !extraBindings) extra.withUniform("NiagaraExtraInfo", LumenUniformType.UNIFORM_BUFFER)
                        .withUniform("NiagaraExtraData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT);
                var result = MotionPipelineFactory.coverage(pipeline, set,
                        LumenFx.id("pipeline/motion/particle/" + index), extra.build(), true, depthState, !translucent, colorReplay);
                if (!LumenGpu.getDevice().precompilePipeline(result, set.source()).isValid())
                    throw new MotionShaderContractException("Particle velocity pipeline failed to compile: " + result.getLocation());
                return result;
            });
        }

        DrawState(Key key, int index, MaterialVertexShaders vertexMaterials, boolean pointShadow, boolean customDepth, boolean nanite) {
            var material = key.material();
            this.key = key;
            boolean depthOnly = pointShadow || customDepth;
            slabTreeLighting = depthOnly ? SlabTreeLighting.NONE : material.slabTreeLighting();
            forwardEnergy = !depthOnly && material.usesForwardTranslucency()
                    ? material.forwardFeatures().legacyEnergy() : LegacyEnergy.NONE;
            dualSource = !depthOnly && !key.modulationOnly() && !key.gammaTarget()
                    && (material.blend() == MaterialDefinition.Blend.COLORED_TRANSMITTANCE
                        || material.blend() == MaterialDefinition.Blend.SOFT_ADDITIVE
                            && material.blendOp() == MaterialBlendOp.ADD
                            && material.fragmentShader().equals(UNITY_PARTICLE_SHADER)
                            && key.storesTransmission())
                    && ParticleDualSourceBlend.supported(LumenGpu.getDevice());
            gpu = key.gpuSprite() || key.gpuRibbon();
            dbufferLookup = key.dbufferLookup();
            storesTransmission = key.storesTransmission();
            extraBindings = !nanite && !gpu && (key.kind() == EffectMesh.Kind.MESH || (material.dynamicSlots() & 14) != 0
                    || key.kind() == EffectMesh.Kind.RIBBON && (material.ribbonParticleData()
                    || material.vertexMaterial() != null && material.vertexMaterial().vertexBasis()));
            var bindings = LumenBindGroupLayout.builder().withUniform("EffectFrame", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform("EffectView", LumenUniformType.UNIFORM_BUFFER);
            if (pointShadow && !nanite) bindings.withUniform("ParticlePointShadowClip", LumenUniformType.UNIFORM_BUFFER);
            if (material.instanceParameters()) bindings.withUniform("MaterialInstance", LumenUniformType.UNIFORM_BUFFER);
            for (String uniform : material.materialCollections()) bindings.withUniform(uniform, LumenUniformType.UNIFORM_BUFFER);
            if (key.gpuSprite()) bindings.withUniform("NiagaraParticleData", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform("NiagaraFloatData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT)
                    .withUniform("NiagaraHalfData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT)
                    .withUniform("NiagaraSortedIndices", LumenUniformType.TEXEL_BUFFER, key.meshSceneCulling() ? LumenGpuFormat.RGBA32_SINT : LumenGpuFormat.R32_SINT);
            else if (key.gpuRibbon()) bindings.withUniform("NiagaraRibbonData", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform("NiagaraFloatData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT)
                    .withUniform("NiagaraHalfData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT)
                    .withUniform("NiagaraRibbonSorted", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT)
                    .withUniform("NiagaraRibbonGroups", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT)
                    .withUniform("NiagaraRibbonPacked", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT)
                    .withUniform("NiagaraRibbonTangents", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT)
                    .withUniform("NiagaraRibbonIndirect", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT)
                    .withUniform("NiagaraRibbonSlice", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT);
            else if (!nanite && (key.kind() == EffectMesh.Kind.MESH || (material.dynamicSlots() & 14) != 0 || key.kind() == EffectMesh.Kind.RIBBON && (material.ribbonParticleData()
                    || material.vertexMaterial() != null && material.vertexMaterial().vertexBasis())))
                bindings.withUniform("NiagaraExtraInfo", LumenUniformType.UNIFORM_BUFFER)
                        .withUniform("NiagaraExtraData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT);
            for (String sampler : new TreeSet<>(material.samplers())) bindings.withSampler(sampler);
            SpecularProfileBindings.layout(bindings, !material.specularProfiles().isEmpty());
            if (material.adaptiveProfile()) bindings.withSampler("LfxSubsurfaceProfiles");
            if (reflectionEnergy()) bindings.withSampler(ParticleLightRenderer.GGX_REFLECTION_SAMPLER);
            if (slabTreeLighting.fuzz()) bindings.withSampler(ParticleLightRenderer.SHEEN_LTC_SAMPLER);
            MaterialVirtualTextureBindings.layout(bindings, material.virtualTextureReads(), material.virtualTextureFeedback());
            if (material.sceneDepth()) bindings.withSampler("SceneDepthSampler");
            if (material.sceneColor()) bindings.withSampler("LfxSceneColor");
            if ((material.customSceneTextures() & 1) != 0) bindings.withSampler("LfxMaterialCustomDepth");
            if ((material.customSceneTextures() & 2) != 0) bindings.withSampler("LfxMaterialCustomStencil");
            for (int slot = 0; slot < MATERIAL_DEFERRED_TEXTURES.length; slot++)
                if ((material.deferredSceneTextures() & 1 << slot) != 0) bindings.withSampler(MATERIAL_DEFERRED_SAMPLERS[slot]);
            if (material.materialView() != 0 || material.vertexMaterial() != null && material.vertexMaterial().firstPersonInputs() != 0)
                bindings.withUniform("MaterialView", LumenUniformType.UNIFORM_BUFFER);
            AtmosphereMaterialTextures.layout(bindings, material.materialView());
            if (material.vertexMaterial() != null && material.vertexMaterial().primitiveMatrices())
                bindings.withUniform("MaterialPrimitive", LumenUniformType.UNIFORM_BUFFER);
            if (dbufferLookup) for (var texture : DBufferTexture.ALL)
                if ((material.dbufferTextures() & texture.mask()) != 0) bindings.withSampler(texture.sampler());
            if (key.cutout()) bindings.withUniform("SpriteCutoutData", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform("SpriteCutoutUVs", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.RG32_FLOAT);
            if (!nanite && key.kind() == EffectMesh.Kind.MESH) bindings.withUniform("NiagaraMeshData", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform("NiagaraMeshInfo", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform("NiagaraMeshVertices", LumenUniformType.TEXEL_BUFFER, key.dynamicMesh() ? LumenGpuFormat.R32_UINT : LumenGpuFormat.RGBA32_FLOAT);
            if (key.meshScene()) bindings.withUniform("NiagaraMeshSceneInfo", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform("NiagaraMeshSceneTransforms", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.RGBA32_FLOAT);
            Optional<LumenBlendFunction> blend = authoredBlend(material.blend(), material.blendOp());
            if (key.storesTransmission() && material.blend() != MaterialDefinition.Blend.MODULATE
                    && material.blend() != MaterialDefinition.Blend.HOLDOUT && !dualSource) {
                var authored = blend.orElseThrow(() -> new IllegalArgumentException(
                        "Opaque material cannot be submitted as separate translucency"));
                blend = Optional.of(LumenTranslucencyComposer.toTransmittanceBlend(authored));
            }
            if (dualSource) blend = Optional.of(key.storesTransmission() ? ParticleDualSourceBlend.SEPARATE : ParticleDualSourceBlend.SCENE);
            if (key.modulationOnly()) blend = Optional.of(new LumenBlendFunction(LumenBlendFactor.DST_COLOR, LumenBlendFactor.ZERO));
            boolean additive = material.blend() == MaterialDefinition.Blend.ADD
                    || material.blend() == MaterialDefinition.Blend.ADDITIVE
                    || material.blend() == MaterialDefinition.Blend.SOFT_ADDITIVE;
            var builder = LumenRenderPipeline.builder(LumenRenderPipeline.GLOBALS_SNIPPET)
                    .withShaderDefine("LFX_KIND_SPRITE", key.kind() == EffectMesh.Kind.SPRITE ? 1 : 0)
                    .withShaderDefine("LFX_KIND_MESH", key.kind() == EffectMesh.Kind.MESH ? 1 : 0)
                    .withShaderDefine("LFX_KIND_RIBBON", key.kind() == EffectMesh.Kind.RIBBON ? 1 : 0)
                    .withShaderDefine("LFX_MATERIAL_INSTANCE", material.instanceParameters() ? 1 : 0)
                    .withShaderDefine("LFX_HAS_SAMPLER0", material.samplers().contains("Sampler0") ? 1 : 0)
                    .withShaderDefine("LFX_HAS_SAMPLER1", material.samplers().contains("Sampler1") ? 1 : 0)
                    .withShaderDefine("LFX_HAS_SAMPLER2", material.samplers().contains("Sampler2") ? 1 : 0)
                    .withShaderDefine("LFX_HAS_SAMPLER3", material.samplers().contains("Sampler3") ? 1 : 0);
            for (int i = 4; i < 16; i++) {
                if (material.samplers().contains("Sampler" + i)) builder.withShaderDefine("LFX_HAS_SAMPLER" + i, 1);
            }
            builder
                    .withShaderDefine("LFX_UNITY_PARTICLE_LIT", material.fragmentShader().equals(UNITY_PARTICLE_SHADER)
                            && material.vertexMaterial() != null
                            && material.vertexMaterial().vertexBasis()
                            && material.vertexMaterial().shader().equals(UNITY_PARTICLE_LIT_VERTEX) ? 1 : 0)
                    .withShaderDefine("LFX_NANITE_MATERIAL", nanite ? 1 : 0)
                    .withShaderDefine("LFX_VERTEX_MATERIAL", material.vertexMaterial() != null ? 1 : 0)
                    .withShaderDefine("LFX_SG_UV4_MASK", material.sgUv4Mask())
                    .withShaderDefine("LFX_MATERIAL_BASIS", material.vertexMaterial() != null && material.vertexMaterial().vertexBasis() ? 1 : 0)
                    .withShaderDefine("LFX_SPHERICAL_SPRITE_NORMALS", key.kind() == EffectMesh.Kind.SPRITE
                            && material.vertexMaterial() != null && material.vertexMaterial().sphericalParticleNormals() ? 1 : 0)
                    .withShaderDefine("LFX_APPLY_FOG", !depthOnly && material.fog().enabled() ? 1 : 0)
                    .withShaderDefine("LFX_TRANSLUCENCY_LIGHTING", !depthOnly && material.usesTranslucencyVolume() ? 1 : 0)
                    .withShaderDefine("LFX_TLV_VERTEX", depthOnly ? 0 : material.translucencyVolume().vertexMode())
                    .withShaderDefine("LFX_TLV_INDIRECT", !depthOnly && material.usesVolumeIndirect() ? 1 : 0)
                    .withShaderDefine("LFX_TLV_VLM", !depthOnly && material.usesVolumeIndirect()
                            && material.forwardFeatures().volumetricLightmap() ? 1 : 0)
                    .withShaderDefine("LFX_FORWARD_TRANSLUCENCY", !depthOnly && material.usesForwardTranslucency() ? 1 : 0)
                    .withShaderDefine("LFX_SURFACE_VOLUME_ENVIRONMENT", !depthOnly && material.usesSurfaceVolumeEnvironment() ? 1 : 0)
                    .withShaderDefine("LFX_FORWARD_RECT_LIGHTS", !depthOnly && material.forwardFeatures().rectLights() ? 1 : 0)
                    .withShaderDefine("LFX_FORWARD_VOLUMETRIC_LIGHTMAP", !depthOnly && material.forwardFeatures().volumetricLightmap() ? 1 : 0)
                    .withShaderDefine("LFX_FORWARD_SKY_REFLECTION", !depthOnly && material.forwardFeatures().skyReflection() ? 1 : 0)
                    .withShaderDefine("LFX_FORWARD_PREINTEGRATED_GF", !depthOnly && material.forwardFeatures().preintegratedGf() ? 1 : 0)
                    .withShaderDefine("LFX_FORWARD_SKY_BLEND", !depthOnly && material.forwardFeatures().skyBlend() ? 1 : 0)
                    .withShaderDefine("LFX_FORWARD_LOCAL_CAPTURES", !depthOnly && material.forwardFeatures().localCaptures() ? 1 : 0)
                    .withShaderDefine("LFX_FORWARD_BLEND_LOCAL_CAPTURES", material.singleLocalCapture() ? 0 : 1)
                    .withShaderDefine("LFX_FORCE_FORWARD_SKY_BLEND", !depthOnly && material.forwardFeatures().forceSkyBlend() ? 1 : 0)
                    .withShaderDefine("LFX_PIXEL_FOG", material.fog().perPixel() ? 1 : 0)
                    .withShaderDefine("LFX_LINEAR_TARGET", key.linearTarget() ? 1 : 0)
                    .withShaderDefine("LFX_EXPONENTIAL_FOG", material.fogKind() != FogKind.HOST ? 1 : 0)
                    .withShaderDefine("LFX_VOLUMETRIC_FOG", material.fogKind() == FogKind.VOLUMETRIC ? 1 : 0)
                    .withShaderDefine("LFX_EXTRA_MATERIAL", (material.dynamicSlots() & 14) != 0 ? 1 : 0)
                    .withShaderDefine("LFX_MESH_SCENE", key.meshScene() ? 1 : 0)
                    .withShaderDefine("LFX_DYNAMIC_MESH", key.dynamicMesh() ? 1 : 0)
                    .withShaderDefine("LFX_MESH_SCENE_CULLING", key.meshSceneCulling() ? 1 : 0)
                    .withShaderDefine("LFX_RIBBON_PARTICLE_DATA", material.ribbonParticleData() ? 1 : 0)
                    .withShaderDefine("LFX_SCENE_DEPTH", material.sceneDepth() ? 1 : 0)
                    .withShaderDefine("LFX_SCENE_COLOR", material.sceneColor() ? 1 : 0)
                    .withShaderDefine("LFX_CUSTOM_SCENE_TEXTURES", material.customSceneTextures())
                    .withShaderDefine("LFX_DEFERRED_SCENE_TEXTURES", material.deferredSceneTextures())
                    .withShaderDefine("LFX_DBUFFER_LOOKUP_MASK", material.dbufferTextures())
                    .withShaderDefine("LFX_DBUFFER_LOOKUP_ACTIVE", dbufferLookup ? 1 : 0)
                    .withShaderDefine("LFX_RECEIVES_DECALS", key.receivesDecals() && material.receivesDecals() ? 1 : 0)
                    .withShaderDefine("LFX_MACRO_UV", material.macroUV() ? 1 : 0)
                    .withShaderDefine("LFX_DEPTH_PROJECTION", material.depthProjection() ? 1 : 0)
                    .withShaderDefine("LFX_SPRITE_CUTOUT", key.cutout() ? 1 : 0)
                    .withShaderDefine("LFX_PARTICLE_POINT_SHADOW", pointShadow ? 1 : 0)
                    .withShaderDefine("LFX_PARTICLE_CUSTOM_DEPTH", customDepth ? 1 : 0)
                    .withShaderDefine("LFX_SUBSTRATE_DUAL_SOURCE", dualSource ? 1 : 0)
                    .withShaderDefine("LFX_SUBSTRATE_MODULATION_ONLY", key.modulationOnly() ? 1 : 0)
                    .withShaderDefine("LFX_PARTICLE_GAMMA_TARGET", key.gammaTarget() ? 1 : 0)
                    .withShaderDefine("LFX_UNITY_PARTICLE_MULTIPLY", material.fragmentShader().equals(UNITY_PARTICLE_SHADER)
                            && material.blend() == MaterialDefinition.Blend.MODULATE ? 1 : 0)
                    .withShaderDefine("LFX_FOG_BLEND", additive ? 1
                            : material.blend() == MaterialDefinition.Blend.PREMULTIPLIED || material.blend() == MaterialDefinition.Blend.HOLDOUT ? 2 : 0)
                    .withBindGroupLayout(LumenBindGroupLayout.MATRICES_PROJECTION).withBindGroupLayout(bindings.build())
                    .withLocation(LumenFx.id((nanite ? "pipeline/nanite_material_" : pointShadow ? "pipeline/point_shadow_particle_"
                            : customDepth ? "pipeline/custom_depth_particle_base_" : "pipeline/effect_") + index))
                    .withVertexShader(LumenFx.id(nanite ? "post/fullscreen" : key.gpuRibbon() ? "core/niagara_gpu_ribbon" : key.gpuSprite()
                            ? key.kind() == EffectMesh.Kind.MESH ? "core/niagara_gpu_mesh" : "core/niagara_gpu_sprite"
                            : key.kind() == EffectMesh.Kind.SPRITE ? "core/instance_sprite"
                            : key.kind() == EffectMesh.Kind.MESH ? "core/instance_mesh" : "core/instance_ribbon"))
                    .withFragmentShader(material.fragmentShader())
                    .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).withCull(!nanite && !pointShadow && material.cull() && !key.disableCull())
                    .withDepthStencilState(depthOnly ? new LumenDepthStencilState(LumenCompareOp.GREATER_THAN_OR_EQUAL, true)
                            : nanite ? new LumenDepthStencilState(depthCompare(material.depth().compare()),
                                    material.blend() == MaterialDefinition.Blend.OPAQUE && material.depth().write()
                                            && material.depth().compare() != MaterialDepth.Compare.DISABLED
                                            && material.depth().compare() != MaterialDepth.Compare.NEVER)
                            : new LumenDepthStencilState(depthCompare(material.depth().compare()),
                                    !key.modulationOnly() && material.depth().write()
                                            && material.depth().compare() != MaterialDepth.Compare.DISABLED
                                            && material.depth().compare() != MaterialDepth.Compare.NEVER))
                    .withColorTargetState(new LumenColorTargetState(depthOnly ? Optional.empty() : blend, key.format(),
                            depthOnly ? 0 : key.modulationOnly() || material.blend() == MaterialDefinition.Blend.MODULATE
                                    || material.hdr() && additive ? 7 : 15));
            if (key.gammaTarget()) builder.withColorTargetState(1,
                    new LumenColorTargetState(Optional.empty(), GammaParticleBlendTargets.COVERAGE_FORMAT, 1));
            if (nanite) builder.withBindGroupLayout(NaniteMaterialGeometry.LAYOUT);
            if (!nanite && !key.gpuSprite() && !key.gpuRibbon()) builder.withVertexBinding(0,
                    key.kind() == EffectMesh.Kind.SPRITE ? SPRITES : key.kind() == EffectMesh.Kind.MESH ? MESHES : RIBBONS);
            if (!depthOnly && material.fog().enabled()) {
                if (material.fogKind() == FogKind.VOLUMETRIC)
                    builder.withBindGroupLayout(LumenBindGroupLayout.builder().withUniform("ExponentialFog", LumenUniformType.UNIFORM_BUFFER)
                            .withUniform("FogVolume", LumenUniformType.UNIFORM_BUFFER).withSampler("FogVolumeSampler").build());
                else if (material.fogKind() == FogKind.EXPONENTIAL)
                    builder.withBindGroupLayout(LumenBindGroupLayout.builder().withUniform("ExponentialFog", LumenUniformType.UNIFORM_BUFFER).build());
                else builder.withBindGroupLayout(LumenBindGroupLayout.FOG);
            }
            if (material.usesAerialPerspective()) {
                builder.withShaderDefine(AerialPerspectiveBinding.DEFINE, 1);
                builder.withBindGroupLayout(AerialPerspectiveBinding.layout());
            }
            if (!depthOnly && material.usesTranslucencyVolume()) {
                var volumeBindings = LumenBindGroupLayout.builder();
                TranslucencyLightingVolume.addBindings(volumeBindings, material.samplesTranslucencyPerPixel());
                if (material.usesVolumeIndirect())
                    SceneIndirectDiffuse.layout(volumeBindings, material.forwardFeatures().volumetricLightmap());
                builder.withBindGroupLayout(volumeBindings.build());
            }
            if (!depthOnly && material.usesForwardTranslucency()) {
                if (material.forwardFeatures().clearCoatBottomNormal())
                    builder.withShaderDefine("LFX_CLEAR_COAT_BOTTOM_NORMAL");
                if (material.forwardFeatures().roughDiffuse())
                    builder.withShaderDefine("LFX_LEGACY_ROUGH_DIFFUSE", 1);
                var forwardBindings = LumenBindGroupLayout.builder();
                ForwardTranslucentLights.layout(forwardBindings, material.forwardFeatures(), material.singleLocalCapture());
                if (material.usesForwardAtmosphere()) {
                    builder.withShaderDefine(ForwardAtmosphereTransmittanceBinding.SHADER_DEFINE, 1);
                    ForwardAtmosphereTransmittanceBinding.layout(forwardBindings);
                }
                builder.withBindGroupLayout(forwardBindings.build());
            } else if (!depthOnly && material.usesSurfaceVolumeEnvironment()) {
                var surfaceBindings = LumenBindGroupLayout.builder();
                SurfaceTranslucencyEnvironment.layout(surfaceBindings, material.forwardFeatures(), material.singleLocalCapture());
                builder.withBindGroupLayout(surfaceBindings.build());
            }
            if (!nanite && material.vertexMaterial() != null) {
                var base = LumenFx.id(key.gpuRibbon() ? "core/niagara_gpu_ribbon" : key.gpuSprite()
                        ? key.kind() == EffectMesh.Kind.MESH ? "core/niagara_gpu_mesh" : "core/niagara_gpu_sprite"
                        : key.kind() == EffectMesh.Kind.SPRITE ? "core/instance_sprite"
                        : key.kind() == EffectMesh.Kind.MESH ? "core/instance_mesh" : "core/instance_ribbon");
                builder.withVertexShader(vertexMaterials.create(base, material.vertexMaterial().shader()));
            }
            SpecularProfileBindings.define(builder, material.specularProfiles());
            ToonProfileBindings.define(builder, material.toonProfiles());
            for (int slot = 0; slot < material.slabSubsurfaceProfiles().size(); slot++) {
                int profileIndex = VfxEngine.INSTANCE.subsurfaceProfileIndex(material.slabSubsurfaceProfiles().get(slot));
                builder.withShaderDefine("LFX_SLAB_SUBSURFACE_PROFILE_" + slot, profileIndex);
            }
            if (reflectionEnergy()) builder.withShaderDefine("LFX_REFLECTION_ENERGY");
            if (slabTreeLighting.reflection()) {
                builder.withShaderDefine("LFX_SUBSTRATE_CONSERVATION", slabTreeLighting.conserve() ? 1 : 0)
                        .withShaderDefine("LFX_SUBSTRATE_PRESERVATION", slabTreeLighting.preserve() ? 1 : 0);
            }
            if (forwardEnergy.enabled()) builder.withShaderDefine("LFX_LEGACY_ENERGY", 1)
                    .withShaderDefine("LFX_LEGACY_ENERGY_CONSERVE", forwardEnergy.conserve() ? 1 : 0)
                    .withShaderDefine("LFX_LEGACY_ENERGY_PRESERVE", forwardEnergy.preserve() ? 1 : 0);
            if (slabTreeLighting.fuzz()) builder.withShaderDefine("LFX_SUBSTRATE_TREE_FUZZ");
            if (material.adaptiveProfile()) builder.withShaderDefine("LFX_SUBSTRATE_ADAPTIVE_PROFILE", 1);
            pipeline = builder.build();
            boundPipeline = pipeline;
            if (!nanite && material.vertexMaterial() != null && !LumenGpu.getDevice().precompilePipeline(pipeline, vertexMaterials).isValid())
                throw new IllegalStateException("Material vertex pipeline failed to compile: " + pipeline.getLocation());
        }
    }

    private static LumenCompareOp depthCompare(MaterialDepth.Compare compare) {
        return switch (compare) {
            case DISABLED, ALWAYS -> LumenCompareOp.ALWAYS_PASS;
            case NEVER -> LumenCompareOp.NEVER_PASS;
            case LESS -> LumenCompareOp.GREATER_THAN;
            case EQUAL -> LumenCompareOp.EQUAL;
            case LESS_EQUAL -> LumenCompareOp.GREATER_THAN_OR_EQUAL;
            case GREATER -> LumenCompareOp.LESS_THAN;
            case NOT_EQUAL -> LumenCompareOp.NOT_EQUAL;
            case GREATER_EQUAL -> LumenCompareOp.LESS_THAN_OR_EQUAL;
        };
    }

    public void prepareStaticMeshResidency(long resourceGeneration, Collection<StaticMeshGeometry> lods) {
        requireClientThread();
        if (lods.isEmpty()) return;
        selectGeneration(resourceGeneration);
        staticMeshes.prepare(LumenGpu.getDevice().createCommandEncoder(), lods, meshTexelLimit());
    }

    private void selectGeneration(long resourceGeneration) {
        Object device = LumenGpu.getDevice().nativeHandle();
        if (generation == resourceGeneration && generationDevice == device) return;
        close();
        generation = resourceGeneration;
        generationDevice = device;
    }

    private long meshTexelLimit() {
        if (maximumMeshTexels == 0) {
            try (var runtime = ComputeRuntime.create(LumenGpu.getDevice())) {
                maximumMeshTexels = Math.min(runtime.maxTexelBufferElements(),
                        LumenGpu.getDevice().getDeviceInfo().limits().maxMemoryAllocationSize() / 16);
            }
        }
        return maximumMeshTexels;
    }

    private static void requireClientThread() {
        if (!Minecraft.getInstance().isSameThread()) throw new IllegalStateException("VFX uploads require the client thread");
    }
    /** Package-private sibling classes on the cold Niagara/material draw path. */
    public static List<Class<?>> packagePrewarmClasses() {
        return List.of(NiagaraMaterialExtras.class, VertexStreamRing.class);
    }

    @Override public void close() { releaseBuffers(); }
    public void expirePointShadows(double time) { requireClientThread(); pointFunctions.expireShadows(time); }
    public Map<ScenePointLight, VolumeShadow> volumeShadows() { return pointFunctions.volumeShadows(); }
    public void removePointShadow(long identity) { requireClientThread(); pointFunctions.removeShadow(identity); }
    public void resetPointShadowCache() { requireClientThread(); pointFunctions.resetShadowCache(); }
    private DrawState resolveDrawState(MaterialDefinition material, EffectMesh.Kind kind, LumenGpuFormat format,
                                       boolean linearTarget, boolean storesTransmission, boolean gpuSprite, boolean gpuRibbon,
                                       boolean disableCull, boolean cutout, boolean dbufferLookup, boolean receivesDecals,
                                       boolean meshScene, boolean meshSceneCulling, boolean dynamicMesh,
                                       Features forwardFeatures, boolean hasAerialPerspective) {
        var probe = probeFastStateKey.set(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon,
                disableCull, cutout, dbufferLookup, receivesDecals, meshScene, meshSceneCulling, dynamicMesh,
                forwardFeatures, hasAerialPerspective);
        DrawState cached = fastStates.get(probe);
        if (cached != null) return cached;
        var stateKey = new Key(material, kind, format, linearTarget, storesTransmission, gpuSprite, gpuRibbon,
                disableCull, cutout, dbufferLookup, receivesDecals, meshScene, meshSceneCulling, dynamicMesh,
                forwardFeatures, hasAerialPerspective);
        boolean missed = NiagaraRuntimeProfiler.ENABLED
                && !prewarming && !states.containsKey(stateKey);
        long missStart = missed ? System.nanoTime() : 0L;
        DrawState resolved = states.computeIfAbsent(stateKey, this::createState);
        if (missed) {
            NiagaraRuntimeProfiler.recordEvent(
                    "EffectGpuRenderer.pipelineMiss", material.sourceObject(),
                    "kind=" + kind + ",fmt=" + format + ",lin=" + linearTarget + ",trans=" + storesTransmission
                            + ",gpuS=" + gpuSprite + ",gpuR=" + gpuRibbon + ",cull=" + disableCull
                            + ",cut=" + cutout + ",ms=" + meshScene + ",msc=" + meshSceneCulling,
                    System.nanoTime() - missStart, false);
        }
        fastStates.put(probe.copy(), resolved);
        return resolved;
    }

    /**
     * Exact pixel-order-preserving O(N) DAG batch coalescing after {@link #DRAW_ORDER} sorting:
     * projects each CPU batch's camera-relative 3D AABB to an NDC screen rect and matches each
     * coalesceable batch against the most recent state-identical emitted batch via an O(1) identity-keyed
     * lookup table. A batch {@code B} merges into that earlier batch {@code A} if and only if every
     * intervening batch {@code C} in the same pass either commutes with {@code B} (both pure additive)
     * or has a strictly disjoint screen-space AABB (zero overlapping pixels), guaranteeing 100%
     * pixel-identical alpha blending while collapsing thousands of interleaved per-emitter draws
     * into minimal instanced GPU draws in linear time.
     */
    static List<List<EffectMesh>> coalesceForTest(List<EffectMesh> meshes, @Nullable Matrix4f viewProj) {
        var list = new ArrayList<Batch>(meshes.size());
        for (EffectMesh mesh : meshes) {
            var batch = new Batch(mesh.key());
            batch.add(mesh);
            list.add(batch);
        }
        list.sort(DRAW_ORDER);
        var out = new ArrayList<Batch>(list.size());
        var lastIndex = new Object2IntOpenHashMap<CoalesceKey>();
        coalesceBatchList(list, viewProj, out, lastIndex, new CoalesceKey(), createPassBuckets(), createPassBuckets());
        var grouped = new ArrayList<List<EffectMesh>>(out.size());
        for (Batch b : out) grouped.add(List.copyOf(b.parts));
        return grouped;
    }

    private void coalesceSortedBatches(boolean depthOnlyPass, @Nullable Matrix4f viewProj) {
        int n = drawing.size();
        if (n <= 1 || depthOnlyPass) return;

        coalesceBatchList(drawing, viewProj, coalescedDrawing, coalesceLastIndex, probeCoalesceKey,
                coalescePassAll, coalescePassBlockers);
        if (coalescedDrawing.size() < n) {
            drawing.clear();
            drawing.addAll(coalescedDrawing);
        }
        coalescedDrawing.clear();
        coalesceLastIndex.clear();
        for (int p = 0; p < COALESCE_PASS_BUCKETS; p++) {
            coalescePassAll[p].clear();
            coalescePassBlockers[p].clear();
        }
    }

    private static void coalesceBatchList(List<Batch> sorted, @Nullable Matrix4f viewProj, List<Batch> out,
                                          Object2IntOpenHashMap<CoalesceKey> lastIndexByKey, CoalesceKey probeKey,
                                          IntArrayList[] passAll, IntArrayList[] passBlockers) {
        out.clear();
        lastIndexByKey.clear();
        lastIndexByKey.defaultReturnValue(-1);
        for (int p = 0; p < COALESCE_PASS_BUCKETS; p++) {
            passAll[p].clear();
            passBlockers[p].clear();
        }
        for (int i = 0, n = sorted.size(); i < n; i++) {
            Batch b = sorted.get(i);
            b.commutativeAdditive = isCommutativeAdditiveCpuBatch(b);
            projectBatchScreenRect(b, viewProj);
            var bMat = b.key.material();
            int bucket = bMat.blend() == MaterialDefinition.Blend.OPAQUE ? 0 : 1 + bMat.translucencyPass().ordinal();
            boolean coalesceable = populateCoalesceKey(probeKey, b);
            boolean merged = false;
            if (coalesceable) {
                int lastIdx = lastIndexByKey.getInt(probeKey);
                if (lastIdx >= 0) {
                    IntArrayList candidates = b.commutativeAdditive ? passBlockers[bucket] : passAll[bucket];
                    boolean blocked = false;
                    for (int k = candidates.size() - 1; k >= 0; k--) {
                        int j = candidates.getInt(k);
                        if (j <= lastIdx) break;
                        if (overlapsScreen(b, out.get(j))) {
                            blocked = true;
                            break;
                        }
                    }
                    if (!blocked) {
                        Batch target = out.get(lastIdx);
                        target.parts.addAll(b.parts);
                        target.bytes = Math.addExact(target.bytes, b.bytes);
                        target.instances = Math.addExact(target.instances, b.instances);
                        if (b.screenFull) {
                            target.screenFull = true;
                        } else if (!target.screenFull) {
                            if (b.screenMinX < target.screenMinX) target.screenMinX = b.screenMinX;
                            if (b.screenMinY < target.screenMinY) target.screenMinY = b.screenMinY;
                            if (b.screenMaxX > target.screenMaxX) target.screenMaxX = b.screenMaxX;
                            if (b.screenMaxY > target.screenMaxY) target.screenMaxY = b.screenMaxY;
                        }
                        merged = true;
                    }
                }
            }
            if (!merged) {
                int idx = out.size();
                out.add(b);
                passAll[bucket].add(idx);
                if (!b.commutativeAdditive) passBlockers[bucket].add(idx);
                if (coalesceable) lastIndexByKey.put(probeKey.copy(), idx);
            }
        }
    }

    private static boolean overlapsScreen(Batch a, Batch b) {
        return a.screenFull || b.screenFull
                || !(a.screenMaxX < b.screenMinX || a.screenMinX > b.screenMaxX
                || a.screenMaxY < b.screenMinY || a.screenMinY > b.screenMaxY);
    }

    private static boolean populateCoalesceKey(CoalesceKey out, Batch batch) {
        if (batch.jsonGpu != null || batch.gpuSprite != null || batch.gpuRibbon != null || batch.gpuMesh != null) return false;
        if (batch.parts.isEmpty()) return false;
        var part = LumenCollections.first(batch.parts);
        if (batch.key.kind() == EffectMesh.Kind.MESH) {
            if (batch.key.mesh() == null || batch.needsMeshScene() || part.emitterScene() != null
                    || !batch.key.mesh().instanceWinding()) {
                return false;
            }
        }
        var material = batch.key.material();
        if (material.macroUV()
                || material.usesForwardTranslucency()
                || material.translucencyVolume() == MaterialDefinition.TranslucencyVolume.SURFACE_VOLUME) return false;
        var vertex = material.vertexMaterial();
        if (vertex != null && vertex.primitiveMatrices()) return false;
        if (batch.state != null && batch.state.key.material().singleLocalCapture()) return false;
        out.set(batch.state, batch.key, batch.materialParameters, batch.firstPerson(), batch.orderedMultiply(), part, batch.unityInstanceId);
        return true;
    }

    private static void projectBatchScreenRect(Batch batch, @Nullable Matrix4f vp) {
        if (vp == null || !batch.hasBounds || batch.jsonGpu != null || batch.gpuSprite != null || batch.gpuRibbon != null || batch.gpuMesh != null
                || batch.key.kind() == EffectMesh.Kind.MESH) {
            batch.screenFull = true;
            return;
        }
        var mat = batch.key.material();
        if (mat.vertexMaterial() != null || mat.sceneColor() || mat.sceneDepth() || mat.macroUV() || batch.firstPerson()
                || mat.depth().write() && mat.depth().compare() != MaterialDepth.Compare.DISABLED
                && mat.depth().compare() != MaterialDepth.Compare.NEVER) {
            batch.screenFull = true;
            return;
        }
        float m00 = vp.m00(), m01 = vp.m01(), m03 = vp.m03();
        float m10 = vp.m10(), m11 = vp.m11(), m13 = vp.m13();
        float m20 = vp.m20(), m21 = vp.m21(), m23 = vp.m23();
        float m30 = vp.m30(), m31 = vp.m31(), m33 = vp.m33();
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY;
        for (int c = 0; c < 8; c++) {
            float x = (c & 1) == 0 ? batch.minX : batch.maxX;
            float y = (c & 2) == 0 ? batch.minY : batch.maxY;
            float z = (c & 4) == 0 ? batch.minZ : batch.maxZ;
            float cw = m03 * x + m13 * y + m23 * z + m33;
            if (cw <= 1e-4f) {
                batch.screenFull = true;
                return;
            }
            float invW = 1.0f / cw;
            float nx = (m00 * x + m10 * y + m20 * z + m30) * invW;
            float ny = (m01 * x + m11 * y + m21 * z + m31) * invW;
            if (nx < minX) minX = nx;
            if (ny < minY) minY = ny;
            if (nx > maxX) maxX = nx;
            if (ny > maxY) maxY = ny;
        }
        // Small 2-pixel NDC safety margin against subpixel rasterization / AA edge overlap.
        batch.screenMinX = minX - 0.004f;
        batch.screenMinY = minY - 0.004f;
        batch.screenMaxX = maxX + 0.004f;
        batch.screenMaxY = maxY + 0.004f;
        batch.screenFull = false;
    }

    private static boolean isCommutativeAdditiveCpuBatch(Batch batch) {
        if (batch.jsonGpu != null || batch.gpuSprite != null || batch.gpuRibbon != null || batch.gpuMesh != null) return false;
        if (batch.key.kind() == EffectMesh.Kind.MESH || batch.parts.isEmpty()) return false;
        var material = batch.key.material();
        var blend = material.blend();
        if (blend != MaterialDefinition.Blend.ADD && blend != MaterialDefinition.Blend.ADDITIVE) return false;
        if (material.blendOp() != MaterialBlendOp.ADD) return false;
        if (material.depth().write() && material.depth().compare() != MaterialDepth.Compare.DISABLED
                && material.depth().compare() != MaterialDepth.Compare.NEVER) return false;
        if (material.sceneColor() || material.sceneDepth() || material.macroUV()
                || material.usesForwardTranslucency()
                || material.translucencyVolume() == MaterialDefinition.TranslucencyVolume.SURFACE_VOLUME) return false;
        if (batch.firstPerson() || batch.orderedMultiply()) return false;
        var vertex = material.vertexMaterial();
        if (vertex != null && vertex.primitiveMatrices()) return false;
        if (LumenCollections.first(batch.parts).materialPrimitive() != null) return false;
        if (batch.state != null && batch.state.key.material().singleLocalCapture()) return false;
        return !material.writesVelocity();
    }

    public void releaseBuffers() {
        requireClientThread();
        releaseEpoch++;
        linkedParticlePipelines.clear();
        states.clear(); fastStates.clear(); precompiledPipelines.clear(); frameUniformSlots.clear(); uniqueUniformBatches.clear(); coalescedDrawing.clear(); coalesceLastIndex.clear();
        for (int p = 0; p < COALESCE_PASS_BUCKETS; p++) { coalescePassAll[p].clear(); coalescePassBlockers[p].clear(); }
        naniteStates.clear(); naniteProgrammable.clear(); batches.clear(); uniqueBatchPool.clear(); uniqueBatchPoolUsed = 0; drawing.clear(); fogUniforms.clear();
        vertexMaterials.clear();
        if (motionShaders != null) motionShaders.clear();
        motionShaders = null; motionUniforms = null; motionHistoryValid = false;
        if (opaqueMotionDepthView != null) { opaqueMotionDepthView.close(); opaqueMotionDepthView = null; }
        if (opaqueMotionDepthTexture != null) { opaqueMotionDepthTexture.close(); opaqueMotionDepthTexture = null; }
        frameMotionRealTime = frameMotionEngineTime = Double.NaN;
        frameMotionProjectionKnown = false;
        frameMotionMatricesKnown = false;
        frameMotionFirstPersonKnown = false;
        cutouts.values().forEach(SpriteCutoutBuffers::close);
        cutouts.clear();
        staticMeshes.close();
        lights.close();
        translucencyLighting.close();
        translucencyLightingSample = null;
        vertexTranslucencyIndirect = null;
        forwardTranslucency.close();
        surfaceTranslucencyEnvironment = null;
        aerialPerspective = null;
        directionalShadows.close();
        volumeDirectionalShadows.close();
        forwardTranslucencySample = null;
        materialReflectionEnergy = null;
        subsurfaceScattering.close();
        deferredSkyLighting.clear();
        directionalParticleLighting.clear();
        localReflections.close();
        opaqueParticleSurfaces.close();
        adaptiveParticleReplays.clear();
        particleDecalDepth.close();
        sceneHasDecals = false;
        shadowPipelines.clear();
        customDepthPipelines.clear();
        sceneDepthDefaults.close();
        materialCustomDepth = materialCustomStencil = null;
        if (blackMaterialScene != null) { blackMaterialScene.close(); blackMaterialScene = null; }
        if (whiteMaterialScene != null) { whiteMaterialScene.close(); whiteMaterialScene = null; }
        Arrays.fill(materialDeferred, null);
        if (shadowSceneTexture != null) { shadowSceneTexture.close(); shadowSceneTexture = null; }
        pointFunctions.close();
        decals.close();
        nativeDecalMaterials.close();
        shaderpackDecalColors.clear();
        gammaBlendTargets.close();
        maximumMeshTexels = 0;
        sceneDepth.close();
        isolatedSceneColor.close();
        materialViewUniforms = null;
        materialExtras.close();
        vertexStreamRing.close();
        prewarmedGeneration = Long.MIN_VALUE;
        prewarmedDevice = null;
    }
}
