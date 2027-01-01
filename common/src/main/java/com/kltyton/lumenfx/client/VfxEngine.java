package com.kltyton.lumenfx.client;

import com.kltyton.lumenfx.client.render.compute.RenderUploadBatch;
import com.kltyton.lumenfx.client.render.niagara.splat.NiagaraGaussianSplatRenderer;
import com.kltyton.lumenfx.client.resource.PrewarmPriorityRegistry;

import com.kltyton.lumenfx.client.component.mesh.StaticMeshComponentDraw;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentControl;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentControl.Pooling;

import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField;
import com.kltyton.lumenfx.api.client.physics.AuthoredPhysicsFieldComponent;
import com.kltyton.lumenfx.client.scene.physics.MinecraftChaosBridge;
import com.kltyton.lumenfx.client.scene.physics.MinecraftPhysicsFieldBridge;
import com.kltyton.lumenfx.client.scene.physics.NiagaraPhysicsFieldWorlds;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop;
import com.kltyton.lumenfx.client.scene.water.MinecraftWaterSceneBridge;
import com.kltyton.lumenfx.client.scene.water.NiagaraWaterWorlds;
import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import com.kltyton.lumenfx.client.scene.physics.NiagaraChaosWorlds;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene;
import com.kltyton.lumenfx.api.client.physics.NiagaraChaosScene.EventDemand;
import com.kltyton.lumenfx.api.client.groom.NiagaraGroomAsset;
import com.kltyton.lumenfx.api.client.water.NiagaraWaterScene;

import com.kltyton.lumenfx.client.resource.shader.PreparedVolumeMaterial;
import com.kltyton.lumenfx.api.client.parameter.NiagaraRuntimeVirtualTexture.Feedback;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTextureDefinition.Volume;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePageRenderer;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTextureMaterialPass;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTextureVolume;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTextureDefinition.StreamingMips;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePlacement;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePlacement.SceneProfile;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePrimitive;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePrimitive.Bounds;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePrimitive.Registration;
import com.kltyton.lumenfx.api.client.parameter.NiagaraStreamingVirtualTexture;
import com.kltyton.lumenfx.effect.HighlightMapping;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.client.render.texture.virtual.MaterialVirtualTextureBindings;
import com.kltyton.lumenfx.client.render.texture.MaterialTextureBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeVolume;
import com.kltyton.lumenfx.client.render.scene.atmosphere.AtmosphereMaterialLighting;
import com.kltyton.lumenfx.client.resource.texture.virtual.VirtualTextureResources;

import com.kltyton.lumenfx.api.client.parameter.NiagaraPlatforms;
import com.kltyton.lumenfx.effect.niagara.scalability.NiagaraPlatformEnvironment;
import com.kltyton.lumenfx.effect.niagara.scalability.NiagaraPlatformEnvironment.TranslucentSortPolicy;
import com.kltyton.lumenfx.client.render.niagara.gpu.scene.NiagaraWorldDistanceField;
import com.kltyton.lumenfx.client.render.niagara.gpu.scene.NiagaraSceneGBuffer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;

import com.kltyton.lumenfx.api.client.parameter.NiagaraParameterCollections;
import com.kltyton.lumenfx.client.material.collection.MaterialCollectionWorlds;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.NiagaraCollectionSources;
import com.kltyton.lumenfx.client.simulation.niagara.parameter.NiagaraCollectionWorlds;
import com.kltyton.lumenfx.effect.niagara.parameter.NiagaraCollectionBinding;
import com.kltyton.lumenfx.client.render.scene.material.MaterialCollectionUniforms;
import com.kltyton.lumenfx.client.render.scene.material.OpaqueSceneColor;
import com.kltyton.lumenfx.effect.EmitterDefinition;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.UnityParticleCollisionEvent;
import com.kltyton.lumenfx.api.client.NiagaraCacheCapture;
import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.EffectGpuRenderer;
import com.kltyton.lumenfx.client.render.EffectMeshBuilder;
import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.gpu.LumenGpuTexturePool;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuDrawBatch;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuSimulationEngine;
import com.kltyton.lumenfx.client.render.ribbon.NiagaraCpuRibbonCompute;
import com.kltyton.lumenfx.client.render.mesh.nanite.NaniteInstanceCollector;
import com.kltyton.lumenfx.client.render.mesh.nanite.NaniteWorldRenderer;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.client.render.depth.ParticleCustomDepthRenderer;
import com.kltyton.lumenfx.client.render.light.shadow.PointShadowSceneRenderer.ParticleCasters;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowRenderer;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.ParticlePointShadowRenderer;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.ParticleShadowGeometry.CpuSource;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.ParticleShadowGeometry.GpuSource;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.PointShadowParticleView;
import com.kltyton.lumenfx.client.render.scene.view.SourceViewLod;
import com.kltyton.lumenfx.client.concurrent.VfxFrameExecutor;
import com.kltyton.lumenfx.client.component.lifecycle.ComponentWorlds;
import com.kltyton.lumenfx.client.playback.EffectTeardown;
import com.kltyton.lumenfx.client.playback.WorldEffectPlayback;
import com.kltyton.lumenfx.client.compat.interop.ReplaySources;
import com.kltyton.lumenfx.client.playback.ReplayTimeline;
import com.kltyton.lumenfx.client.playback.WorldEffectPlayback.FrameEffect;
import com.kltyton.lumenfx.client.playback.WorldEffectPlayback.Scope;
import com.kltyton.lumenfx.client.simulation.EffectInstance;
import com.kltyton.lumenfx.client.simulation.niagara.NativeVectorMath;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.render.light.scene.SceneDirectionalLight;
import com.kltyton.lumenfx.effect.render.material.PrimitiveCustomData;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.NiagaraTickBehavior.ComponentTickGroup;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.client.resource.texture.EffectTexture;
import com.kltyton.lumenfx.client.resource.texture.EffectTextures;
import com.kltyton.lumenfx.client.resource.texture.EffectSamplerFactory;
import com.kltyton.lumenfx.client.resource.texture.TextureMetadata;
import com.kltyton.lumenfx.client.resource.texture.target.RenderTargetTexture;
import com.kltyton.lumenfx.client.resource.shader.PreparedShadingEnergyShaders;
import com.kltyton.lumenfx.client.resource.texture.subsurface.SubsurfaceProfiles;
import com.kltyton.lumenfx.client.resource.texture.specular.SpecularProfiles;
import com.kltyton.lumenfx.client.resource.texture.toon.ToonProfiles;
import com.kltyton.lumenfx.client.render.light.subsurface.LegacySubsurfaceScattering;
import com.kltyton.lumenfx.client.render.fog.FogIntegration;
import com.kltyton.lumenfx.client.resource.shader.PreparedFogIntegration;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraDrawShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraStatelessShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraNaniteShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraGaussianSplatShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNaniteVertexMaterial;
import com.kltyton.lumenfx.client.resource.shader.PreparedNaniteMaterials;
import com.kltyton.lumenfx.client.render.niagara.stateless.NiagaraStatelessDataCache;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraSortShaders;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraIdShaders;
import com.kltyton.lumenfx.client.render.texture.target.TextureMipPrograms;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuPrograms;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuBatchDispatcher;
import com.kltyton.lumenfx.client.render.niagara.debug.NiagaraDebugLineRenderer;
import com.kltyton.lumenfx.client.render.niagara.debug.NiagaraGpuDebugLines;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteCollector;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteFrame;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuSpriteSorting;
import com.kltyton.lumenfx.client.render.diagnostic.PipelinePrewarmTrace;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuMeshSorting;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraCpuSpriteCompute;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuMeshCollector;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuMeshFrame;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuRibbonFrame;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuView;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraSceneInputs;
import com.kltyton.lumenfx.client.render.niagara.gpu.splat.NiagaraCpuSplatCollector;
import com.kltyton.lumenfx.client.render.niagara.splat.NiagaraGaussianSplatDraw;
import com.kltyton.lumenfx.client.render.scene.capture.NiagaraManagedSceneCaptures;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraCameraFrame;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraTickClock;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraWorldSystemSimulation;
import com.kltyton.lumenfx.client.simulation.niagara.component.NiagaraComponentPool;
import com.kltyton.lumenfx.client.simulation.niagara.material.NiagaraMaterialObjects;
import com.kltyton.lumenfx.client.simulation.niagara.scalability.NiagaraScalabilityManager;
import com.kltyton.lumenfx.client.simulation.niagara.scalability.NiagaraScalabilityManager.CullingMode;
import com.kltyton.lumenfx.client.simulation.niagara.scalability.NiagaraScalabilityView;
import com.kltyton.lumenfx.client.simulation.niagara.scalability.NiagaraFxBudget;
import com.kltyton.lumenfx.client.render.niagara.visibility.NiagaraRenderVisibility;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.export.NiagaraParticleExportCallbacks;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.channel.NiagaraDataChannelWorlds;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.mesh.NiagaraStaticMeshWorlds;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.mesh.NiagaraSkeletalMeshWorlds;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshStreaming;
import com.kltyton.lumenfx.client.resource.mesh.SkeletalMeshStreaming;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.debug.NiagaraCpuDebugLines;
import com.kltyton.lumenfx.client.render.niagara.gpu.channel.NiagaraGpuDataChannelWorlds;
import com.kltyton.lumenfx.client.render.niagara.gpu.channel.NiagaraGpuDataChannelReadbacks;
import com.kltyton.lumenfx.effect.niagara.channel.NiagaraDataChannelDefinition.Channel;
import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import com.kltyton.lumenfx.api.client.parameter.DynamicMaterialValues.OfflineFont;
import com.kltyton.lumenfx.api.client.parameter.TextureParameter;
import com.kltyton.lumenfx.client.audio.MinecraftNiagaraAudio;
import com.kltyton.lumenfx.client.audio.analysis.NiagaraAudioBusAnalysis;
import com.kltyton.lumenfx.api.client.NiagaraAudioBuses;
import com.kltyton.lumenfx.client.render.niagara.gpu.export.NiagaraGpuParticleExportReadbacks;
import com.kltyton.lumenfx.client.render.niagara.gpu.cache.NiagaraGpuCacheReadbacks;
import com.kltyton.lumenfx.client.render.volume.NiagaraVolumeInstance;
import com.kltyton.lumenfx.client.render.volume.NiagaraVolumeRenderer;
import com.kltyton.lumenfx.effect.render.fog.VolumetricFog;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Function;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import com.kltyton.lumenfx.client.render.compute.GlKernelPrewarm;
import java.util.stream.Stream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Camera;
import net.minecraft.client.multiplayer.ClientLevel;
import com.kltyton.lumenfx.host.LumenCameraState;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;

import com.kltyton.lumenfx.api.client.VfxCameraShakes;
import com.kltyton.lumenfx.api.client.VfxComponents;
import com.kltyton.lumenfx.api.client.VfxPostProcesses;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.client.keyframe.KeyframeEffectManager;
import com.kltyton.lumenfx.client.render.frame.VfxExtractedFrame;
import com.kltyton.lumenfx.client.render.frame.VfxFrameExtractor;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuEligibility;
import com.kltyton.lumenfx.client.render.light.scene.DeferredSkyLighting;
import com.kltyton.lumenfx.client.render.light.scene.SceneIndirectDiffuse;
import com.kltyton.lumenfx.client.render.mesh.CpuMeshSceneCollector;
import com.kltyton.lumenfx.client.render.mesh.CpuMeshSceneInput;
import com.kltyton.lumenfx.client.render.mesh.MeshView;
import com.kltyton.lumenfx.client.render.mesh.scene.MeshScenePrograms;
import com.kltyton.lumenfx.client.render.mesh.scene.MeshSceneView;
import com.kltyton.lumenfx.client.render.motion.MotionHistory;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuDataBuffer;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuRibbonDraw;
import com.kltyton.lumenfx.client.render.niagara.gpu.mesh.NiagaraGpuSkeletalMeshBindings;
import com.kltyton.lumenfx.client.render.oit.LumenOitCoordinator;
import com.kltyton.lumenfx.client.render.temporal.geometry.ParticleMotionView;
import com.kltyton.lumenfx.client.resource.EffectLoadFailureNotifier;
import com.kltyton.lumenfx.client.resource.shader.PreparedNiagaraMeshSceneShaders;
import com.kltyton.lumenfx.client.scene.world.MinecraftWorldGeometryCache;
import com.kltyton.lumenfx.client.simulation.budget.LumenGlobalFxBudget;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimePrewarm;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler;
import com.kltyton.lumenfx.effect.render.TranslucencyPass;
import com.kltyton.lumenfx.effect.render.component.ComponentRendererSettings;
import com.kltyton.lumenfx.effect.render.decal.ParticleDecal;
import com.kltyton.lumenfx.effect.render.light.ParticleLight;
import com.kltyton.lumenfx.effect.render.light.scene.SceneIndirectLighting;
import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
import com.kltyton.lumenfx.effect.render.mesh.MeshRendererSettings;
import com.kltyton.lumenfx.effect.render.mesh.SkeletalMeshAsset;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.memory.LumenGpuResourcePool;
import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.host.LumenMcCompat;
import java.nio.ByteOrder;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import net.minecraft.util.Util;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FogType;
import org.joml.Vector4f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
public final class VfxEngine {
    private static final int GPU_VIEWLESS_FRAME_LIMIT = 3;
    private static final int UNBOUNDED_CACHE_STEPS_PER_FRAME = 64;
    private static final int SCENE_VELOCITY_READER = 32;
    private static final int SUBSURFACE_HISTORY = 1024;
    private static final int OPAQUE_MATERIAL_LIGHTING = 2048;
    private static final int CAP_NANITE_PREVIOUS_VIEW = 1 << 16;
    private static final int CAP_UNITY_CAMERA_VELOCITY = 1 << 17;
    private static final int CAP_HAS_RIBBON = 1 << 18;
    private static final int CAP_NEEDS_MESH_VIEW = 1 << 19;
    private static final int CAP_READS_OPAQUE_SCENE_COLOR = 1 << 20;
    private static final int CAP_TRANSLUCENCY_VOLUME = 1 << 21;
    private static final int CAP_FORWARD_TRANSLUCENCY = 1 << 22;
    private static final int CAP_LIT_VOLUME_FOG = 1 << 23;
    private static final int CAP_GAMMA_BLENDING = 1 << 24;
    private static final int CAP_SCENE_COLOR = 1 << 25;
    private static final int NATIVE_OPAQUE_SCENE = 7 | NiagaraGpuBatchDispatcher.READ_CAPTURED_GBUFFER
            | NiagaraGpuBatchDispatcher.READ_PARTIAL_DEPTH | NiagaraGpuBatchDispatcher.READ_CUSTOM_DEPTH
            | NiagaraGpuBatchDispatcher.READ_SCENE_DEPTH | NiagaraGpuBatchDispatcher.READ_SCREEN_SPACE_AO
            | NiagaraGpuBatchDispatcher.POST_OPAQUE_SCENE | SCENE_VELOCITY_READER
            | SUBSURFACE_HISTORY | OPAQUE_MATERIAL_LIGHTING;
    private static final int LINEAR_SCENE_CAPABILITIES = NATIVE_OPAQUE_SCENE | CAP_GAMMA_BLENDING | CAP_SCENE_COLOR;
    public static final VfxEngine INSTANCE = new VfxEngine();
    private static final Logger LOGGER = LoggerFactory.getLogger(VfxEngine.class);
    private volatile Map<Identifier, String> rejectedEffects = Map.of();
    private final Set<Identifier> warnedRejectedEffects = ConcurrentHashMap.newKeySet();
    private record Pending(Scope scope, EffectHandle handle, Identifier effect, EffectDefinition definition,
                           long seed, long sequence) { }
    private record Resources(long generation, Map<Identifier, EffectDefinition> definitions,
                             Map<EffectDefinition, RenderSettings> particleViews,
                             Map<Identifier, EffectTexture> textures, PreparedFogIntegration fogIntegration,
                             Map<Identifier, PreparedNiagaraShaders> niagaraShaders, PreparedNiagaraDrawShaders niagaraDrawShaders,
                             PreparedNiagaraSortShaders niagaraSortShaders, PreparedNiagaraIdShaders niagaraIdShaders,
                             PreparedNiagaraMeshSceneShaders meshSceneShaders,
                             PreparedNiagaraStatelessShaders statelessShaders,
                             PreparedNiagaraNaniteShaders naniteShaders,
                             @Nullable PreparedNiagaraGaussianSplatShaders gaussianSplatShaders,
                             PreparedNaniteMaterials naniteMaterials,
                             Map<Identifier, RenderTargetTexture> textureTargets, @Nullable TextureMipPrograms textureMipPrograms,
                             VirtualTextureResources virtualTextures, @Nullable PreparedShadingEnergyShaders shadingEnergyShaders,
                             SubsurfaceProfiles subsurfaceProfiles, SpecularProfiles specularProfiles, ToonProfiles toonProfiles) { }
    public record ReplacedTextures(Map<Identifier, EffectTexture> images, Map<Identifier, RenderTargetTexture> targets,
                                   @Nullable TextureMipPrograms mipPrograms) {
        public ReplacedTextures(Map<Identifier, EffectTexture> images, Map<Identifier, RenderTargetTexture> targets) {
            this(images, targets, null);
        }
    }
    public static final class PreparedReload implements AutoCloseable {
        private final Map<Identifier, EffectDefinition> definitions;
        private final NiagaraCollectionWorlds.Catalog collectionCatalog;
        private final Map<EffectDefinition, RenderSettings> particleViews;
        private final PreparedFogIntegration fogIntegration;
        private final Map<Identifier, PreparedNiagaraShaders> niagaraShaders;
        private final PreparedNiagaraDrawShaders niagaraDrawShaders;
        private final PreparedNiagaraSortShaders niagaraSortShaders;
        private final PreparedNiagaraIdShaders niagaraIdShaders;
        private final PreparedNiagaraMeshSceneShaders meshSceneShaders;
        private final PreparedNiagaraStatelessShaders statelessShaders;
        private final PreparedNiagaraNaniteShaders naniteShaders;
        private final @Nullable PreparedNiagaraGaussianSplatShaders gaussianSplatShaders;
        private final PreparedNaniteMaterials naniteMaterials;
        private MeshScenePrograms meshScenePrograms;
        private NaniteInstanceCollector naniteInstances;
        private NaniteWorldRenderer naniteRenderer;
        private FogIntegration volumeIntegrator;
        private NiagaraGpuPrograms niagaraPrograms;
        private final ReloadOwnership textures = new ReloadOwnership();
        private boolean published;
        private boolean closed;
        private PreparedReload(Map<Identifier, EffectDefinition> definitions, Map<EffectDefinition, RenderSettings> particleViews,
                                PreparedFogIntegration fogIntegration, Map<Identifier, PreparedNiagaraShaders> niagaraShaders,
                                PreparedNiagaraDrawShaders niagaraDrawShaders, PreparedNiagaraSortShaders niagaraSortShaders,
                                PreparedNiagaraIdShaders niagaraIdShaders,
                                PreparedNiagaraMeshSceneShaders meshSceneShaders,
                                PreparedNiagaraStatelessShaders statelessShaders, PreparedNiagaraNaniteShaders naniteShaders,
                                @Nullable PreparedNiagaraGaussianSplatShaders gaussianSplatShaders,
                                PreparedNaniteMaterials naniteMaterials, @Nullable GlKernelPrewarm prewarmed) {
            this.definitions = definitions;
            List<NiagaraCollectionBinding> collectionBindings = new ArrayList<>();
            for (EffectDefinition effect : definitions.values()) {
                var niagara = effect.niagara();
                if (niagara != null) collectionBindings.addAll(NiagaraCollectionSources.bindings(niagara));
            }
            collectionCatalog = NiagaraCollectionWorlds.prepare(collectionBindings);
            this.particleViews = particleViews;
            this.fogIntegration = fogIntegration;
            this.niagaraShaders = Map.copyOf(niagaraShaders);
            this.niagaraDrawShaders = niagaraDrawShaders;
            this.niagaraSortShaders = niagaraSortShaders;
            this.niagaraIdShaders = niagaraIdShaders;
            this.meshSceneShaders = meshSceneShaders;
            this.statelessShaders = statelessShaders;
            this.naniteShaders = naniteShaders;
            this.gaussianSplatShaders = gaussianSplatShaders;
            this.naniteMaterials = naniteMaterials;
            try {
                if (fogIntegration != null)
                    volumeIntegrator = new FogIntegration(fogIntegration);
                boolean needsCompute = !niagaraShaders.isEmpty() || meshSceneShaders != null || naniteShaders != null
                        || gaussianSplatShaders != null || definitions.values().stream().filter(effect -> effect.niagara() != null)
                                .flatMap(effect -> effect.niagara().emitters().stream())
                                .anyMatch(emitter -> emitter.simulation() instanceof NiagaraDefinition.StatelessSimulation stateless
                                        && stateless.target().equals("GPUComputeSim"));
                boolean cpuSortCompute = niagaraDrawShaders != null && niagaraSortShaders != null && niagaraIdShaders != null
                        && ComputeRuntime.supportsStorageBufferKernels(LumenGpu.getDevice())
                        && (NiagaraGpuSpriteSorting.hasCpuSpriteWork(definitions.values())
                                || NiagaraGpuMeshSorting.hasCpuMeshWork(definitions.values()));
                if (niagaraDrawShaders != null && (needsCompute || cpuSortCompute))
                    niagaraPrograms = new NiagaraGpuPrograms(niagaraShaders, niagaraDrawShaders, niagaraSortShaders, niagaraIdShaders,
                            statelessShaders, gaussianSplatShaders, prewarmed);
                if (meshSceneShaders != null) meshScenePrograms = new MeshScenePrograms(meshSceneShaders);
                if (naniteShaders != null) {
                    var runtime = Objects.requireNonNull(niagaraPrograms).runtime();
                    naniteInstances = new NaniteInstanceCollector(runtime, naniteShaders);
                    naniteRenderer = new NaniteWorldRenderer(runtime, naniteShaders, this.naniteMaterials);
                }
            } catch (RuntimeException | Error error) {
                try { close(); }
                catch (RuntimeException | Error cleanup) {
                    if (cleanup != error) error.addSuppressed(cleanup);
                }
                throw error;
            }
        }

        /** GPU program ownership moves earlier than the texture snapshot. */
        public boolean texturesInstalled() { return textures.installed(); }

        @Override public void close() {
            if (closed) return;
            closed = true;
            try (var cleanup = new EffectTeardown()) {
                if (!published) {
                    if (volumeIntegrator != null) cleanup.run(volumeIntegrator::close);
                    if (meshScenePrograms != null) cleanup.run(meshScenePrograms::close);
                    if (naniteRenderer != null) cleanup.run(naniteRenderer::close);
                    if (naniteInstances != null) cleanup.run(naniteInstances::close);
                    if (niagaraPrograms != null) cleanup.run(niagaraPrograms::close);
                }
            } finally {
                volumeIntegrator = null;
                niagaraPrograms = null;
                meshScenePrograms = null;
                naniteInstances = null;
                naniteRenderer = null;
            }
        }
    }
    public record CameraProjection(boolean initialized, float horizontalScale, float nearClipCm, int width, int height,
                                   @Nullable Matrix4fc matrix) {
        public CameraProjection(boolean initialized, float horizontalScale, float nearClipCm, int width, int height) {
            this(initialized, horizontalScale, nearClipCm, width, height, null);
        }
    }
    private record FrameClock(long generation, ClientLevel level, double sampledTime, double time,
                              double engineTime, double realTime, float delta, float realDelta) {
        FrameInput input(Vec3 position, Quaternionf rotation, @Nullable CameraProjection cameraProjection) {
            return new FrameInput(generation, level, position, rotation.x(), rotation.y(), rotation.z(), rotation.w(),
                    time, engineTime, realTime, delta, realDelta, cameraProjection);
        }
    }
    private record HostSimulationFrame(FrameClock clock, Set<EffectInstance> simulated, long activationBoundary) { }
    private record EarlyGpuFrame(FrameInput input, long renderFrame, List<EffectInstance> submitted) { }

    public record FrameInput(long generation, ClientLevel level, Vec3 camera, float qx, float qy, float qz, float qw,
                             double time, double engineTime, double realTime, float delta, float realDelta,
                             @Nullable CameraProjection cameraProjection) {
        public FrameInput(long generation, ClientLevel level, Vec3 camera, float qx, float qy, float qz, float qw,
                          double time, double engineTime, double realTime, float delta, float realDelta) {
            this(generation, level, camera, qx, qy, qz, qw, time, engineTime, realTime, delta, realDelta, null);
        }

        public FrameInput(long generation, ClientLevel level, Vec3 camera, float qx, float qy, float qz, float qw,
                          double time, float delta) {
            this(generation, level, camera, qx, qy, qz, qw, time, time, time, delta, delta);
        }
    }

    private record PostOpaqueWork(EffectInstance instance, boolean finishHost) { }
    private record PostOpaqueFrame(List<PostOpaqueWork> work, NiagaraGpuView.Frame view, NiagaraGpuView.@Nullable Frame previousView,
                                   @Nullable MeshView meshView, float ribbonLodDistanceFactor,
                                   boolean lowLatency) { }

    /** Owns the old and current simulation results until the native rendering phases have consumed them. */
    public static final class PreparedFrame implements AutoCloseable {
        private final VfxEngine owner;
        private final FrameInput input;
        private final EffectFrame frame;
        private final List<NaniteInstanceCollector.Prepared> naniteInstances;
        private List<NaniteInstanceCollector.Prepared> lateNaniteInstances = List.of();
        private final NiagaraSceneInputs sceneInputs;
        private @Nullable NiagaraSceneInputs preparedSceneInputs;
        private final @Nullable PostOpaqueFrame postOpaque;
        private boolean niagaraVisibilitySubmitted;
        private @Nullable EffectFrame lateTranslucency;
        private final NiagaraGpuView.@Nullable Frame gpuView;
        private final long gpuViewCut;
        private final long asyncTraceFrame;
        private final long naniteFrameSequence;
        private final List<EffectInstance> instances;
        private final List<CpuSource> cpuShadowCasters;
        private final List<StaticMeshComponentDraw> componentShadowCasters;
        private final List<GpuSource> gpuShadowCasters;
        private final List<NiagaraGaussianSplatDraw> cpuSplatDraws;
        private final boolean paused;
        private final @Nullable NiagaraStatelessDataCache statelessData;
        private final long statelessFrame;
        private final int materialTextureFrame;
        private boolean closed;

        private PreparedFrame(VfxEngine owner, FrameInput input, EffectFrame frame, List<EffectInstance> instances,
                              @Nullable NiagaraStatelessDataCache statelessData, long statelessFrame,
                              List<CpuSource> cpuShadowCasters, List<StaticMeshComponentDraw> componentShadowCasters,
                              @Nullable List<GpuSource> gpuShadowCasters,
                              List<NiagaraGaussianSplatDraw> cpuSplatDraws,
                              NiagaraSceneInputs sceneInputs, @Nullable PostOpaqueFrame postOpaque,
                              NiagaraGpuView.@Nullable Frame gpuView, List<NaniteInstanceCollector.Prepared> naniteInstances,
                              long naniteFrameSequence) {
            this.owner = owner; this.input = input; this.frame = frame;
            this.sceneInputs = sceneInputs;
            this.postOpaque = postOpaque;
            this.gpuView = gpuView;
            this.naniteInstances = new ArrayList<>(naniteInstances);
            this.naniteFrameSequence = naniteFrameSequence;
            gpuViewCut = WorldHdrCapture.INSTANCE.cameraCutVersion();
            asyncTraceFrame = WorldHdrCapture.INSTANCE.renderFrameSequence();
            this.instances = List.copyOf(instances);
            this.cpuShadowCasters = List.copyOf(cpuShadowCasters);
            this.componentShadowCasters = List.copyOf(componentShadowCasters);
            this.gpuShadowCasters = gpuShadowCasters == null ? List.of() : List.copyOf(gpuShadowCasters);
            this.cpuSplatDraws = List.copyOf(cpuSplatDraws);
            paused = Minecraft.getInstance().isPaused();
            materialTextureFrame = paused ? owner.materialTextureFrame : ++owner.materialTextureFrame;
            this.statelessData = statelessData;
            this.statelessFrame = statelessFrame;
        }

        public boolean needsSceneColor() { return frame.needsSceneColor() || lateTranslucency != null && lateTranslucency.needsSceneColor(); }

        public List<NaniteInstanceCollector.Prepared> naniteInstances() {
            if (closed) throw new IllegalStateException("Nanite instances belong to a finished view");
            var result = new ArrayList<>(naniteInstances);
            result.addAll(lateNaniteInstances);
            return List.copyOf(result);
        }

        public void finish() {
            if (closed) return;
            if (postOpaque != null && lateTranslucency == null)
                throw new IllegalStateException("Cannot finish a Niagara view before its PostOpaque simulation");
            closed = true;
            try {
                instances.forEach(instance -> instance.finishRenderFrame(paused));
                NiagaraManagedSceneCaptures.INSTANCE.renderPending(input.level());
                if (frame.motionView() != null) owner.particleMotionView.commit(frame.motionView(), paused);
                if (gpuView != null && !paused) {
                    owner.previousGpuView = gpuView;
                    owner.gpuViewLevel = input.level();
                    owner.gpuViewCutVersion = gpuViewCut;
                }
            } finally {
                naniteInstances.clear();
                lateNaniteInstances = List.of();
                try { retirePreparedInstances(instances, false); }
                finally { if (statelessData != null) statelessData.finishFrame(statelessFrame); }
            }
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            try {
                if (owner.niagaraPrograms != null)
                    owner.niagaraPrograms.abortAsyncTraceRenderFrame(input.level(), asyncTraceFrame);
                if (frame.motionView() != null) owner.particleMotionView.reset();
                if (gpuView != null) owner.previousGpuView = null;
            } finally {
                naniteInstances.clear();
                lateNaniteInstances = List.of();
                try { retirePreparedInstances(instances, true); }
                finally { if (statelessData != null) statelessData.abortFrame(statelessFrame); }
            }
        }

    }

    private static void retirePreparedInstances(List<EffectInstance> instances, boolean abandoned) {
        Throwable failure = null;
        for (var instance : instances) {
            if (abandoned) try { instance.abandonPreparedGpuFrame(); }
            catch (RuntimeException | Error error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
            try { instance.releasePreviousGpuRenderData(); }
            catch (RuntimeException | Error error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
            try { instance.retirePreparedFrame(); }
            catch (RuntimeException | Error error) {
                if (failure == null) failure = error;
                else if (failure != error) failure.addSuppressed(error);
            }
        }
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof Error error) throw error;
    }
    private NiagaraMaterialObjects dynamicMaterialObjects = new NiagaraMaterialObjects();
    private volatile Resources resources = new Resources(0, Map.of(), Map.of(), Map.of(), null, Map.of(),
            null, null, null, null, null, null, null, PreparedNaniteMaterials.EMPTY, Map.of(), null, new VirtualTextureResources(Map.of()), null,
            SubsurfaceProfiles.EMPTY, SpecularProfiles.EMPTY, ToonProfiles.EMPTY);
    private final ConcurrentLinkedQueue<Pending> pending = new ConcurrentLinkedQueue<>();
    private StaticMeshStreaming meshStreaming = new StaticMeshStreaming();
    private SkeletalMeshStreaming skeletalMeshStreaming = new SkeletalMeshStreaming();
    private final ConcurrentLinkedQueue<Long> retiredPointLights = new ConcurrentLinkedQueue<>();
    private final WorldEffectPlayback playback = new WorldEffectPlayback();
    private final EffectGpuRenderer renderer = new EffectGpuRenderer();
    private final JsonGpuSimulationEngine jsonGpuEngine = new JsonGpuSimulationEngine();
    private final JsonGpuSimulationEngine.SubmissionList frameJsonGpuSubmissions = new JsonGpuSimulationEngine.SubmissionList(jsonGpuEngine);
    private volatile boolean jsonGpuPrewarmPending = true;
    private CompletableFuture<Void> materialReload = CompletableFuture.completedFuture(null);
    private volatile boolean renderPipelinesPrewarmPending = true;
    private final CopyOnWriteArrayList<Runnable> prewarmHooks =
            new CopyOnWriteArrayList<>();
    private long prewarmedNiagaraDefinitionGeneration = -1L;
    private volatile boolean niagaraExecutionPrewarmed;
    private long lastBudgetFrameSequence = Long.MIN_VALUE;
    private long distanceFieldNeedGeneration = -1L;
    private @Nullable NiagaraPlatformEnvironment distanceFieldNeedPlatform;
    private boolean resourcesNeedGlobalDistanceField;
    private final ParticlePointShadowRenderer particleShadows = new ParticlePointShadowRenderer();
    private final ParticleCustomDepthRenderer particleCustomDepth = new ParticleCustomDepthRenderer();
    private int materialTextureFrame;
    private long naniteFrameSequence;
    private final NiagaraDebugLineRenderer debugLineRenderer = new NiagaraDebugLineRenderer();
    private @Nullable NiagaraGaussianSplatRenderer gaussianSplatRenderer;
    private final NiagaraVolumeRenderer volumeRenderer = new NiagaraVolumeRenderer();
    private final VfxFrameExecutor workers = VfxFrameExecutor.INSTANCE;
    private final NiagaraWorldDistanceField worldDistanceField = new NiagaraWorldDistanceField();
    private @Nullable ComputeVolume neutralAerialPerspective;
    private final NiagaraSceneGBuffer niagaraSceneGBuffer = new NiagaraSceneGBuffer();
    private final OpaqueSceneColor opaqueSceneColor = new OpaqueSceneColor();
    private final EffectMeshBuilder[] builders;
    private final ParticleMotionView particleMotionView =
            new ParticleMotionView();
    private final List<EffectInstance> frameInstances = new ArrayList<>();
    private final NiagaraWorldSystemSimulation worldSystemSimulation = new NiagaraWorldSystemSimulation();
    private final NiagaraScalabilityManager niagaraScalability = new NiagaraScalabilityManager();
    private final NiagaraComponentPool componentPool = new NiagaraComponentPool();
    private final NiagaraRenderVisibility niagaraRenderVisibility = new NiagaraRenderVisibility();
    private final NiagaraFxBudget niagaraFxBudget = new NiagaraFxBudget();
    private final List<EffectInstance.EmitterFrame> frameEmitters = new ArrayList<>();
    private final List<EffectMesh> frameMeshes = new ArrayList<>();
    private final List<ParticleLight> frameLights = new ArrayList<>();
    private final List<ScenePointLight> framePointLights = new ArrayList<>();
    private final List<SceneDirectionalLight> frameDirectionalLights = new ArrayList<>();
    private final List<ParticleDecal> frameDecals = new ArrayList<>();
    private final List<NiagaraVolumeInstance> frameVolumes = new ArrayList<>();
    private final List<NiagaraGpuSpriteCollector.Task> frameGpuTasks = new ArrayList<>();
    private final List<NiagaraGpuMeshCollector.Task> frameGpuMeshTasks = new ArrayList<>();
    private final List<CpuMeshSceneInput> frameCpuMeshSources = new ArrayList<>();
    private final List<NiagaraCpuRibbonCompute.Source> frameCpuRibbonSources = new ArrayList<>();
    private final List<NiagaraCpuSpriteCompute.Source> frameCpuSpriteSources = new ArrayList<>();
    private final List<NiagaraCpuSplatCollector.Source> frameCpuSplatSources = new ArrayList<>();
    private final List<EffectInstance> frameLate = new ArrayList<>();
    private final List<EffectInstance> frameOrdinary = new ArrayList<>();
    private final List<EffectInstance> frameSeeking = new ArrayList<>();
    private final List<EffectInstance> frameStepping = new ArrayList<>();
    private final List<EffectInstance> frameDispatchBatch = new ArrayList<>();
    private final List<StaticMeshComponentDraw> frameComponentMeshes = new ArrayList<>();
    private final List<StaticMeshComponentDraw> frameComponentShadowCasters = new ArrayList<>();
    private final List<CpuSource> frameCpuShadowCasters = new ArrayList<>();
    private final List<GpuSource> frameGpuShadowCasters = new ArrayList<>();
    private final List<NiagaraGpuRibbonFrame> frameGpuRibbons = new ArrayList<>();
    private final List<NaniteInstanceCollector.Prepared> frameNanitePrepared = new ArrayList<>();
    private final Set<EffectInstance> frameDeferredGpu = new LinkedHashSet<>();
    private final Map<EffectInstance, NiagaraCacheCapture> frameManualCaptures = new LinkedHashMap<>();
    private final List<NiagaraGpuSpriteCollector.Task> framePostOpaqueSpriteTasks = new ArrayList<>();
    private final List<NiagaraGpuMeshCollector.Task> framePostOpaqueMeshTasks = new ArrayList<>();
    private final List<NaniteInstanceCollector.GpuInput> frameNaniteTasks = new ArrayList<>();
    private final List<NiagaraGaussianSplatDraw> frameSplatDraws = new ArrayList<>();
    private final List<NiagaraGpuDebugLines.Frame> frameDebugLines = new ArrayList<>();
    private final List<NiagaraCpuDebugLines.Snapshot> frameCpuDebugLines = new ArrayList<>();
    private final List<Object> frameSplatKeys = new ArrayList<>();
    private final Matrix4f scratchProjection = new Matrix4f();
    private final Quaternionf scratchOrientation = new Quaternionf();
    private long capabilityGeneration = Long.MIN_VALUE;
    private @Nullable NiagaraPlatformEnvironment capabilityPlatform;
    private final IdentityHashMap<EffectDefinition, Integer> definitionCapabilities = new IdentityHashMap<>();
    private @Nullable Scope activeScope;
    private final AtomicLong pendingSequence = new AtomicLong();
    private long sceneRegistrationBoundary = Long.MAX_VALUE;
    private final ReplayTimeline replayTimeline = new ReplayTimeline();
    private long lastReplayBoundary;
    private ClientLevel clockLevel;
    private double simulationTime;
    private double gameClockStart;
    private long realClockStart;
    private long realClockLast;
    private @Nullable HostSimulationFrame hostSimulationFrame;
    private @Nullable FrameInput extractedHostInput;
    private @Nullable EarlyGpuFrame earlyGpuFrame;
    private boolean renderResourcesReleased;
    private NiagaraGpuPrograms niagaraPrograms;
    private NaniteInstanceCollector naniteInstances;
    private NaniteWorldRenderer naniteRenderer;
    private MeshScenePrograms meshScenePrograms;
    private NiagaraGpuSpriteCollector gpuSpriteCollector;
    private NiagaraGpuMeshCollector gpuMeshCollector;
    private NiagaraGpuSpriteCollector postOpaqueSprites;
    private NiagaraGpuMeshCollector postOpaqueMeshes;
    private CpuMeshSceneCollector cpuMeshCollector;
    private @Nullable NiagaraCpuRibbonCompute cpuRibbonCompute;
    private @Nullable NiagaraCpuSpriteCompute cpuSpriteCompute;
    private @Nullable NiagaraCpuSplatCollector cpuSplatCollector;
    private NiagaraGpuView.Frame previousGpuView;
    private ClientLevel gpuViewLevel;
    private long gpuViewCutVersion = Long.MIN_VALUE;
    private int queuedGpuFrames;
    private volatile @Nullable BiConsumer<ClientLevel, UnityParticleCollisionEvent.ForceImpact> unityColliderForceConsumer;

    private VfxEngine() {
        builders = new EffectMeshBuilder[workers.maximumWorkers()];
        for (int i = 0; i < builders.length; i++) builders[i] = new EffectMeshBuilder(i);
    }

    public boolean hasEffect(Identifier id) {
        if (id == null) return false;
        return resources.definitions().containsKey(id);
    }

    public EffectHandle spawn(ClientLevel level, Identifier id, Vec3 position, long seed) {
        return createEffect(level, id, position, seed, false, Pooling.None);
    }

    public EffectHandle createNiagaraComponent(ClientLevel level, Identifier id, Vec3 position, long seed) {
        return createNiagaraComponent(level, id, position, seed, Pooling.None);
    }

    public EffectHandle createNiagaraComponent(ClientLevel level, Identifier id, Vec3 position, long seed, Pooling pooling) {
        return createEffect(level, id, position, seed, true, pooling);
    }

    public void recordRejectedEffects(List<EffectLoadFailureNotifier.Failure> failures) {
        warnedRejectedEffects.clear();
        if (failures == null || failures.isEmpty()) {
            rejectedEffects = Map.of();
            return;
        }
        Map<Identifier, String> map = new HashMap<>(failures.size());
        for (var failure : failures) {
            map.putIfAbsent(failure.effectId(), failure.reason());
        }
        rejectedEffects = Map.copyOf(map);
    }

    private EffectHandle createEffect(ClientLevel level, Identifier id, Vec3 position, long seed, boolean component, Pooling pooling) {
        Objects.requireNonNull(level, "A VFX instance needs a client world");
        Resources snapshot = resources;
        EffectDefinition definition = snapshot.definitions().get(id);
        if (definition == null) {
            String rejection = rejectedEffects.get(id);
            if (rejection != null) {
                if (warnedRejectedEffects.add(id)) {
                    LOGGER.warn("Skipping spawn of rejected LumenFX effect {}: {}", id, rejection);
                }
                EffectHandle rejected = new EffectHandle(position);
                rejected.setEffectId(id);
                rejected.invalidate();
                return rejected;
            }
            throw new IllegalArgumentException("Unknown VFX effect " + id);
        }
        if (component && definition.niagara() == null) throw new IllegalArgumentException("VFX effect is not a Niagara system: " + id);
        var niagara = definition.niagara();
        var control = component ? new NiagaraComponentControl(Objects.requireNonNull(niagara).component().autoActivate(), pooling) : null;
        EffectHandle handle = new EffectHandle(position, control,
                niagara == null ? PrimitiveCustomData.EMPTY : niagara.component().customPrimitiveData());
        handle.setEffectId(id);
        if (!definition.receivesDecals()) handle.setReceivesDecals(false);
        var request = new Pending(Scope.capture(level, snapshot.generation()), handle, id, definition, seed,
                pendingSequence.incrementAndGet());
        pending.add(request);
        // A concurrent caller may have read the old resource snapshot before the reload retired its queue entries.
        if (snapshot != resources && pending.remove(request)) handle.invalidate();
        return handle;
    }

    public void setNiagaraScalabilityMode(CullingMode mode) {
        requireClientThread();
        if (niagaraScalability.setMode(mode)) niagaraFxBudget.clear();
    }

    public Channel dataChannel(String sourceAssetPath) {
        String path = SourceNames.canonical(sourceAssetPath);
        Channel result = null;
        for (var definition : resources.definitions().values()) {
            var niagara = definition.niagara();
            if (niagara == null) continue;
            var candidate = niagara.dataChannels().get(path);
            if (candidate == null) continue;
            if (result != null && !result.equals(candidate))
                throw new IllegalArgumentException("Conflicting Niagara data channel schemas for " + sourceAssetPath);
            result = candidate;
        }
        if (result == null) throw new IllegalArgumentException("Unknown Niagara data channel " + sourceAssetPath);
        return result;
    }

    public void reload(Map<Identifier, EffectDefinition> values) {
        try (PreparedReload prepared = prepareReload(values)) {
            EffectTextures.releaseReplaced(commitReload(prepared, resources.textures()));
        }
    }

    public PreparedReload prepareReload(Map<Identifier, EffectDefinition> values) {
        Resources snapshot = resources;
        return prepareReload(values, snapshot.fogIntegration(), snapshot.niagaraShaders(),
                snapshot.niagaraDrawShaders(), snapshot.niagaraSortShaders(), snapshot.niagaraIdShaders(),
                snapshot.meshSceneShaders(), snapshot.statelessShaders(), snapshot.naniteShaders(),
                snapshot.gaussianSplatShaders(), snapshot.naniteMaterials());
    }

    public PreparedReload prepareReload(Map<Identifier, EffectDefinition> values, PreparedFogIntegration fogIntegration,
                                         Map<Identifier, PreparedNiagaraShaders> niagaraShaders,
                                         PreparedNiagaraDrawShaders niagaraDrawShaders, PreparedNiagaraSortShaders niagaraSortShaders,
                                         PreparedNiagaraIdShaders niagaraIdShaders,
                                         PreparedNiagaraMeshSceneShaders meshSceneShaders,
                                         PreparedNiagaraStatelessShaders statelessShaders, PreparedNiagaraNaniteShaders naniteShaders,
                                         @Nullable PreparedNiagaraGaussianSplatShaders gaussianSplatShaders,
                                         PreparedNaniteMaterials naniteMaterials) {
        return planReload(values, fogIntegration, niagaraShaders, niagaraDrawShaders, niagaraSortShaders,
                niagaraIdShaders, meshSceneShaders, statelessShaders, naniteShaders, gaussianSplatShaders,
                naniteMaterials).create.apply(null);
    }

    /** Validated resource selection, before allocating any native objects for the new generation. */
    public static final class ReloadPlan {
        private final Map<Identifier, PreparedNiagaraShaders> shaders;
        private final Function<@Nullable GlKernelPrewarm, PreparedReload> create;

        private ReloadPlan(Map<Identifier, PreparedNiagaraShaders> shaders,
                           Function<@Nullable GlKernelPrewarm, PreparedReload> create) {
            this.shaders = shaders;
            this.create = create;
        }

        public CompletableFuture<Void> install(Executor render, Consumer<PreparedReload> install) {
            return NiagaraGpuPrograms.prewarm(shaders, render, warmed -> {
                try (PreparedReload candidate = create.apply(warmed)) {
                    install.accept(candidate);
                }
            });
        }

        /** Keep the candidate alive until its last render-thread upload, then release or publish it once. */
        public CompletableFuture<Void> installStaged(Executor render, RenderUploadBatch<PreparedReload> staging) {
            return staging.run(render, ready -> NiagaraGpuPrograms.prewarm(shaders, render,
                    warmed -> ready.accept(() -> create.apply(warmed)), staging));
        }
    }

    public ReloadPlan planReload(Map<Identifier, EffectDefinition> values, PreparedFogIntegration fogIntegration,
                                         Map<Identifier, PreparedNiagaraShaders> niagaraShaders,
                                         PreparedNiagaraDrawShaders niagaraDrawShaders, PreparedNiagaraSortShaders niagaraSortShaders,
                                         PreparedNiagaraIdShaders niagaraIdShaders,
                                         PreparedNiagaraMeshSceneShaders meshSceneShaders,
                                         PreparedNiagaraStatelessShaders statelessShaders, PreparedNiagaraNaniteShaders naniteShaders,
                                         @Nullable PreparedNiagaraGaussianSplatShaders gaussianSplatShaders,
                                         PreparedNaniteMaterials naniteMaterials) {
        requireClientThread();
        Map<Identifier, EffectDefinition> definitions = Map.copyOf(values);
        for (var effect : definitions.values()) if (effect.niagara() != null) {
            for (var channel : effect.niagara().dataChannels().values()) {
                var islands = channel.islands();
                if (islands != null) {
                    for (Identifier handler : islands.systems()) {
                        var definition = definitions.get(handler);
                        if (definition == null || definition.niagara() == null)
                            throw new IllegalArgumentException("Niagara data channel " + channel.path() + " requires handler system " + handler);
                    }
                }
                var burst = channel.gameplayBurst();
                if (burst != null) {
                    for (Identifier handler : burst.systems()) {
                        var definition = definitions.get(handler);
                        if (definition == null || definition.niagara() == null)
                            throw new IllegalArgumentException("Niagara data channel " + channel.path() + " requires handler system " + handler);
                    }
                }
            }
        }
        Map<Identifier, PreparedNiagaraShaders> requiredNiagara = new LinkedHashMap<>();
        boolean needsStateless = false, needsGpuStateless = false;
        for (EffectDefinition effect : definitions.values()) {
            if (effect.niagara() == null) continue;
            for (var emitter : effect.niagara().emitters()) {
                if (emitter.simulation() instanceof NiagaraDefinition.StatelessSimulation stateless && stateless.target().equals("GPUComputeSim")) {
                    needsGpuStateless = true;
                    needsStateless |= (stateless.metadataView().get("allowed_features").getAsInt() & 1) != 0;
                }
                if (emitter.simulation() instanceof NiagaraDefinition.GpuSimulation gpu) {
                    Identifier key = Identifier.fromNamespaceAndPath(gpu.hlslSource().getNamespace(), gpu.shaderPipeline());
                    PreparedNiagaraShaders shaders = niagaraShaders.get(key);
                    if (shaders == null) throw new IllegalArgumentException("Missing Niagara GPU shader bundle " + key);
                    shaders.requireSource(gpu.metadataView());
                    requiredNiagara.put(key, shaders);
                }
            }
        }
        boolean needsMeshScene = definitions.values().stream().flatMap(effect -> effect.emitters().stream())
                .anyMatch(emitter -> emitter.meshSettings() != null && emitter.meshSettings().sceneTransforms()
                        != MeshRendererSettings.SceneTransforms.LEGACY);
        if (needsMeshScene && meshSceneShaders == null)
            throw new IllegalArgumentException("Missing Niagara mesh GPUScene shader bundle");
        boolean needsNanite = definitions.values().stream().flatMap(effect -> effect.emitters().stream())
                .anyMatch(emitter -> emitter.meshSettings() != null && emitter.meshSettings().nanite() != null);
        if (needsNanite && naniteShaders == null)
            throw new IllegalArgumentException("Missing Niagara Nanite shader bundle");
        boolean needsSplat = PreparedNiagaraGaussianSplatShaders.isRequired(definitions.values());
        if (needsSplat && gaussianSplatShaders == null)
            throw new IllegalArgumentException("Missing Niagara Gaussian Splat shader bundle");
        boolean needsGpuUtilities = !requiredNiagara.isEmpty() || needsMeshScene || needsGpuStateless || needsNanite || needsSplat;
        if (needsStateless && statelessShaders == null)
            throw new IllegalArgumentException("Missing Niagara analytic shader bundle");
        if (needsGpuUtilities && niagaraDrawShaders == null)
            throw new IllegalArgumentException("Missing Niagara GPU indirect-draw shader bundle");
        if (needsGpuUtilities && niagaraSortShaders == null)
            throw new IllegalArgumentException("Missing Niagara GPU sorting shader bundle");
        if (needsGpuUtilities && niagaraIdShaders == null)
            throw new IllegalArgumentException("Missing Niagara GPU ID shader bundle");
        if (needsMeshScene && !meshSceneShaders.engineHead().equals(niagaraDrawShaders.engineHead()))
            throw new IllegalArgumentException("Niagara mesh and simulation shader engine versions differ");
        if (needsNanite && !naniteShaders.engineHead().equals(niagaraDrawShaders.engineHead()))
            throw new IllegalArgumentException("Niagara Nanite and simulation shader engine versions differ");
        if (needsSplat && !gaussianSplatShaders.engineHead().equals(niagaraDrawShaders.engineHead()))
            throw new IllegalArgumentException("Niagara Gaussian Splat and simulation shader engine versions differ");
        if (definitions.values().stream().anyMatch(value -> value.niagara() != null)) NativeVectorMath.initialize();
        var viewPlan = resolveParticleViews(definitions);
        if (viewPlan.needsVolume() && fogIntegration == null)
            throw new IllegalArgumentException("Native volume integration requires its offline shader bundle");
        // CPU-simulated ribbons may request compute later, after this resource generation is installed.
        var requiredStateless = needsStateless ? statelessShaders : null;
        return new ReloadPlan(requiredNiagara, warmed -> new PreparedReload(definitions, viewPlan.particleViews(), fogIntegration,
                requiredNiagara, niagaraDrawShaders, niagaraSortShaders, niagaraIdShaders,
                needsMeshScene ? meshSceneShaders : null, requiredStateless,
                needsNanite ? naniteShaders : null, needsSplat ? gaussianSplatShaders : null, naniteMaterials, warmed));
    }

    public record ParticleViewPlan(Map<EffectDefinition, RenderSettings> particleViews, boolean needsVolume) { }

    public static ParticleViewPlan resolveParticleViews(Map<Identifier, EffectDefinition> definitions) {
        var particleViews = new IdentityHashMap<EffectDefinition, RenderSettings>();
        boolean needsVolume = false;
        for (var entry : definitions.entrySet()) {
            var effect = entry.getValue();
            var effectView = RenderSettings.STANDARD;
            var requests = Stream.concat(Stream.of(effect.renderSettings()),
                    effect.materials().values().stream().map(MaterialDefinition::renderSettings)).iterator();
            while (requests.hasNext()) {
                var requested = requests.next();
                if (!requested.hdr() && requested.indirectLighting().equals(RenderSettings.STANDARD.indirectLighting()))
                    continue;
                needsVolume |= requested.fog() instanceof VolumetricFog;
                effectView = mergeViewInputs(effectView, requested);
            }
            if (effectView.hdr()) particleViews.put(effect, effectView);
        }
        return new ParticleViewPlan(Collections.unmodifiableMap(particleViews), needsVolume);
    }

    /** Publishes definitions, render profile and GPU textures through one immutable snapshot. */
    public Map<Identifier, EffectTexture> commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures) {
        return commitReload(prepared, textures, resources.textureTargets()).images();
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets) {
        return commitReload(prepared, textures, targets, resources.textureMipPrograms());
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets, @Nullable TextureMipPrograms mipPrograms) {
        return commitReload(prepared, textures, targets, mipPrograms, volumeRenderer.materials());
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets, @Nullable TextureMipPrograms mipPrograms,
                                         Map<Identifier, PreparedVolumeMaterial> volumeMaterials) {
        return commitReload(prepared, textures, targets, mipPrograms, volumeMaterials, resources.virtualTextures());
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets, @Nullable TextureMipPrograms mipPrograms,
                                         Map<Identifier, PreparedVolumeMaterial> volumeMaterials,
                                         VirtualTextureResources virtualTextures) {
        return commitReload(prepared, textures, targets, mipPrograms, volumeMaterials, virtualTextures,
                resources.shadingEnergyShaders(), resources.subsurfaceProfiles());
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets, @Nullable TextureMipPrograms mipPrograms,
                                         Map<Identifier, PreparedVolumeMaterial> volumeMaterials,
                                         VirtualTextureResources virtualTextures, @Nullable PreparedShadingEnergyShaders shadingEnergyShaders,
                                         SubsurfaceProfiles subsurfaceProfiles) {
        return commitReload(prepared, textures, targets, mipPrograms, volumeMaterials, virtualTextures,
                shadingEnergyShaders, subsurfaceProfiles, resources.specularProfiles());
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets, @Nullable TextureMipPrograms mipPrograms,
                                         Map<Identifier, PreparedVolumeMaterial> volumeMaterials,
                                         VirtualTextureResources virtualTextures, @Nullable PreparedShadingEnergyShaders shadingEnergyShaders,
                                         SubsurfaceProfiles subsurfaceProfiles, SpecularProfiles specularProfiles) {
        return commitReload(prepared, textures, targets, mipPrograms, volumeMaterials, virtualTextures,
                shadingEnergyShaders, subsurfaceProfiles, specularProfiles, meshStreaming);
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets, @Nullable TextureMipPrograms mipPrograms,
                                         Map<Identifier, PreparedVolumeMaterial> volumeMaterials,
                                         VirtualTextureResources virtualTextures, @Nullable PreparedShadingEnergyShaders shadingEnergyShaders,
                                         SubsurfaceProfiles subsurfaceProfiles, SpecularProfiles specularProfiles,
                                         StaticMeshStreaming streaming) {
        return commitReload(prepared, textures, targets, mipPrograms, volumeMaterials, virtualTextures,
                shadingEnergyShaders, subsurfaceProfiles, specularProfiles, streaming, skeletalMeshStreaming);
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets, @Nullable TextureMipPrograms mipPrograms,
                                         Map<Identifier, PreparedVolumeMaterial> volumeMaterials,
                                         VirtualTextureResources virtualTextures, @Nullable PreparedShadingEnergyShaders shadingEnergyShaders,
                                         SubsurfaceProfiles subsurfaceProfiles, SpecularProfiles specularProfiles,
                                         StaticMeshStreaming streaming, SkeletalMeshStreaming skeletalStreaming) {
        return commitReload(prepared, textures, targets, mipPrograms, volumeMaterials, virtualTextures,
                shadingEnergyShaders, subsurfaceProfiles, specularProfiles, resources.toonProfiles(), streaming, skeletalStreaming);
    }

    public ReplacedTextures commitReload(PreparedReload prepared, Map<Identifier, EffectTexture> textures,
                                         Map<Identifier, RenderTargetTexture> targets, @Nullable TextureMipPrograms mipPrograms,
                                         Map<Identifier, PreparedVolumeMaterial> volumeMaterials,
                                         VirtualTextureResources virtualTextures, @Nullable PreparedShadingEnergyShaders shadingEnergyShaders,
                                         SubsurfaceProfiles subsurfaceProfiles, SpecularProfiles specularProfiles, ToonProfiles toonProfiles,
                                         StaticMeshStreaming streaming, SkeletalMeshStreaming skeletalStreaming) {
        requireClientThread();
        if (!Collections.disjoint(textures.keySet(), targets.keySet()))
            throw new IllegalArgumentException("An effect texture identifier cannot name both an image and a render target");
        if (prepared.published || prepared.closed)
            throw new IllegalStateException("The resource candidate has already been consumed");
        Resources previous = resources;
        SkeletalMeshStreaming previousSkeletalMeshStreaming = skeletalMeshStreaming;
        Resources next = new Resources(previous.generation() + 1, prepared.definitions, prepared.particleViews,
                Map.copyOf(textures), prepared.fogIntegration, prepared.niagaraShaders,
                prepared.niagaraDrawShaders, prepared.niagaraSortShaders, prepared.niagaraIdShaders, prepared.meshSceneShaders,
                prepared.statelessShaders, prepared.naniteShaders, prepared.gaussianSplatShaders, prepared.naniteMaterials,
                Map.copyOf(targets), mipPrograms, virtualTextures, shadingEnergyShaders,
                subsurfaceProfiles, specularProfiles, toonProfiles);
        try (var teardown = new EffectTeardown()) {
            teardown.run(this::releaseRenderResources);
        }
        volumeRenderer.materials(volumeMaterials);
        installRenderResources(prepared);
        NiagaraCollectionWorlds.publish(prepared.collectionCatalog);
        NiagaraSkeletalMeshWorlds.clear();
        dynamicMaterialObjects = new NiagaraMaterialObjects();
        meshStreaming = streaming;
        skeletalMeshStreaming = skeletalStreaming;
        previousSkeletalMeshStreaming.clearResidency();
        renderResourcesReleased = false;
        var retired = new ReplacedTextures(previous.textures(), previous.textureTargets(),
                previous.textureMipPrograms() == mipPrograms ? null : previous.textureMipPrograms());
        resources = next;
        return prepared.textures.afterSwap(retired, () -> {
            jsonGpuEngine.close();
            frameJsonGpuSubmissions.clear();
            jsonGpuPrewarmPending = true;
            renderPipelinesPrewarmPending = true;
            niagaraExecutionPrewarmed = false;
            if (LumenGpu.isInstalled() && LumenGpu.isOnRenderThread() && LumenGpu.tryGetDevice() != null) {
                prewarmGpuEngine();
            }
            KeyframeEffectManager.onResourceReload();
            pending.forEach(request -> {
                if (request.scope().resourceGeneration() != next.generation() && pending.remove(request)) {
                    request.handle().invalidate();
                }
            });
        }, EffectTextures::releaseReplaced);
    }

    private void installRenderResources(PreparedReload prepared) {
        WorldHdrCapture.INSTANCE.configureFogIntegration(prepared.volumeIntegrator);
        niagaraPrograms = prepared.niagaraPrograms;
        naniteInstances = prepared.naniteInstances;
        naniteRenderer = prepared.naniteRenderer;
        meshScenePrograms = prepared.meshScenePrograms;
        prepared.published = true;
        prepared.volumeIntegrator = null;
        prepared.niagaraPrograms = null;
        prepared.naniteInstances = null;
        prepared.meshScenePrograms = null;
    }

    public void ensureRenderResources() {
        requireClientThread();
        if (!renderResourcesReleased) return;
        Resources snapshot = resources;
        try (PreparedReload prepared = new PreparedReload(snapshot.definitions(), snapshot.particleViews(),
                snapshot.fogIntegration(), snapshot.niagaraShaders(),
                snapshot.niagaraDrawShaders(), snapshot.niagaraSortShaders(), snapshot.niagaraIdShaders(),
                snapshot.meshSceneShaders(), snapshot.statelessShaders(), snapshot.naniteShaders(),
                snapshot.gaussianSplatShaders(), snapshot.naniteMaterials(), null)) {
            installRenderResources(prepared);
            renderResourcesReleased = false;
            jsonGpuPrewarmPending = true;
            renderPipelinesPrewarmPending = true;
            niagaraExecutionPrewarmed = false;
            prewarmGpuEngine();
        }
    }

    /**
     * Prewarms the GPU-driven JSON particle compute engine so the first active effect in gameplay does not stall
     * on shader compilation. Safe to invoke from any thread; schedules onto the render thread when called off-thread.
     */
    public boolean prewarmGpuEngine() {
        if (!JsonGpuEligibility.isEnabled()) {
            jsonGpuPrewarmPending = false;
            return false;
        }
        if (jsonGpuEngine.isInitialized()) {
            jsonGpuPrewarmPending = false;
            return true;
        }
        if (!LumenGpu.isInstalled()) {
            return false;
        }
        if (!LumenGpu.isOnRenderThread()) {
            jsonGpuPrewarmPending = true;
            var mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(this::prewarmGpuEngine);
            }
            return false;
        }
        if (LumenGpu.tryGetDevice() == null) {
            jsonGpuPrewarmPending = true;
            return false;
        }
        boolean ok = jsonGpuEngine.prewarm();
        jsonGpuPrewarmPending = false;
        return ok;
    }

    /** Registers a client-side prewarm callback invoked during {@link #prewarmRenderPipelines()}. */
    public void registerPrewarmHook(Runnable hook) {
        Objects.requireNonNull(hook, "hook");
        prewarmHooks.addIfAbsent(hook);
    }

    private boolean isComputeSortingAvailable(Resources snapshot, LumenGpuDevice device) {
        boolean supportsCompute = ComputeRuntime.supportsStorageBufferKernels(device);
        return supportsCompute && (niagaraPrograms != null
                || (snapshot.niagaraDrawShaders() != null && snapshot.niagaraSortShaders() != null));
    }

    private boolean isComputeRibbonsAvailable(Resources snapshot, LumenGpuDevice device) {
        if (niagaraPrograms != null) {
            return niagaraPrograms.supportsRibbonGeneration();
        }
        return ComputeRuntime.supportsStorageBufferKernels(device)
                && snapshot.niagaraDrawShaders() != null
                && snapshot.niagaraIdShaders() != null
                && snapshot.niagaraSortShaders() != null
                && !snapshot.niagaraSortShaders().ribbonStages().isEmpty();
    }

    private Predicate<EffectDefinition> linearTargetPredicate(Resources snapshot, NiagaraPlatformEnvironment platform) {
        return effect -> snapshot.particleViews().containsKey(effect)
                || (computeDefinitionCapabilities(effect, platform) & LINEAR_SCENE_CAPABILITIES) != 0;
    }

    private static int prewarmGpuSimulationStages(NiagaraGpuPrograms programs,
                                                  Identifier shaderId,
                                                  PreparedNiagaraShaders preparedShader) {
        int stagesWarmed = 0;
        for (var stageEntry : preparedShader.stages().entrySet()) {
            int stageIndex = stageEntry.getKey();
            for (String variantKey : stageEntry.getValue().keySet()) {
                try {
                    programs.stage(shaderId, stageIndex, variantKey);
                    stagesWarmed++;
                } catch (RuntimeException ex) {
                    LOGGER.debug("Skipped Niagara GPU simulation stage prewarm {}/{}/{}: {}",
                            shaderId, stageIndex, variantKey, ex.getMessage());
                }
            }
        }
        return stagesWarmed;
    }

    private int prewarmNiagaraEffectGpuStages(Resources snapshot, NiagaraGpuPrograms programs, EffectDefinition effect) {
        var niagara = effect.niagara();
        if (niagara == null) return 0;
        int warmed = 0;
        boolean statelessWarmed = false;
        for (var emitter : niagara.emitters()) {
            if (emitter.simulation() instanceof NiagaraDefinition.StatelessSimulation stateless
                    && stateless.target().equals("GPUComputeSim")) {
                if (!statelessWarmed && snapshot.statelessShaders() != null) {
                    try {
                        programs.stateless();
                        programs.statelessNoise();
                        programs.statelessData();
                        warmed++;
                        statelessWarmed = true;
                    } catch (RuntimeException ex) {
                        LOGGER.debug("Skipped Niagara GPU stateless prewarm for {}: {}",
                                emitter.name(), ex.getMessage());
                    }
                }
            } else if (emitter.simulation() instanceof NiagaraDefinition.GpuSimulation gpu) {
                var shaderId = NiagaraGpuBatchDispatcher.shaderId(gpu);
                var preparedShader = snapshot.niagaraShaders().get(shaderId);
                if (preparedShader != null) {
                    NiagaraGpuBatchDispatcher.prewarmStaticBinding(preparedShader, gpu.metadataView());
                    warmed += prewarmGpuSimulationStages(programs, shaderId, preparedShader);
                }
            }
        }
        return warmed;
    }

    /**
     * Prewarms all materials (including override and vertex materials), static meshes, and GPU compute programs
     * for a single loaded effect ID. Executes synchronously on the render thread or marshals via
     * {@link Minecraft#execute(Runnable)} when called off-thread.
     */
    public int prewarmEffect(@Nullable Identifier id) {
        if (id == null) return 0;
        return prewarmEffects(List.of(id));
    }

    /**
     * Batch-prewarms all materials (including override and vertex materials), static meshes, and GPU compute
     * programs for the specified loaded effect IDs. Executes synchronously on the render thread or marshals via
     * {@link Minecraft#execute(Runnable)} when called off-thread.
     */
    public int prewarmEffects(@Nullable Collection<Identifier> ids) {
        if (ids == null || ids.isEmpty()) return 0;
        Resources snapshot = resources;
        var matchedIds = new LinkedHashSet<Identifier>();
        for (var id : ids) {
            if (id != null && snapshot.definitions().containsKey(id)) {
                matchedIds.add(id);
            }
        }
        if (matchedIds.isEmpty() || !LumenGpu.isInstalled()) {
            return 0;
        }
        if (!LumenGpu.isOnRenderThread()) {
            List<Identifier> deferred = List.copyOf(matchedIds);
            var mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> prewarmEffects(deferred));
            }
            return 0;
        }
        var device = LumenGpu.tryGetDevice();
        if (device == null) {
            return 0;
        }
        snapshot = resources;
        var definitions = new ArrayList<EffectDefinition>(matchedIds.size());
        var seenDefs = new LinkedHashSet<EffectDefinition>();
        for (var id : matchedIds) {
            var def = snapshot.definitions().get(id);
            if (def != null && seenDefs.add(def)) {
                definitions.add(def);
            }
        }
        if (definitions.isEmpty()) {
            return 0;
        }
        var platform = NiagaraPlatforms.snapshot();
        boolean computeSortingAvailable = isComputeSortingAvailable(snapshot, device);
        boolean computeRibbonsAvailable = isComputeRibbonsAvailable(snapshot, device);
        int warmed = renderer.prewarmEffectDefinitions(snapshot.generation(), definitions,
                computeSortingAvailable, computeRibbonsAvailable, linearTargetPredicate(snapshot, platform),
                PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(snapshot.definitions()),
                PrewarmPriorityRegistry.INSTANCE.resolveDecalPriorities(snapshot.definitions()));
        var skeletalMeshes = new LinkedHashSet<SkeletalMeshAsset>();
        boolean hasNiagara = false;
        for (var effect : definitions) {
            var niagara = effect.niagara();
            if (niagara != null) {
                hasNiagara = true;
                skeletalMeshes.addAll(niagara.skeletalMeshInputs().values());
            }
        }
        if (!skeletalMeshes.isEmpty()) {
            skeletalMeshStreaming.prewarm(skeletalMeshes);
            NiagaraGpuSkeletalMeshBindings.prewarm(skeletalMeshes);
        }
        if (jsonGpuEngine.isAvailable()) {
            jsonGpuEngine.prewarmEffects(definitions);
        }
        if (hasNiagara) {
            NiagaraRuntimePrewarm.prewarmDefinitions(definitions);
            NiagaraRuntimePrewarm.prewarmRuntimeClassesOnce();
            var programs = niagaraPrograms;
            if (programs != null) {
                for (var effect : definitions) {
                    warmed += prewarmNiagaraEffectGpuStages(snapshot, programs, effect);
                }
                warmed += programs.prewarmSortAndIdStages();
            }
        }
        return warmed;
    }

    /**
     * Prewarms a single named material key within a loaded effect ID. Executes synchronously on the render
     * thread or marshals via {@link Minecraft#execute(Runnable)} when called off-thread.
     */
    public boolean prewarmMaterial(@Nullable Identifier id, @Nullable String materialKey) {
        if (id == null || materialKey == null || materialKey.isEmpty()) return false;
        Resources snapshot = resources;
        var effect = snapshot.definitions().get(id);
        if (effect == null || !effect.materials().containsKey(materialKey) || !LumenGpu.isInstalled()) {
            return false;
        }
        if (!LumenGpu.isOnRenderThread()) {
            var mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(() -> prewarmMaterial(id, materialKey));
            }
            return false;
        }
        var device = LumenGpu.tryGetDevice();
        if (device == null) {
            return false;
        }
        snapshot = resources;
        effect = snapshot.definitions().get(id);
        if (effect == null || !effect.materials().containsKey(materialKey)) {
            return false;
        }
        var platform = NiagaraPlatforms.snapshot();
        return renderer.prewarmEffectMaterial(snapshot.generation(), effect, materialKey,
                isComputeSortingAvailable(snapshot, device), isComputeRibbonsAvailable(snapshot, device),
                linearTargetPredicate(snapshot, platform),
                PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(snapshot.definitions()),
                PrewarmPriorityRegistry.INSTANCE.resolveDecalPriorities(snapshot.definitions()));
    }

    /**
     * Warm the renderer's own pipeline cache while the resource barrier is still closed.
     * The normal world-render entry retains ownership of target allocation, overlays,
     * execution prewarm, external hooks and its generation-complete latch.
     */
    public CompletableFuture<Void> prewarmReloadMaterials(Executor render) {
        return prewarmReloadMaterials(render, ForkJoinPool.commonPool());
    }

    public CompletableFuture<Void> prewarmReloadMaterials(Executor render, Executor background) {
        requireClientThread();
        LumenGpu.assertOnRenderThread();
        var snapshot = resources;
        var device = LumenGpu.tryGetDevice();
        if (device == null || snapshot.definitions().isEmpty()) {
            materialReload = CompletableFuture.completedFuture(null);
            return materialReload;
        }
        var compute = jsonGpuEngine.prewarmReloadKernels(snapshot.definitions().values(), render, background);
        if (!device.supportsMaterialReloadPrewarm()) {
            materialReload = compute;
            return materialReload;
        }
        var platform = NiagaraPlatforms.snapshot();
        boolean needsDecalDepth = snapshot.definitions().values().stream()
                .anyMatch(effect -> (computeDefinitionCapabilities(effect, platform) & 2) != 0);
        var surfaceShaders = opaqueGBufferPriorities(snapshot, platform);
        var materials = renderer.prewarmReloadMaterials(render, snapshot.generation(), snapshot.definitions().values(),
                isComputeSortingAvailable(snapshot, device), isComputeRibbonsAvailable(snapshot, device),
                linearTargetPredicate(snapshot, platform), needsDecalDepth,
                PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(snapshot.definitions()),
                PrewarmPriorityRegistry.INSTANCE.resolveDecalPriorities(snapshot.definitions()), surfaceShaders);
        materialReload = CompletableFuture.allOf(materials, compute);
        return materialReload;
    }

    private Set<Identifier> opaqueGBufferPriorities(Resources snapshot, NiagaraPlatformEnvironment platform) {
        var requested = PrewarmPriorityRegistry.INSTANCE.resolveOpaqueGBufferPriorities();
        if (requested.isEmpty()) return Set.of();
        return snapshot.definitions().values().stream().anyMatch(effect ->
                (computeDefinitionCapabilities(effect, platform) & NiagaraGpuBatchDispatcher.READ_CAPTURED_GBUFFER) != 0)
                ? requested : Set.of();
    }

    private void ensureNiagaraExecutionPrewarmed() {
        if (niagaraExecutionPrewarmed || !materialReload.isDone()) return;
        if (!LumenGpu.isInstalled() || !LumenGpu.isOnRenderThread()) return;
        var mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) return;
        if (LumenGpu.tryGetDevice() == null) return;
        Resources snapshot = resources;
        if (snapshot.definitions().isEmpty()) return;
        prewarmNiagaraExecution(snapshot, niagaraPrograms);
    }

    /**
     * Prewarms render graphics pipelines (composite, world surface capture, and loaded effect draw states)
     * on the render thread outside any pass so first combat playback avoids synchronous shader compilation stalls.
     */
    public boolean prewarmRenderPipelines() {
        if (!LumenGpu.isInstalled()) {
            return false;
        }
        if (!LumenGpu.isOnRenderThread()) {
            renderPipelinesPrewarmPending = true;
            var mc = Minecraft.getInstance();
            if (mc != null) {
                mc.execute(this::prewarmRenderPipelines);
            }
            return false;
        }
        var device = LumenGpu.tryGetDevice();
        if (device == null) {
            renderPipelinesPrewarmPending = true;
            return false;
        }
        // A level may still be rendering behind a reload overlay. Its first-frame hooks
        // need the later reload listeners and must not synchronously drain the material queue.
        if (!materialReload.isDone()) return false;
        long totalStartNs = System.nanoTime();
        Resources snapshot = resources;
        var platform = NiagaraPlatforms.snapshot();
        var mainTarget = LumenGpu.mainRenderTarget();
        int mainWidth = mainTarget != null && mainTarget.width > 0 ? mainTarget.width : 0;
        int mainHeight = mainTarget != null && mainTarget.height > 0 ? mainTarget.height : 0;
        if (mainWidth <= 0 || mainHeight <= 0) {
            var mc = Minecraft.getInstance();
            var window = mc != null ? mc.getWindow() : null;
            if (window != null && window.getWidth() > 0 && window.getHeight() > 0) {
                mainWidth = window.getWidth();
                mainHeight = window.getHeight();
            } else {
                mainWidth = 1920;
                mainHeight = 1080;
            }
        }
        int combinedCaps = 0;
        boolean hasNiagara = false;
        boolean needsPostProcess = VfxPostProcesses.activeCount() > 0;
        boolean needsTranslucencyStages = false;
        boolean needsModulation = false;
        boolean needsOpaqueMask = false;
        boolean needsOpaqueSurfaces = false;
        boolean needsMaterialLighting = false;
        boolean needsSubsurface = false;
        boolean hasSceneDepthMaterial = false;
        var skeletalMeshes = new LinkedHashSet<SkeletalMeshAsset>();
        var localHighlightMappings = new LinkedHashSet<HighlightMapping>();
        for (var effect : snapshot.definitions().values()) {
            int caps = computeDefinitionCapabilities(effect, platform);
            combinedCaps |= caps;
            if (effect.renderSettings().highlightMapping().enabled()) {
                localHighlightMappings.add(effect.renderSettings().highlightMapping());
            }
            for (var mat : effect.materials().values()) {
                if (mat.renderSettings().highlightMapping().enabled()) {
                    localHighlightMappings.add(mat.renderSettings().highlightMapping());
                }
                if (mat.sceneDepth() || mat.depthProjection()) {
                    hasSceneDepthMaterial = true;
                }
                var pass = mat.translucencyPass();
                if (pass == TranslucencyPass.BEFORE_DOF
                        || pass == TranslucencyPass.AFTER_MOTION_BLUR) {
                    needsTranslucencyStages = true;
                }
                if (mat.blend() == MaterialDefinition.Blend.MODULATE
                        || mat.blend() == MaterialDefinition.Blend.COLORED_TRANSMITTANCE) {
                    needsModulation = true;
                }
                if (mat.blend() == MaterialDefinition.Blend.OPAQUE) {
                    needsOpaqueSurfaces = true;
                    needsOpaqueMask = true;
                }
                if (mat.defaultLitSurface() && !mat.blend().translucent()) {
                    needsOpaqueSurfaces = true;
                    needsMaterialLighting = true;
                }
                if ((mat.particleLightingFeatures() & MaterialDefinition.SUBSURFACE_DIFFUSION) != 0) {
                    needsOpaqueSurfaces = true;
                    needsSubsurface = true;
                }
            }
            var niagara = effect.niagara();
            if (niagara != null) {
                hasNiagara = true;
                skeletalMeshes.addAll(niagara.skeletalMeshInputs().values());
                for (var ne : niagara.emitters()) {
                    for (var nr : ne.renderers()) {
                        var component = nr.component();
                        if (component == null) continue;
                        String sourceClass = component.sourceClass();
                        if (sourceClass.toLowerCase(Locale.ROOT).contains("postprocesscomponent")) {
                            needsPostProcess = true;
                        }
                        int outputs = VfxComponents.sceneOutputs(sourceClass);
                        if ((outputs & 4) != 0) {
                            needsOpaqueSurfaces = true;
                            needsOpaqueMask = true;
                        }
                    }
                }
            }
        }
        boolean surfaceCaptureNeeded = (combinedCaps & (1 | 2
                | NiagaraGpuBatchDispatcher.READ_CAPTURED_GBUFFER
                | OPAQUE_MATERIAL_LIGHTING | SUBSURFACE_HISTORY)) != 0;
        boolean materialResponseNeeded = (combinedCaps & 2) != 0;
        boolean needsGBuffer = (combinedCaps & NiagaraGpuBatchDispatcher.READ_CAPTURED_GBUFFER) != 0;
        boolean needsVelocity = (combinedCaps & SCENE_VELOCITY_READER) != 0
                || MotionHistory.INSTANCE.isEnabled();
        boolean needsPartialDepth = (combinedCaps & NiagaraGpuBatchDispatcher.READ_PARTIAL_DEPTH) != 0;
        boolean needsGammaBlend = (combinedCaps & CAP_GAMMA_BLENDING) != 0;
        boolean needsDecalDepth = materialResponseNeeded;
        boolean needsLights = (combinedCaps & 1) != 0;
        boolean needsSceneColor = (combinedCaps & (CAP_SCENE_COLOR | CAP_READS_OPAQUE_SCENE_COLOR)) != 0;
        boolean needsSceneDepth = hasSceneDepthMaterial
                || (combinedCaps & (NiagaraGpuBatchDispatcher.READ_SCENE_DEPTH
                        | NiagaraGpuBatchDispatcher.READ_PARTIAL_DEPTH | LINEAR_SCENE_CAPABILITIES)) != 0
                || !snapshot.definitions().isEmpty();
        needsMaterialLighting |= (combinedCaps & OPAQUE_MATERIAL_LIGHTING) != 0;
        needsSubsurface |= (combinedCaps & SUBSURFACE_HISTORY) != 0;
        if (needsMaterialLighting || needsSubsurface) needsOpaqueSurfaces = true;

        WorldHdrCapture.INSTANCE.prewarmPipelines(snapshot.generation(), surfaceCaptureNeeded, materialResponseNeeded);
        WorldHdrCapture.INSTANCE.prewarmAuxiliaryTargets(needsPostProcess, needsTranslucencyStages,
                needsModulation, needsVelocity, needsPartialDepth, needsOpaqueMask);
        if (!localHighlightMappings.isEmpty()) {
            WorldHdrCapture.INSTANCE.prewarmLocalHighlightMappings(localHighlightMappings, needsModulation);
        }
        WorldHdrCapture.INSTANCE.prewarmExecutionPaths(needsLights, needsPostProcess, needsSceneColor, needsSceneDepth);
        if (surfaceCaptureNeeded && needsSceneDepth && !WorldHdrCapture.INSTANCE.externalSceneOwner()) {
            LumenGpuTexturePool.prewarmSceneDepth();
        }
        if (needsGBuffer) {
            niagaraSceneGBuffer.prewarm(mainWidth, mainHeight);
        }
        renderer.prewarmRenderTargets(snapshot.generation(), mainWidth, mainHeight, needsGammaBlend, needsDecalDepth,
                needsOpaqueSurfaces, needsOpaqueSurfaces, needsMaterialLighting, needsSubsurface);
        if (!skeletalMeshes.isEmpty()) {
            int loadedLods = skeletalMeshStreaming.prewarm(skeletalMeshes);
            int pooledBuffers = NiagaraGpuSkeletalMeshBindings
                    .prewarm(skeletalMeshes);
            LOGGER.info("LumenFX pipeline prewarm [skeletal_mesh]: assets={} loadedLods={} pooledGpuBuffers={}",
                    skeletalMeshes.size(), loadedLods, pooledBuffers);
        }
        if (hasNiagara) {
            long visStartNs = System.nanoTime();
            int visCompiled = niagaraRenderVisibility.prewarm(mainWidth, mainHeight);
            LOGGER.info("LumenFX pipeline prewarm [visibility]: precompiled {} pipelines (viewport={}x{}, backend={}) in {} ms",
                    visCompiled, mainWidth, mainHeight, device.getDeviceInfo().backendName(),
                    String.format(Locale.ROOT, "%.2f", (System.nanoTime() - visStartNs) / 1_000_000.0));
        }
        boolean computeSortingAvailable = isComputeSortingAvailable(snapshot, device);
        boolean computeRibbonsAvailable = isComputeRibbonsAvailable(snapshot, device);
        if (PipelinePrewarmTrace.ENABLED) {
            try (var trace = PipelinePrewarmTrace.begin(snapshot.generation())) {
                renderer.prewarmEffects(snapshot.generation(), snapshot.definitions().values(),
                        computeSortingAvailable, computeRibbonsAvailable, linearTargetPredicate(snapshot, platform),
                        PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(snapshot.definitions()),
                        PrewarmPriorityRegistry.INSTANCE.resolveDecalPriorities(snapshot.definitions()));
            }
        } else {
            renderer.prewarmEffects(snapshot.generation(), snapshot.definitions().values(),
                    computeSortingAvailable, computeRibbonsAvailable, linearTargetPredicate(snapshot, platform),
                    PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(snapshot.definitions()),
                    PrewarmPriorityRegistry.INSTANCE.resolveDecalPriorities(snapshot.definitions()));
        }
        if (jsonGpuEngine.isAvailable()) {
            jsonGpuEngine.prewarmEffects(snapshot.definitions().values());
        }
        if (niagaraPrograms != null) {
            prewarmNiagaraGpuResources(snapshot, niagaraPrograms);
        }
        double defsMs = 0.0;
        double classesMs = 0.0;
        int initializedClasses = 0;
        if (hasNiagara) {
            if (prewarmedNiagaraDefinitionGeneration != snapshot.generation()) {
                var defSummary = NiagaraRuntimePrewarm
                        .prewarmDefinitions(snapshot.definitions().values());
                prewarmedNiagaraDefinitionGeneration = snapshot.generation();
                defsMs = defSummary.elapsedNanos() / 1_000_000.0;
                LOGGER.info("LumenFX pipeline prewarm [niagara_defs]: generation={} vmPlans={}/{} storeLayouts={} bindingPairs={} dataSetBindings={} particleLayouts={} allocHistories={} in {} ms",
                        snapshot.generation(), defSummary.vmPlans(), defSummary.vmTotal(),
                        defSummary.storeLayouts(), defSummary.bindingPairs(), defSummary.dataSetBindings(),
                        defSummary.particleLayouts(), defSummary.allocHistories(),
                        String.format(Locale.ROOT, "%.2f", defsMs));
            }
            var classSummary = NiagaraRuntimePrewarm
                    .prewarmRuntimeClassesOnce();
            if (classSummary.executed()) {
                classesMs = classSummary.elapsedNanos() / 1_000_000.0;
                initializedClasses = classSummary.initializedCount();
                LOGGER.info("LumenFX pipeline prewarm [niagara_classes]: initialized {} observed runtime classes in {} ms",
                        initializedClasses, String.format(Locale.ROOT, "%.2f", classesMs));
            }
        }
        if (!snapshot.definitions().isEmpty()) {
            VfxFrameExecutor.INSTANCE.prewarm();
            if (!niagaraExecutionPrewarmed) {
                prewarmNiagaraExecution(snapshot, niagaraPrograms);
            }
        }
        for (var hook : prewarmHooks) {
            try {
                hook.run();
            } catch (RuntimeException ex) {
                LOGGER.warn("LumenFX client prewarm hook failed: {}", ex.getMessage(), ex);
            }
        }
        double totalMs = (System.nanoTime() - totalStartNs) / 1_000_000.0;
        LOGGER.info("LumenFX pipeline prewarm [total]: generation={} hasNiagara={} totalMs={} niagaraDefsMs={} niagaraClassesMs={} initializedClasses={}",
                snapshot.generation(), hasNiagara,
                String.format(Locale.ROOT, "%.2f", totalMs),
                String.format(Locale.ROOT, "%.2f", defsMs),
                String.format(Locale.ROOT, "%.2f", classesMs),
                initializedClasses);
        renderPipelinesPrewarmPending = false;
        return true;
    }

    private void prewarmNiagaraGpuResources(Resources snapshot, NiagaraGpuPrograms programs) {
        final int maxParticlePrewarmSlots = 128;
        final long maxParticlePrewarmBytes = 16L * 1024L * 1024L;
        final int maxPerEmitterPrewarmCapacity = 4096;
        var platform = NiagaraPlatforms.snapshot();
        int gpuEmitterCount = 0;
        int totalEmitterCount = 0;
        int simStagesWarmed = 0;
        boolean hasSprite = false;
        boolean hasMesh = false;
        boolean hasRibbon = false;
        boolean hasSplat = false;
        boolean hasPostOpaque = false;
        boolean hasSkeletalMesh = false;
        var bucketSizes = new LinkedHashMap<Long, Integer>();
        for (var effect : snapshot.definitions().values()) {
            var emitterBursts = new HashMap<String, Integer>();
            for (var emitterDef : effect.emitters()) {
                switch (emitterDef.renderer()) {
                    case SPRITE -> hasSprite = true;
                    case MESH -> hasMesh = true;
                    case RIBBON, BEAM -> hasRibbon = true;
                    case SPLAT -> hasSplat = true;
                    default -> { }
                }
                int maxBurst = 0;
                for (var burst : emitterDef.bursts()) {
                    int burstCap = burst.maximum() == Integer.MAX_VALUE ? burst.minimum() : burst.maximum();
                    if (burstCap > maxBurst) maxBurst = burstCap;
                }
                if (maxBurst > 0) emitterBursts.merge(emitterDef.name(), maxBurst, Math::max);
            }
            var niagara = effect.niagara();
            if (niagara == null) continue;
            if (!niagara.skeletalMeshInputs().isEmpty()) hasSkeletalMesh = true;
            if (!niagara.gaussianSplatInputs().isEmpty()) hasSplat = true;
            for (var emitter : niagara.emitters()) {
                totalEmitterCount++;
                if (emitter.simulation() instanceof NiagaraDefinition.StatelessSimulation stateless
                        && stateless.target().equals("GPUComputeSim")) {
                    gpuEmitterCount++;
                    continue;
                }
                if (emitter.simulation() instanceof NiagaraDefinition.GpuSimulation gpu) {
                    gpuEmitterCount++;
                    var shaderId = NiagaraGpuBatchDispatcher.shaderId(gpu);
                    var preparedShader = snapshot.niagaraShaders().get(shaderId);
                    var meta = gpu.metadataView();
                    if (preparedShader != null) {
                        NiagaraGpuBatchDispatcher
                                .prewarmStaticBinding(preparedShader, meta);
                        simStagesWarmed += prewarmGpuSimulationStages(programs, shaderId, preparedShader);
                        if ((NiagaraGpuBatchDispatcher
                                .opaqueInputs(preparedShader, meta, platform)
                                & NiagaraGpuBatchDispatcher.POST_OPAQUE_SCENE) != 0) {
                            hasPostOpaque = true;
                        }
                    }
                    if (!hasSkeletalMesh && meta.has("interfaces") && meta.get("interfaces").isJsonArray()) {
                        for (var iface : meta.getAsJsonArray("interfaces")) {
                            if (iface.isJsonObject() && iface.getAsJsonObject().has("class")
                                    && "NiagaraDataInterfaceSkeletalMesh".equals(iface.getAsJsonObject().get("class").getAsString())) {
                                hasSkeletalMesh = true;
                                break;
                            }
                        }
                    }
                    var capacities = new LinkedHashSet<Integer>();
                    capacities.add(0);
                    var emitterSettings = meta.has("emitter_settings") && meta.get("emitter_settings").isJsonObject()
                            ? meta.getAsJsonObject("emitter_settings") : null;
                    if (emitterSettings != null && emitterSettings.has("PreAllocationCount")) {
                        int preAlloc = Math.max(0, emitterSettings.get("PreAllocationCount").getAsInt());
                        if (preAlloc > 0) capacities.add(Math.min(preAlloc, maxPerEmitterPrewarmCapacity));
                    }
                    int burstCap = emitterBursts.getOrDefault(emitter.name(), 0);
                    if (burstCap > 0) capacities.add(Math.min(burstCap, maxPerEmitterPrewarmCapacity));
                    if (emitter.maximumParticles() > 0) {
                        capacities.add(Math.min(emitter.maximumParticles(), maxPerEmitterPrewarmCapacity));
                    }
                    var seenStrides = new HashSet<Integer>();
                    for (int capacity : capacities) {
                        int stride = NiagaraGpuDataBuffer.bucketStride(capacity);
                        if (!seenStrides.add(stride)) continue;
                        int weight = capacity == 0 ? 3 : 2;
                        for (long bytes : NiagaraGpuDataBuffer
                                .bufferSizesForCapacity(emitter.attributes(), capacity)) {
                            if (bytes > 0L) {
                                bucketSizes.merge(bytes, weight, (existing, added) -> Math.min(12, existing + added));
                            }
                        }
                    }
                }
            }
        }
        var pool = programs.bufferPool();
        if (gpuEmitterCount > 0) {
            pool.prewarmReadbacks(Math.min(48, Math.max(16, gpuEmitterCount * 4)));
            pool.prewarmIndirectDraws(Math.min(64, Math.max(32, gpuEmitterCount * 3 + 16)));
            int prewarmedStorage = 0;
            long prewarmedBytes = 0L;
            for (var entry : bucketSizes.entrySet()) {
                long bytes = entry.getKey();
                int remainingSlots = maxParticlePrewarmSlots - prewarmedStorage;
                if (remainingSlots <= 0) break;
                int maxByBytes = (int) Math.min(remainingSlots, (maxParticlePrewarmBytes - prewarmedBytes) / bytes);
                int target = Math.min(entry.getValue(), maxByBytes);
                if (target > 0) {
                    pool.prewarmParticleData(bytes, target);
                    prewarmedStorage += target;
                    prewarmedBytes += bytes * target;
                }
            }
        }
        if (gpuEmitterCount > 0 || totalEmitterCount > 0 || hasSprite || hasMesh || hasRibbon) {
            pool.prewarmCounts(Math.min(64, Math.max(24, totalEmitterCount)));
        }
        if (hasSprite || hasMesh || hasRibbon) {
            pool.prewarmParticleData(256L, 12);
            pool.prewarmIndirectDraws(32);
        }
        if (hasSprite) {
            if (gpuSpriteCollector == null) gpuSpriteCollector = new NiagaraGpuSpriteCollector(programs);
            if (cpuSpriteCompute == null) cpuSpriteCompute = new NiagaraCpuSpriteCompute(programs);
            gpuSpriteCollector.prewarm(hasPostOpaque);
            if (hasPostOpaque) {
                if (postOpaqueSprites == null) postOpaqueSprites = new NiagaraGpuSpriteCollector(programs);
                postOpaqueSprites.prewarm(true);
            }
        }
        if (hasMesh) {
            if (gpuMeshCollector == null) gpuMeshCollector = new NiagaraGpuMeshCollector(programs);
            if (cpuMeshCollector == null) cpuMeshCollector = new CpuMeshSceneCollector(programs);
            gpuMeshCollector.prewarm(hasPostOpaque);
            if (hasPostOpaque) {
                if (postOpaqueMeshes == null) postOpaqueMeshes = new NiagaraGpuMeshCollector(programs);
                postOpaqueMeshes.prewarm(true);
            }
        }
        if (hasRibbon && programs.supportsRibbonGeneration()) {
            if (cpuRibbonCompute == null) cpuRibbonCompute = new NiagaraCpuRibbonCompute(programs, false);
            NiagaraGpuRibbonDraw.prewarm(programs);
        }
        if (hasSplat && snapshot.gaussianSplatShaders() != null) {
            if (cpuSplatCollector == null) cpuSplatCollector = new NiagaraCpuSplatCollector(programs);
            if (gaussianSplatRenderer == null) gaussianSplatRenderer = new NiagaraGaussianSplatRenderer(programs);
        }
        if (gpuEmitterCount > 0 || hasSprite || hasMesh || hasRibbon || hasSplat) {
            programs.prewarmDefaults(LumenGpu.getDevice().createCommandEncoder());
            int sortCompiled = programs.prewarmSortAndIdStages();
            if (sortCompiled > 0 || simStagesWarmed > 0) {
                LOGGER.info("LumenFX pipeline prewarm [niagara_compute]: precompiled {} sort/id/ribbon/splat and {} emitter simulation compute stages (skeletal={})",
                        sortCompiled, simStagesWarmed, hasSkeletalMesh);
            }
        }
    }

    private record WarmupBatchKey(int kindOrdinal, Identifier shader, MaterialDefinition.Blend blend,
                                  boolean sceneColor, boolean flagA, boolean flagB) { }

    private record WarmupFormatMaterialKey(int kindOrdinal, int formatFlags, MaterialDefinition material) { }

    /**
     * Executes isolated, silent offscreen 1x1 dry-run waves over loaded Niagara and JSON/ribbon
     * definitions so per-emitter allocation histories, GPU compute dispatches, ribbon trail caches,
     * indirect draws, VAO/sampler bindings, and JIT hot paths are warmed ahead of gameplay.
     */
    private void prewarmNiagaraExecution(Resources snapshot, @Nullable NiagaraGpuPrograms programs) {
        final int WARMUP_TICKS = 10;
        final float WARMUP_DT = 0.08f;
        final long WALL_CLOCK_BUDGET_NS = 6_000_000_000L;

        var level = Minecraft.getInstance().level;
        var device = LumenGpu.tryGetDevice();
        if (level == null || device == null || !LumenGpu.isOnRenderThread()) return;
        var allDefinitions = snapshot.definitions().values();
        if (allDefinitions.isEmpty()) return;
        var selected = selectWarmupDefinitions(snapshot.definitions());
        if (selected.isEmpty()) {
            niagaraExecutionPrewarmed = true;
            return;
        }
        niagaraExecutionPrewarmed = true;
        long startNs = System.nanoTime();
        boolean hadCameraShakes = VfxCameraShakes.activeCount() > 0;
        boolean hadPostProcesses = VfxPostProcesses.activeCount() > 0;
        boolean useJsonGpu = jsonGpuEngine.isAvailable() && !jsonGpuEngine.hasLiveEmitters();
        var offscreenFormat = WorldHdrCapture.INSTANCE.externalSceneOwner()
                ? LumenGpuFormat.RGBA8_UNORM
                : LumenGpuFormat.RGBA16_FLOAT;
        var offscreen = new LumenTextureTarget(
                "LumenFX.NiagaraExecutionPrewarm", 1, 1, true, offscreenFormat);
        var declarations = PrewarmPriorityRegistry.INSTANCE.resourceDeclarations();
        var ids = new IdentityHashMap<EffectDefinition, Identifier>();
        snapshot.definitions().forEach((id, definition) -> ids.put(definition, id));
        var warmupJsonSubmissions = new JsonGpuSimulationEngine.SubmissionList(jsonGpuEngine);
        var seenBatches = new HashSet<WarmupBatchKey>();
        var seenFormatMaterials = new HashSet<WarmupFormatMaterialKey>();
        int warmedDefinitions = 0;
        int totalGpuSprites = 0;
        int totalGpuMeshes = 0;
        int totalCpuMeshes = 0;
        int totalGpuRibbons = 0;
        int totalCpuRibbons = 0;
        try {
            if (offscreen.getColorTexture() != null && offscreen.getDepthTexture() != null) {
                device.createCommandEncoder().clearColorAndDepthTextures(
                        offscreen.getColorTexture(), new Vector4f(0, 0, 0, 0),
                        offscreen.getDepthTexture(), 1.0);
            }
            var cameraPos = new Vec3(0.0, 0.0, 2.0);
            var orientation = new Quaternionf();
            var modelView = new Matrix4f();
            var projection = new Matrix4f().perspective((float) Math.toRadians(60.0), 1.0f, 0.05f, 64.0f,
                    device.getDeviceInfo().isZZeroToOne());
            var viewProj = new Matrix4f(projection).mul(modelView);
            var cameraFrame = NiagaraCameraFrame.capture(cameraPos, orientation, 60.0f, 1, 1, 5.0f);
            float lodDistance = SourceViewLod.factor(projection);
            var meshView = new MeshView(
                    projection, modelView, device.getDeviceInfo().isZZeroToOne(), lodDistance, meshPlatform());
            boolean computeSorting = programs != null && ComputeRuntime.supportsStorageBufferKernels(device);
            boolean computeRibbons = programs != null && programs.supportsRibbonGeneration();
            var plan = new NiagaraTickClock.Plan(1, WARMUP_DT, WARMUP_DT, false);

            var queue = new ExecutionPrewarmQueue(selected.size(), WALL_CLOCK_BUDGET_NS);
            while (queue.hasTime(System.nanoTime() - startNs)) {
                int waveStart = queue.start();
                int waveEnd = queue.end();
                var warmupWorldSim = new NiagaraWorldSystemSimulation();
                // Failed dry runs must not suppress a shader in a later retry.
                var knownBatches = new HashSet<>(seenBatches);
                var knownFormats = new HashSet<>(seenFormatMaterials);
                int sprites = totalGpuSprites, meshes = totalGpuMeshes, cpuMeshes = totalCpuMeshes;
                int ribbons = totalGpuRibbons, cpuRibbons = totalCpuRibbons;
                var waveHandles = new ArrayList<EffectHandle>(waveEnd - waveStart);
                var waveInstances = new ArrayList<EffectInstance>(waveEnd - waveStart);
                try {
                    for (int i = waveStart; i < waveEnd; i++) {
                        var handle = new EffectHandle(Vec3.ZERO);
                        handle.setNiagaraAudioBackend(playback -> null);
                        var id = ids.get(selected.get(i));
                        var bucket = declarations.byNamespace().get(id.getNamespace());
                        if (bucket != null) {
                            var profile = bucket.collisionProfiles().get(id);
                            if (profile != null) handle.setNiagaraCollisionWorld(profile.bind(level));
                        }
                        waveHandles.add(handle);
                        waveInstances.add(new EffectInstance(selected.get(i), handle, 1L + i, level));
                    }

                    // Ten 80ms dry-run ticks (800ms simulated time) with moving handles so delayed bursts,
                    // ribbon trails, allocation histories, and HotSpot C2 JIT hot paths warm before gameplay.
                    for (int tick = 0; tick < WARMUP_TICKS; tick++) {
                        boolean collectAndDraw = tick == 1 || tick == 4 || tick == WARMUP_TICKS - 1;
                        double simTime = (tick + 1) * (double) WARMUP_DT;
                        var tickPos = new Vec3(tick * 0.25, 0.0, 0.0);
                        for (int i = 0; i < waveHandles.size(); i++) {
                            waveHandles.get(i).moveTo(tickPos);
                        }
                        for (var builder : builders) {
                            builder.begin(cameraPos, orientation, meshView, lodDistance, modelView, WARMUP_DT, Vec3.ZERO);
                            builder.computeRibbonsAvailable(computeRibbons);
                            builder.computeSortingAvailable(computeSorting);
                            builder.particleMotionActive(false);
                        }
                        frameEmitters.clear();
                        warmupJsonSubmissions.clear();
                        warmupWorldSim.beginTick(NiagaraWorldSystemSimulation.Phase.Render, WARMUP_DT);
                        for (var instance : waveInstances) {
                            instance.tickPlan(plan);
                            instance.beginSimulationFrame(simTime);
                            if (!instance.isNiagara() && useJsonGpu && instance.collectJsonGpuSubmissions(warmupJsonSubmissions)) {
                                continue;
                            }
                            instance.trackWorldSimulation(warmupWorldSim, NiagaraWorldSystemSimulation.Phase.Render, false);
                            frameEmitters.addAll(instance.prepareSimulationStep(
                                    simTime, simTime, simTime, cameraPos, cameraFrame, 0, warmupWorldSim, false));
                        }
                        for (var step : warmupWorldSim.stagePendingSystemSteps()) {
                            step.execute();
                            step.finish();
                        }
                        int partitions = frameEmitters.isEmpty() ? 0 : executeEmitters(true);
                        for (var instance : waveInstances) {
                            instance.finishFrameSimulationStep(level, programs, 0);
                        }
                        frameEmitters.clear();

                        var localMeshes = new ArrayList<EffectMesh>();
                        var localCpuMeshSources = new ArrayList<CpuMeshSceneInput>();
                        var localCpuSpriteSources = new ArrayList<NiagaraCpuSpriteCompute.Source>();
                        var localCpuRibbonSources = new ArrayList<NiagaraCpuRibbonCompute.Source>();
                        for (int i = 0; i < partitions; i++) {
                            localMeshes.addAll(builders[i].finish());
                            localCpuMeshSources.addAll(builders[i].sceneMeshes());
                            localCpuSpriteSources.addAll(builders[i].computeSprites());
                            localCpuRibbonSources.addAll(builders[i].computeRibbons());
                        }
                        for (var builder : builders) builder.clear();

                        var encoder = device.createCommandEncoder();
                        List<JsonGpuDrawBatch> localJsonGpuBatches = List.of();
                        if (!warmupJsonSubmissions.isEmpty()) {
                            localJsonGpuBatches = jsonGpuEngine.stepAndEmit(encoder, warmupJsonSubmissions,
                                    simTime, WARMUP_DT, false, cameraPos, viewProj);
                            warmupJsonSubmissions.clear();
                        }

                        var localGpuRibbons = new ArrayList<NiagaraGpuRibbonFrame>();
                        List<NiagaraGpuSpriteFrame> localGpuSprites = List.of();
                        List<NiagaraGpuMeshFrame> localGpuMeshes = List.of();
                        if (programs != null) {
                            var viewFrame = new NiagaraGpuView.Frame(
                                    cameraFrame, modelView, projection, projection, projection,
                                    1, 1, simTime, simTime, WARMUP_DT, WARMUP_DT, 1.0f);
                            var gpuView = new NiagaraGpuView(viewFrame, null, device.getDeviceInfo().isZZeroToOne(), NiagaraSceneInputs.EMPTY);
                            for (var instance : waveInstances) {
                                if (instance.hasGpuEmitters()) instance.prepareAnalyticRenderers(encoder, programs);
                            }
                            EffectInstance.dispatchPreparedGpu(waveInstances, encoder, programs, this::niagaraShaders,
                                    gpuView, offscreen.getDepthTextureView());

                            var localGpuTasks = new ArrayList<NiagaraGpuSpriteCollector.Task>();
                            var localGpuMeshTasks = new ArrayList<NiagaraGpuMeshCollector.Task>();
                            var localLights = new ArrayList<ParticleLight>();
                            var localDecals = new ArrayList<ParticleDecal>();
                            var localVolumes = new ArrayList<NiagaraVolumeInstance>();
                            for (var instance : waveInstances) {
                                if (!instance.hasGpuEmitters()) continue;
                                if (collectAndDraw) {
                                    instance.appendGpuRenderers(encoder, programs, this::niagaraShaders, cameraPos, orientation,
                                            instance.gpuSortDepth(cameraPos, meshView), false, false, false, lodDistance, gpuView, offscreen,
                                            localGpuTasks, localGpuRibbons, meshView, localGpuMeshTasks, localLights, localDecals, localVolumes,
                                            null, EffectInstance.GpuRenderPhase.ALL, true, null);
                                }
                                instance.finishGpuFrame(encoder);
                            }
                            if (collectAndDraw) {
                                if (!localCpuMeshSources.isEmpty()) {
                                    if (cpuMeshCollector == null) cpuMeshCollector = new CpuMeshSceneCollector(programs);
                                    cpuMeshCollector.append(encoder, localCpuMeshSources, cameraPos, orientation, meshView, localGpuMeshTasks);
                                }
                                if (!localCpuSpriteSources.isEmpty()) {
                                    if (cpuSpriteCompute == null) cpuSpriteCompute = new NiagaraCpuSpriteCompute(programs);
                                    cpuSpriteCompute.append(encoder, localCpuSpriteSources, cameraPos, orientation, meshView, localGpuTasks, null);
                                }
                                if (!localCpuRibbonSources.isEmpty() && computeRibbons) {
                                    if (cpuRibbonCompute == null) cpuRibbonCompute = new NiagaraCpuRibbonCompute(programs, false);
                                    cpuRibbonCompute.append(encoder, localCpuRibbonSources, cameraPos, meshView, lodDistance, localGpuRibbons, null);
                                }
                                if (!localGpuTasks.isEmpty()) {
                                    if (gpuSpriteCollector == null) gpuSpriteCollector = new NiagaraGpuSpriteCollector(programs);
                                    localGpuSprites = gpuSpriteCollector.prepare(encoder, localGpuTasks);
                                }
                                if (!localGpuMeshTasks.isEmpty()) {
                                    if (gpuMeshCollector == null) gpuMeshCollector = new NiagaraGpuMeshCollector(programs);
                                    localGpuMeshes = gpuMeshCollector.prepare(encoder, localGpuMeshTasks, meshScenePrograms,
                                            new MeshSceneView(orientation, cameraPos, null, WARMUP_DT),
                                            gpuView);
                                }
                            }
                        }
                        for (var instance : waveInstances) instance.finishPreparedFrame();

                        if (collectAndDraw && (!localMeshes.isEmpty() || !localGpuSprites.isEmpty()
                                || !localGpuMeshes.isEmpty() || !localGpuRibbons.isEmpty()
                                || !localJsonGpuBatches.isEmpty())) {
                            // Deduplicate across the full prewarm by pipeline signature AND distinct (vertex format, material)
                            // so every shader, VAO, texture, and sampler binding path executes at least once before gameplay.
                            var sampleMeshes = new ArrayList<EffectMesh>(localMeshes.size());
                            for (var mesh : localMeshes) {
                                var mat = mesh.key().material();
                                int kindOrd = mesh.key().kind().ordinal();
                                boolean isCutout = mesh.key().cutout() != null;
                                boolean hasVertMat = mat.vertexMaterial() != null;
                                int fmtFlags = (mesh.key().widthSegments() << 4)
                                        | (isCutout ? 1 : 0) | (hasVertMat ? 2 : 0) | (mesh.key().disableCull() ? 4 : 0);
                                boolean novel = seenBatches.add(new WarmupBatchKey(kindOrd, mat.fragmentShader(),
                                        mat.blend(), mat.sceneColor(), isCutout, hasVertMat))
                                        | seenFormatMaterials.add(new WarmupFormatMaterialKey(kindOrd, fmtFlags, mat));
                                if (novel) {
                                    sampleMeshes.add(mesh);
                                    if (mesh.key().kind() == EffectMesh.Kind.RIBBON) totalCpuRibbons++;
                                    else totalCpuMeshes++;
                                }
                            }
                            var sampleSprites = new ArrayList<NiagaraGpuSpriteFrame>(localGpuSprites.size());
                            for (var sprite : localGpuSprites) {
                                var mat = sprite.material();
                                boolean isCutout = sprite.cutout() != null;
                                boolean hasVertMat = mat.vertexMaterial() != null;
                                int fmtFlags = (isCutout ? 1 : 0) | (hasVertMat ? 2 : 0);
                                boolean novel = seenBatches.add(new WarmupBatchKey(10, mat.fragmentShader(),
                                        mat.blend(), mat.sceneColor(), isCutout, hasVertMat))
                                        | seenFormatMaterials.add(new WarmupFormatMaterialKey(10, fmtFlags, mat));
                                if (novel) {
                                    sampleSprites.add(sprite);
                                    totalGpuSprites++;
                                }
                            }
                            var sampleGpuMeshes = new ArrayList<NiagaraGpuMeshFrame>(localGpuMeshes.size());
                            for (var gpuMesh : localGpuMeshes) {
                                var mat = gpuMesh.material();
                                boolean hasScene = gpuMesh.preparedScene() != null;
                                boolean hasVertMat = mat.vertexMaterial() != null;
                                int fmtFlags = (hasScene ? 1 : 0) | (hasVertMat ? 2 : 0);
                                boolean novel = seenBatches.add(new WarmupBatchKey(11, mat.fragmentShader(),
                                        mat.blend(), mat.sceneColor(), hasScene, hasVertMat))
                                        | seenFormatMaterials.add(new WarmupFormatMaterialKey(11, fmtFlags, mat));
                                if (novel) {
                                    sampleGpuMeshes.add(gpuMesh);
                                    totalGpuMeshes++;
                                }
                            }
                            var sampleRibbons = new ArrayList<NiagaraGpuRibbonFrame>(localGpuRibbons.size());
                            for (var ribbon : localGpuRibbons) {
                                var mat = ribbon.material();
                                boolean disableCull = ribbon.disableCull();
                                boolean hasVertMat = mat.vertexMaterial() != null;
                                int fmtFlags = (disableCull ? 1 : 0) | (hasVertMat ? 2 : 0);
                                boolean novel = seenBatches.add(new WarmupBatchKey(12, mat.fragmentShader(),
                                        mat.blend(), mat.sceneColor(), disableCull, hasVertMat))
                                        | seenFormatMaterials.add(new WarmupFormatMaterialKey(12, fmtFlags, mat));
                                if (novel) {
                                    sampleRibbons.add(ribbon);
                                    totalGpuRibbons++;
                                }
                            }
                            var sampleJsonGpuBatches = new ArrayList<JsonGpuDrawBatch>(localJsonGpuBatches.size());
                            for (var batch : localJsonGpuBatches) {
                                var mat = batch.material();
                                int kindOrd = 13 + batch.kind().ordinal();
                                boolean isRibbon = batch.kind() == EffectMesh.Kind.RIBBON;
                                boolean hasVertMat = mat.vertexMaterial() != null;
                                int fmtFlags = (batch.widthSegments() << 2) | (hasVertMat ? 1 : 0);
                                boolean novel = seenBatches.add(new WarmupBatchKey(kindOrd, mat.fragmentShader(),
                                        mat.blend(), mat.sceneColor(), isRibbon, hasVertMat))
                                        | seenFormatMaterials.add(new WarmupFormatMaterialKey(kindOrd, fmtFlags, mat));
                                if (novel) {
                                    sampleJsonGpuBatches.add(batch);
                                    if (isRibbon) totalGpuRibbons++;
                                    else totalGpuSprites++;
                                }
                            }
                            if (!sampleMeshes.isEmpty() || !sampleSprites.isEmpty() || !sampleGpuMeshes.isEmpty()
                                    || !sampleRibbons.isEmpty() || !sampleJsonGpuBatches.isEmpty()) {
                                var warmupFrame = new EffectFrame(snapshot.generation(), simTime, simTime, simTime,
                                        sampleMeshes, sampleSprites, sampleRibbons, WARMUP_DT, sampleGpuMeshes,
                                        null, List.of(), List.of(), List.of(), List.of(), List.of(), sampleJsonGpuBatches);
                                renderer.runPrewarmDryRun(() ->
                                        renderIsolatedPreviewFrame(warmupFrame, modelView, projection, orientation, cameraPos, offscreen));
                            }
                        }
                    }
                    warmedDefinitions += waveInstances.size();
                    if (PipelinePrewarmTrace.ENABLED) {
                        LOGGER.info("LumenFX execution prewarm [{}, {}): {}", waveStart, waveEnd,
                                selected.subList(waveStart, waveEnd).stream().map(ids::get).toList());
                    }
                    queue.complete();
                } catch (RuntimeException ex) {
                    seenBatches = knownBatches;
                    seenFormatMaterials = knownFormats;
                    totalGpuSprites = sprites;
                    totalGpuMeshes = meshes;
                    totalCpuMeshes = cpuMeshes;
                    totalGpuRibbons = ribbons;
                    totalCpuRibbons = cpuRibbons;
                    if (queue.retryIndividually()) {
                        LOGGER.warn("LumenFX pipeline prewarm [niagara_exec]: isolating batch [{}, {}) after {}",
                                waveStart, waveEnd, ex.getMessage());
                    } else {
                        LOGGER.warn("LumenFX pipeline prewarm [niagara_exec]: skipped definition {} ({}) due to {}",
                                waveStart, ids.get(selected.get(waveStart)), ex.getMessage());
                    }
                } finally {
                    frameEmitters.clear();
                    warmupJsonSubmissions.clear();
                    for (var builder : builders) builder.clear();
                    warmupWorldSim.discardPending();
                    for (var instance : waveInstances) {
                        instance.close();
                    }
                    if (useJsonGpu && jsonGpuEngine.hasLiveEmitters()) {
                        jsonGpuEngine.stepAndEmit(device.createCommandEncoder(), warmupJsonSubmissions,
                                0.0, 0.0f, false, cameraPos, null);
                    }
                    if (!hadCameraShakes) VfxCameraShakes.clearAll();
                    if (!hadPostProcesses) VfxPostProcesses.clearAll();
                }
            }
            if (queue.pending() > 0) {
                LOGGER.warn("LumenFX pipeline prewarm [niagara_exec]: budget reached, {} definitions still pending",
                        queue.pending());
            }
            LOGGER.info("LumenFX pipeline prewarm [niagara_exec]: warmed {}/{} definition(s) (selected={}, failed={}, pending={}, gpuSprites={}, gpuMeshes={}, cpuMeshes={}, gpuRibbons={}, cpuRibbons={}) in {} ms",
                    warmedDefinitions, allDefinitions.size(), selected.size(), queue.failed(), queue.pending(), totalGpuSprites, totalGpuMeshes, totalCpuMeshes, totalGpuRibbons, totalCpuRibbons,
                    String.format(Locale.ROOT, "%.2f", (System.nanoTime() - startNs) / 1_000_000.0));
        } finally {
            frameEmitters.clear();
            warmupJsonSubmissions.clear();
            for (var builder : builders) builder.clear();
            if (!hadCameraShakes) VfxCameraShakes.clearAll();
            if (!hadPostProcesses) VfxPostProcesses.clearAll();
            offscreen.destroyBuffers();
        }
    }

    /**
     * Cover the distinct Niagara features, then share the remaining bounded execution budget
     * between explicit priorities and both simulation paths.
     */
    private static List<EffectDefinition> selectWarmupDefinitions(Map<Identifier, EffectDefinition> loaded) {
        // Feature ties and the stable complexity sort inherit this order. Map.copyOf has no stable traversal.
        var definitions = new TreeMap<>(loaded).values();
        final int MAX_WARMUP_DEFINITIONS = ExecutionPrewarmQueue.LIMIT;
        final int BIT_GPU_SPRITE = 1 << 0;
        final int BIT_GPU_MESH = 1 << 1;
        final int BIT_CPU_SPRITE = 1 << 2;
        final int BIT_CPU_MESH = 1 << 3;
        final int BIT_GPU_RIBBON = 1 << 4;
        final int BIT_CPU_RIBBON = 1 << 5;
        final int BIT_SPLAT = 1 << 6;
        final int BIT_LIGHT = 1 << 7;
        final int BIT_DECAL = 1 << 8;
        final int BIT_COMPONENT = 1 << 9;
        final int BIT_SKELETAL_MESH = 1 << 10;
        final int BIT_STATELESS_GPU = 1 << 11;
        final int BIT_SCENE_COLOR = 1 << 12;
        final int BIT_POST_PROCESS = 1 << 13;
        final int BIT_MATERIAL_SLOT_PARAMS = 1 << 14;
        final int GPU_BITS = BIT_GPU_SPRITE | BIT_GPU_MESH | BIT_GPU_RIBBON | BIT_STATELESS_GPU;

        var masks = new LinkedHashMap<EffectDefinition, Integer>();
        var scores = new IdentityHashMap<EffectDefinition, Integer>();
        var niagaraCandidates = new ArrayList<EffectDefinition>();
        var jsonCandidates = new ArrayList<EffectDefinition>();
        int allBits = 0;
        for (var effect : definitions) {
            if (effect == null) continue;
            var niagara = effect.niagara();
            if (niagara != null) {
                if (niagara.emitters().isEmpty()) continue;
                int mask = 0;
                if (!niagara.skeletalMeshInputs().isEmpty()) mask |= BIT_SKELETAL_MESH;
                if (!niagara.gaussianSplatInputs().isEmpty()) mask |= BIT_SPLAT;
                for (var mat : effect.materials().values()) {
                    if (mat.sceneColor()) {
                        mask |= BIT_SCENE_COLOR;
                        break;
                    }
                }
                var gpuEmitterNames = new HashSet<String>();
                for (var emitter : niagara.emitters()) {
                    var sim = emitter.simulation();
                    if (sim instanceof NiagaraDefinition.GpuSimulation gpu) {
                        gpuEmitterNames.add(emitter.name());
                        var meta = gpu.metadataView();
                        if ((mask & BIT_SKELETAL_MESH) == 0 && meta.has("interfaces") && meta.get("interfaces").isJsonArray()) {
                            for (var iface : meta.getAsJsonArray("interfaces")) {
                                if (iface.isJsonObject() && iface.getAsJsonObject().has("class")
                                        && "NiagaraDataInterfaceSkeletalMesh".equals(iface.getAsJsonObject().get("class").getAsString())) {
                                    mask |= BIT_SKELETAL_MESH;
                                    break;
                                }
                            }
                        }
                    } else if (sim instanceof NiagaraDefinition.StatelessSimulation stateless
                            && stateless.target().equals("GPUComputeSim")) {
                        gpuEmitterNames.add(emitter.name());
                        mask |= BIT_STATELESS_GPU;
                    }
                    for (var nr : emitter.renderers()) {
                        var component = nr.component();
                        if (component == null) continue;
                        mask |= BIT_COMPONENT;
                        String lowerClass = component.sourceClass().toLowerCase(Locale.ROOT);
                        if (lowerClass.contains("postprocesscomponent")) mask |= BIT_POST_PROCESS;
                        int outputs = VfxComponents.sceneOutputs(component.sourceClass());
                        if ((outputs & 1) != 0) mask |= BIT_LIGHT;
                        if ((outputs & 2) != 0) mask |= BIT_DECAL;
                        if ((mask & BIT_MATERIAL_SLOT_PARAMS) == 0 && hasMaterialSlotParameterComponent(component)) {
                            mask |= BIT_MATERIAL_SLOT_PARAMS;
                        }
                    }
                }
                int ribbonOrMeshCount = 0;
                for (var emitterDef : effect.emitters()) {
                    boolean isGpu = gpuEmitterNames.contains(emitterDef.name());
                    switch (emitterDef.renderer()) {
                        case SPRITE -> mask |= isGpu ? BIT_GPU_SPRITE : BIT_CPU_SPRITE;
                        case MESH -> { mask |= isGpu ? BIT_GPU_MESH : BIT_CPU_MESH; ribbonOrMeshCount++; }
                        case RIBBON, BEAM -> { mask |= isGpu ? BIT_GPU_RIBBON : BIT_CPU_RIBBON; ribbonOrMeshCount++; }
                        case SPLAT -> mask |= BIT_SPLAT;
                        case LIGHT -> mask |= BIT_LIGHT;
                        case DECAL -> mask |= BIT_DECAL;
                        default -> { }
                    }
                }
                int complexity = gpuEmitterNames.size() * 4 + niagara.emitters().size() * 2
                        + ribbonOrMeshCount * 2 + Integer.bitCount(mask);
                scores.put(effect, complexity);
                niagaraCandidates.add(effect);
                if (mask != 0) {
                    masks.put(effect, mask);
                    allBits |= mask;
                }
            } else if (!effect.emitters().isEmpty()) {
                int ribbonCount = 0;
                for (var emitterDef : effect.emitters()) {
                    if (emitterDef.renderer() == EmitterDefinition.Renderer.RIBBON
                            || emitterDef.renderer() == EmitterDefinition.Renderer.BEAM) {
                        ribbonCount++;
                    }
                }
                scores.put(effect, effect.emitters().size() * 2 + ribbonCount * 3);
                jsonCandidates.add(effect);
            }
        }
        if (niagaraCandidates.isEmpty() && jsonCandidates.isEmpty()) return List.of();
        var selected = new ArrayList<EffectDefinition>(Math.min(MAX_WARMUP_DEFINITIONS,
                niagaraCandidates.size() + jsonCandidates.size()));
        var chosen = Collections.newSetFromMap(new IdentityHashMap<EffectDefinition, Boolean>());
        int uncovered = allBits;
        while (uncovered != 0 && selected.size() < MAX_WARMUP_DEFINITIONS) {
            EffectDefinition best = null;
            int bestGain = 0;
            int bestScore = -1;
            for (var entry : masks.entrySet()) {
                var candidate = entry.getKey();
                if (chosen.contains(candidate)) continue;
                int mask = entry.getValue();
                int gain = Integer.bitCount(mask & uncovered);
                if (gain == 0) continue;
                int score = gain * 8 + scores.getOrDefault(candidate, 0) + ((mask & GPU_BITS) != 0 ? 1 : 0);
                if (gain > bestGain || (gain == bestGain && score > bestScore)) {
                    bestGain = gain;
                    bestScore = score;
                    best = candidate;
                }
            }
            if (best == null) break;
            selected.add(best);
            chosen.add(best);
            uncovered &= ~masks.get(best);
        }
        Comparator<EffectDefinition> byComplexityDesc = (a, b) ->
                Integer.compare(scores.getOrDefault(b, 0), scores.getOrDefault(a, 0));
        niagaraCandidates.sort(byComplexityDesc);
        jsonCandidates.sort(byComplexityDesc);
        var priorities = new ArrayList<EffectDefinition>();
        for (var id : PrewarmPriorityRegistry.INSTANCE.resolveExecutionPriorities()) {
            var candidate = loaded.get(id);
            if (candidate != null && scores.containsKey(candidate)) priorities.add(candidate);
        }
        ExecutionPrewarmQueue.fill(selected, priorities, niagaraCandidates, jsonCandidates);
        return selected;
    }

    private static boolean hasMaterialSlotParameterComponent(
            ComponentRendererSettings component) {
        String lowerClass = component.sourceClass().toLowerCase(Locale.ROOT);
        if (lowerClass.contains("material")) return true;
        for (var binding : component.bindings()) {
            String prop = binding.property().toLowerCase(Locale.ROOT);
            if (prop.contains("paramval") || prop.contains("slotindex") || prop.contains("parametername")) {
                return true;
            }
        }
        return false;
    }

    private boolean resourcesNeedGlobalDistanceField() {
        Resources snapshot = resources;
        var platform = NiagaraPlatforms.snapshot();
        if (distanceFieldNeedGeneration == snapshot.generation() && distanceFieldNeedPlatform == platform) {
            return resourcesNeedGlobalDistanceField;
        }
        boolean needed = false;
        if (platform.distanceFieldClipmapCount() > 0 && platform.globalDistanceFieldTraceSupported()) {
            outer:
            for (var effect : snapshot.definitions().values()) {
                var niagara = effect.niagara();
                if (niagara == null) continue;
                for (var emitter : niagara.emitters()) {
                    if (emitter.simulation() instanceof NiagaraDefinition.GpuSimulation gpu) {
                        var shaders = snapshot.niagaraShaders().get(NiagaraGpuBatchDispatcher.shaderId(gpu));
                        if (shaders != null && (NiagaraGpuBatchDispatcher.opaqueInputs(shaders, gpu.metadataView(), platform)
                                & NiagaraGpuBatchDispatcher.READ_GLOBAL_DISTANCE_FIELD) != 0) {
                            needed = true;
                            break outer;
                        }
                    }
                }
            }
        }
        distanceFieldNeedGeneration = snapshot.generation();
        distanceFieldNeedPlatform = platform;
        resourcesNeedGlobalDistanceField = needed;
        return needed;
    }

    /** Advances the global FX budget and idle GPU pool reclamation once per render frame across all backends. */
    public void beginRenderBudgetFrame(long frameSequence) {
        if (lastBudgetFrameSequence == frameSequence) return;
        lastBudgetFrameSequence = frameSequence;
        var budget = LumenGlobalFxBudget.INSTANCE;
        budget.beginFrame();
        long memoryFrame = budget.frameIndex();
        if (LumenGpu.isInstalled() && LumenGpu.isOnRenderThread()) jsonGpuEngine.maintainBuffers(memoryFrame);
        LumenGpuResourcePool.INSTANCE.reclaimIdle(memoryFrame, LumenGpuResourcePool.DEFAULT_MAX_IDLE_FRAMES);
        if (jsonGpuPrewarmPending && LumenGpu.isInstalled() && LumenGpu.isOnRenderThread()) {
            prewarmGpuEngine();
        }
        if (renderPipelinesPrewarmPending && LumenGpu.isInstalled() && LumenGpu.isOnRenderThread()) {
            prewarmRenderPipelines();
        }
        ensureNiagaraExecutionPrewarmed();
        if (niagaraPrograms != null && resourcesNeedGlobalDistanceField()
                && LumenGpu.isInstalled() && LumenGpu.isOnRenderThread() && LumenGpu.tryGetDevice() != null) {
            var level = Minecraft.getInstance().level;
            if (level != null) {
                var cameraFrame = captureBeforeCamera(LumenMcCompat.mainCamera());
                if (cameraFrame != null) {
                    worldDistanceField.prepare(level, cameraFrame, NiagaraPlatforms.snapshot(),
                            Minecraft.getInstance().options.getEffectiveRenderDistance(),
                            WorldHdrCapture.INSTANCE.cameraCutVersion(), frameSequence);
                }
            }
        }
    }

    public void releaseRenderResources() {
        requireClientThread();
        try (var teardown = new EffectTeardown()) {
            releaseRenderResources(teardown);
        }
    }

    private void releaseRenderResources(EffectTeardown teardown) {
        teardown.run(RenderUploadBatch::cancelPending);
        materialReload = CompletableFuture.completedFuture(null);
        NiagaraRuntimeProfiler.dumpSummary("releaseRenderResources");
        clearHostSimulationFrame();
        teardown.run(componentPool::clear);
        NiagaraGpuParticleExportReadbacks.clear();
        NiagaraGpuCacheReadbacks.clear(null);
        volumeRenderer.close();
        WorldSurfaceOverlayRuntime.closeAndClear();
        debugLineRenderer.clear();
        if (gaussianSplatRenderer != null) {
            gaussianSplatRenderer.close();
            gaussianSplatRenderer = null;
        }
        NiagaraParticleExportCallbacks.clear();
        NiagaraDataChannelWorlds.clear();
        NiagaraGpuDataChannelWorlds.clear();
        NiagaraGpuDataChannelReadbacks.clear(null);
        MinecraftNiagaraAudio.INSTANCE.clearWaves();
        NiagaraAudioBusAnalysis.clear();
        NiagaraAudioBuses.clear();
        worldSystemSimulation.clear();
        niagaraScalability.clear();
        niagaraRenderVisibility.close();
        niagaraFxBudget.clear();
        worldDistanceField.close();
        if (neutralAerialPerspective != null) {
            neutralAerialPerspective.close();
            neutralAerialPerspective = null;
        }
        niagaraSceneGBuffer.close();
        opaqueSceneColor.close();
        particleMotionView.reset();
        renderResourcesReleased = true;
        previousGpuView = null; gpuViewLevel = null; gpuViewCutVersion = Long.MIN_VALUE;
        queuedGpuFrames = 0;
        teardown.run(playback::discardFrameEffects);
        meshStreaming.clearResidency();
        skeletalMeshStreaming.clearResidency();
        NiagaraGpuSkeletalMeshBindings.clearPrewarmedPool();
        resources.virtualTextures().clearResidency();
        NiagaraManagedSceneCaptures.INSTANCE.close();
        if (gpuSpriteCollector != null) { gpuSpriteCollector.close(); gpuSpriteCollector = null; }
        if (gpuMeshCollector != null) { gpuMeshCollector.close(); gpuMeshCollector = null; }
        if (postOpaqueSprites != null) { postOpaqueSprites.close(); postOpaqueSprites = null; }
        if (postOpaqueMeshes != null) { postOpaqueMeshes.close(); postOpaqueMeshes = null; }
        if (cpuMeshCollector != null) { cpuMeshCollector.close(); cpuMeshCollector = null; }
        if (cpuRibbonCompute != null) { cpuRibbonCompute.close(); cpuRibbonCompute = null; }
        if (cpuSpriteCompute != null) { cpuSpriteCompute.close(); cpuSpriteCompute = null; }
        if (cpuSplatCollector != null) { cpuSplatCollector.close(); cpuSplatCollector = null; }
        frameCpuMeshSources.clear();
        frameCpuRibbonSources.clear();
        frameCpuSpriteSources.clear();
        frameCpuSplatSources.clear();
        jsonGpuEngine.close();
        frameJsonGpuSubmissions.clear();
        jsonGpuPrewarmPending = true;
        renderPipelinesPrewarmPending = true;
        niagaraExecutionPrewarmed = false;
        LumenGpuResourcePool.INSTANCE.close();
        renderer.releaseBuffers();
        particleShadows.close();
        particleCustomDepth.close();
        MaterialCollectionUniforms.INSTANCE.close();
        retiredPointLights.clear();
        WorldHdrCapture.INSTANCE.release();
        if (naniteRenderer != null) { naniteRenderer.close(); naniteRenderer = null; }
        if (naniteInstances != null) { naniteInstances.close(); naniteInstances = null; }
        if (niagaraPrograms != null) { niagaraPrograms.close(); niagaraPrograms = null; }
        if (meshScenePrograms != null) { meshScenePrograms.close(); meshScenePrograms = null; }
        MaterialTextureBindings.clearSharedSamplers();
    }

    public MeshScenePrograms meshScenePrograms() {
        return Objects.requireNonNull(meshScenePrograms, "Mesh scene programs were not prepared for this resource generation");
    }

    public boolean hasActiveLightRenderers() {
        return hasActiveSceneRenderers(1);
    }

    public boolean hasActiveSceneRenderers() { return hasActiveSceneRenderers(3); }
    public boolean hasActiveDecalRenderers() { return hasActiveSceneRenderers(2); }
    public boolean hasActiveSceneStages() { return hasActiveSceneRenderers(NATIVE_OPAQUE_SCENE); }

    public boolean hasActiveGBufferReaders() { return hasActiveSceneRenderers(NiagaraGpuBatchDispatcher.READ_CAPTURED_GBUFFER); }
    public boolean hasActiveLitOpaqueMaterials() { return hasActiveSceneRenderers(OPAQUE_MATERIAL_LIGHTING); }
    public boolean hasActiveNiagaraVelocityReaders() { return hasActiveSceneRenderers(SCENE_VELOCITY_READER); }
    public boolean hasActiveSubsurfaceHistory() {
        return LegacySubsurfaceScattering.usesBurleyHistory(NiagaraPlatforms.snapshot())
                && hasActiveSceneRenderers(SUBSURFACE_HISTORY);
    }

    private boolean hasActiveSceneRenderers(int mask) {
        var level = Minecraft.getInstance().level;
        long generation = resources.generation();
        int particleGeneration = WorldEffectPlayback.worldResetEpoch();
        if (playback.hasFrameEffects() && activeScope != null && activeScope.current(level, generation, particleGeneration)) {
            for (var value : playback.activeEffects()) {
                if (value instanceof FrameEffect effect && effect.handle().isAlive()
                        && (hasActiveInstanceSceneRenderers(effect.instance(), effect.handle(), mask)
                            || (mask & NiagaraGpuBatchDispatcher.POST_OPAQUE_SCENE) != 0
                                && effect.instance().requiresCurrentGpuDataChannel())) return true;
            }
        }
        if (!pending.isEmpty()) {
            for (var value : pending) {
                if (value.sequence() <= sceneRegistrationBoundary
                        && value.scope().current(level, generation, particleGeneration) && value.handle().isAlive()
                        && hasSceneRenderers(value.definition(), value.handle(), mask)) return true;
            }
        }
        return false;
    }

    private int definitionCapabilities(EffectDefinition definition) {
        var platform = NiagaraPlatforms.snapshot();
        long generation = resources.generation();
        if (generation != capabilityGeneration || platform != capabilityPlatform) {
            definitionCapabilities.clear();
            capabilityGeneration = generation;
            capabilityPlatform = platform;
        }
        Integer cached = definitionCapabilities.get(definition);
        if (cached != null) return cached;
        int caps = computeDefinitionCapabilities(definition, platform);
        definitionCapabilities.put(definition, caps);
        return caps;
    }

    private int computeDefinitionCapabilities(EffectDefinition definition, NiagaraPlatformEnvironment platform) {
        int caps = 0;
        for (var binding : definition.unityRenderers().values()) {
            if (binding.lights() != null) caps |= 1;
            var billboard = binding.billboard();
            if (billboard != null) {
                if (billboard.usesCameraVelocity()) caps |= CAP_UNITY_CAMERA_VELOCITY;
                if (billboard.order().usesCameraDistance()) caps |= CAP_NEEDS_MESH_VIEW;
            }
        }
        for (var material : definition.materials().values()) {
            if (material.sceneColor()) caps |= CAP_SCENE_COLOR;
            if (material.customSceneTextures() != 0
                    || (material.deferredSceneTextures() & MaterialDefinition.RAW_SCENE_COLOR) != 0
                    || material.blend() == MaterialDefinition.Blend.OPAQUE) caps |= 4;
            if ((material.deferredSceneTextures() & MaterialDefinition.GBUFFER_SCENE_TEXTURES) != 0)
                caps |= NiagaraGpuBatchDispatcher.READ_CAPTURED_GBUFFER;
            if ((material.deferredSceneTextures() & MaterialDefinition.SCENE_AMBIENT_OCCLUSION) != 0)
                caps |= NiagaraGpuBatchDispatcher.READ_SCREEN_SPACE_AO;
            if ((material.particleLightingFeatures() & MaterialDefinition.SUBSURFACE_DIFFUSION) != 0)
                caps |= SUBSURFACE_HISTORY;
            if (material.defaultLitSurface() && !material.blend().translucent()) caps |= OPAQUE_MATERIAL_LIGHTING;
            var vertex = material.vertexMaterial();
            if (vertex != null && vertex.naniteShader() != null && (vertex.previousView() || vertex.previousMatrices()
                    || vertex.previousClock() || vertex.previousFirstPerson() || (vertex.firstPersonInputs() & 0xf00) != 0))
                caps |= CAP_NANITE_PREVIOUS_VIEW;
            if (EffectFrame.readsOpaqueSceneColor(material)) caps |= CAP_READS_OPAQUE_SCENE_COLOR;
            if (material.usesTranslucencyVolume()) caps |= CAP_TRANSLUCENCY_VOLUME;
            if (material.usesForwardTranslucency()) caps |= CAP_FORWARD_TRANSLUCENCY;
            if (EffectFrame.usesLitVolumeFog(material)) caps |= CAP_LIT_VOLUME_FOG;
            if (material.blend().translucent()
                    && material.renderSettings().blendColorSpace() == RenderSettings.BlendColorSpace.UNITY_GAMMA)
                caps |= CAP_GAMMA_BLENDING;
        }
        for (var emitter : definition.emitters()) {
            if (definition.niagara() != null && !platform.renders(emitter.renderer())) continue;
            switch (emitter.renderer()) {
                case LIGHT -> caps |= 1;
                case DECAL -> caps |= 2;
                case RIBBON -> caps |= CAP_HAS_RIBBON;
                case MESH -> caps |= CAP_NEEDS_MESH_VIEW;
                default -> {}
            }
        }
        if (definition.niagara() != null) {
            if (platform.translucentSortPolicy() != TranslucentSortPolicy.DISTANCE) caps |= CAP_NEEDS_MESH_VIEW;
            for (var emitter : definition.niagara().emitters()) {
                for (var renderer : emitter.renderers()) {
                    var component = renderer.component();
                    if (component != null) {
                        int outputs = VfxComponents.sceneOutputs(component.sourceClass());
                        caps |= outputs & 7;
                        if ((outputs & ComponentFactory.GEOMETRY) != 0)
                            caps |= CAP_NEEDS_MESH_VIEW;
                    }
                }
                if (emitter.simulation() instanceof NiagaraDefinition.GpuSimulation gpu) {
                    var shaders = resources.niagaraShaders().get(NiagaraGpuBatchDispatcher.shaderId(gpu));
                    if (shaders != null) {
                        int inputs = NiagaraGpuBatchDispatcher.opaqueInputs(shaders, gpu.metadataView(), platform);
                        caps |= inputs & (NiagaraGpuBatchDispatcher.READ_CAPTURED_GBUFFER
                                | NiagaraGpuBatchDispatcher.READ_PARTIAL_DEPTH | NiagaraGpuBatchDispatcher.READ_CUSTOM_DEPTH
                                | NiagaraGpuBatchDispatcher.READ_SCENE_DEPTH | NiagaraGpuBatchDispatcher.READ_SCREEN_SPACE_AO
                                | NiagaraGpuBatchDispatcher.POST_OPAQUE_SCENE);
                        if ((inputs & NiagaraGpuBatchDispatcher.READ_SCENE_VELOCITY) != 0) caps |= SCENE_VELOCITY_READER;
                    }
                }
            }
        }
        return caps;
    }

    private boolean hasActiveInstanceSceneRenderers(EffectInstance instance, EffectHandle handle, int mask) {
        var definition = instance.definition();
        if (instance.hasActiveSceneRenderers(mask, definitionCapabilities(definition))) return true;
        if ((mask & 4) != 0) {
            var override = handle.customDepthStencilOverride();
            return (override == null ? definition.customDepthStencil() : override).enabled();
        }
        return false;
    }

    private boolean hasSceneRenderers(EffectDefinition definition, EffectHandle handle, int mask) {
        if ((definitionCapabilities(definition) & mask) != 0) return true;
        if ((mask & 4) != 0) {
            var override = handle.customDepthStencilOverride();
            return (override == null ? definition.customDepthStencil() : override).enabled();
        }
        return false;
    }

    /** New scene-dependent systems join before the material capture starts. */
    public long beginSceneFrame() {
        requireClientThread();
        long previous = sceneRegistrationBoundary;
        sceneRegistrationBoundary = pendingSequence.get();
        return previous;
    }

    public void endSceneFrame(long previous) { sceneRegistrationBoundary = previous; }

    public long resourceGeneration() { return resources.generation(); }

    /** Looks up an immutable loaded {@link EffectDefinition} for isolated preview rendering (U34). */
    public @Nullable EffectDefinition loadedDefinition(Identifier id) {
        return id == null ? null : resources.definitions().get(id);
    }

    /** Renders an isolated preview {@link EffectFrame} directly into {@code target} without touching world queues (U34). */
    public void renderIsolatedPreviewFrame(
            EffectFrame frame,
            Matrix4fc modelView,
            @Nullable Matrix4fc projection,
            Quaternionf cameraOrientation,
            Vec3 cameraPosition,
            LumenRenderTarget target
    ) {
        requireClientThread();
        ensureRenderResources();
        if (projection != null) {
            var previousProjection = LumenGpu.getProjectionMatrixBuffer();
            var previousType = LumenGpu.getProjectionType();
            var device = LumenGpu.tryGetDevice();
            if (device != null && previousProjection != null) {
                LumenGpuBufferSlice previewProjection;
                try (var projBuf = device.createCommandEncoder().transientMemory().allocateGpuMapped(
                        64, device.getDeviceInfo().limits().minUniformOffsetAlignment(),
                        LumenGpuBuffer.USAGE_UNIFORM)) {
                    new Matrix4f(projection).get(projBuf.data().order(ByteOrder.nativeOrder()));
                    previewProjection = projBuf.slice();
                }
                LumenGpu.setProjectionMatrix(previewProjection, LumenProjectionType.PERSPECTIVE);
                try {
                    renderer.draw(frame, modelView, cameraOrientation, target, cameraPosition);
                } finally {
                    LumenGpu.setProjectionMatrix(previousProjection, previousType);
                }
                return;
            }
        }
        renderer.draw(frame, modelView, cameraOrientation, target, cameraPosition);
    }

    /**
     * Uploads and prepares isolated CPU Niagara mesh scene inputs into {@link NiagaraGpuMeshFrame}s
     * without mutating world render queues.
     */
    public List<NiagaraGpuMeshFrame> prepareIsolatedCpuMeshes(
            List<CpuMeshSceneInput> sources,
            Vec3 cameraPosition,
            Quaternionf cameraOrientation,
            Matrix4fc modelView,
            Matrix4fc projection,
            int width,
            int height,
            double time,
            float deltaTime
    ) {
        requireClientThread();
        if (sources == null || sources.isEmpty()) return List.of();
        ensureRenderResources();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return List.of();
        var programs = niagaraPrograms;
        if (programs == null) {
            Resources snapshot = resources;
            if (snapshot.niagaraDrawShaders() == null) return List.of();
            programs = new NiagaraGpuPrograms(snapshot.niagaraShaders(), snapshot.niagaraDrawShaders(),
                    snapshot.niagaraSortShaders(), snapshot.niagaraIdShaders(),
                    snapshot.statelessShaders(), snapshot.gaussianSplatShaders());
            niagaraPrograms = programs;
        }
        if (meshScenePrograms == null && resources.meshSceneShaders() != null) {
            meshScenePrograms = new MeshScenePrograms(resources.meshSceneShaders());
        }
        int viewWidth = Math.max(1, width);
        int viewHeight = Math.max(1, height);
        boolean zZeroToOne = device.getDeviceInfo().isZZeroToOne();
        float fov = projection.m00() != 0.0f ? horizontalFov(projection.m00()) : 60.0f;
        float lodDistance = SourceViewLod.factor(projection);
        var cameraFrame = NiagaraCameraFrame.capture(cameraPosition, cameraOrientation, fov, viewWidth, viewHeight, 5.0f);
        var meshView = new MeshView(
                projection, modelView, zZeroToOne, lodDistance, meshPlatform());
        var viewFrame = new NiagaraGpuView.Frame(
                cameraFrame, modelView, projection, projection, projection,
                viewWidth, viewHeight, time, time, deltaTime, deltaTime, 1.0f);
        var gpuView = new NiagaraGpuView(viewFrame, null, zZeroToOne, NiagaraSceneInputs.EMPTY);
        var encoder = device.createCommandEncoder();
        var tasks = new ArrayList<NiagaraGpuMeshCollector.Task>();
        if (cpuMeshCollector == null) {
            cpuMeshCollector = new CpuMeshSceneCollector(programs);
        }
        cpuMeshCollector.append(encoder, sources, cameraPosition, cameraOrientation, meshView, tasks);
        if (tasks.isEmpty()) return List.of();
        if (gpuMeshCollector == null) {
            gpuMeshCollector = new NiagaraGpuMeshCollector(programs);
        }
        return gpuMeshCollector.prepare(encoder, tasks, meshScenePrograms,
                new MeshSceneView(cameraOrientation, cameraPosition, null, deltaTime),
                gpuView);
    }

    public EffectTexture texture(Identifier id) { return resources.textures().get(id); }
    public RenderTargetTexture textureTarget(Identifier id) { return resources.textureTargets().get(id); }
    public @Nullable TextureMipPrograms textureMipPrograms() { return resources.textureMipPrograms(); }
    public @Nullable PreparedShadingEnergyShaders shadingEnergyShaders() { return resources.shadingEnergyShaders(); }
    public @Nullable PreparedNaniteVertexMaterial naniteVertexMaterial(Identifier shader) { return resources.naniteMaterials().vertex().get(shader); }
    public int subsurfaceProfileIndex(String source) { return resources.subsurfaceProfiles().index(source); }
    public int toonProfileIndex(String source) { return resources.toonProfiles().index(source); }
    public int specularProfileIndex(String source) { return resources.specularProfiles().index(source); }

    public @Nullable TextureMipPrograms replaceTextureMipPrograms(@Nullable TextureMipPrograms mipPrograms) {
        requireClientThread();
        Resources previous = resources;
        resources = new Resources(previous.generation(), previous.definitions(), previous.particleViews(), previous.textures(),
                previous.fogIntegration(), previous.niagaraShaders(),
                previous.niagaraDrawShaders(), previous.niagaraSortShaders(), previous.niagaraIdShaders(), previous.meshSceneShaders(),
                previous.statelessShaders(), previous.naniteShaders(), previous.gaussianSplatShaders(), previous.naniteMaterials(), previous.textureTargets(), mipPrograms, previous.virtualTextures(), previous.shadingEnergyShaders(),
                previous.subsurfaceProfiles(), previous.specularProfiles(), previous.toonProfiles());
        return previous.textureMipPrograms();
    }

    public Map<Identifier, EffectTexture> replaceTextures(Map<Identifier, EffectTexture> textures) {
        requireClientThread();
        Resources previous = resources;
        resources = new Resources(previous.generation(), previous.definitions(), previous.particleViews(),
                Map.copyOf(textures), previous.fogIntegration(), previous.niagaraShaders(),
                previous.niagaraDrawShaders(), previous.niagaraSortShaders(), previous.niagaraIdShaders(), previous.meshSceneShaders(),
                previous.statelessShaders(), previous.naniteShaders(), previous.gaussianSplatShaders(), previous.naniteMaterials(), previous.textureTargets(), previous.textureMipPrograms(), previous.virtualTextures(),
                previous.shadingEnergyShaders(), previous.subsurfaceProfiles(), previous.specularProfiles(), previous.toonProfiles());
        return previous.textures();
    }

    public Map<Identifier, RenderTargetTexture> replaceTextureTargets(Map<Identifier, RenderTargetTexture> targets) {
        requireClientThread();
        Resources previous = resources;
        resources = new Resources(previous.generation(), previous.definitions(), previous.particleViews(), previous.textures(),
                previous.fogIntegration(), previous.niagaraShaders(),
                previous.niagaraDrawShaders(), previous.niagaraSortShaders(), previous.niagaraIdShaders(), previous.meshSceneShaders(),
                previous.statelessShaders(), previous.naniteShaders(), previous.gaussianSplatShaders(), previous.naniteMaterials(), Map.copyOf(targets), previous.textureMipPrograms(), previous.virtualTextures(),
                previous.shadingEnergyShaders(), previous.subsurfaceProfiles(), previous.specularProfiles(), previous.toonProfiles());
        return previous.textureTargets();
    }

    public @Nullable RenderSettings viewSettings() {
        var snapshot = resources;
        var level = Minecraft.getInstance().level;
        if (level == null) return null;
        RenderSettings settings = RenderSettings.STANDARD;
        var views = snapshot.particleViews();
        if (!views.isEmpty()) {
            long generation = snapshot.generation();
            int particleGeneration = WorldEffectPlayback.worldResetEpoch();
            if (activeScope != null && activeScope.current(level, generation, particleGeneration)) {
                for (var active : playback.activeEffects()) {
                    if (active instanceof FrameEffect effect && effect.handle().isAlive()) {
                        settings = mergeViewInputs(settings, views.get(effect.instance().definition()));
                    }
                }
            }
            for (var queued : pending) {
                if (queued.sequence() <= sceneRegistrationBoundary && queued.scope().current(level, generation, particleGeneration)
                        && queued.handle().isAlive()) {
                    settings = mergeViewInputs(settings, views.get(queued.definition()));
                }
            }
            if (settings.hdr()) return settings;
        }
        return hasActiveSceneRenderers(LINEAR_SCENE_CAPABILITIES) ? RenderSettings.STANDARD : null;
    }

    public boolean hasActiveDeferredSkyLighting() {
        return anyActiveIndirectLighting(DeferredSkyLighting::active);
    }

    public boolean hasActiveOpaqueIndirectLighting(NiagaraPlatformEnvironment platform) {
        return anyActiveIndirectLighting(indirect ->
                SceneIndirectDiffuse.hasOpaqueBasePassLighting(indirect, platform));
    }

    private boolean anyActiveIndirectLighting(
            Predicate<SceneIndirectLighting> predicate) {
        var snapshot = resources;
        var level = Minecraft.getInstance().level;
        if (level == null || snapshot.particleViews().isEmpty()) return false;
        long generation = snapshot.generation();
        int particleGeneration = WorldEffectPlayback.worldResetEpoch();
        if (activeScope != null && activeScope.current(level, generation, particleGeneration)) {
            for (var active : playback.activeEffects()) {
                if (active instanceof FrameEffect effect && effect.handle().isAlive()
                        && definitionMatchesIndirect(effect.instance().definition(), predicate)) {
                    return true;
                }
            }
        }
        for (var queued : pending) {
            if (queued.sequence() <= sceneRegistrationBoundary && queued.scope().current(level, generation, particleGeneration)
                    && queued.handle().isAlive() && definitionMatchesIndirect(queued.definition(), predicate)) {
                return true;
            }
        }
        return false;
    }

    private static boolean definitionMatchesIndirect(
            EffectDefinition definition,
            Predicate<SceneIndirectLighting> predicate) {
        if (predicate.test(definition.renderSettings().indirectLighting())) return true;
        for (var material : definition.materials().values()) {
            if (predicate.test(material.renderSettings().indirectLighting())) return true;
        }
        return false;
    }

    private static RenderSettings mergeViewInputs(RenderSettings current, @Nullable RenderSettings requested) {
        if (requested == null) return current;
        var defaults = RenderSettings.STANDARD;
        var indirect = requested.indirectLighting().equals(defaults.indirectLighting()) ? current.indirectLighting() : requested.indirectLighting();
        if (current.hdr() && current.indirectLighting().equals(indirect)) return current;
        return new RenderSettings(true, defaults.fog(), defaults.meshLod(), indirect);
    }

    public PreparedNiagaraShaders niagaraShaders(Identifier id) { return resources.niagaraShaders().get(id); }
    public NiagaraGpuPrograms niagaraPrograms() { return niagaraPrograms; }
    public void distanceFieldBlockChanged(ClientLevel level, BlockPos position) {
        worldDistanceField.blockChanged(level, position);
        MinecraftWaterSceneBridge.onBlockChanged(level, position);
        MinecraftWorldGeometryCache.INSTANCE.invalidateBlock(level, position);
    }

    public void recordBlockBreak(ClientLevel level, BlockPos position, BlockState brokenState) {
        MinecraftChaosBridge.recordBlockBreak(level, position, brokenState);
        MinecraftWaterSceneBridge.onBlockChanged(level, position);
        MinecraftWorldGeometryCache.INSTANCE.invalidateBlock(level, position);
    }

    public void recordExplosion(ClientLevel level, Vec3 centerMc, float radiusMeters, float strengthMps) {
        MinecraftChaosBridge.recordExplosion(level, centerMc, radiusMeters, strengthMps);
    }
    public void publishPhysicsField(ClientLevel level, @Nullable NiagaraPhysicsField field) {
        requireClientThread();
        if (Minecraft.getInstance().level != level) throw new IllegalArgumentException("Physics field belongs to a different level");
        NiagaraPhysicsFieldWorlds.publish(level, field);
    }
    public void publishWaterScene(ClientLevel level, @Nullable NiagaraWaterScene scene) {
        requireClientThread();
        if (Minecraft.getInstance().level != level) throw new IllegalArgumentException("Water scene belongs to a different level");
        NiagaraWaterWorlds.publish(level, scene);
    }

    public void publishChaosScene(ClientLevel level, @Nullable NiagaraChaosScene scene) {
        requireClientThread();
        if (Minecraft.getInstance().level != level) throw new IllegalArgumentException("Chaos scene belongs to a different level");
        NiagaraChaosWorlds.publish(level, scene);
    }

    public void setChaosEventProducer(ClientLevel level, @Nullable Consumer<EventDemand> enable) {
        requireClientThread();
        if (Minecraft.getInstance().level != level) throw new IllegalArgumentException("Chaos event producer belongs to a different level");
        NiagaraChaosWorlds.producer(level, enable);
    }

    public void setUnityColliderForceConsumer(
            @Nullable BiConsumer<ClientLevel, UnityParticleCollisionEvent.ForceImpact> consumer) {
        unityColliderForceConsumer = consumer;
    }

    public void dispatchUnityColliderForces(@Nullable ClientLevel level, List<UnityParticleCollisionEvent.ForceImpact> forces) {
        if (forces.isEmpty()) return;
        var consumer = unityColliderForceConsumer;
        if (consumer != null) for (var force : forces) consumer.accept(level, force);
    }

    public NiagaraGroomAsset niagaraGroomAsset(Identifier effect, String source) {
        requireClientThread();
        var definition = resources.definitions().get(effect);
        if (definition == null) throw new IllegalArgumentException("Unknown effect " + effect);
        var asset = definition.groomAssets().get(SourceNames.canonical(source));
        if (asset == null) throw new IllegalArgumentException("Unknown Niagara Groom " + source + " in " + effect);
        return asset;
    }

    public AuthoredPhysicsFieldComponent authoredPhysicsFieldComponent(Identifier effect, String component) {
        requireClientThread();
        var definition = resources.definitions().get(effect);
        if (definition == null) throw new IllegalArgumentException("Unknown effect " + effect);
        var field = definition.physicsFieldComponents().get(SourceNames.canonical(component));
        if (field == null) throw new IllegalArgumentException("Unknown Chaos FieldSystemComponent " + component + " in " + effect);
        return field;
    }

    public OfflineFont offlineMaterialFont(Identifier effect, String source) {
        requireClientThread();
        var definition = resources.definitions().get(effect);
        if (definition == null) throw new IllegalArgumentException("Unknown effect " + effect);
        var textures = definition.materialFonts().get(SourceNames.canonical(source));
        if (textures == null) throw new IllegalArgumentException("Unknown offline material font " + source + " in " + effect);
        var pages = new HashMap<Integer, TextureParameter>();
        textures.forEach((page, texture) -> pages.put(page, TextureParameter.resource(texture)));
        return new OfflineFont(pages);
    }
    public void distanceFieldChunkChanged(ClientLevel level, ChunkPos position) {
        worldDistanceField.chunkChanged(level, position);
        MinecraftWaterSceneBridge.onChunkChanged(level, position);
        MinecraftWorldGeometryCache.INSTANCE.invalidateChunk(level, position);
    }

    public void requestNanitePages(ClientLevel level, int[] packedStream) {
        naniteStreaming(level).requestPages(level, Objects.requireNonNull(packedStream));
    }

    public void prefetchNaniteMesh(ClientLevel level, StaticMeshAsset mesh, int framesUntilRender) {
        var asset = Objects.requireNonNull(mesh.nanite(), "Static mesh has no native Nanite resource");
        naniteStreaming(level).prefetch(level, asset, framesUntilRender);
    }

    private NaniteWorldRenderer naniteStreaming(ClientLevel level) {
        requireClientThread();
        if (level != Minecraft.getInstance().level) throw new IllegalArgumentException("Nanite streaming requires the current client world");
        return Objects.requireNonNull(naniteRenderer, "The current renderer has no prepared Nanite resources");
    }

    public FrameInput capture(ClientLevel level, LumenCameraState camera, double time) {
        requireClientThread();
        var host = hostSimulationFrame;
        if (host != null && (host.clock().level() != level || host.clock().generation() != resources.generation()
                || host.clock().sampledTime() != time)) {
            clearHostSimulationFrame();
            host = null;
        }
        if (host == null) synchronizeReplay(level);
        FrameClock clock = host != null ? host.clock() : advanceFrameClock(level, time);
        var window = Minecraft.getInstance().getWindow();
        Matrix4fc projection = camera.projectionMatrix;
        float nearClip = camera.initialized ? Math.abs(projection.m32() / (projection.m23() - projection.m22())) * 100.0f : 0.0f;
        var cameraProjection = new CameraProjection(camera.initialized, projection.m00(), nearClip,
                window.getWidth(), window.getHeight(), camera.initialized ? new Matrix4f(projection) : null);
        var input = clock.input(camera.pos, camera.orientation, cameraProjection);
        if (!renderResourcesReleased) {
            if (extractedHostInput == null) {
                var scalabilityView = camera.initialized ? new NiagaraScalabilityView(camera.pos, camera.viewRotationMatrix,
                        projection, LumenGpu.getDevice().getDeviceInfo().isZZeroToOne()) : null;
                long boundary = host == null ? playback.frameActivation() : host.activationBoundary();
                Set<EffectInstance> simulated = host == null ? Set.of() : host.simulated();
                Supplier<@Nullable NiagaraCameraFrame> snapshot = () -> captureInterfaceCamera(input, cameraProjection);
                NiagaraDataChannelWorlds.flush(level);
                if (activeScope != null && activeScope.current(level, clock.generation(), WorldEffectPlayback.worldResetEpoch())) {
                    niagaraScalability.view(scalabilityView);
                    simulated = simulateHostInstances(input, NiagaraWorldSystemSimulation.Phase.AfterCamera, simulated,
                            snapshot, boundary, false, null);
                }
                boolean earlySpawn = host != null && clock.generation() == resources.generation() && !pending.isEmpty()
                        && NiagaraPlatforms.snapshot().worldSpawnsPerTickGroup();
                if (earlySpawn) {
                    prepareInstances(level);
                    niagaraScalability.view(scalabilityView);
                    simulated = simulateHostInstances(input, NiagaraWorldSystemSimulation.Phase.AfterCamera, simulated,
                            snapshot, boundary, true, NiagaraWorldSystemSimulation.Phase.AfterCamera);
                }
                NiagaraGpuParticleExportReadbacks.poll(level);
                NiagaraGpuCacheReadbacks.poll();
                NiagaraParticleExportCallbacks.drain(level);
                if (clock.generation() == resources.generation() && (earlySpawn || !pending.isEmpty())) {
                    if (!pending.isEmpty()) prepareInstances(level);
                    niagaraScalability.view(scalabilityView);
                    simulated = simulateHostInstances(input, NiagaraWorldSystemSimulation.Phase.AfterCamera, simulated,
                            snapshot, boundary, true, null);
                }
                hostSimulationFrame = new HostSimulationFrame(clock, simulated, boundary);
            }
            extractedHostInput = input;
        }
        return input;
    }

    private void synchronizeReplay(ClientLevel level) {
        if (clockLevel != level) replayTimeline.clear();
        boolean cut = replayTimeline.advance(ReplaySources.current());
        if (cut && clockLevel == level) {
            if (earlyGpuFrame != null) endNativeGpuFrame(earlyGpuFrame.input());
            clearHostSimulationFrame();
            // Retire old instances, but preserve requests arriving since the last observed playhead.
            pending.removeIf(item -> {
                if (item.sequence() > lastReplayBoundary) return false;
                item.handle().invalidate();
                return true;
            });
            playback.discardFrameEffects();
            if (activeScope != null) activeScope = new Scope(level, Long.MIN_VALUE, WorldEffectPlayback.worldResetEpoch());
            NiagaraGpuParticleExportReadbacks.clear(level);
            NiagaraParticleExportCallbacks.clear(level);
            if (niagaraPrograms != null) niagaraPrograms.clearAsyncTraces(level);
            previousGpuView = null;
            gpuViewLevel = null;
            gpuViewCutVersion = Long.MIN_VALUE;
            WorldHdrCapture.INSTANCE.cameraCut();
            resetReplayClock = true;
        }
        lastReplayBoundary = pendingSequence.get();
    }

    private boolean resetReplayClock;

    private FrameClock advanceFrameClock(ClientLevel level, double sampledTime) {
        double time = replayTimeline.position(sampledTime);
        worldSystemSimulation.advanceFrame();
        long monotonicTime = Util.getNanos();
        niagaraFxBudget.beginFrame(NiagaraPlatforms.snapshot(), monotonicTime * 1.0e-9);
        boolean reset = clockLevel != level || resetReplayClock;
        resetReplayClock = false;
        float delta = reset ? 0 : (float)Math.max(0, time - simulationTime);
        float realDelta = reset ? 0 : (float)((monotonicTime - realClockLast) * 1.0e-9);
        if (reset) {
            if (clockLevel != null) clearDataChannelWorld(clockLevel);
            if (clockLevel != null) {
                meshStreaming.clearResidency();
                skeletalMeshStreaming.clearResidency();
                NiagaraStaticMeshWorlds.clear(clockLevel);
                NiagaraSkeletalMeshWorlds.clear(clockLevel);
                NiagaraGpuCacheReadbacks.clear(clockLevel);
                NiagaraAudioBusAnalysis.clear(clockLevel);
                NiagaraAudioBuses.clear(clockLevel);
            }
            renderer.resetPointShadowCache();
            ComponentWorlds.retainWorld(level);
            clockLevel = level; simulationTime = time; gameClockStart = time; realClockStart = monotonicTime;
        }
        else simulationTime = Math.max(simulationTime, time);
        if (!renderResourcesReleased)
            meshStreaming.advance(simulationTime, lods -> renderer.prepareStaticMeshResidency(resources.generation(), lods));
        if (!renderResourcesReleased) skeletalMeshStreaming.advance();
        NiagaraCollectionWorlds.advance(level, simulationTime);
        var channelEnvironment = NiagaraPlatforms.snapshot();
        if (channelEnvironment.dataChannelsEnabled()) {
            NiagaraGpuDataChannelReadbacks.poll(level);
            NiagaraDataChannelWorlds.advance(level, simulationTime, channelEnvironment.dataChannelsAutoUploadGpuSpawns());
        } else clearDataChannelWorld(level);
        realClockLast = monotonicTime;
        double realSeconds = (monotonicTime - realClockStart) * 1.0e-9;
        ComponentWorlds.advance(level, simulationTime - gameClockStart);
        drainPointLightRetirements();
        renderer.expirePointShadows(realSeconds);
        return new FrameClock(resources.generation(), level, sampledTime, simulationTime, simulationTime - gameClockStart,
                replayTimeline.active() ? simulationTime - gameClockStart : realSeconds,
                delta, replayTimeline.active() ? delta : realDelta);
    }

    public void simulateBeforeCamera(ClientLevel level, Camera camera, double time) {
        requireClientThread();
        clearHostSimulationFrame();
        if (renderResourcesReleased) return;
        synchronizeReplay(level);
        prepareInstances(level);
        if (!playback.hasFrameEffects() && pending.isEmpty()) {
            if (ComponentWorlds.hasOwners(level) || resetReplayClock) advanceFrameClock(level, time);
            return;
        }
        flushMissedGpuFrames(level);
        FrameClock clock = advanceFrameClock(level, time);
        FrameInput input = clock.input(LumenMcCompat.cameraPosition(camera), camera.rotation(), null);
        long boundary = playback.frameActivation();
        hostSimulationFrame = new HostSimulationFrame(clock, simulateHostInstances(input,
                NiagaraWorldSystemSimulation.Phase.BeforeCamera, Set.of(), () -> captureBeforeCamera(camera),
                boundary, false, null), boundary);
    }

    private Set<EffectInstance> simulateHostInstances(FrameInput input, NiagaraWorldSystemSimulation.Phase phase,
                                                     Set<EffectInstance> alreadySimulated,
                                                     Supplier<@Nullable NiagaraCameraFrame> cameraSnapshot,
                                                     long activationBoundary, boolean postActorSpawn,
                                                     NiagaraWorldSystemSimulation.@Nullable Phase spawnBeforeGroup) {
        var normalPlan = new NiagaraTickClock.Plan(1, input.delta(), input.delta(), false);
        var ready = new ArrayList<EffectInstance>();
        var deferredPrograms = previousGpuView != null && gpuViewLevel == input.level() ? niagaraPrograms : null;
        boolean cameraUpdated = phase == NiagaraWorldSystemSimulation.Phase.AfterCamera;
        updateNiagaraScalability(input, postActorSpawn || cameraUpdated && hostSimulationFrame != null);
        for (var effect : playback.activeEffects()) {
            if (!(effect instanceof FrameEffect entry) || (entry.activation() > activationBoundary) != postActorSpawn) continue;
            var instance = entry.instance();
            if (!alreadySimulated.contains(instance) && instance.handle().isAlive()
                    && instance.beginHostSimulationFrame(input.time(), cameraUpdated, deferredPrograms, this::niagaraShaders,
                    () -> normalPlan, postActorSpawn, spawnBeforeGroup)) {
                instance.trackWorldSimulation(worldSystemSimulation, phase, postActorSpawn);
                ready.add(instance);
            }
        }
        if (!postActorSpawn) worldSystemSimulation.beginTick(phase, input.delta());
        if (ready.isEmpty()) return alreadySimulated;
        var cameraFrame = ready.stream().anyMatch(EffectInstance::needsCameraInterface) ? cameraSnapshot.get() : null;
        simulateFrameSteps(ready, input, cameraFrame, false, postActorSpawn, true);
        ready.forEach(EffectInstance::finishHostSimulationFrame);
        var simulated = new HashSet<>(alreadySimulated);
        simulated.addAll(ready);
        return Set.copyOf(simulated);
    }

    private void updateNiagaraScalability(FrameInput view, boolean newOnly) {
        niagaraRenderVisibility.poll();
        try (var timing = niagaraFxBudget.game()) {
            var frame = hostSimulationFrame;
            var simulated = frame == null ? Set.<EffectInstance>of() : frame.simulated();
            for (var effect : playback.activeEffects()) {
                if (!(effect instanceof FrameEffect entry)) continue;
                var instance = entry.instance();
                if (!simulated.contains(instance)) instance.applyComponentRequests();
            }
            niagaraScalability.update(playback.activeEffects(), effect -> effect instanceof FrameEffect entry ? entry.instance() : null,
                    view.camera(), view.engineTime(), newOnly,
                    niagaraRenderVisibility.completedTime() - view.delta(), Minecraft.getInstance().isWindowActive(),
                    niagaraFxBudget.worstUsage(), view.delta(),
                    playback::addFrameEffect);
        }
    }

    private void flushMissedGpuFrames(ClientLevel level) {
        var cached = previousGpuView;
        var programs = niagaraPrograms;
        if (cached == null || gpuViewLevel != level || programs == null) {
            queuedGpuFrames = 0;
            return;
        }
        int pendingSteps = 0;
        var pendingInstances = new ArrayList<EffectInstance>();
        for (var effect : playback.activeEffects()) {
            if (!(effect instanceof FrameEffect entry)) continue;
            var instance = entry.instance();
            if (instance.handle().isAlive() && instance.pendingHostFinish()) {
                pendingSteps = Math.max(pendingSteps, instance.pendingGpuSteps());
                pendingInstances.add(instance);
            }
        }
        if (pendingSteps == 0) {
            queuedGpuFrames = 0;
            return;
        }
        if (++queuedGpuFrames < GPU_VIEWLESS_FRAME_LIMIT && pendingSteps < NiagaraGpuBatchDispatcher.VIEWLESS_STEP_LIMIT)
            return;
        var device = LumenGpu.getDevice();
        var encoder = device.createCommandEncoder();
        var projection = cached.baseProjection();
        var temporary = new NiagaraGpuView.Frame(cached.camera(), cached.modelView(), projection, projection, projection,
                cached.width(), cached.height(), cached.gameTime(), cached.realTime(), cached.deltaTime(),
                cached.realDeltaTime(), cached.resolutionFraction());
        var channelEnvironment = NiagaraPlatforms.snapshot();
        int reads = 0;
        for (var instance : pendingInstances) reads |= instance.sceneReads(programs, this::niagaraShaders);
        var sceneInputs = NiagaraSceneInputs.EMPTY;
        if ((reads & NiagaraGpuBatchDispatcher.READ_GLOBAL_DISTANCE_FIELD) != 0
                && channelEnvironment.distanceFieldClipmapCount() > 0
                && gpuViewCutVersion == WorldHdrCapture.INSTANCE.cameraCutVersion()) {
            sceneInputs = sceneInputs.withGlobalDistanceField(worldDistanceField.cached(level, cached.camera(), gpuViewCutVersion));
        }
        var view = new NiagaraGpuView(temporary, null, device.getDeviceInfo().isZZeroToOne(), sceneInputs);
        programs.captureSharedMeshFields(level);
        EffectInstance.flushGpuWithoutScene(pendingInstances, encoder, programs, this::niagaraShaders, view, () ->
                NiagaraGpuDataChannelWorlds.beginFrame(level, programs, channelEnvironment.dataChannelsRetainGpu(),
                        channelEnvironment.dataChannelsAutoUploadGpuSpawns()));
        queuedGpuFrames = 0;
    }

    private static @Nullable NiagaraCameraFrame captureBeforeCamera(Camera camera) {
        if (!camera.isInitialized()) return null;
        var window = Minecraft.getInstance().getWindow();
        double horizontal = Math.atan(Math.tan(Math.toRadians(LumenMcCompat.cameraFov(camera)) / 2)
                * window.getWidth() / window.getHeight());
        return NiagaraCameraFrame.capture(LumenMcCompat.cameraPosition(camera), camera.rotation(), (float)Math.toDegrees(2 * horizontal),
                window.getWidth(), window.getHeight(), 0.05f * 100.0f);
    }

    private void clearHostSimulationFrame() {
        hostSimulationFrame = null;
        extractedHostInput = null;
    }

    private static void clearDataChannelWorld(ClientLevel level) {
        NiagaraGpuDataChannelReadbacks.clear(level);
        NiagaraGpuDataChannelWorlds.clear(level);
        NiagaraDataChannelWorlds.clear(level);
    }

    private void warmUp(List<EffectInstance> instances, FrameInput view, @Nullable NiagaraCameraFrame cameraFrame) {
        try (var timing = niagaraFxBudget.game()) { runWarmup(instances, view, cameraFrame); }
    }

    private void runWarmup(List<EffectInstance> instances, FrameInput view, @Nullable NiagaraCameraFrame cameraFrame) {
        List<EffectInstance> warming = new ArrayList<>();
        while (true) {
            warming.clear();
            frameEmitters.clear();
            for (var instance : instances) if (instance.beginWarmupStep()) {
                warming.add(instance);
                frameEmitters.addAll(instance.prepareWarmupFrame(view.time(), view.engineTime(), view.realTime(), view.camera(), cameraFrame));
            }
            if (warming.isEmpty()) return;
            executeEmitters(false);
            for (var instance : warming) instance.finishWarmupStep(niagaraPrograms);
        }
    }

    private int simulateFrameSteps(List<EffectInstance> instances, FrameInput view,
                                   @Nullable NiagaraCameraFrame cameraFrame, boolean pack,
                                   boolean postActorSpawn, boolean warmup) {
        var groups = new EnumMap<ComponentTickGroup, List<EffectInstance>>(ComponentTickGroup.class);
        for (var instance : instances) {
            groups.computeIfAbsent(instance.selectedTickGroup(), ignored -> new ArrayList<>()).add(instance);
        }
        int partitions = 0;
        try (var timing = niagaraFxBudget.game()) {
            NiagaraDataChannelWorlds.flush(view.level());
            for (var group : groups.values()) {
                if (warmup) runWarmup(group, view, cameraFrame);
                partitions = Math.max(partitions, runSimulationSteps(group, view, cameraFrame, pack, postActorSpawn));
                NiagaraDataChannelWorlds.flush(view.level());
            }
        }
        return partitions;
    }

    private int runSimulationSteps(List<EffectInstance> instances, FrameInput view,
                                   @Nullable NiagaraCameraFrame cameraFrame, boolean pack, boolean postActorSpawn) {
        for (var instance : instances) instance.resolveFrameTickPlan(postActorSpawn);
        frameSeeking.clear();
        frameOrdinary.clear();
        for (var instance : instances) {
            if (instance.needsAgeRenderPack()) frameSeeking.add(instance);
            else frameOrdinary.add(instance);
        }
        if (frameSeeking.isEmpty()) {
            frameOrdinary.clear();
            return simulateTickSteps(instances, view, cameraFrame, pack, postActorSpawn);
        }
        int partitions = simulateTickSteps(frameOrdinary, view, cameraFrame, pack, postActorSpawn);
        frameOrdinary.clear();
        // The native solo MultiTick budget measures only that component's simulation.
        for (var instance : frameSeeking)
            partitions = Math.max(partitions, simulateTickSteps(Collections.singletonList(instance), view, cameraFrame, pack, postActorSpawn));
        frameSeeking.clear();
        return partitions;
    }

    private int simulateTickSteps(List<EffectInstance> instances, FrameInput view,
                                  @Nullable NiagaraCameraFrame cameraFrame, boolean pack, boolean postActorSpawn) {
        if (instances.isEmpty()) return 0;
        int rounds = 1, partitions = 0;
        int passes = 1;
        for (var instance : instances) {
            rounds = Math.max(rounds, instance.simulationSteps());
            if (instance.usesNonOverlappingNiagaraPass()) passes = 2;
        }
        var stepping = frameStepping;
        for (int step = 0; step < rounds; step++) {
            boolean stepped = false;
            for (int pass = 0; pass < passes; pass++) {
                frameEmitters.clear();
                stepping.clear();
                try {
                    for (var instance : instances) {
                        if (passes == 2 && instance.usesNonOverlappingNiagaraPass() != (pass == 1)) continue;
                        if (step < instance.simulationSteps()) {
                            stepping.add(instance);
                            frameEmitters.addAll(instance.prepareSimulationStep(view.time(), view.engineTime(), view.realTime(),
                                    view.camera(), cameraFrame, step, worldSystemSimulation, postActorSpawn));
                        } else if (step == 0 && instance.simulationSteps() == 0) {
                            var emitters = instance.prepareRenderFrame(view.time());
                            if (pack) frameEmitters.addAll(emitters);
                        }
                    }
                    executeSharedSystemSteps();
                } catch (RuntimeException | Error failure) {
                    stepping.clear();
                    worldSystemSimulation.discardPending();
                    throw failure;
                }
                partitions = Math.max(partitions, executeEmitters(pack));
                for (var instance : stepping) instance.finishFrameSimulationStep(view.level(), niagaraPrograms, step);
                stepped |= !stepping.isEmpty();
            }
            if (!stepped) break;
        }
        stepping.clear();
        return partitions;
    }

    private void executeSharedSystemSteps() {
        var steps = worldSystemSimulation.stagePendingSystemSteps();
        try {
            int first = 0;
            while (first < steps.size()) {
                var step = steps.get(first);
                if (!step.canRunOnTaskExecutor()) {
                    step.execute();
                    step.finish();
                    first++;
                    continue;
                }
                int end = first + 1;
                while (end < steps.size() && steps.get(end).canRunOnTaskExecutor()) end++;
                int start = first;
                int count = end - start;
                int partitions = Math.min(workers.maximumWorkers(), count);
                workers.executeIndexed(count, partitions, null, (partition, offset) ->
                        steps.get(start + offset).execute());
                for (int index = start; index < end; index++) steps.get(index).finish();
                first = end;
            }
        } catch (RuntimeException | Error failure) {
            steps.forEach(NiagaraWorldSystemSimulation.PreparedStep::discard);
            throw failure;
        }
    }

    public void invalidatePointLight(long identity) { retiredPointLights.add(identity); }
    private void drainPointLightRetirements() {
        for (Long identity; (identity = retiredPointLights.poll()) != null;) renderer.removePointShadow(identity);
    }

    public void draw(FrameInput view, Matrix4fc modelView, LumenRenderTarget target) {
        try (var prepared = prepareFrame(view, modelView, target)) {
            if (prepared != null) {
                var projection = new Matrix4f();
                WorldHdrCapture.INSTANCE.copyProjection(projection);
                var extracted = extractFrame(prepared, modelView, projection,
                        LumenOitCoordinator.INSTANCE.oitExecutedThisFrame(),
                        WorldHdrCapture.INSTANCE.externalSceneOwner());
                try {
                    drawExtracted(extracted, prepared, target, null);
                    prepared.finish();
                } finally {
                    extracted.release();
                }
            }
        }
    }

    /** Produces an immutable extracted frame snapshot decoupled from GPU command recording. */
    public VfxExtractedFrame extractFrame(
            PreparedFrame prepared,
            Matrix4fc modelView,
            Matrix4fc projection,
            boolean nativeOitActive,
            boolean shaderpackActive
    ) {
        var budget = LumenGlobalFxBudget.INSTANCE;
        return VfxFrameExtractor.extract(
                budget.frameIndex(),
                prepared.frame,
                prepared.input.camera(),
                modelView,
                projection,
                nativeOitActive,
                shaderpackActive,
                budget,
                null);
    }

    /** Renders a previously extracted immutable frame snapshot without re-running scene extraction. */
    public void drawExtracted(
            VfxExtractedFrame extracted,
            PreparedFrame prepared,
            LumenRenderTarget target,
            @Nullable Boolean opaquePhase
    ) {
        requireClientThread();
        if (prepared.owner != this || prepared.closed) throw new IllegalStateException("Effect frame has no live preparation owner");
        var view = prepared.input;
        if (view.level() != Minecraft.getInstance().level || view.generation() != resources.generation())
            throw new IllegalStateException("Effect frame belongs to an expired world or resource generation");
        boolean skipOitConsumed = LumenOitCoordinator.INSTANCE.oitBatchesConsumed();
        List<EffectMesh> filteredMeshes;
        if (Boolean.TRUE.equals(opaquePhase)) {
            filteredMeshes = extracted.opaqueMeshes();
        } else if (Boolean.FALSE.equals(opaquePhase)) {
            if (skipOitConsumed || extracted.oitEligibleMeshes().isEmpty()) {
                filteredMeshes = extracted.postOitMeshes();
            } else {
                var merged = new ArrayList<EffectMesh>(extracted.oitEligibleMeshes().size() + extracted.postOitMeshes().size());
                merged.addAll(extracted.oitEligibleMeshes());
                merged.addAll(extracted.postOitMeshes());
                filteredMeshes = merged;
            }
        } else {
            if (extracted.stats().culledMeshCount() == 0 && !skipOitConsumed) {
                drawPrepared(prepared, extracted.modelView(), target, null);
                return;
            }
            var merged = new ArrayList<EffectMesh>(extracted.opaqueMeshes().size()
                    + (skipOitConsumed ? 0 : extracted.oitEligibleMeshes().size())
                    + extracted.postOitMeshes().size());
            merged.addAll(extracted.opaqueMeshes());
            if (!skipOitConsumed) merged.addAll(extracted.oitEligibleMeshes());
            merged.addAll(extracted.postOitMeshes());
            filteredMeshes = merged;
        }
        var virtualTextures = resources.virtualTextures();
        virtualTextures.beginMaterialReads(view.level(), prepared.materialTextureFrame, target.width, target.height);
        long drawStart = System.nanoTime();
        try (var timing = niagaraFxBudget.render()) {
            EffectFrame baseFrame = opaquePhase == null ? prepared.frame
                    : Boolean.FALSE.equals(opaquePhase) && prepared.postOpaque != null
                            ? Objects.requireNonNull(prepared.lateTranslucency, "The opaque stage has not submitted Niagara")
                            : prepared.frame.geometryPhase(opaquePhase);
            drawSceneFrame(prepared, baseFrame.withMeshes(filteredMeshes), extracted.modelView(), target, opaquePhase);
            finishAsyncTraceRenderFrame(prepared, target);
        } finally {
            LumenGlobalFxBudget.INSTANCE.recordRenderNanos(System.nanoTime() - drawStart);
            virtualTextures.materialReads().end();
        }
    }

    public void drawPrepared(PreparedFrame prepared, Matrix4fc modelView, LumenRenderTarget target, Boolean opaquePhase) {
        requireClientThread();
        if (prepared.owner != this || prepared.closed) throw new IllegalStateException("Effect frame has no live preparation owner");
        var view = prepared.input;
        if (view.level() != Minecraft.getInstance().level || view.generation() != resources.generation())
            throw new IllegalStateException("Effect frame belongs to an expired world or resource generation");
        var virtualTextures = resources.virtualTextures();
        virtualTextures.beginMaterialReads(view.level(), prepared.materialTextureFrame, target.width, target.height);
        long drawStart = System.nanoTime();
        try (var timing = niagaraFxBudget.render()) {
            drawScene(prepared, modelView, target, opaquePhase);
            finishAsyncTraceRenderFrame(prepared, target);
        } finally {
            LumenGlobalFxBudget.INSTANCE.recordRenderNanos(System.nanoTime() - drawStart);
            virtualTextures.materialReads().end();
        }
    }

    private void finishAsyncTraceRenderFrame(PreparedFrame prepared, LumenRenderTarget target) {
        var programs = niagaraPrograms;
        var level = prepared.input.level();
        long renderFrame = prepared.asyncTraceFrame;
        if (programs == null || !programs.hasAsyncTraceRenderFrame(level, renderFrame)) return;
        if (prepared.postOpaque != null && prepared.lateTranslucency == null) return;
        int reads = programs.asyncTraceNeedsDistanceField(level, renderFrame)
                ? NiagaraGpuBatchDispatcher.READ_GLOBAL_DISTANCE_FIELD : 0;
        var inputs = prepared.preparedSceneInputs == null ? prepared.sceneInputs : prepared.preparedSceneInputs;
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        var view = prepareGpuView(encoder, level, Objects.requireNonNull(prepared.gpuView), target, inputs, reads);
        programs.finishAsyncTraceRenderFrame(level, encoder, view);
    }

    private void drawScene(PreparedFrame prepared, Matrix4fc modelView, LumenRenderTarget target, Boolean opaquePhase) {
        EffectFrame frame = opaquePhase == null ? prepared.frame : Boolean.FALSE.equals(opaquePhase) && prepared.postOpaque != null
                ? Objects.requireNonNull(prepared.lateTranslucency, "The opaque stage has not submitted Niagara")
                : prepared.frame.geometryPhase(opaquePhase);
        drawSceneFrame(prepared, frame, modelView, target, opaquePhase);
    }

    private void drawSceneFrame(PreparedFrame prepared, EffectFrame frame, Matrix4fc modelView, LumenRenderTarget target, Boolean opaquePhase) {
        var view = prepared.input;
        var orientation = new Quaternionf(view.qx(), view.qy(), view.qz(), view.qw());
        var worldCapture = WorldHdrCapture.INSTANCE;
        var platform = NiagaraPlatforms.snapshot();
        var baseInputs = prepared.preparedSceneInputs == null ? prepared.sceneInputs : prepared.preparedSceneInputs;
        var atmosphereLighting = AtmosphereMaterialLighting.resolve(baseInputs.atmosphere(), frame.directionalLights(), platform);
        var nanite = prepareNaniteWorld(prepared, target, Boolean.FALSE.equals(opaquePhase), atmosphereLighting);
        Supplier<NiagaraSceneInputs> afterBaseDepth = null;
        if (!Boolean.FALSE.equals(opaquePhase) && prepared.preparedSceneInputs == null
                && worldCapture.composing() && target == worldCapture.linearTarget()) {
            var settings = ParticleCustomDepthRenderer.Settings.capture();
            Supplier<NiagaraSceneInputs> produceDepth = () ->
                    prepared.preparedSceneInputs = particleCustomDepth.prepare(prepared.frame, modelView, orientation,
                            view.camera(), target, baseInputs, settings, nanite);
            if (settings.mode() == 0 || settings.beforeBasePass()) produceDepth.get();
            else afterBaseDepth = produceDepth;
        }
        var sceneInputs = prepared.preparedSceneInputs == null ? baseInputs : prepared.preparedSceneInputs;
        var splatInputs = sceneInputs;
        ParticleCasters particleCasters = null;
        DirectionalShadowRenderer.ParticleCasters directionalCasters = null;
        if (!Boolean.FALSE.equals(opaquePhase) && (!frame.pointLights().isEmpty() || !frame.directionalLights().isEmpty())
                && (!prepared.cpuShadowCasters.isEmpty() || !prepared.componentShadowCasters.isEmpty()
                    || !prepared.gpuShadowCasters.isEmpty()
                    || nanite != null && nanite.hasShadows())) {
            var projection = new Matrix4f();
            WorldHdrCapture.INSTANCE.copyUnjitteredProjection(projection);
            float lodDistanceFactor = SourceViewLod.factor(projection);
            boolean zeroToOne = LumenGpu.getDevice().getDeviceInfo().isZZeroToOne();
            String hostPlatform = meshPlatform();
            if (!frame.pointLights().isEmpty())
                particleCasters = (light, depth, matrices) -> particleShadows.draw(frame, prepared.cpuShadowCasters,
                        prepared.componentShadowCasters, prepared.gpuShadowCasters, PointShadowParticleView.create(light, view.camera(),
                                matrices.spot() ? matrices.hostProjection(0) : projection,
                                lodDistanceFactor, zeroToOne, hostPlatform), target, depth, matrices, 0, depth.viewCount(),
                        niagaraPrograms, meshScenePrograms, nanite, baseInputs.atmosphere(), view.camera());
            if (!frame.directionalLights().isEmpty())
                directionalCasters = (depth, matrices, cascade) -> particleShadows.draw(frame, prepared.cpuShadowCasters,
                        prepared.componentShadowCasters, prepared.gpuShadowCasters, PointShadowParticleView.directional(matrices, cascade,
                                lodDistanceFactor, zeroToOne, hostPlatform), target, depth, matrices, cascade, cascade + 1,
                        niagaraPrograms, meshScenePrograms, nanite, baseInputs.atmosphere(), view.camera());
        }
        boolean captureGBuffer = worldCapture.capturesNiagaraGBuffer() && worldCapture.composing()
                && target == worldCapture.linearTarget();
        boolean publishDecalAo = worldCapture.composing() && target == worldCapture.linearTarget() && !frame.decals().isEmpty();
        int preparedCaps = 0;
        if (prepared.postOpaque != null) {
            for (var instance : prepared.instances) preparedCaps |= definitionCapabilities(instance.definition());
        }
        // Split host stages still need the final opaque color before the later transparent pass.
        boolean captureRawColor = false;
        if (!Boolean.FALSE.equals(opaquePhase)) {
            captureRawColor = prepared.frame.readsOpaqueSceneColor();
            if (!captureRawColor && nanite != null) {
                for (var surface : nanite.surfaces()) {
                    if (EffectFrame.readsOpaqueSceneColor(surface.material())) {
                        captureRawColor = true;
                        break;
                    }
                }
            }
            if (!captureRawColor && prepared.postOpaque != null) {
                for (var work : prepared.postOpaque.work()) {
                    if ((definitionCapabilities(work.instance().definition()) & CAP_READS_OPAQUE_SCENE_COLOR) != 0) {
                        captureRawColor = true;
                        break;
                    }
                }
            }
        }
        boolean captureDeferredTextures = captureGBuffer || captureRawColor || publishDecalAo;
        boolean splitOpaqueDepth = false;
        if (prepared.postOpaque != null) {
            for (var work : prepared.postOpaque.work()) {
                if ((work.instance().sceneReads(Objects.requireNonNull(niagaraPrograms), this::niagaraShaders)
                        & NiagaraGpuBatchDispatcher.READ_PARTIAL_DEPTH) != 0) {
                    splitOpaqueDepth = true;
                    break;
                }
            }
        }
        boolean captureVisibility = false;
        if (!prepared.niagaraVisibilitySubmitted && !Boolean.FALSE.equals(opaquePhase)) {
            for (var instance : prepared.instances) {
                if (instance.hasNiagaraVisibilityProxy()) {
                    captureVisibility = true;
                    break;
                }
            }
        }
        boolean usesTranslucencyVolume = prepared.frame.usesTranslucencyVolume()
                || (preparedCaps & CAP_TRANSLUCENCY_VOLUME) != 0;
        boolean usesForwardTranslucency = prepared.frame.usesForwardTranslucency()
                || (preparedCaps & CAP_FORWARD_TRANSLUCENCY) != 0;
        if (!Boolean.FALSE.equals(opaquePhase)) {
            boolean volumeLighting = prepared.frame.usesVolumeSceneLighting()
                    || (preparedCaps & CAP_LIT_VOLUME_FOG) != 0;
            worldCapture.volumeSceneLighting(volumeLighting);
        }
        if (opaquePhase == null && (!frame.volumes().isEmpty() || prepared.postOpaque != null || captureDeferredTextures || captureVisibility)) {
            var opaque = frame.geometryPhase(true);
            renderer.draw(opaque, modelView, orientation, target, view.camera(), true, particleCasters, sceneInputs, afterBaseDepth,
                    usesTranslucencyVolume, usesForwardTranslucency, directionalCasters, nanite, splitOpaqueDepth);
            if (!opaque.volumes().isEmpty() && worldCapture.composing() && target == worldCapture.linearTarget()) {
                worldCapture.ensureLinearDepth();
            }
            volumeRenderer.draw(opaque, modelView, orientation, target, view.camera(), renderer.volumeShadows(), sceneInputs.atmosphere());
            if (captureVisibility) submitNiagaraVisibility(prepared, modelView, target);
            if (captureDeferredTextures) prepareDeferredSceneTextures(prepared, modelView, target, captureGBuffer, captureRawColor, publishDecalAo);
            var transparent = preparePostOpaqueGpu(prepared, target, orientation);
            var transparentInputs = prepared.preparedSceneInputs == null ? sceneInputs : prepared.preparedSceneInputs;
            splatInputs = transparentInputs;
            var transparentLighting = AtmosphereMaterialLighting.resolve(transparentInputs.atmosphere(),
                    transparent.directionalLights(), platform);
            renderer.draw(transparent, modelView, orientation, target, view.camera(), false, null,
                    transparentInputs, null,
                    usesTranslucencyVolume, usesForwardTranslucency, null, prepareNaniteWorld(prepared, target, true, transparentLighting));
        } else {
            renderer.draw(frame, modelView, orientation, target, view.camera(), opaquePhase == null || opaquePhase, particleCasters,
                    sceneInputs, afterBaseDepth, usesTranslucencyVolume, usesForwardTranslucency, directionalCasters, nanite,
                    !Boolean.FALSE.equals(opaquePhase) && splitOpaqueDepth);
            if (Boolean.TRUE.equals(opaquePhase)) {
                if (!frame.volumes().isEmpty() && worldCapture.composing() && target == worldCapture.linearTarget()) {
                    worldCapture.ensureLinearDepth();
                }
                volumeRenderer.draw(frame, modelView, orientation, target, view.camera(), renderer.volumeShadows(), sceneInputs.atmosphere());
                if (captureVisibility) submitNiagaraVisibility(prepared, modelView, target);
                if (captureDeferredTextures)
                    prepareDeferredSceneTextures(prepared, modelView, target, captureGBuffer, captureRawColor, publishDecalAo);
                if (prepared.postOpaque != null) preparePostOpaqueGpu(prepared, target, orientation);
            }
        }
        if (!Boolean.TRUE.equals(opaquePhase)) {
            var environment = NiagaraPlatforms.snapshot();
            if (environment.gaussianSplatEnabled()) drawGaussianSplats(prepared, modelView, target, splatInputs);
            if (Objects.requireNonNull(environment.console(NiagaraGpuDebugLines.DRAW_ENABLED)).bits() != 0) {
                frameDebugLines.clear();
                frameCpuDebugLines.clear();
                for (var instance : prepared.instances) {
                    var debug = instance.debugLines();
                    if (debug != null) frameDebugLines.add(debug);
                    var cpu = instance.cpuDebugLines();
                    if (cpu != null) frameCpuDebugLines.add(cpu);
                }
                if ((!frameDebugLines.isEmpty() || !frameCpuDebugLines.isEmpty())
                        && worldCapture.composing() && target == worldCapture.linearTarget()) {
                    worldCapture.ensureLinearDepth();
                }
                float occluded = Float.intBitsToFloat(Objects.requireNonNull(
                        environment.console(NiagaraDebugLineRenderer.OCCLUDED_SCALE)).bits());
                debugLineRenderer.draw(frameDebugLines, frameCpuDebugLines, modelView, target, view.camera(), occluded);
                frameDebugLines.clear();
                frameCpuDebugLines.clear();
            }
        }
    }

    private void drawGaussianSplats(PreparedFrame prepared, Matrix4fc modelView, LumenRenderTarget target, NiagaraSceneInputs inputs) {
        var programs = niagaraPrograms;
        if (programs == null) return;
        frameSplatDraws.clear();
        frameSplatDraws.addAll(prepared.cpuSplatDraws);
        for (var instance : prepared.instances) frameSplatDraws.addAll(instance.gaussianSplatDraws(programs.runtime()));
        if (frameSplatDraws.isEmpty()) return;
        var splatCapture = WorldHdrCapture.INSTANCE;
        if (splatCapture.composing() && target == splatCapture.linearTarget()) {
            splatCapture.ensureLinearDepth();
        }
        if (gaussianSplatRenderer == null) gaussianSplatRenderer = new NiagaraGaussianSplatRenderer(programs);
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        var viewFrame = prepared.gpuView == null ? captureGpuView(prepared.input, modelView, target) : prepared.gpuView;
        var gpuView = prepareGpuView(encoder, prepared.input.level(), viewFrame, target, inputs, 0);
        gaussianSplatRenderer.draw(encoder, frameSplatDraws, gpuView, target, inputs, prepared.materialTextureFrame);
        frameSplatDraws.clear();
    }

    private NaniteWorldRenderer.@Nullable Frame prepareNaniteWorld(PreparedFrame prepared, LumenRenderTarget target, boolean late,
                                                                    AtmosphereMaterialLighting atmosphere) {
        var view = prepared.gpuView;
        if (naniteRenderer == null || view == null || target.getDepthTextureView() == null) return null;
        var sources = late ? prepared.lateNaniteInstances : prepared.naniteInstances;
        if (sources.isEmpty()) return null;
        var capture = WorldHdrCapture.INSTANCE;
        boolean mainView = !late && capture.composing() && target == capture.linearTarget();
        if (capture.composing() && target == capture.linearTarget()) {
            capture.ensureLinearDepth();
        }
        var previous = gpuViewLevel == prepared.input.level() && gpuViewCutVersion == prepared.gpuViewCut ? previousGpuView : null;
        return naniteRenderer.prepare(prepared.input, view, previous, prepared.frame.motionView(), sources,
                prepared.naniteFrameSequence, mainView, atmosphere);
    }

    private void submitNiagaraVisibility(PreparedFrame prepared, Matrix4fc modelView, LumenRenderTarget target) {
        var capture = WorldHdrCapture.INSTANCE;
        if (capture.composing() && target == capture.linearTarget()) {
            capture.ensureLinearDepth();
        }
        var sceneDepth = target.getDepthTextureView();
        if (sceneDepth == null) return;
        var view = prepared.input;
        var projection = new Matrix4f();
        if (capture.composing() && target == capture.linearTarget()) {
            capture.copyProjection(projection);
        } else {
            var camera = view.cameraProjection();
            if (camera == null || camera.matrix() == null) return;
            projection.set(camera.matrix());
        }
        niagaraRenderVisibility.submit(sceneDepth, projection.mul(modelView), view.camera(), view.engineTime(), prepared.instances);
        prepared.niagaraVisibilitySubmitted = true;
    }

    private void prepareDeferredSceneTextures(PreparedFrame prepared, Matrix4fc modelView, LumenRenderTarget target,
                                              boolean captureGBuffer, boolean captureRawColor, boolean publishDecalAo) {
        var capture = WorldHdrCapture.INSTANCE;
        if (capture.composing() && target == capture.linearTarget()) {
            capture.ensureLinearDepth();
        }
        var scene = prepared.preparedSceneInputs == null ? prepared.sceneInputs : prepared.preparedSceneInputs;
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        if (captureGBuffer) {
            var projection = new Matrix4f();
            capture.copyProjection(projection);
            scene = resolveSceneGBuffer(encoder, modelView, projection, target, scene);
        }
        if (publishDecalAo)
            scene = scene.withTextureIfAbsent(NiagaraSceneInputs.Texture.SCREEN_SPACE_AO, capture.sceneDecalAo());
        if (captureRawColor && !scene.textures().containsKey(NiagaraSceneInputs.Texture.SCENE_COLOR))
            scene = scene.withTextureIfAbsent(NiagaraSceneInputs.Texture.SCENE_COLOR, opaqueSceneColor.capture(encoder, target));
        prepared.preparedSceneInputs = scene;
    }

    private EffectFrame preparePostOpaqueGpu(PreparedFrame prepared, LumenRenderTarget target, Quaternionf orientation) {
        var post = prepared.postOpaque;
        var transparent = prepared.frame.geometryPhase(false);
        if (post == null) return transparent;
        if (prepared.lateTranslucency != null) return prepared.lateTranslucency;
        var view = prepared.input;
        var programs = Objects.requireNonNull(niagaraPrograms, "GPU resources expired during the current Niagara view");
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        int sceneReads = 0;
        frameDispatchBatch.clear();
        for (var work : post.work()) {
            var instance = work.instance();
            frameDispatchBatch.add(instance);
            sceneReads |= instance.sceneReads(programs, this::niagaraShaders);
        }
        var inputs = prepared.preparedSceneInputs == null ? prepared.sceneInputs : prepared.preparedSceneInputs;
        var gpuView = prepareGpuView(encoder, view.level(), post.view(), post.previousView(), target, inputs, sceneReads);
        var depth = target.getDepthTextureView();
        EffectInstance.dispatchPreparedGpu(frameDispatchBatch, encoder, programs, this::niagaraShaders, gpuView, depth);
        frameDispatchBatch.clear();
        framePostOpaqueSpriteTasks.clear();
        framePostOpaqueMeshTasks.clear();
        if (naniteInstances != null) frameNaniteTasks.clear();
        var naniteTasks = naniteInstances == null ? null : frameNaniteTasks;
        for (var work : post.work()) {
            var instance = work.instance();
            instance.appendGpuRenderers(encoder, programs, this::niagaraShaders, view.camera(), orientation,
                    instance.gpuSortDepth(view.camera(), post.meshView()), false, false, true, post.ribbonLodDistanceFactor(), gpuView, target,
                    framePostOpaqueSpriteTasks, List.of(), post.meshView(), framePostOpaqueMeshTasks, null, null, null, null,
                    EffectInstance.GpuRenderPhase.AFTER_POST_OPAQUE, post.lowLatency(), naniteTasks);
        }
        if (naniteInstances != null && naniteRenderer != null && depth != null) {
            var sources = naniteInstances.prepareGpu(encoder, naniteTasks, previousCamera(post.previousView(), view.camera()));
            prepared.lateNaniteInstances = naniteRenderer.select(encoder, view.level(), prepared.naniteFrameSequence, sources);
            NaniteWorldRenderer.selectFallbacks(framePostOpaqueMeshTasks, prepared.lateNaniteInstances);
        }
        for (var work : post.work()) {
            work.instance().finishGpuFrame(encoder);
            if (work.finishHost()) work.instance().finishPreparedFrame();
        }
        queuedGpuFrames = 0;
        boolean hasExtraSprites = !framePostOpaqueSpriteTasks.isEmpty();
        boolean hasExtraMeshes = !framePostOpaqueMeshTasks.isEmpty();
        List<NiagaraGpuSpriteFrame> sprites = hasExtraSprites ? new ArrayList<>(transparent.gpuSprites()) : transparent.gpuSprites();
        List<NiagaraGpuMeshFrame> meshes = hasExtraMeshes ? new ArrayList<>(transparent.gpuMeshes()) : transparent.gpuMeshes();
        if (hasExtraSprites) {
            if (postOpaqueSprites == null) postOpaqueSprites = new NiagaraGpuSpriteCollector(programs);
            sprites.addAll(postOpaqueSprites.prepare(encoder, framePostOpaqueSpriteTasks));
        }
        if (hasExtraMeshes) {
            if (postOpaqueMeshes == null) postOpaqueMeshes = new NiagaraGpuMeshCollector(programs);
            meshes.addAll(postOpaqueMeshes.prepare(encoder, framePostOpaqueMeshTasks, meshScenePrograms,
                    new MeshSceneView(orientation, view.camera(), transparent.motionView(),
                            view.delta()), gpuView));
        }
        framePostOpaqueSpriteTasks.clear();
        framePostOpaqueMeshTasks.clear();
        frameNaniteTasks.clear();
        prepared.lateTranslucency = new EffectFrame(transparent.generation(), transparent.time(), transparent.engineTime(),
                transparent.realTime(), transparent.meshes(), sprites, transparent.gpuRibbons(), transparent.deltaTime(),
                meshes, transparent.motionView(), transparent.lights(), transparent.decals(), transparent.pointLights(),
                transparent.volumes(), transparent.directionalLights(), transparent.jsonGpuBatches());
        return prepared.lateTranslucency;
    }

    public PreparedFrame prepareFrame(FrameInput view, Matrix4fc modelView, LumenRenderTarget target) {
        return prepareFrame(view, modelView, target, NiagaraSceneInputs.EMPTY);
    }

    /** Dispatches GPU work already prepared by the host's simulation phases. */
    public void dispatchNativeGpuStage(FrameInput input, Matrix4fc modelView, LumenRenderTarget target,
                                       NiagaraGpuBatchDispatcher.TickStage stage) {
        try (var timing = niagaraFxBudget.render()) { dispatchPreparedNativeGpuStage(input, modelView, target, stage); }
    }

    private void dispatchPreparedNativeGpuStage(FrameInput input, Matrix4fc modelView, LumenRenderTarget target,
                                               NiagaraGpuBatchDispatcher.TickStage stage) {
        requireClientThread();
        var host = hostSimulationFrame;
        var programs = niagaraPrograms;
        if (input != extractedHostInput || host == null || programs == null
                || input.level() != Minecraft.getInstance().level || input.generation() != resources.generation()) return;
        var batch = frameDispatchBatch;
        batch.clear();
        for (var effect : playback.activeEffects()) {
            if (!(effect instanceof FrameEffect entry)) continue;
            var instance = entry.instance();
            if (!instance.pendingHostFinish() || !instance.handle().isAlive() || !host.simulated().contains(instance)
                    || instance.gpuTickStage(programs, this::niagaraShaders) != stage) continue;
            batch.add(instance);
        }
        if (batch.isEmpty()) return;
        if (earlyGpuFrame == null) {
            beginGpuChannelFrame(input, programs);
            earlyGpuFrame = new EarlyGpuFrame(input, WorldHdrCapture.INSTANCE.renderFrameSequence(), new ArrayList<>());
        }
        if (earlyGpuFrame.input() != input) {
            batch.clear();
            throw new IllegalStateException("Overlapping native Niagara GPU frames");
        }
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        var view = prepareGpuView(encoder, input.level(), captureGpuView(input, modelView, target), target,
                NiagaraSceneInputs.EMPTY, 0);
        earlyGpuFrame.submitted().addAll(batch);
        EffectInstance.dispatchPreparedGpu(batch, encoder, programs, this::niagaraShaders, view, null);
        batch.clear();
    }

    public void endNativeGpuFrame(FrameInput input) {
        var frame = earlyGpuFrame;
        if (frame == null || frame.input() != input) return;
        earlyGpuFrame = null;
        if (niagaraPrograms != null) niagaraPrograms.abortAsyncTraceRenderFrame(input.level(), frame.renderFrame());
        frameDispatchBatch.clear();
        for (var instance : frame.submitted()) {
            if (instance.pendingHostFinish()) frameDispatchBatch.add(instance);
        }
        if (!frameDispatchBatch.isEmpty()) {
            retirePreparedInstances(frameDispatchBatch, true);
            frameDispatchBatch.clear();
        }
    }

    public PreparedFrame prepareFrame(FrameInput view, Matrix4fc modelView, LumenRenderTarget target, NiagaraSceneInputs sceneInputs) {
        long simStart = System.nanoTime();
        try (var timing = niagaraFxBudget.render()) {
            if (jsonGpuPrewarmPending && LumenGpu.isInstalled() && LumenGpu.isOnRenderThread()) {
                prewarmGpuEngine();
            }
            if (renderPipelinesPrewarmPending && LumenGpu.isInstalled() && LumenGpu.isOnRenderThread()) {
                prewarmRenderPipelines();
            }
            ensureNiagaraExecutionPrewarmed();
            return prepareRenderFrame(view, modelView, target, sceneInputs);
        } finally {
            LumenGlobalFxBudget.INSTANCE.recordSimulationNanos(System.nanoTime() - simStart);
        }
    }

    static boolean supportsPostOpaqueDepth(boolean composing, boolean linearTarget) {
        return composing && linearTarget;
    }

    private PreparedFrame prepareRenderFrame(FrameInput view, Matrix4fc modelView, LumenRenderTarget target, NiagaraSceneInputs sceneInputs) {
        requireClientThread();
        if (view.level() != Minecraft.getInstance().level || view.generation() != resources.generation()) return null;
        prepareInstances(view.level());
        updateNiagaraScalability(view, view == extractedHostInput && hostSimulationFrame != null);
        frameInstances.clear();
        frameEmitters.clear();
        playback.collectFrameEffects(frameInstances, instance -> componentPool.reclaim(instance, view.engineTime()));
        var cameraEntity = LumenMcCompat.mainCameraEntity();
        var viewActor = cameraEntity == null ? null : cameraEntity.getUUID();
        for (var instance : frameInstances) instance.captureViewActor(viewActor);
        var host = hostSimulationFrame;
        boolean preparedAtHost = view == extractedHostInput && host != null;
        Set<EffectInstance> prepared = preparedAtHost ? host.simulated() : Set.of();
        clearHostSimulationFrame();
        var normalPlan = new NiagaraTickClock.Plan(1, view.delta(), view.delta(), false);
        var late = frameLate;
        late.clear();
        boolean needCameraInterface = false;
        boolean anyNeedsAgeRenderPack = false;
        boolean anyNiagara = false;
        for (int i = 0, n = frameInstances.size(); i < n; i++) {
            var instance = frameInstances.get(i);
            if (instance.isNiagara()) anyNiagara = true;
            if (prepared.contains(instance)) continue;
            late.add(instance);
            instance.tickPlan(normalPlan);
            instance.beginSimulationFrame(view.time());
            if (instance.isNiagara()) {
                instance.trackWorldSimulation(worldSystemSimulation, NiagaraWorldSystemSimulation.Phase.Render, false);
                if (instance.needsCameraInterface()) needCameraInterface = true;
                if (instance.needsAgeRenderPack()) anyNeedsAgeRenderPack = true;
            }
        }
        if (anyNiagara) worldSystemSimulation.beginTick(NiagaraWorldSystemSimulation.Phase.Render, view.delta());
        NiagaraCameraFrame cameraFrame = needCameraInterface ? captureInterfaceCamera(view, target) : null;
        if (anyNiagara) warmUp(late, view, cameraFrame);
        var manualCaptures = frameManualCaptures;
        manualCaptures.clear();
        if (anyNiagara) {
            late.removeIf(instance -> {
                var capture = instance.manualCacheRequest();
                if (capture == null || !instance.beginManualCache(capture)) return false;
                manualCaptures.put(instance, capture);
                return true;
            });
        }
        Vec3 cameraPosition = view.camera();
        float qx = view.qx(), qy = view.qy(), qz = view.qz(), qw = view.qw();
        scratchOrientation.set(qx, qy, qz, qw);
        ParticleMotionView.Snapshot motionView = null;
        int frameCaps = 0;
        for (var instance : frameInstances) frameCaps |= definitionCapabilities(instance.definition());
        boolean nanitePreviousView = (frameCaps & CAP_NANITE_PREVIOUS_VIEW) != 0;
        boolean unityCameraVelocity = (frameCaps & CAP_UNITY_CAMERA_VELOCITY) != 0;
        if (WorldHdrCapture.INSTANCE.particleMotionActive() || nanitePreviousView || unityCameraVelocity) {
            var minecraft = Minecraft.getInstance();
            var hdr = WorldHdrCapture.INSTANCE;
            hdr.copyProjection(scratchProjection);
            motionView = particleMotionView.capture(view.level(), cameraEntity,
                    hdr.cameraCutVersion(), cameraPosition, scratchOrientation, scratchProjection, modelView,
                    view.realTime(), view.engineTime(), hdr.firstPersonMaterialView(), hdr.renderFrameSequence(),
                    minecraft.options.getCameraType());
        }
        Vec3 cameraVelocity = unityCameraVelocity && motionView != null ? motionView.cameraVelocity() : Vec3.ZERO;
        MeshView meshView = null;
        float ribbonLodDistanceFactor = 1;
        if ((frameCaps & CAP_HAS_RIBBON) != 0) {
            WorldHdrCapture.INSTANCE.copyUnjitteredProjection(scratchProjection);
            ribbonLodDistanceFactor = SourceViewLod.factor(scratchProjection);
        }
        if ((frameCaps & CAP_NEEDS_MESH_VIEW) != 0) {
            var meshProjection = new Matrix4f();
            WorldHdrCapture.INSTANCE.copyCameraProjection(meshProjection);
            float meshLodDistance = SourceViewLod.factor(meshProjection);
            meshView = new MeshView(meshProjection, modelView,
                    LumenGpu.getDevice().getDeviceInfo().isZZeroToOne(), meshLodDistance, meshPlatform());
        }
        boolean computeRibbonsAvailable = niagaraPrograms != null ? niagaraPrograms.supportsRibbonGeneration()
                : resources.niagaraDrawShaders() != null && resources.niagaraIdShaders() != null
                        && resources.niagaraSortShaders() != null && !resources.niagaraSortShaders().ribbonStages().isEmpty()
                        && ComputeRuntime.supportsStorageBufferKernels(LumenGpu.getDevice());
        boolean computeSortingAvailable = niagaraPrograms != null
                && ComputeRuntime.supportsStorageBufferKernels(LumenGpu.getDevice());
        boolean particleMotionActive = WorldHdrCapture.INSTANCE.particleMotionActive();
        frameJsonGpuSubmissions.clear();
        boolean useJsonGpu = !particleMotionActive && jsonGpuEngine.isAvailable();
        boolean hasCpuLate = false;
        if (useJsonGpu) {
            for (int i = 0, n = late.size(); i < n; i++) {
                if (!late.get(i).collectJsonGpuSubmissions(frameJsonGpuSubmissions)) {
                    hasCpuLate = true;
                }
            }
        } else {
            hasCpuLate = !late.isEmpty();
        }
        boolean needBuilders = hasCpuLate || !prepared.isEmpty() || !manualCaptures.isEmpty() || anyNeedsAgeRenderPack || anyNiagara;
        if (needBuilders) {
            for (var builder : builders) {
                builder.begin(cameraPosition, scratchOrientation, meshView, ribbonLodDistanceFactor, modelView,
                        view.delta(), cameraVelocity);
                builder.computeRibbonsAvailable(computeRibbonsAvailable);
                builder.computeSortingAvailable(computeSortingAvailable);
                builder.particleMotionActive(particleMotionActive);
            }
        }
        int partitions = hasCpuLate ? simulateFrameSteps(late, view, cameraFrame, true, false, false) : 0;
        boolean gpuChannelsPrepared;
        try {
            gpuChannelsPrepared = !manualCaptures.isEmpty()
                    && runManualCaptures(manualCaptures, view, cameraFrame, modelView, target, sceneInputs);
        } catch (RuntimeException | Error failure) {
            late.clear();
            manualCaptures.clear();
            try { retirePreparedInstances(frameInstances, true); }
            catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
            throw failure;
        }
        if (!prepared.isEmpty() || !manualCaptures.isEmpty() || anyNeedsAgeRenderPack) {
            frameEmitters.clear();
            for (var instance : frameInstances) {
                if (prepared.contains(instance)) frameEmitters.addAll(instance.packPreparedFrame());
                else if (manualCaptures.containsKey(instance)) frameEmitters.addAll(instance.prepareRenderFrame(view.time()));
                else if (instance.needsAgeRenderPack()) frameEmitters.addAll(instance.packPreparedFrame());
            }
            partitions = Math.max(partitions, executeEmitters(true));
        }
        late.clear();
        manualCaptures.clear();
        frameEmitters.clear();
        if (anyNiagara) {
            for (var instance : frameInstances) instance.prepareCullProxyViews(frameEmitters);
            if (!frameEmitters.isEmpty()) partitions = Math.max(partitions, executeEmitters(true));
            for (var instance : frameInstances) instance.publishSimulationInputs();
        }
        if (meshView != null) for (var instance : frameInstances)
            instance.requestStaticMeshLods(meshView, cameraPosition, view.engineTime());
        frameMeshes.clear();
        frameCpuMeshSources.clear();
        frameCpuRibbonSources.clear();
        frameCpuSpriteSources.clear();
        frameCpuSplatSources.clear();
        frameLights.clear();
        frameDecals.clear();
        frameVolumes.clear();
        framePointLights.clear();
        frameDirectionalLights.clear();
        var componentMeshes = frameComponentMeshes;
        componentMeshes.clear();
        if (anyNiagara || (frameCaps & 1) != 0) {
            for (var instance : frameInstances) {
                instance.collectPointLights(framePointLights);
                instance.collectDirectionalLights(frameDirectionalLights);
                instance.collectDecals(frameDecals);
                instance.collectComponentMeshes(viewActor, componentMeshes);
            }
        }
        if (!componentMeshes.isEmpty()) {
            for (var component : componentMeshes) if (component.visible()) builders[0].add(component);
            partitions = Math.max(partitions, 1);
        }
        boolean movingShadowLights = false;
        for (var light : framePointLights) {
            if (light.data().castDynamicShadow()) {
                movingShadowLights = true;
                break;
            }
        }
        if (!movingShadowLights) {
            for (var light : frameDirectionalLights) {
                if ((light.lightingChannels() != 0 || light.affectsTranslucency()
                        || light.castVolumetricShadow() && light.volumetricScattering() > 0) && light.cascades() != null
                        && (light.cascades().count() > 0 && light.cascades().distance() > 0 || light.cascades().farCount() > 0)) {
                    movingShadowLights = true;
                    break;
                }
            }
        }
        var cpuShadowCasters = frameCpuShadowCasters;
        cpuShadowCasters.clear();
        var gpuShadowCasters = movingShadowLights ? frameGpuShadowCasters : null;
        if (gpuShadowCasters != null) gpuShadowCasters.clear();
        drainPointLightRetirements();
        for (int i = 0; i < partitions; i++) {
            frameMeshes.addAll(builders[i].finish());
            frameCpuMeshSources.addAll(builders[i].sceneMeshes());
            frameCpuRibbonSources.addAll(builders[i].computeRibbons());
            frameCpuSpriteSources.addAll(builders[i].computeSprites());
            frameLights.addAll(builders[i].lights());
            frameDecals.addAll(builders[i].decals());
            frameVolumes.addAll(builders[i].volumes());
            frameCpuSplatSources.addAll(builders[i].splats());
            if (movingShadowLights) cpuShadowCasters.addAll(builders[i].shadowSources());
        }
        for (int i = partitions; i < builders.length; i++) builders[i].clear();
        frameGpuTasks.clear();
        frameGpuMeshTasks.clear();
        List<NiagaraGpuSpriteFrame> gpuSprites = List.of();
        List<NiagaraGpuMeshFrame> gpuMeshes = List.of();
        List<NiagaraGaussianSplatDraw> cpuSplatDraws = List.of();
        var gpuRibbons = frameGpuRibbons;
        gpuRibbons.clear();
        var naniteFrame = frameNanitePrepared;
        naniteFrame.clear();
        NiagaraStatelessDataCache statelessData = null;
        long statelessFrame = 0;
        if (niagaraPrograms != null) {
            int requests = 0;
            for (EffectInstance instance : frameInstances) {
                NiagaraDefinition definition = instance.definition().niagara();
                if (definition == null) continue;
                for (var emitter : definition.emitters())
                    if (emitter.simulation() instanceof NiagaraDefinition.StatelessSimulation stateless
                            && stateless.target().equals("GPUComputeSim")) requests = Math.incrementExact(requests);
            }
            statelessData = niagaraPrograms.beginStatelessFrame(requests);
            if (statelessData != null) statelessFrame = statelessData.frame();
        }
        var deferredGpu = frameDeferredGpu;
        deferredGpu.clear();
        PostOpaqueFrame postOpaque = null;
        NiagaraGpuView.Frame currentGpuView = null;
        long naniteSequence = naniteRenderer == null ? 0 : ++naniteFrameSequence;
        try {
            LumenCommandEncoder encoder = null;
            if (niagaraPrograms != null) {
                encoder = LumenGpu.getDevice().createCommandEncoder();
                if (!gpuChannelsPrepared) beginGpuChannelFrame(view, niagaraPrograms);
                currentGpuView = captureGpuView(view, modelView, target);
                var hdr = WorldHdrCapture.INSTANCE;
                var previousView = gpuViewLevel == view.level() && gpuViewCutVersion == hdr.cameraCutVersion() ? previousGpuView : null;
                List<NaniteInstanceCollector.GpuInput> naniteTasks = null;
                if (naniteInstances != null) {
                    frameNaniteTasks.clear();
                    naniteTasks = frameNaniteTasks;
                }
                boolean postOpaqueScene = supportsPostOpaqueDepth(hdr.composing(), target == hdr.linearTarget());
                if (postOpaqueScene) {
                    for (var instance : frameInstances)
                        if (instance.requiresPostOpaque(niagaraPrograms, this::niagaraShaders)) deferredGpu.add(instance);
                    for (var instance : deferredGpu) instance.retainPreviousGpuRenderData(encoder, niagaraPrograms, this::niagaraShaders);
                }
                boolean lowLatency = LumenMcCompat.mainCamera().getFluidInCamera()
                        != FogType.WATER;
                if (!deferredGpu.isEmpty()) {
                    var work = new ArrayList<PostOpaqueWork>(deferredGpu.size());
                    for (var instance : deferredGpu) {
                        work.add(new PostOpaqueWork(instance, !prepared.contains(instance) || instance.pendingHostFinish()));
                    }
                    postOpaque = new PostOpaqueFrame(work, currentGpuView, previousView, meshView, ribbonLodDistanceFactor, lowLatency);
                }
                int sceneReads = 0;
                for (var instance : frameInstances)
                    if (!deferredGpu.contains(instance)) sceneReads |= instance.sceneReads(niagaraPrograms, this::niagaraShaders);
                var gpuView = prepareGpuView(encoder, view.level(), currentGpuView, target, sceneInputs, sceneReads);
                for (var instance : frameInstances) if (instance.hasGpuEmitters())
                    instance.prepareAnalyticRenderers(encoder, niagaraPrograms);
                if (statelessData != null) statelessData.flush(statelessFrame, niagaraPrograms);
                for (var stage : NiagaraGpuBatchDispatcher.TickStage.values()) {
                    frameDispatchBatch.clear();
                    for (var instance : frameInstances) {
                        if (!deferredGpu.contains(instance) && instance.gpuTickStage(niagaraPrograms, this::niagaraShaders) == stage)
                            frameDispatchBatch.add(instance);
                    }
                    EffectInstance.dispatchPreparedGpu(frameDispatchBatch, encoder, niagaraPrograms, this::niagaraShaders, gpuView,
                            target.getDepthTextureView());
                }
                frameDispatchBatch.clear();
                for (var instance : frameInstances) {
                    if (!instance.hasGpuEmitters()) continue;
                    instance.appendGpuRenderers(encoder, niagaraPrograms, this::niagaraShaders, cameraPosition, scratchOrientation,
                            instance.gpuSortDepth(cameraPosition, meshView), false, false, false, ribbonLodDistanceFactor, gpuView, target,
                            frameGpuTasks, gpuRibbons, meshView, frameGpuMeshTasks, frameLights, frameDecals, frameVolumes, gpuShadowCasters,
                            deferredGpu.contains(instance) ? EffectInstance.GpuRenderPhase.BEFORE_POST_OPAQUE : EffectInstance.GpuRenderPhase.ALL,
                            lowLatency, naniteTasks);
                }
                if (naniteInstances != null && target.getDepthTextureView() != null) {
                    Vec3 previousCamera = previousCamera(previousView, cameraPosition);
                    naniteFrame.addAll(naniteInstances.prepareCpu(encoder, frameCpuMeshSources, cameraPosition, previousCamera));
                    naniteFrame.addAll(naniteInstances.prepareGpu(encoder, naniteTasks, previousCamera));
                }
                for (var instance : frameInstances)
                    if (instance.hasGpuEmitters() && !deferredGpu.contains(instance)) instance.finishGpuFrame(encoder);
                if (deferredGpu.isEmpty()) queuedGpuFrames = 0;
                if (!frameCpuMeshSources.isEmpty() && cpuMeshCollector == null)
                    cpuMeshCollector = new CpuMeshSceneCollector(niagaraPrograms);
                if (cpuMeshCollector != null)
                    cpuMeshCollector.append(encoder, frameCpuMeshSources, cameraPosition, scratchOrientation,
                            meshView, frameGpuMeshTasks);
                if (!frameCpuSpriteSources.isEmpty() && cpuSpriteCompute == null)
                    cpuSpriteCompute = new NiagaraCpuSpriteCompute(niagaraPrograms);
                if (cpuSpriteCompute != null)
                    cpuSpriteCompute.append(encoder, frameCpuSpriteSources, cameraPosition, scratchOrientation,
                            meshView, frameGpuTasks, gpuShadowCasters);
                if (naniteRenderer != null) {
                    var selected = naniteRenderer.select(encoder, view.level(), naniteSequence, naniteFrame);
                    naniteFrame.clear();
                    naniteFrame.addAll(selected);
                    NaniteWorldRenderer.selectFallbacks(frameGpuMeshTasks, selected);
                }
                if (!frameGpuTasks.isEmpty()) {
                    if (gpuSpriteCollector == null) gpuSpriteCollector = new NiagaraGpuSpriteCollector(niagaraPrograms);
                    gpuSprites = gpuSpriteCollector.prepare(encoder, frameGpuTasks);
                }
                if (!frameGpuMeshTasks.isEmpty()) {
                    if (gpuMeshCollector == null) gpuMeshCollector = new NiagaraGpuMeshCollector(niagaraPrograms);
                    gpuMeshes = gpuMeshCollector.prepare(encoder, frameGpuMeshTasks, meshScenePrograms,
                            new MeshSceneView(scratchOrientation, cameraPosition, motionView, view.delta()), gpuView);
                }
                if (!frameCpuSplatSources.isEmpty() || cpuSplatCollector != null) {
                    if (cpuSplatCollector == null) cpuSplatCollector = new NiagaraCpuSplatCollector(niagaraPrograms);
                    cpuSplatDraws = cpuSplatCollector.prepare(encoder, frameCpuSplatSources);
                    frameSplatKeys.clear();
                    for (var source : frameCpuSplatSources) frameSplatKeys.add(source.key());
                    cpuSplatCollector.retainActive(frameSplatKeys);
                    frameSplatKeys.clear();
                }
                frameNaniteTasks.clear();
            }
            if (!frameCpuRibbonSources.isEmpty() || cpuRibbonCompute != null) {
                if (encoder == null) encoder = LumenGpu.getDevice().createCommandEncoder();
                if (cpuRibbonCompute == null) {
                    var programs = niagaraPrograms;
                    boolean ownsPrograms = programs == null;
                    if (ownsPrograms) programs = new NiagaraGpuPrograms(Map.of(), resources.niagaraDrawShaders(),
                            resources.niagaraSortShaders(), resources.niagaraIdShaders());
                    cpuRibbonCompute = new NiagaraCpuRibbonCompute(programs, ownsPrograms);
                }
                cpuRibbonCompute.append(encoder, frameCpuRibbonSources, cameraPosition, meshView, ribbonLodDistanceFactor,
                        gpuRibbons, gpuShadowCasters);
            }
            List<JsonGpuDrawBatch> jsonGpuBatches = List.of();
            if (!frameJsonGpuSubmissions.isEmpty() || frameJsonGpuSubmissions.rejected() != 0 || jsonGpuEngine.hasLiveEmitters()) {
                if (encoder == null) encoder = LumenGpu.getDevice().createCommandEncoder();
                Matrix4f jsonVp = null;
                scratchProjection.zero();
                WorldHdrCapture.INSTANCE.copyProjectionIfAvailable(scratchProjection);
                if (scratchProjection.m00() != 0f || scratchProjection.m11() != 0f) {
                    jsonVp = jsonGpuEngine.scratchViewProj().set(scratchProjection).mul(modelView);
                }
                jsonGpuBatches = jsonGpuEngine.renderFrame(encoder, frameJsonGpuSubmissions,
                        view.time(), view.delta(), Minecraft.getInstance().isPaused(), cameraPosition, jsonVp);
            }
            frameJsonGpuSubmissions.clear();
            for (var instance : frameInstances)
                if (!deferredGpu.contains(instance) && (!prepared.contains(instance) || instance.pendingHostFinish())) instance.finishPreparedFrame();
            deferredGpu.clear();
            var componentShadowCasters = frameComponentShadowCasters;
            componentShadowCasters.clear();
            if (movingShadowLights && !componentMeshes.isEmpty()) {
                for (var component : componentMeshes) {
                    if (component.lighting().castsDynamicShadow()) componentShadowCasters.add(component);
                }
            }
            var result = new PreparedFrame(this, view,
                    new EffectFrame(view.generation(), view.time(), view.engineTime(), view.realTime(), frameMeshes, gpuSprites,
                            gpuRibbons, view.delta(), gpuMeshes, motionView, frameLights, frameDecals,
                            framePointLights, frameVolumes, frameDirectionalLights, jsonGpuBatches), frameInstances, statelessData, statelessFrame, cpuShadowCasters,
                    componentShadowCasters,
                    gpuShadowCasters, cpuSplatDraws, sceneInputs, postOpaque, currentGpuView, naniteFrame, naniteSequence);
            componentMeshes.clear();
            componentShadowCasters.clear();
            cpuShadowCasters.clear();
            if (gpuShadowCasters != null) gpuShadowCasters.clear();
            gpuRibbons.clear();
            naniteFrame.clear();
            return result;
        } catch (RuntimeException | Error failure) {
            if (niagaraPrograms != null)
                niagaraPrograms.abortAsyncTraceRenderFrame(view.level(), WorldHdrCapture.INSTANCE.renderFrameSequence());
            deferredGpu.clear();
            componentMeshes.clear();
            cpuShadowCasters.clear();
            if (gpuShadowCasters != null) gpuShadowCasters.clear();
            gpuRibbons.clear();
            naniteFrame.clear();
            frameNaniteTasks.clear();
            frameSplatKeys.clear();
            frameDispatchBatch.clear();
            frameJsonGpuSubmissions.clear();
            try { retirePreparedInstances(frameInstances, true); }
            catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            if (statelessData != null) try { statelessData.abortFrame(statelessFrame); }
            catch (RuntimeException | Error cleanup) {
                if (cleanup != failure) failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private static String meshPlatform() {
        String os = System.getProperty("os.name");
        return os.startsWith("Windows") ? "Windows" : os.startsWith("Mac") ? "Mac" : os;
    }

    private static Vec3 previousCamera(NiagaraGpuView.@Nullable Frame frame, Vec3 current) {
        if (frame == null) return current;
        var camera = frame.camera();
        return new Vec3(camera.x() * .01, camera.z() * .01, camera.y() * .01);
    }

    private boolean runManualCaptures(Map<EffectInstance, NiagaraCacheCapture> requests, FrameInput view,
                                      @Nullable NiagaraCameraFrame cameraFrame, Matrix4fc modelView,
                                      LumenRenderTarget target, NiagaraSceneInputs sceneInputs) {
        var programs = niagaraPrograms;
        boolean hasGpu = programs != null && requests.keySet().stream().anyMatch(EffectInstance::hasGpuEmitters);
        var encoder = hasGpu ? LumenGpu.getDevice().createCommandEncoder() : null;
        var gpuFrame = hasGpu ? captureGpuView(view, modelView, target) : null;
        var gpuViews = new HashMap<Integer, NiagaraGpuView>();
        IntFunction<NiagaraGpuView> scene = reads -> gpuViews.computeIfAbsent(reads, mask ->
                prepareGpuView(Objects.requireNonNull(encoder), view.level(), Objects.requireNonNull(gpuFrame), target, sceneInputs, mask));
        if (hasGpu) {
            var gpu = Objects.requireNonNull(programs);
            beginGpuChannelFrame(view, gpu);
            if (requests.keySet().stream().anyMatch(EffectInstance::requiresCurrentGpuDataChannel)) {
                for (var instance : frameInstances) {
                    if (requests.containsKey(instance) || instance.requiresCurrentGpuDataChannel() || instance.pendingGpuSteps() == 0) continue;
                    int reads = instance.sceneReads(gpu, this::niagaraShaders);
                    EffectInstance.dispatchPreparedGpu(List.of(instance), Objects.requireNonNull(encoder), gpu, this::niagaraShaders, scene.apply(reads),
                            target.getDepthTextureView());
                }
            }
        }

        var ordered = requests.entrySet().stream()
                .sorted(Comparator.comparing(entry -> entry.getKey().requiresCurrentGpuDataChannel())).toList();
        for (var entry : ordered) {
            var instance = entry.getKey();
            var capture = entry.getValue();
            try {
                if (instance.hasGpuEmitters() && programs == null) {
                    capture.result().completeExceptionally(new IllegalStateException("Manual Niagara capture requires the GPU simulation programs"));
                    continue;
                }
                flushManualGpu(instance, encoder, programs, scene, target);
                if (!instance.canAdvanceManualCache()) {
                    instance.captureManualCache(capture, encoder, programs);
                    instance.finishManualCache(capture);
                    continue;
                }
                long stepBudget = !capture.currentFrame() && capture.options().frameLimit() == 0
                        ? UNBOUNDED_CACHE_STEPS_PER_FRAME : Long.MAX_VALUE;
                while (stepBudget-- > 0 && instance.manualCacheRequest() == capture && instance.handle().isAlive()) {
                    frameEmitters.clear();
                    frameEmitters.addAll(instance.prepareManualCacheStep(capture, view.time(), view.engineTime(),
                            view.realTime(), view.camera(), cameraFrame));
                    executeEmitters(false);
                    instance.finishSimulationStep(view.level(), programs);
                    flushManualGpu(instance, encoder, programs, scene, target);
                    instance.captureManualCache(capture, encoder, programs);
                    if (!instance.canAdvanceManualCache()) break;
                }
                if (capture.finishing()) instance.finishManualCache(capture);
            } catch (RuntimeException | Error failure) {
                capture.result().completeExceptionally(failure);
                throw failure;
            } finally {
                instance.endManualCacheFrame();
            }
        }
        return hasGpu;
    }

    private void flushManualGpu(EffectInstance instance, @Nullable LumenCommandEncoder encoder,
                                @Nullable NiagaraGpuPrograms programs, IntFunction<NiagaraGpuView> scene,
                                LumenRenderTarget target) {
        if (instance.pendingGpuSteps() == 0) return;
        var gpu = Objects.requireNonNull(programs);
        int reads = instance.sceneReads(gpu, this::niagaraShaders);
        instance.flushManualCacheGpu(Objects.requireNonNull(encoder), gpu, this::niagaraShaders, scene.apply(reads),
                target.getDepthTextureView());
    }

    private void beginGpuChannelFrame(FrameInput view, NiagaraGpuPrograms programs) {
        if (earlyGpuFrame != null && earlyGpuFrame.input() == view) return;
        var environment = NiagaraPlatforms.snapshot();
        programs.captureSharedMeshFields(view.level());
        programs.beginAsyncTraceRenderFrame(view.level(), WorldHdrCapture.INSTANCE.renderFrameSequence());
        NiagaraGpuDataChannelWorlds.beginFrame(view.level(), programs,
                environment.dataChannelsRetainGpu(), environment.dataChannelsAutoUploadGpuSpawns());
    }

    private static NiagaraGpuView.Frame captureGpuView(FrameInput view, Matrix4fc modelView, LumenRenderTarget target) {
        var hdr = WorldHdrCapture.INSTANCE;
        var projection = new Matrix4f();
        var unjittered = new Matrix4f();
        var baseProjection = new Matrix4f();
        hdr.copyProjection(projection);
        hdr.copyUnjitteredProjection(unjittered);
        hdr.copyCameraProjection(baseProjection);
        var orientation = new Quaternionf(view.qx(), view.qy(), view.qz(), view.qw());
        var camera = NiagaraCameraFrame.capture(view.camera(), orientation, horizontalFov(baseProjection.m00()),
                target.width, target.height, hdr.nearClipCm());
        return new NiagaraGpuView.Frame(camera, modelView, projection, unjittered, baseProjection,
                target.width, target.height, view.engineTime(), view.realTime(), view.delta(), view.realDelta(),
                hdr.materialResolutionFraction(), hdr.temporalAAParameters());
    }

    private NiagaraGpuView prepareGpuView(LumenCommandEncoder encoder, ClientLevel level, NiagaraGpuView.Frame frame,
                                          LumenRenderTarget target, NiagaraSceneInputs inputs, int reads) {
        var hdr = WorldHdrCapture.INSTANCE;
        var previous = gpuViewLevel == level && gpuViewCutVersion == hdr.cameraCutVersion() ? previousGpuView : null;
        return prepareGpuView(encoder, level, frame, previous, target, inputs, reads);
    }

    private NiagaraGpuView prepareGpuView(LumenCommandEncoder encoder, ClientLevel level, NiagaraGpuView.Frame frame,
                                          NiagaraGpuView.@Nullable Frame previous, LumenRenderTarget target, NiagaraSceneInputs inputs, int reads) {
        var hdr = WorldHdrCapture.INSTANCE;
        if (hdr.composing() && target == hdr.linearTarget()) {
            hdr.ensureLinearDepth();
        }
        if ((reads & NiagaraGpuBatchDispatcher.READ_GLOBAL_DISTANCE_FIELD) != 0 && inputs.globalDistanceField() == null)
            inputs = inputs.withGlobalDistanceField(worldDistanceField.prepare(level, frame.camera(),
                    NiagaraPlatforms.snapshot(), Minecraft.getInstance().options.getEffectiveRenderDistance(),
                    hdr.cameraCutVersion(), lastBudgetFrameSequence));
        if ((reads & NiagaraGpuBatchDispatcher.READ_CAPTURED_GBUFFER) != 0) {
            inputs = resolveSceneGBuffer(encoder, frame.modelView(), frame.projection(), target, inputs);
        }
        if ((reads & NiagaraGpuBatchDispatcher.READ_PARTIAL_DEPTH) != 0)
            inputs = inputs.withTextureIfAbsent(NiagaraSceneInputs.Texture.PARTIAL_DEPTH, hdr.partialDepth(target));
        if ((reads & NiagaraGpuBatchDispatcher.READ_SCENE_COLOR) != 0)
            inputs = inputs.withTextureIfAbsent(NiagaraSceneInputs.Texture.SCENE_COLOR, target.getColorTextureView());
        if ((reads & NiagaraGpuBatchDispatcher.READ_SCENE_VELOCITY) != 0
                && !inputs.textures().containsKey(NiagaraSceneInputs.Texture.GBUFFER_VELOCITY))
            inputs = inputs.withTextureIfAbsent(NiagaraSceneInputs.Texture.GBUFFER_VELOCITY,
                    hdr.prepareNiagaraSceneVelocity(target.getDepthTextureView()));
        return new NiagaraGpuView(frame, previous, LumenGpu.getDevice().getDeviceInfo().isZZeroToOne(), inputs,
                hdr.renderFrameSequence());
    }

    private NiagaraSceneInputs resolveSceneGBuffer(LumenCommandEncoder encoder, Matrix4fc modelView, Matrix4fc projection,
                                                   LumenRenderTarget target, NiagaraSceneInputs inputs) {
        var hdr = WorldHdrCapture.INSTANCE;
        var surfaces = hdr.sceneSurfaces();
        if (surfaces != null && surfaces.width() == target.width && surfaces.height() == target.height) {
            return niagaraSceneGBuffer.resolve(encoder, surfaces, modelView, inputs, hdr.particleGBuffer());
        }
        var shaderpack = hdr.shaderpackFrame();
        if (shaderpack != null) {
            var hostSurfaces = hdr.resolveShaderpackSurfaces(shaderpack, projection);
            if (hostSurfaces.width() == target.width && hostSurfaces.height() == target.height) {
                var encoding = hostSurfaces.surfaceEncoding() != null
                        ? hostSurfaces.surfaceEncoding() : shaderpack.colourEncoding();
                return niagaraSceneGBuffer.resolveShaderpack(encoder, hostSurfaces, modelView, encoding,
                        inputs, hdr.particleGBuffer());
            }
        }
        return inputs;
    }

    private static @Nullable NiagaraCameraFrame captureInterfaceCamera(FrameInput view, LumenRenderTarget target) {
        var source = view.cameraProjection();
        if (source == null) {
            // Explicit FrameInput callers predating the extraction snapshot use the supplied render view.
            var projection = new Matrix4f();
            WorldHdrCapture.INSTANCE.copyCameraProjection(projection);
            source = new CameraProjection(true, projection.m00(), WorldHdrCapture.INSTANCE.nearClipCm(), target.width, target.height);
        }
        return captureInterfaceCamera(view, source);
    }

    private static @Nullable NiagaraCameraFrame captureInterfaceCamera(FrameInput view, CameraProjection source) {
        if (!source.initialized()) return null;
        return NiagaraCameraFrame.capture(view.camera(), new Quaternionf(view.qx(), view.qy(), view.qz(), view.qw()),
                horizontalFov(source.horizontalScale()), source.width(), source.height(), source.nearClipCm());
    }

    private static float horizontalFov(float projectionScale) {
        return (float) Math.toDegrees(2 * Math.atan(1.0 / Math.abs(projectionScale)));
    }

    private final List<EffectInstance.EmitterFrame> workerEmitters = new ArrayList<>();
    private final List<EffectInstance.EmitterFrame> ownerEmitters = new ArrayList<>();
    private static final Comparator<EffectInstance.EmitterFrame> DESCENDING_WORKLOAD =
            (a, b) -> Integer.compare(b.estimatedWorkload(), a.estimatedWorkload());

    private int executeEmitters(boolean pack) {
        int count = frameEmitters.size();
        if (count == 0) return 0;
        int maxGroup = 0;
        int totalWorkload = 0;
        for (int i = 0; i < count; i++) {
            var emitter = frameEmitters.get(i);
            int g = emitter.group();
            if (g > maxGroup) maxGroup = g;
            totalWorkload += emitter.estimatedWorkload();
        }
        int maxUsedPartitions = 1;
        for (int group = 0; group <= maxGroup; group++) {
            workerEmitters.clear();
            ownerEmitters.clear();
            int groupWork = 0;
            for (int i = 0; i < count; i++) {
                var emitter = frameEmitters.get(i);
                if (emitter.group() != group) continue;
                int work = emitter.estimatedWorkload();
                groupWork += work;
                if (emitter.requiresOwnerThread()) ownerEmitters.add(emitter);
                else workerEmitters.add(emitter);
            }
            int workerItems = workerEmitters.size();
            int ownerItems = ownerEmitters.size();
            if (workerItems == 0 && ownerItems == 0) continue;
            if (workerItems == 0) {
                for (int i = 0; i < ownerItems; i++) {
                    var emitter = ownerEmitters.get(i);
                    if (pack) emitter.updateForStep(builders[0]);
                    else emitter.updateSimulation();
                }
                continue;
            }
            int effectiveSlots = workerItems + (ownerItems > 0 ? 1 : 0);
            int partitions = workers.partitions(effectiveSlots, Math.max(groupWork, totalWorkload));
            if (partitions > 1 && workerItems > 1) {
                // Longest-processing-time-first ordering eliminates tail stragglers across workers.
                workerEmitters.sort(DESCENDING_WORKLOAD);
            }
            if (partitions > maxUsedPartitions) maxUsedPartitions = partitions;
            var concurrentTime = niagaraFxBudget.trackingWorkers() ? new LongAdder() : null;
            long start = concurrentTime == null ? 0 : System.nanoTime();
            Runnable ownerWork = ownerItems == 0 ? null : () -> {
                long ownerStart = concurrentTime == null ? 0 : System.nanoTime();
                try {
                    for (int i = 0; i < ownerItems; i++) {
                        var emitter = ownerEmitters.get(i);
                        if (pack) emitter.updateForStep(builders[0]);
                        else emitter.updateSimulation();
                    }
                } finally {
                    if (concurrentTime != null) concurrentTime.add(System.nanoTime() - ownerStart);
                }
            };
            try {
                workers.executeIndexed(workerItems, partitions, ownerWork, (partition, index) -> {
                    long itemStart = concurrentTime == null ? 0 : System.nanoTime();
                    try {
                        var emitter = workerEmitters.get(index);
                        if (pack) emitter.updateForStep(builders[partition]);
                        else emitter.updateSimulation();
                    } finally {
                        if (concurrentTime != null) concurrentTime.add(System.nanoTime() - itemStart);
                    }
                });
            } finally {
                if (concurrentTime != null) niagaraFxBudget.workers(System.nanoTime() - start, concurrentTime.sum());
            }
        }
        workerEmitters.clear();
        ownerEmitters.clear();
        return maxUsedPartitions;
    }

    private void prepareInstances(ClientLevel level) {
        long currentGeneration = resources.generation();
        int particleGeneration = WorldEffectPlayback.worldResetEpoch();
        double worldTime = clockLevel == level ? simulationTime - gameClockStart : 0;
        boolean prime = componentPool.update(NiagaraPlatforms.snapshot());
        if (activeScope == null || !activeScope.current(level, currentGeneration, particleGeneration)) {
            ClientLevel previousLevel = activeScope == null ? null : activeScope.level();
            if (previousLevel != null && previousLevel != level) {
                NiagaraPhysicsFieldWorlds.publish(previousLevel, null);
                NiagaraWaterWorlds.publish(previousLevel, null);
                NiagaraChaosWorlds.remove(previousLevel);
                PhysicsModInterop.onLevelUnload(previousLevel);
                NiagaraParameterCollections.clearWorld(previousLevel); MaterialCollectionWorlds.clearWorld(previousLevel);
                NiagaraGpuParticleExportReadbacks.clear(previousLevel);
                NiagaraGpuCacheReadbacks.clear(previousLevel);
                NiagaraParticleExportCallbacks.clear(previousLevel);
                clearDataChannelWorld(previousLevel);
                if (niagaraPrograms != null) {
                    niagaraPrograms.sharedMeshFields().clear(previousLevel);
                    niagaraPrograms.clearAsyncTraces(previousLevel);
                    niagaraPrograms.physicsFields().close();
                }
                MaterialCollectionUniforms.INSTANCE.close();
                worldDistanceField.close();
                MinecraftWorldGeometryCache.INSTANCE.clearLevel(previousLevel);
                resources.virtualTextures().clearWorld(previousLevel);
            }
            worldSystemSimulation.clear();
            niagaraScalability.clear();
            if (previousLevel != level) niagaraScalability.setMode(CullingMode.Enabled);
            niagaraRenderVisibility.close();
            niagaraFxBudget.clear();
            componentPool.clear();
            prime = true;
            playback.discardFrameEffects();
            if (cpuRibbonCompute != null) {
                LumenGpu.queueFencedTask(cpuRibbonCompute::close);
                cpuRibbonCompute = null;
                frameCpuRibbonSources.clear();
            }
            if (cpuSpriteCompute != null) {
                LumenGpu.queueFencedTask(cpuSpriteCompute::close);
                cpuSpriteCompute = null;
                frameCpuSpriteSources.clear();
            }
            if (previousLevel != null && previousLevel != level) {
                renderPipelinesPrewarmPending = true;
            }
            NiagaraManagedSceneCaptures.INSTANCE.close();
            for (var builder : builders) builder.clear();
            activeScope = new Scope(level, currentGeneration, particleGeneration);
        }
        if (prime) primeNiagaraComponents(level, worldTime);
        List<Pending> deferred = null;
        try {
            for (Pending item; (item = pending.poll()) != null;) {
                if (!item.scope().current(level, currentGeneration, particleGeneration)
                        || !item.handle().isAlive() || item.handle().stopping()) {
                    item.handle().invalidate(); continue;
                }
                if (item.sequence() > sceneRegistrationBoundary && (resources.particleViews().containsKey(item.definition())
                        || hasSceneRenderers(item.definition(), item.handle(), LINEAR_SCENE_CAPABILITIES))) {
                    if (deferred == null) deferred = new ArrayList<>();
                    deferred.add(item); continue;
                }
                try {
                    var control = item.handle().niagaraComponent();
                    boolean pooled = control != null && control.pooling() != Pooling.None
                            && componentPool.canPool(Objects.requireNonNull(item.definition().niagara()).componentPool());
                    var instance = pooled ? componentPool.acquire(item.definition(), item.handle(), item.seed(), worldTime) : null;
                    if (instance == null) {
                        instance = new EffectInstance(item.definition(), item.handle(), item.seed(), level,
                                resources.virtualTextures().bindings(item.effect()), resources.virtualTextures().runtimeBindings(level),
                                dynamicMaterialObjects);
                        instance.pooledLease(pooled);
                    }
                    playback.addFrameEffect(instance);
                } catch (RuntimeException | Error failure) {
                    item.handle().invalidate();
                    throw failure;
                }
            }
        } finally { if (deferred != null) pending.addAll(deferred); }
    }

    private void primeNiagaraComponents(ClientLevel level, double time) {
        for (var entry : resources.definitions().entrySet()) {
            var definition = entry.getValue();
            if (definition.niagara() == null || definition.niagara().componentPool().primedMinimum() == 0) continue;
            componentPool.prime(definition, () -> {
                var control = new NiagaraComponentControl(false, Pooling.ManualRelease);
                var handle = new EffectHandle(Vec3.ZERO, control, definition.niagara().component().customPrimitiveData());
                return new EffectInstance(definition, handle, 0, level, resources.virtualTextures().bindings(entry.getKey()),
                        resources.virtualTextures().runtimeBindings(level), dynamicMaterialObjects);
            }, time);
        }
    }

    public void finishClientTick(ClientLevel level) {
        requireClientThread();
        MinecraftWaterSceneBridge.tick(level);
        var interop = MinecraftChaosBridge.tickAndCollectInterop(level);
        MinecraftPhysicsFieldBridge.tick(level, interop);
        playback.afterParticleTick(level);
    }

    public void disconnected() {
        requireClientThread();
        try {
            playback.discardAll();
        } finally {
            try {
                disconnectWorld();
            } finally {
                workers.close();
            }
        }
    }

    private void disconnectWorld() {
        replayTimeline.clear();
        resetReplayClock = false;
        WorldSurfaceOverlayRuntime.closeAndClear();
        NiagaraPhysicsFieldWorlds.clear();
        NiagaraWaterWorlds.clear();
        NiagaraChaosWorlds.clear();
        clearHostSimulationFrame();
        NiagaraParameterCollections.clearWorlds();
        MaterialCollectionWorlds.clearWorlds();
        NiagaraSkeletalMeshWorlds.clear();
        if (clockLevel != null) NiagaraStaticMeshWorlds.clear(clockLevel);
        if (activeScope != null && activeScope.level() != clockLevel) NiagaraStaticMeshWorlds.clear(activeScope.level());
        MaterialCollectionUniforms.INSTANCE.close();
        if (activeScope == null && pending.isEmpty() && !resources.virtualTextures().hasResidency()) return;
        try (var teardown = new EffectTeardown()) {
            teardown.run(ComponentWorlds::clear);
            for (Pending value; (value = pending.poll()) != null;) value.handle().invalidate();
            teardown.run(this::releaseRenderResources);
            for (var builder : builders) builder.clear();
            frameInstances.clear();
            frameEmitters.clear();
            frameMeshes.clear();
            frameGpuTasks.clear();
            frameGpuMeshTasks.clear();
            activeScope = null;
            frameLights.clear();
            frameDecals.clear();
            frameVolumes.clear();
            framePointLights.clear();
            frameDirectionalLights.clear();
            particleMotionView.reset();
            clockLevel = null;
        }
    }

    public boolean requestVirtualTexture(Identifier effect, String source, Feedback region) {
        requireClientThread();
        return resources.virtualTextures().request(effect, source, region);
    }

    public @Nullable NiagaraStreamingVirtualTexture streamedVirtualTexture(Identifier effect, String source) {
        requireClientThread();
        return resources.virtualTextures().bindings(effect).get(source);
    }

    public RuntimeVirtualTexturePlacement authoredRuntimeVirtualTexture(Identifier effect, String component) {
        requireClientThread();
        return resources.virtualTextures().placement(effect, component);
    }

    public @Nullable RuntimeVirtualTextureVolume placeAuthoredRuntimeVirtualTexture(ClientLevel level, Identifier effect,
            String component, SceneProfile profile, int tileSizeBias, int tileCountBias, RuntimeVirtualTexturePageRenderer renderer) {
        requireClientThread();
        if (level != Minecraft.getInstance().level) throw new IllegalArgumentException("Runtime virtual texture requires the current client scene");
        return resources.virtualTextures().placeAuthored(level, effect, component, profile, tileSizeBias, tileCountBias, renderer);
    }

    public @Nullable RuntimeVirtualTextureVolume placeAuthoredRuntimeVirtualTexture(ClientLevel level, Identifier effect,
            String component, SceneProfile profile, int tileSizeBias, int tileCountBias) {
        requireClientThread();
        if (level != Minecraft.getInstance().level) throw new IllegalArgumentException("Runtime virtual texture requires the current client scene");
        return resources.virtualTextures().placeAuthored(level, effect, component, profile, tileSizeBias, tileCountBias);
    }

    public Registration registerRuntimeVirtualTexturePrimitive(ClientLevel level, Identifier effect, String component,
            RuntimeVirtualTexturePrimitive geometry, Bounds bounds) {
        requireClientThread();
        if (level != Minecraft.getInstance().level) throw new IllegalArgumentException("RVT primitive requires the current client scene");
        return resources.virtualTextures().registerPrimitive(level, effect, component, geometry, bounds);
    }

    public RuntimeVirtualTextureVolume placeRuntimeVirtualTexture(ClientLevel level, Identifier effect, String source, Volume volume,
                                                                 int tileSizeBias, int tileCountBias, int componentBias,
                                                                 RuntimeVirtualTexturePageRenderer renderer) {
        return placeRuntimeVirtualTexture(level, effect, source, volume, tileSizeBias, tileCountBias, componentBias, renderer, null);
    }

    public RuntimeVirtualTextureVolume placeRuntimeVirtualTexture(ClientLevel level, Identifier effect, String source, Volume volume,
                                                                 int tileSizeBias, int tileCountBias, int componentBias,
                                                                 RuntimeVirtualTexturePageRenderer renderer, @Nullable StreamingMips streaming) {
        requireClientThread();
        if (level != Minecraft.getInstance().level) throw new IllegalArgumentException("Runtime virtual texture requires the current client scene");
        return resources.virtualTextures().place(level, effect, source, volume, tileSizeBias, tileCountBias, componentBias, renderer, streaming);
    }

    public MaterialDefinition runtimeVirtualTextureWriter(Identifier effect, String sourceObject) {
        var definition = resources.definitions().get(effect);
        String source = SourceNames.canonical(sourceObject.replace(':', '.'));
        if (definition != null) for (var material : definition.materials().values())
            if (material.runtimeVirtualTextureOutputs() != 0 && SourceNames.canonical(material.sourceObject()).equals(source))
                return material;
        throw new IllegalArgumentException("Unknown runtime virtual texture writer " + sourceObject + " in " + effect);
    }

    public RuntimeVirtualTextureVolume placeRuntimeVirtualTexture(ClientLevel level, Identifier effect, String source, Volume volume,
                                                                 int tileSizeBias, int tileCountBias, int componentBias,
                                                                 RuntimeVirtualTextureMaterialPass material) {
        requireClientThread();
        if (level != Minecraft.getInstance().level) throw new IllegalArgumentException("Runtime virtual texture requires the current client scene");
        return resources.virtualTextures().place(level, effect, source, volume, tileSizeBias, tileCountBias, componentBias, material);
    }

    public void renderVirtualTexturePages(FrameInput input) {
        if (input.level() == Minecraft.getInstance().level && input.generation() == resources.generation()) {
            var virtualTextures = resources.virtualTextures();
            var target = LumenGpu.mainRenderTarget();
            virtualTextures.beginMaterialReads(input.level(), materialTextureFrame, target.width(), target.height());
            try { virtualTextures.renderScenePages(input.level()); }
            finally { virtualTextures.materialReads().end(); }
        }
    }

    public MaterialVirtualTextureBindings materialVirtualTextures() { return resources.virtualTextures().materialReads(); }

    public ComputeVolume neutralAerialPerspective() {
        if (neutralAerialPerspective == null) {
            var sampling = new ComputeVolume.Sampling(
                    new EffectSamplerFactory.Settings(TextureMetadata.Address.CLAMP, TextureMetadata.Address.CLAMP,
                            TextureMetadata.FilterMode.LINEAR, TextureMetadata.FilterMode.POINT, 1), TextureMetadata.Address.CLAMP);
            neutralAerialPerspective = ComputeVolume.createTarget("LumenFX inactive aerial perspective", 1, 1, 1,
                    LumenGpuFormat.RGBA16_FLOAT, false, false, new float[] {0, 0, 0, 1}, sampling);
        }
        return neutralAerialPerspective;
    }

    private static void requireClientThread() {
        if (!Minecraft.getInstance().isSameThread()) throw new IllegalStateException("VFX simulation requires the client thread");
    }
}
