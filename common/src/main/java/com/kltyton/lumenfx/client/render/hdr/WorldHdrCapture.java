package com.kltyton.lumenfx.client.render.hdr;

import com.kltyton.lumenfx.client.render.diagnostic.MaterialTrace;
import com.kltyton.lumenfx.client.render.diagnostic.PixelTrace;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.VfxPostProcesses;
import com.kltyton.lumenfx.api.client.parameter.NiagaraPlatforms;
import com.kltyton.lumenfx.client.render.decal.DecalNormalHistory;
import com.kltyton.lumenfx.client.render.scene.surface.OpaqueParticleSurfaces;
import com.kltyton.lumenfx.client.compat.shaderpack.FrameOwnership;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackCompat;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackFrame;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackMaterialSurfaces;
import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.render.hdr.external.GlSceneTransfer;
import com.kltyton.lumenfx.client.render.hdr.external.HostSurfaceReconstructor;
import com.kltyton.lumenfx.client.render.fog.FogView;
import com.kltyton.lumenfx.client.render.fog.VolumetricFogTarget;
import com.kltyton.lumenfx.client.render.fog.FogIntegration;
import com.kltyton.lumenfx.client.render.light.shadow.PointShadowSceneRenderer.VolumeShadow;
import com.kltyton.lumenfx.client.render.light.function.LightFunctionAtlas;
import com.kltyton.lumenfx.client.render.light.function.LightFunctionRenderer.VolumeMaterial;
import com.kltyton.lumenfx.client.render.motion.MotionHistory;
import com.kltyton.lumenfx.client.render.temporal.geometry.GeometryMotionRenderer;
import com.kltyton.lumenfx.client.render.temporal.geometry.GeometryMotionRenderer.CoverageTargets;
import com.kltyton.lumenfx.client.render.temporal.velocity.SceneVelocityTarget;
import com.kltyton.lumenfx.effect.HighlightMapping;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.render.TranslucencyPass;
import com.kltyton.lumenfx.effect.render.fog.VolumetricFog;
import com.kltyton.lumenfx.effect.render.light.ParticleLight;
import com.kltyton.lumenfx.client.render.translucency.TranslucencyLightingVolume.LocalLights;
import com.kltyton.lumenfx.client.render.translucency.TranslucencyLightingVolume.DirectionalLights;
import com.kltyton.lumenfx.client.render.translucency.TranslucencyLightingVolume.ViewHistory;
import com.kltyton.lumenfx.effect.render.light.scene.ScenePointLight;
import com.kltyton.lumenfx.effect.render.light.scene.SceneDirectionalLight;
import com.kltyton.lumenfx.effect.render.light.scene.SceneIndirectLighting;
import com.kltyton.lumenfx.client.render.light.scene.SceneIndirectDiffuse;
import com.kltyton.lumenfx.client.render.light.scene.DeferredSkyLighting;
import net.minecraft.client.Minecraft;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowRenderer;
import com.kltyton.lumenfx.client.render.gpu.LumenFramePipeline;
import com.kltyton.lumenfx.client.render.gpu.LumenGpuTexturePool;
import com.kltyton.lumenfx.client.render.gpu.LumenTranslucencyComposer;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.nio.ByteBuffer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.render.decal.DecalBuffers;
import com.kltyton.lumenfx.client.render.hdr.external.DepthTextureCopy;
import com.kltyton.lumenfx.client.render.scene.material.FirstPersonMaterialView;
import com.kltyton.lumenfx.client.render.scene.material.SceneColorCopy;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture;
import com.kltyton.lumenfx.client.render.temporal.geometry.TranslucentMotionReplayLog;
import com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.mojang.logging.LogUtils;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Captures native world colors before UNORM clipping, then composes effects in linear HDR. */
public final class WorldHdrCapture {
    public static final WorldHdrCapture INSTANCE = new WorldHdrCapture();
    private static final Vector4f TRANSLUCENCY_CLEAR = new Vector4f(0, 0, 0, 1);
    private long outputFrameIndex;
    private final GeometryMotionRenderer geometryMotion = new GeometryMotionRenderer();
    private final DecalNormalHistory decalNormals = new DecalNormalHistory();
    private final SceneSurfaceCapture surfaceCapture =
            new SceneSurfaceCapture();
    private final SceneVelocityTarget niagaraVelocityTarget = new SceneVelocityTarget("LumenFX Niagara opaque velocity");
    private final LumenGpuTexturePool.StagingTexture niagaraPartialDepth = new LumenGpuTexturePool.StagingTexture("Niagara partial opaque depth", 0);
    private @Nullable LumenGpuTextureView partialDepth;
    private @Nullable LumenGpuTextureView shaderpackOpaqueDepth;
    private @Nullable LumenGpuTextureView externalMotionDepth;
    private boolean externalOpaquePhase;
    private final SceneColorCopy materialSceneColor =
            new SceneColorCopy();
    private boolean materialSceneColorReady;
    private boolean linearDepthReady;
    private int translucencyDepthInitialized;
    private boolean motionFrameOpen, geometryPrepared;
    private boolean temporalParticleMotion;
    private FrameOwnership frameOwnership = FrameOwnership.inactive();
    private @Nullable ShaderpackFrame shaderpackFrame;
    private List<ParticleLight> sceneLights = List.of();
    private List<ScenePointLight> sceneComponentLights = List.of();
    private List<SceneDirectionalLight> sceneDirectionalLights = List.of();
    private LightFunctionAtlas.@Nullable Frame forwardLightFunctions;
    private DirectionalShadowRenderer.@Nullable Frame forwardDirectionalShadows;
    private DirectionalLights translucencyDirectionalLights = DirectionalLights.EMPTY;
    private LocalLights translucencyLocalLights = LocalLights.EMPTY;
    private List<ScenePointLight> fogLocalLights = List.of();
    private Map<ScenePointLight, VolumeShadow> fogLocalShadows = Map.of();
    private @Nullable VolumeMaterial fogDirectionalMaterial;
    private LightFunctionAtlas.@Nullable Frame fogLightFunctions;
    private DecalBuffers.@Nullable Frame sceneDecals;
    private float jitterX, jitterY, previousJitterX, previousJitterY;
    private boolean sourceJitterKnown = true, previousJitterKnown = true;
    private int postVolumeUserFlags;
    private LumenTextureTarget encodedWorld;
    private LumenTextureTarget sceneMeter;
    private LumenTextureTarget linearWorld;
    private LumenTextureTarget translucency;
    private LumenTextureTarget beforeDofTranslucency;
    private LumenTextureTarget afterMotionBlurTranslucency;
    private LumenTextureTarget composedWorld;
    private LumenTextureTarget compositionScratch;
    private enum Transfer { DECODE, ENCODE }
    private record ColorTransfer(Transfer transfer, int encoding, LumenGpuFormat format,
                                 NativeHighlightMapping.Settings highlightMapping, float radiance) {
        ColorTransfer(Transfer transfer, int encoding, LumenGpuFormat format, NativeHighlightMapping.Settings highlight) {
            this(transfer, encoding, format, highlight, 0f);
        }
    }
    private final Map<ColorTransfer, LumenRenderPipeline> colorTransfers = new HashMap<>();
    private GlSceneTransfer externalTransfer;
    private final DepthTextureCopy depthCopy =
            new DepthTextureCopy();
    private @Nullable HostSurfaceReconstructor hostSurfaceReconstructor;
    private final Map<LumenGpuFormat, LumenRenderPipeline> modulationComposites = new HashMap<>();
    private record LocalHighlightCompositeKey(LumenGpuFormat format, boolean hasModulation, HighlightMapping mapping) { }
    private final Map<LocalHighlightCompositeKey, LumenRenderPipeline> localHighlightComposites = new HashMap<>();
    private final TranslucencyModulationTargets modulationTargets = new TranslucencyModulationTargets();
    private final LocalHighlightTargets localHighlightTargets = new LocalHighlightTargets();
    private final PostProcessVolumePass postProcessVolume = new PostProcessVolumePass();
    private long prewarmedGeneration = Long.MIN_VALUE;
    private @Nullable Object prewarmedDevice;
    private LumenRenderTarget output;
    private RenderSettings settings;
    private LumenGpuBufferSlice worldFog;
    private final Matrix4f worldProjection = new Matrix4f();
    private final Matrix4f unjitteredWorldProjection = new Matrix4f();
    private boolean viewPaused;
    private long renderFrameSequence;
    private final Matrix4f cameraProjectionInverse = new Matrix4f();
    private final Matrix4f baseCameraProjection = new Matrix4f();
    private final Vector4f cameraNearPoint = new Vector4f();
    private boolean projectionCaptured;
    private @Nullable FirstPersonMaterialView firstPersonMaterialView;
    private final Matrix4f firstPersonProjectionMatrix = new Matrix4f();
    private boolean nearClipCaptured;
    private float nearClipCm;
    private float depthBias, depthScaleCm;
    private long cameraCutVersion;
    private boolean capturingNative;
    private boolean composing;
    private boolean translucencyReady;
    private boolean beforeDofReady, afterMotionBlurReady;
    private @Nullable LumenRenderTarget translucencyWrittenDepth;
    private final EnumSet<TranslucencyPass> translucencyDepthStages = EnumSet.noneOf(TranslucencyPass.class);
    private boolean opaqueParticleDepthWritten;
    private final FogView fogView = new FogView();
    private final Map<VolumetricFog, VolumetricFogTarget> volumeFog = new HashMap<>();
    private final Map<VolumetricFog, VolumetricFogTarget.Frame> volumeFrames = new HashMap<>();
    private Object volumeFogWorld;
    private FogIntegration volumeIntegrator;
    private boolean volumeSceneLighting;
    private Vec3 fogCamera;
    private Object fogWorld, fogCameraOwner;
    private boolean fogViewReady;
    private boolean decalNormalReprojection;
    private boolean capturesNiagaraGBuffer;
    private boolean capturesSubsurfaceHistory;
    private @Nullable LumenGpuTextureView sceneDecalAo;
    private OpaqueParticleSurfaces.@Nullable Frame particleGBuffer;

    private static final float[] DEFAULT_TAA_PARAMETERS = {0f, 1f, 0f, 0f};

    public void configureFogIntegration(FogIntegration fog) {
        LumenGpu.assertOnRenderThread();
        if (volumeIntegrator != null)
            throw new IllegalStateException("The previous fog integration resources have not been released");
        volumeIntegrator = fog;
    }

    private FogIntegration fogIntegration() {
        if (volumeIntegrator == null) throw new IllegalStateException("The fog integration program has not been prepared");
        return volumeIntegrator;
    }

    public void beginRenderFrame() {
        renderFrameSequence = Math.incrementExact(renderFrameSequence);
        if (MaterialTrace.ENABLED) MaterialTrace.beginFrame(renderFrameSequence);
        if (PixelTrace.ENABLED) PixelTrace.beginFrame(renderFrameSequence);
    }

    public long renderFrameSequence() { return renderFrameSequence; }

    public void prepareFrameOwnership() {
        LumenGpu.assertOnRenderThread();
        FrameOwnership next = ShaderpackCompat.prepareFrameOwnership();
        if (next.identity() != frameOwnership.identity() || next.external() != frameOwnership.external()) {
            cameraCut();
            geometryMotion.discardFrame();
            MotionHistory.INSTANCE.reset();
        }
        frameOwnership = next;
    }

    public boolean externalSceneOwner() { return frameOwnership.external(); }

    public float materialViewMipBias() {
        return 0;
    }

    public float materialResolutionFraction() {
        return 1;
    }

    public float @Nullable [] temporalAAParameters() {
        LumenGpu.assertOnRenderThread();
        if (externalSceneOwner()) {
            float[] samples = Objects.requireNonNull(shaderpackFrame,
                    "Temporal view requires the current shaderpack frame").temporalAAParameters();
            return samples != null && samples.length == 4 ? samples : null;
        }
        return DEFAULT_TAA_PARAMETERS;
    }

    public float eyeAdaptationExposure() {
        return shaderpackFrame != null && Float.isFinite(shaderpackFrame.cameraExposure()) && shaderpackFrame.cameraExposure() > 0f
                ? shaderpackFrame.cameraExposure() : 1f;
    }

    public int postVolumeUserFlags() { return postVolumeUserFlags; }

    public void setPostVolumeUserFlags(int postVolumeUserFlags) { this.postVolumeUserFlags = postVolumeUserFlags; }

    public void writeMaterialView(ByteBuffer destination, int inputs) {
        LumenGpu.assertOnRenderThread();
        if ((inputs & 1) == 0) destination.putFloat(0).putFloat(0).putFloat(0).putFloat(0);
        else {
            float[] samples = temporalAAParameters();
            if (samples == null) throw new IllegalStateException("The shaderpack has not supplied its temporal sample parameters");
            if (samples.length != 4) throw new IllegalStateException("Shaderpack temporal sample parameters must have four components");
            for (float value : samples) destination.putFloat(value);
        }
        // This scene is maintained without pre-exposure; camera tone exposure is applied downstream.
        float stateFrameIndex = (inputs & MaterialDefinition.VIEW_STATE_FRAME_INDEX) == 0
                ? 0f : (Math.max(0L, renderFrameSequence - 1L) & 63L);
        destination.putFloat((inputs & 4) == 0 ? 0 : nearClipCm()).putFloat(1).putFloat(1).putFloat(stateFrameIndex);
    }

    public void begin(LumenRenderTarget destination, RenderSettings profile) {
        begin(destination, profile, LumenGpu.getShaderFog());
    }

    public void begin(LumenRenderTarget destination, RenderSettings profile, LumenGpuBufferSlice fog) {
        LumenGpu.assertOnRenderThread();
        if (capturingNative || composing) throw new IllegalStateException("A world HDR capture is already active");
        surfaceCapture.discardFrame();
        shaderpackFrame = null;
        sceneLights = List.of();
        sceneComponentLights = List.of();
        sceneDirectionalLights = List.of();
        forwardLightFunctions = null;
        forwardDirectionalShadows = null;
        translucencyDirectionalLights = DirectionalLights.EMPTY;
        translucencyLocalLights = LocalLights.EMPTY;
        fogLocalLights = List.of(); fogLocalShadows = Map.of();
        fogDirectionalMaterial = null;
        fogLightFunctions = null;
        sceneDecals = null;
        partialDepth = null;
        worldFog = fog;
        materialSceneColorReady = false;
        projectionCaptured = false;
        nearClipCaptured = false;
        translucencyReady = false;
        beforeDofReady = afterMotionBlurReady = false;
        translucencyWrittenDepth = null;
        translucencyDepthStages.clear();
        opaqueParticleDepthWritten = false;
        modulationTargets.reset();
        localHighlightTargets.reset();
        volumeFrames.clear();
        volumeSceneLighting = false;
        fogViewReady = false;
        geometryPrepared = false;
        capturesNiagaraGBuffer = false;
        capturesSubsurfaceHistory = false;
        sceneDecalAo = null;
        particleGBuffer = null;
        var effects = VfxEngine.INSTANCE;
        boolean nativeDecalReceivers = profile != null && !externalSceneOwner() && effects.hasActiveDecalRenderers();
        decalNormalReprojection = nativeDecalReceivers && DecalNormalHistory.enabled();
        if (!decalNormalReprojection) decalNormals.close();
        if (profile == null) {
            output = destination;
            if (externalSceneOwner()) {
                settings = RenderSettings.STANDARD;
                motionFrameOpen = MotionHistory.INSTANCE.isEnabled();
                capturesNiagaraGBuffer = effects.hasActiveGBufferReaders();
                temporalParticleMotion = effects.hasActiveNiagaraVelocityReaders();
            }
            return;
        }
        output = destination;
        settings = profile;
        motionFrameOpen = MotionHistory.INSTANCE.isEnabled();
        capturesNiagaraGBuffer = effects.hasActiveGBufferReaders();
        temporalParticleMotion = effects.hasActiveNiagaraVelocityReaders();
        if (externalSceneOwner()) return;
        ensureLinearWorld(destination.width, destination.height, LumenGpuFormat.RGBA16_FLOAT);
        capturingNative = true;
        var platform = NiagaraPlatforms.snapshot();
        boolean hasLitOpaque = effects.hasActiveLitOpaqueMaterials();
        capturesSubsurfaceHistory = effects.hasActiveSubsurfaceHistory();
        boolean deferredSky = hasLitOpaque && (DeferredSkyLighting.active(profile.indirectLighting())
                || effects.hasActiveDeferredSkyLighting());
        temporalParticleMotion |= capturesSubsurfaceHistory;
        boolean opaqueIndirect = hasLitOpaque && (SceneIndirectDiffuse.hasOpaqueBasePassLighting(profile.indirectLighting(), platform)
                || effects.hasActiveOpaqueIndirectLighting(platform));
        if (nativeDecalReceivers || effects.hasActiveLightRenderers() || capturesNiagaraGBuffer
                || opaqueIndirect || deferredSky || capturesSubsurfaceHistory)
            surfaceCapture.begin(destination, nativeDecalReceivers);
    }

    private void ensureLinearWorld(int width, int height, LumenGpuFormat format) {
        if (linearWorld != null && linearWorld.getColorTexture().getFormat() != format) {
            linearWorld.destroyBuffers();
            linearWorld = null;
        }
        if (linearWorld == null) {
            linearWorld = new LumenTextureTarget("LumenFX linear particle view", width, height, true, format);
        } else if (linearWorld.width != width || linearWorld.height != height) {
            linearWorld.resize(width, height);
        }
    }

    private void ensureShaderpackTransfer(int width, int height, LumenGpuFormat format) {
        ensureLinearWorld(width, height,
                format == LumenGpuFormat.RGBA32_FLOAT ? LumenGpuFormat.RGBA32_FLOAT : LumenGpuFormat.RGBA16_FLOAT);
        if (encodedWorld != null && encodedWorld.getColorTexture() != null
                && encodedWorld.getColorTexture().getFormat() != format) {
            encodedWorld.destroyBuffers();
            encodedWorld = null;
        }
        if (encodedWorld == null) {
            encodedWorld = new LumenTextureTarget("LumenFX shaderpack transfer", width, height, false, format);
        } else if (encodedWorld.width != width || encodedWorld.height != height) {
            encodedWorld.resize(width, height);
        }
    }

    private static boolean isFloatingPointFormat(LumenGpuFormat format) {
        return format == LumenGpuFormat.RGBA16_FLOAT || format == LumenGpuFormat.RGBA32_FLOAT || format == LumenGpuFormat.RG11B10_FLOAT
                || format == LumenGpuFormat.R16_FLOAT || format == LumenGpuFormat.R32_FLOAT
                || format == LumenGpuFormat.RG16_FLOAT || format == LumenGpuFormat.RG32_FLOAT;
    }

    private static LumenGpuFormat resolveShaderpackTransferFormat(ShaderpackFrame frame) {
        return switch (frame.sceneColorFormatName()) {
            case "R11F_G11F_B10F" -> LumenGpuFormat.RG11B10_FLOAT;
            case "RGB10_A2" -> LumenGpuFormat.RGB10A2_UNORM;
            case "RGBA8", "RGB8", "RG8", "R8", "RGBA", "RGBA4", "RGBA2", "RGB5_A1", "RGB565", "R3_G3_B2" ->
                LumenGpuFormat.RGBA8_UNORM;
            case "RGBA16", "RGB16", "RG16", "R16" -> LumenGpuFormat.RGBA16_UNORM;
            case "RGBA32F", "RGB32F", "RG32F", "R32F" -> LumenGpuFormat.RGBA32_FLOAT;
            default -> LumenGpuFormat.RGBA16_FLOAT;
        };
    }

    public ShaderpackMaterialSurfaces resolveShaderpackSurfaces(ShaderpackFrame frame, Matrix4fc fallbackProjection) {
        LumenGpu.assertOnRenderThread();
        var existing = frame.materialSurfaces();
        if (existing != null && existing.width() == linearWorld.width && existing.height() == linearWorld.height) {
            return existing;
        }
        Matrix4fc projection = frame.materialProjection();
        if (projection == null) {
            projection = existing != null && existing.materialProjection() != null
                    ? existing.materialProjection()
                    : fallbackProjection;
        }
        if (hostSurfaceReconstructor == null) {
            hostSurfaceReconstructor = new HostSurfaceReconstructor();
        }
        return hostSurfaceReconstructor.reconstruct(linearWorld, projection);
    }

    private void copyDepth(LumenGpuTexture source, LumenGpuTexture destination) {
        copyDepth(LumenGpu.getDevice().createCommandEncoder(), source, destination);
    }

    private void copyDepth(LumenRenderTarget source, LumenRenderTarget destination) {
        copyDepth(Objects.requireNonNull(source.getDepthTexture()), Objects.requireNonNull(destination.getDepthTexture()));
    }

    /** Copies any host, shaderpack, or internal depth texture safely even when USAGE_COPY_SRC is absent. */
    public void copyDepth(LumenCommandEncoder encoder, LumenGpuTexture source, LumenGpuTexture destination) {
        LumenGpu.assertOnRenderThread();
        if (externalTransfer == null) {
            externalTransfer = new GlSceneTransfer();
        }
        depthCopy.copy(encoder, source, destination, externalTransfer);
    }

    public boolean capturingNative() { return capturingNative; }
    public SceneSurfaceCapture.@Nullable Surfaces sceneSurfaces() { return surfaceCapture.surfaces(); }
    public boolean composing() { return composing; }
    public @Nullable ShaderpackFrame shaderpackFrame() { return shaderpackFrame; }
    public @Nullable LumenGpuTextureView nativeEncodedScene() {
        return composing && shaderpackFrame == null ? output.getColorTextureView() : null;
    }
    public @Nullable LumenGpuTextureView shaderpackEncodedScene() {
        return composing && shaderpackFrame != null ? encodedWorld.getColorTextureView() : null;
    }
    public DecalBuffers.@Nullable Frame sceneDecals() { return sceneDecals; }
    public void sceneDecals(DecalBuffers.@Nullable Frame value) { sceneDecals = value; }
    public void sceneLights(List<ParticleLight> lights, List<ScenePointLight> components, List<SceneDirectionalLight> directional) {
        if (!volumeFrames.isEmpty()) throw new IllegalStateException("Scene lights must be published before volume preparation");
        sceneLights = List.copyOf(lights);
        sceneComponentLights = List.copyOf(components);
        sceneDirectionalLights = List.copyOf(directional);
        forwardLightFunctions = null;
        forwardDirectionalShadows = null;
        translucencyDirectionalLights = DirectionalLights.EMPTY;
    }
    public List<ParticleLight> sceneLights() { return sceneLights; }
    public List<ScenePointLight> sceneComponentLights() { return sceneComponentLights; }
    public List<SceneDirectionalLight> sceneDirectionalLights() { return sceneDirectionalLights; }
    public LightFunctionAtlas.@Nullable Frame forwardLightFunctions() { return forwardLightFunctions; }
    public void forwardLightFunctions(LightFunctionAtlas.@Nullable Frame frame) { forwardLightFunctions = frame; }
    public DirectionalShadowRenderer.@Nullable Frame forwardDirectionalShadows() { return forwardDirectionalShadows; }
    public void forwardDirectionalShadows(DirectionalShadowRenderer.@Nullable Frame frame) { forwardDirectionalShadows = frame; }
    public DirectionalLights translucencyDirectionalLights() { return translucencyDirectionalLights; }
    public void translucencyDirectionalLights(DirectionalLights value) { translucencyDirectionalLights = value; }
    public LocalLights translucencyLocalLights() { return translucencyLocalLights; }
    public void translucencyLocalLights(LocalLights value) { translucencyLocalLights = value; }
    public @Nullable ViewHistory translucencyViewHistory(boolean paused) {
        return !fogViewReady || fogWorld == null || fogCameraOwner == null ? null
                : new ViewHistory(fogWorld, fogCameraOwner, cameraCutVersion, renderFrameSequence, paused);
    }
    public boolean usesVolumeSceneLighting() { return composing && volumeSceneLighting; }

    public void volumeSceneLighting(boolean required) { volumeSceneLighting = required; }
    public SceneIndirectLighting sceneIndirectLighting() {
        return composing ? settings.indirectLighting() : SceneIndirectLighting.NONE;
    }

    public void fogLocalLights(List<ScenePointLight> lights, Map<ScenePointLight, VolumeShadow> shadows,
                               LightFunctionAtlas.@Nullable Frame lightFunctions, @Nullable VolumeMaterial directionalMaterial) {
        if (!volumeFrames.isEmpty()) throw new IllegalStateException("Local lights must be published before volume preparation");
        fogLocalLights = List.copyOf(lights);
        fogLocalShadows = shadows;
        fogLightFunctions = lightFunctions;
        fogDirectionalMaterial = directionalMaterial;
    }
    public boolean viewPaused() { return (temporalParticleMotion || decalNormalReprojection) && motionFrameOpen && viewPaused; }
    public boolean fogViewPaused() { return viewPaused; }
    public boolean particleMotionActive() { return (temporalParticleMotion || decalNormalReprojection) && motionFrameOpen && geometryPrepared; }
    public boolean decalNormalReprojection() { return decalNormalReprojection && motionFrameOpen && geometryPrepared; }
    public boolean capturesNiagaraGBuffer() { return capturesNiagaraGBuffer; }
    public boolean capturesSubsurfaceHistory() { return capturesSubsurfaceHistory; }
    public void sceneDecalAo(@Nullable LumenGpuTextureView value) { sceneDecalAo = value; }
    public @Nullable LumenGpuTextureView sceneDecalAo() { return sceneDecalAo; }
    public OpaqueParticleSurfaces.@Nullable Frame particleGBuffer() { return particleGBuffer; }
    public void particleGBuffer(OpaqueParticleSurfaces.Frame frame) { particleGBuffer = frame; }
    public DecalNormalHistory.@Nullable Input decalNormalInput(@Nullable LumenGpuTextureView depth) {
        if (!decalNormalReprojection() || !decalNormals.hasPreviousView()) return null;
        return decalNormals.input(prepareNiagaraSceneVelocity(depth));
    }
    public @Nullable CoverageTargets particleMotionTargets() {
        return particleMotionActive() ? geometryMotion.coverageTargets() : null;
    }
    public @Nullable LumenGpuTextureView particleMotionVectorWorldOffset() {
        return particleMotionActive() ? geometryMotion.motionOffset() : null;
    }
    public LumenGpuTextureView particleMotionDepth(LumenCommandEncoder encoder, LumenRenderTarget scene) {
        if (!particleMotionActive()) throw new IllegalStateException("Particle velocity frame is not prepared");
        return geometryMotion.particleDepth(encoder, scene);
    }

    public boolean hasParticleMotionDepth() { return particleMotionActive() && geometryMotion.hasParticleDepth(); }
    public void snapshotTranslucentMotionPreColorDepth(LumenCommandEncoder encoder, LumenRenderTarget scene) {
        if (hasParticleMotionDepth()) geometryMotion.snapshotTranslucentPreColorDepth(encoder, scene);
    }
    public @Nullable LumenGpuTextureView translucentMotionPreColorDepth() {
        return hasParticleMotionDepth() ? geometryMotion.translucentPreColorDepth() : null;
    }
    public void clearTranslucentMotionPreColorDepth() { geometryMotion.clearTranslucentPreColorDepth(); }
    public boolean executeTranslucentMotionLog(
            LumenCommandEncoder encoder, LumenRenderTarget scene,
            CoverageTargets targets,
            @Nullable LumenScissorState scissor,
            List<TranslucentMotionReplayLog.DrawSpec> draws,
            long maxPrimitives,
            BiConsumer<LumenRenderPass,
                    TranslucentMotionReplayLog.DrawCursor> captureDrawer,
            Consumer<LumenScissorState> singlePixelOverflowFallback) {
        if (!particleMotionActive()) throw new IllegalStateException("Particle velocity frame is not prepared");
        return geometryMotion.executeTranslucentMotionLog(encoder, scene, targets, scissor, draws,
                maxPrimitives, captureDrawer, singlePixelOverflowFallback);
    }
    public void beginTranslucentStepReplay(LumenCommandEncoder encoder, LumenRenderTarget scene) {
        if (!particleMotionActive()) throw new IllegalStateException("Particle velocity frame is not prepared");
        geometryMotion.beginTranslucentStepReplay(encoder, scene);
    }
    public void runTranslucentStepPrimitive(
            LumenCommandEncoder encoder, LumenRenderTarget scene,
            CoverageTargets targets,
            MaterialDepth.Compare compare, boolean writesColorDepth,
            int instanceBase, int indirectOffsetUints, boolean indirectGuard,
            @Nullable LumenScissorState scissor,
            BiConsumer<LumenRenderPass, LumenGpuBufferSlice> drawPrimitive) {
        if (!particleMotionActive()) throw new IllegalStateException("Particle velocity frame is not prepared");
        geometryMotion.runTranslucentStepPrimitive(encoder, scene, targets, compare, writesColorDepth,
                instanceBase, indirectOffsetUints, indirectGuard, scissor, drawPrimitive);
    }
    public void recordParticleMotionHistory(boolean valid) { geometryMotion.recordParticleHistory(valid); }
    public void writeTemporalJitter(ByteBuffer data) {
        data.putFloat(jitterX).putFloat(jitterY).putFloat(previousJitterX).putFloat(previousJitterY);
    }
    public Object cameraOwner() { return fogCameraOwner; }

    public void prepareGeometryMotion(Object world, Object cameraOwner) {
        LumenGpu.assertOnRenderThread();
        if ((!capturingNative && !externalSceneOwner()) || !motionFrameOpen) return;
        if (geometryPrepared) throw new IllegalStateException("World geometry was prepared more than once for the current view");
        if (capturingNative) {
            geometryMotion.prepare(MotionHistory.INSTANCE.preparedDraws(), output, world, cameraOwner, cameraCutVersion);
            geometryPrepared = true;
            return;
        }
        LumenGpuTexture externalDepth = ShaderpackCompat.activeSceneDepth();
        if (externalDepth != null) {
            geometryMotion.prepare(MotionHistory.INSTANCE.preparedDraws(), externalMotionDepthView(externalDepth),
                    externalDepth.getWidth(0), externalDepth.getHeight(0), world, cameraOwner, cameraCutVersion);
            geometryPrepared = true;
        } else if (output != null && output.getDepthTextureView() != null) {
            geometryMotion.prepare(MotionHistory.INSTANCE.preparedDraws(), output, world, cameraOwner, cameraCutVersion);
            geometryPrepared = true;
        }
    }

    public void syncExternalMotionDepth(@Nullable LumenGpuTexture depthTexture) {
        LumenGpu.assertOnRenderThread();
        if (!externalSceneOwner() || !motionFrameOpen || !geometryPrepared || depthTexture == null) return;
        geometryMotion.updateSceneDepth(externalMotionDepthView(depthTexture));
    }

    private LumenGpuTextureView externalMotionDepthView(LumenGpuTexture texture) {
        var view = externalMotionDepth;
        if (view != null && view.texture() == texture) return view;
        if (view != null) LumenFramePipeline.deferRelease(view);
        externalMotionDepth = LumenGpu.getDevice().createTextureView(texture);
        return externalMotionDepth;
    }

    public @Nullable LumenGpuTextureView prepareNiagaraSceneVelocity(@Nullable LumenGpuTextureView sceneDepth) {
        LumenGpu.assertOnRenderThread();
        if (!motionFrameOpen || !geometryPrepared || sceneDepth == null) return null;
        var previous = geometryMotion.previousNdc();
        if (previous.getWidth(0) != sceneDepth.getWidth(0) || previous.getHeight(0) != sceneDepth.getHeight(0)) return null;
        return niagaraVelocityTarget.resolve(geometryMotion.velocityDepth(sceneDepth), previous, geometryMotion.coverageDepth(),
                geometryMotion.hasFrameHistory() && sourceJitterKnown && previousJitterKnown,
                jitterX, jitterY, previousJitterX, previousJitterY);
    }

    private void closeMotionFrame(boolean submitted) {
        if (!motionFrameOpen) return;
        if (submitted) {
            if (viewPaused) {
                geometryMotion.holdFrame();
                MotionHistory.INSTANCE.holdFrame();
            } else {
                geometryMotion.commitFrame();
                MotionHistory.INSTANCE.endFrame();
                previousJitterX = jitterX;
                previousJitterY = jitterY;
                previousJitterKnown = sourceJitterKnown;
            }
        } else {
            geometryMotion.discardFrame();
            MotionHistory.INSTANCE.reset();
        }
        motionFrameOpen = false;
        geometryPrepared = false;
        temporalParticleMotion = false;
    }
    public LumenRenderTarget linearTarget() { return linearWorld; }
    public LumenGpuBufferSlice worldFog() {
        if (worldFog == null) throw new IllegalStateException("The current world view has no fog uniform");
        return worldFog;
    }

    public void captureProjection(Matrix4fc projection) {
        LumenGpu.assertOnRenderThread();
        worldProjection.set(projection);
        unjitteredWorldProjection.set(projection);
        jitterX = jitterY = 0;
        sourceJitterKnown = true;
        projectionCaptured = true;
    }

    public void prepareProjection(Matrix4f projection, boolean paused) {
        viewPaused = paused;
        captureProjection(projection);
    }

    public void copyUnjitteredProjection(Matrix4f destination) {
        if (!projectionCaptured) throw new IllegalStateException("The current world projection has not been submitted");
        destination.set(unjitteredWorldProjection);
    }

    public void copyProjection(Matrix4f destination) {
        LumenGpu.assertOnRenderThread();
        if (!projectionCaptured) throw new IllegalStateException("The current world projection has not been submitted");
        destination.set(worldProjection);
    }

    /** Supplies the projection actually submitted by the host, including its view effects. */
    public void copyProjectionIfAvailable(Matrix4f destination) {
        LumenGpu.assertOnRenderThread();
        if (projectionCaptured) destination.set(worldProjection);
    }

    public void captureCameraProjection(Matrix4fc projection) {
        LumenGpu.assertOnRenderThread();
        baseCameraProjection.set(projection);
        float nearNdcZ = projection.m32() > 0.0f ? 1.0f : -1.0f;
        cameraProjectionInverse.set(projection).invert().transform(cameraNearPoint.set(0, 0, nearNdcZ, 1));
        nearClipCm = Math.abs(cameraNearPoint.z / cameraNearPoint.w) * 100.0f;
        depthBias = projection.m22();
        depthScaleCm = projection.m32() * 100.0f;
        nearClipCaptured = true;
    }

    public void captureFirstPersonView(float hudFov, int width, int height, Matrix4fc projectionMatrix,
                                       Matrix4fc viewRotationMatrix, boolean firstPersonActive) {
        LumenGpu.assertOnRenderThread();
        firstPersonProjectionMatrix.setPerspective((float) Math.toRadians(hudFov),
                (float) Math.max(1, width) / Math.max(1, height), 0.05f, 100.0f);
        firstPersonMaterialView = FirstPersonMaterialView.fromProjections(
                projectionMatrix, firstPersonProjectionMatrix, viewRotationMatrix, 1, firstPersonActive);
    }

    public void captureFirstPersonView(FirstPersonMaterialView view) {
        LumenGpu.assertOnRenderThread();
        firstPersonMaterialView = Objects.requireNonNull(view, "view");
    }

    public @Nullable FirstPersonMaterialView firstPersonMaterialView() {
        return firstPersonMaterialView;
    }

    public void copyCameraProjection(Matrix4f destination) {
        if (!nearClipCaptured) throw new IllegalStateException("The current canonical camera projection has not been captured");
        destination.set(baseCameraProjection);
    }

    public float nearClipCm() {
        if (!nearClipCaptured) throw new IllegalStateException("The current camera clipping range has not been captured");
        return nearClipCm;
    }

    public float depthBias() { return depthBias; }
    public float depthScaleCm() { return depthScaleCm; }
    public long cameraCutVersion() { return cameraCutVersion; }
    public void cameraCut() {
        cameraCutVersion++;
        outputFrameIndex = 0;
        previousJitterX = previousJitterY = 0;
        previousJitterKnown = false;
    }
    public long outputFrameIndex() { return outputFrameIndex; }

    public void prepareFogView(Matrix4fc modelView, Vec3 camera, Object world, Object cameraOwner) {
        LumenGpu.assertOnRenderThread();
        if (volumeFogWorld != world) {
            volumeFog.values().forEach(LumenFramePipeline::deferRelease);
            volumeFog.clear();
            volumeFrames.clear();
            volumeFogWorld = world;
        }
        fogView.prepare(modelView, camera);
        fogCamera = camera;
        fogWorld = world;
        fogCameraOwner = cameraOwner;
        fogViewReady = true;
        if (decalNormalReprojection())
            decalNormals.begin(world, cameraOwner, cameraCutVersion, camera, unjitteredWorldProjection, modelView,
                    linearWorld.width, linearWorld.height);
    }

    public VolumetricFogTarget.Frame prepareSceneFog(VolumetricFog profile) {
        LumenGpu.assertOnRenderThread();
        if (!composing || !fogViewReady) throw new IllegalStateException("The particle fog view has not been prepared");
        var cached = volumeFrames.get(profile);
        if (cached != null) return cached;
        var target = volumeFog.computeIfAbsent(profile, value -> new VolumetricFogTarget(value, fogIntegration()));
        var opaqueDepth = particleOpaqueDepth();
        var frame = target.prepare(fogView, fogCamera, fogWorld, fogCameraOwner, opaqueDepth,
                sceneLights, fogLocalLights, fogLocalShadows, fogLightFunctions,
                SceneDirectionalLight.selectForward(sceneDirectionalLights), forwardDirectionalShadows, fogDirectionalMaterial,
                eyeAdaptationExposure());
        volumeFrames.put(profile, frame);
        return frame;
    }

    public VolumetricFogTarget.Frame volumeFrame(VolumetricFog expected) {
        var frame = volumeFrames.get(expected);
        if (frame == null)
            throw new IllegalStateException("The current source volume fog has not been prepared for this view");
        return frame;
    }

    public void beginComposition() {
        LumenGpu.assertOnRenderThread();
        if (!capturingNative) return;
        surfaceCapture.end();
        capturingNative = false;
        composing = true;
        linearDepthReady = false;
        decodeWorld(output, 1);
    }

    /** Lazily copies the native output depth into {@code linearWorld} only when a pass reads or writes it. */
    public void ensureLinearDepth() {
        LumenGpu.assertOnRenderThread();
        if (linearDepthReady || !composing || linearWorld == null || output == null || shaderpackFrame != null) return;
        linearDepthReady = true;
        copyDepth(output, linearWorld);
    }

    /** Preserves the first opaque depth stage before geometry from partial-depth readers writes its depth. */
    public void capturePartialDepth(LumenCommandEncoder encoder, LumenRenderTarget target) {
        if (target == linearWorld) ensureLinearDepth();
        partialDepth = Objects.requireNonNull(niagaraPartialDepth.stageFull(encoder,
                Objects.requireNonNull(target.getDepthTextureView())), "Cannot copy the native opaque depth attachment");
    }

    public @Nullable LumenGpuTextureView partialDepth(LumenRenderTarget target) {
        if (target != linearWorld || !composing) return null;
        if (partialDepth == null) {
            ensureLinearDepth();
            return target.getDepthTextureView();
        }
        return partialDepth;
    }

    private void decodeWorld(LumenRenderTarget source, int encoding) {
        transferColor(source, linearWorld, encoding, Transfer.DECODE, NativeHighlightMapping.Settings.OFF);
    }

    private void transferColor(LumenRenderTarget source, LumenRenderTarget destination, int encoding, Transfer transfer) {
        transferColor(source, destination, encoding, transfer, NativeHighlightMapping.Settings.OFF);
    }

    private void transferColor(LumenRenderTarget source, LumenRenderTarget destination, int encoding, Transfer transfer,
                               NativeHighlightMapping.Settings highlightMapping) {
        transferColor(source, destination, encoding, transfer, highlightMapping, 0f);
    }

    private void transferColor(LumenRenderTarget source, LumenRenderTarget destination, int encoding, Transfer transfer,
                               NativeHighlightMapping.Settings highlightMapping, float radiance) {
        if (transfer == Transfer.ENCODE) {
            HdrPostProcessCoordinator.recordGpuEncodePass(externalSceneOwner(), encoding);
        }
        var target = Objects.requireNonNull(destination.getColorTextureView());
        var input = Objects.requireNonNull(source.getColorTextureView());
        var effectiveHighlight = transfer == Transfer.ENCODE && highlightMapping != null
                ? highlightMapping : NativeHighlightMapping.Settings.OFF;
        var key = new ColorTransfer(transfer, encoding, target.texture().getFormat(), effectiveHighlight, radiance);
        var pipeline = colorTransfers.computeIfAbsent(key, WorldHdrCapture::colorTransferPipeline);
        var nearest = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        LumenFramePipeline.runFullscreen("LumenFX particle scene color transfer", pipeline, target,
                pass -> {
                    pass.bindTexture("WorldSampler", input, nearest);
                    if (radiance > 0f) pass.bindTexture("LfxSceneMeter", sceneMeter.getColorTextureView(), nearest);
                });
    }

    static LumenRenderPipeline createEncodePipelineForTest(int encoding, LumenGpuFormat format,
                                                           NativeHighlightMapping.Settings highlightMapping) {
        return colorTransferPipeline(new ColorTransfer(Transfer.ENCODE, encoding, format,
                highlightMapping == null ? NativeHighlightMapping.Settings.OFF : highlightMapping));
    }

    private static LumenRenderPipeline colorTransferPipeline(ColorTransfer key) {
        String shader = key.transfer() == Transfer.DECODE ? "world_to_linear" : "linear_to_world";
        var effectiveHighlight = key.transfer() == Transfer.ENCODE
                ? key.highlightMapping() : NativeHighlightMapping.Settings.OFF;
        var layout = LumenBindGroupLayout.builder().withSampler("WorldSampler");
        if (key.radiance() > 0f) layout.withSampler("LfxSceneMeter");
        String variant = key.radiance() == 0f ? "" : "/radiance_" + Integer.toHexString(Float.floatToIntBits(key.radiance()));
        var builder = LumenFramePipeline.fullscreenPipeline(LumenFx.id("post/" + shader))
                .withLocation(LumenFx.id("pipeline/" + shader + "/" + key.encoding() + "/"
                        + key.format().ordinal() + effectiveHighlight.pipelineSuffix() + variant))
                .withShaderDefine("LFX_WORLD_ENCODING", key.encoding())
                .withBindGroupLayout(layout.build())
                .withColorTargetState(LumenFramePipeline.opaqueColorTarget(key.format()));
        if (key.radiance() > 0f) builder.withShaderDefine("LFX_RADIANCE", key.radiance());
        if (key.transfer() == Transfer.ENCODE) {
            NativeHighlightMapping.applyDefines(builder, effectiveHighlight);
        }
        return builder.build();
    }

    public void beginExternalComposition(ShaderpackFrame frame, boolean opaquePhase) {
        LumenGpu.assertOnRenderThread();
        if (!externalSceneOwner() || capturingNative || composing || settings == null)
            throw new IllegalStateException("Shaderpack composition requires its prepared frame owner");
        validateExternalFrame(frame);
        unjitteredWorldProjection.set(frame.projectionMatrix());
        boolean jitterAvailable = frame.sourceJitterKnown()
                && Float.isFinite(frame.sourceJitterNdcX())
                && Float.isFinite(frame.sourceJitterNdcY());
        float jx = jitterAvailable ? frame.sourceJitterNdcX() : 0f;
        float jy = jitterAvailable ? frame.sourceJitterNdcY() : 0f;
        worldProjection.translation(jx, jy, 0)
                .mul(unjitteredWorldProjection);
        jitterX = jx;
        jitterY = jy;
        sourceJitterKnown = jitterAvailable;
        projectionCaptured = true;
        if (opaquePhase) {
            partialDepth = null;
        }
        importExternalScene(frame, true);
        if (motionFrameOpen && linearWorld.getDepthTextureView() != null) {
            if (!geometryPrepared) {
                Object motionWorld = fogWorld != null ? fogWorld : frame.worldIdentity();
                Object motionCamera = fogCameraOwner != null ? fogCameraOwner : frame.worldIdentity();
                geometryMotion.prepare(MotionHistory.INSTANCE.preparedDraws(), linearWorld, motionWorld, motionCamera, cameraCutVersion);
                geometryPrepared = true;
            } else {
                geometryMotion.updateSceneDepth(linearWorld.getDepthTextureView());
            }
        }
        shaderpackFrame = frame;
        externalOpaquePhase = opaquePhase;
        composing = true;
    }

    public void finishExternalComposition(ShaderpackFrame frame) {
        finishExternalCompositionStages(frame, EnumSet.allOf(TranslucencyPass.class), true);
    }

    public void finishExternalCompositionStages(
            ShaderpackFrame frame, EnumSet<TranslucencyPass> stages, boolean finalStage) {
        LumenGpu.assertOnRenderThread();
        if (!externalSceneOwner() || !composing)
            throw new IllegalStateException("The shaderpack scene has not been imported");
        LumenRenderTarget scene = composeStages(linearWorld, stages);
        exportExternalScene(frame, scene, depthTargetFor(stages, true), finalStage);
        if (finalStage) {
            closeMotionFrame(true);
            finishFogFrame();
            composing = false;
        }
    }

    public void finishExternalDeferredComposition(
            ShaderpackFrame frame, EnumSet<TranslucencyPass> stages, boolean finalStage) {
        LumenGpu.assertOnRenderThread();
        if (!externalSceneOwner() || !composing)
            throw new IllegalStateException("The shaderpack scene has not been imported");
        validateExternalFrame(frame);
        shaderpackFrame = frame;
        LumenRenderTarget deferredDepth = depthTargetFor(stages, false);
        if (anyLayerReady(stages)) {
            importExternalScene(frame, false);
            LumenRenderTarget scene = composeStages(linearWorld, stages);
            exportExternalScene(frame, scene, deferredDepth, finalStage);
        } else if (finalStage && PostProcessVolumePass.hasActiveEffect(VfxPostProcesses.currentSample())) {
            importExternalScene(frame, false);
            exportExternalScene(frame, linearWorld, deferredDepth, true);
        } else if (deferredDepth != null) {
            copyDepth(deferredDepth.getDepthTexture(), frame.depth0());
        }
        if (finalStage) {
            closeMotionFrame(true);
            finishFogFrame();
            composing = false;
        }
    }

    public void finishExternalOpaqueComposition(ShaderpackFrame frame) {
        LumenGpu.assertOnRenderThread();
        if (!externalSceneOwner() || !composing)
            throw new IllegalStateException("The shaderpack scene has not been imported");
        LumenRenderTarget scene = composeStages(linearWorld, EnumSet.allOf(TranslucencyPass.class));
        LumenRenderTarget depthSource = finalDepth();
        exportExternalScene(frame, scene, depthSource, false);
        copyDepth(depthSource.getDepthTexture(), frame.depth1());
        materialSceneColorReady = false;
        composing = false;
    }

    private static void validateExternalFrame(ShaderpackFrame frame) {
        if (!frame.available()) {
            throw new IllegalArgumentException("The shaderpack frame is unavailable: " + frame.packName());
        }
        if (frame.sceneColorWidth() <= 0 || frame.sceneColorHeight() <= 0
                || frame.viewportWidth() <= 0 || frame.viewportHeight() <= 0) {
            throw new IllegalArgumentException("The shaderpack scene or camera dimensions are invalid: " + frame.packName());
        }
    }

    private void importExternalScene(ShaderpackFrame frame, boolean importDepth) {
        int sceneWidth = frame.viewportWidth(), sceneHeight = frame.viewportHeight();
        int colorWidth = frame.sceneColorWidth(), colorHeight = frame.sceneColorHeight();
        LumenGpuFormat transferFormat = resolveShaderpackTransferFormat(frame);
        ensureShaderpackTransfer(sceneWidth, sceneHeight, transferFormat);
        LumenGpuTexture externalColor = frame.sceneColorTexture();
        if (externalColor != null && (frame.sceneColorGlTextureId() <= 0 || !LumenGpu.getDevice().isOpenGl())) {
            copyExternalColorTexture(externalColor, colorWidth, colorHeight,
                    encodedWorld.getColorTexture(), sceneWidth, sceneHeight);
        } else {
            if (externalTransfer == null) externalTransfer = new GlSceneTransfer();
            externalTransfer.importColor(frame.sceneColorGlTextureId(), frame.sceneColorGlTarget(),
                    colorWidth, colorHeight, encodedWorld.getColorTexture(), sceneWidth, sceneHeight);
        }
        int encoding = frame.colourEncoding().orDefaultForFormat(isFloatingPointFormat(transferFormat)).shaderCode();
        // Capture once for both directions. The pack may change exposure between composition stages.
        var radiance = frame.sceneRadiance();
        if (radiance != null) {
            if (sceneMeter == null) {
                sceneMeter = new LumenTextureTarget("LumenFX scene meter", 1, 1, false, LumenGpuFormat.RG16_FLOAT);
            }
            if (externalTransfer == null) externalTransfer = new GlSceneTransfer();
            radiance.meter().capture(sceneMeter.getColorTexture(), externalTransfer);
        }
        transferColor(encodedWorld, linearWorld, encoding, Transfer.DECODE, NativeHighlightMapping.Settings.OFF,
                radiance == null ? 0f : radiance.multiplier());
        if (importDepth) {
            copyDepth(frame.depth0(), linearWorld.getDepthTexture());
            linearDepthReady = true;
        }
    }

    private void exportExternalScene(ShaderpackFrame frame, LumenRenderTarget scene, @Nullable LumenRenderTarget depthSource,
                                     boolean applyPostProcess) {
        // External shaderpack owns final bloom/tonemapping; consume coordinator handoff decision (L46/L47).
        HdrPostProcessCoordinator.State postState = HdrPostProcessCoordinator.resolve(composing, true);
        HdrPostProcessCoordinator.recordExternalPostYield();
        int encoding = HdrPostProcessCoordinator.externalTransferEncodeCode(
                postState,
                frame.colourEncoding(),
                isFloatingPointFormat(encodedWorld.getColorTexture().getFormat()));
        VfxPostProcesses.Sample postSample = applyPostProcess ? VfxPostProcesses.currentSample() : null;
        var radiance = frame.sceneRadiance();
        if (radiance != null) {
            if (PostProcessVolumePass.hasActiveEffect(postSample)) {
                var staging = postProcessVolume.ensureLinearStaging(scene.width, scene.height);
                postProcessVolume.apply(scene, staging, ColourEncoding.LINEAR.shaderCode(), postSample, renderFrameSequence);
                scene = staging;
            }
            transferColor(scene, encodedWorld, encoding, Transfer.ENCODE,
                    NativeHighlightMapping.Settings.OFF, radiance.multiplier());
        } else if (PostProcessVolumePass.hasActiveEffect(postSample)) {
            HdrPostProcessCoordinator.recordGpuEncodePass(true, encoding);
            postProcessVolume.apply(scene, encodedWorld, encoding, postSample, renderFrameSequence);
        } else {
            transferColor(scene, encodedWorld, encoding, Transfer.ENCODE);
        }
        LumenGpuTexture externalColor = frame.sceneColorTexture();
        if (externalColor != null && (frame.sceneColorGlTextureId() <= 0 || !LumenGpu.getDevice().isOpenGl())) {
            copyExternalColorTexture(encodedWorld.getColorTexture(), encodedWorld.width, encodedWorld.height,
                    externalColor, frame.sceneColorWidth(), frame.sceneColorHeight());
        } else {
            if (externalTransfer == null) externalTransfer = new GlSceneTransfer();
            externalTransfer.exportColor(encodedWorld.getColorTexture(), encodedWorld.width, encodedWorld.height,
                    frame.sceneColorGlTextureId(), frame.sceneColorGlTarget(),
                    frame.sceneColorWidth(), frame.sceneColorHeight());
        }
        if (depthSource != null) {
            copyDepth(depthSource.getDepthTexture(), frame.depth0());
        }
    }

    private void copyExternalColorTexture(
            LumenGpuTexture source, int sourceWidth, int sourceHeight,
            LumenGpuTexture destination, int destinationWidth, int destinationHeight) {
        var device = LumenGpu.getDevice();
        if (source.getFormat() == destination.getFormat()
                && sourceWidth == destinationWidth
                && sourceHeight == destinationHeight
                && (source.usage() & LumenGpuTexture.USAGE_COPY_SRC) != 0
                && (destination.usage() & LumenGpuTexture.USAGE_COPY_DST) != 0) {
            device.createCommandEncoder().copyTextureToTexture(
                    source, destination, 0, 0, 0, 0, 0, destinationWidth, destinationHeight);
            return;
        }
        var key = new ColorTransfer(Transfer.DECODE, 0, destination.getFormat(), NativeHighlightMapping.Settings.OFF);
        var pipeline = colorTransfers.computeIfAbsent(key, WorldHdrCapture::colorTransferPipeline);
        var filter = (sourceWidth != destinationWidth || sourceHeight != destinationHeight)
                ? LumenFilterMode.LINEAR : LumenFilterMode.NEAREST;
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(filter);
        LumenGpuTextureView srcView = device.createTextureView(source);
        LumenGpuTextureView dstView = device.createTextureView(destination);
        try {
            LumenFramePipeline.runFullscreen("LumenFX external scene color copy", pipeline, dstView,
                    pass -> pass.bindTexture("WorldSampler", srcView, sampler));
        } finally {
            LumenFramePipeline.deferRelease(srcView);
            LumenFramePipeline.deferRelease(dstView);
        }
    }

    private @Nullable LumenRenderTarget depthTargetFor(EnumSet<TranslucencyPass> stages, boolean includeLinear) {
        if (stages.contains(TranslucencyPass.AFTER_MOTION_BLUR)
                && translucencyDepthStages.contains(TranslucencyPass.AFTER_MOTION_BLUR)
                && afterMotionBlurTranslucency != null) {
            return afterMotionBlurTranslucency;
        }
        if (stages.contains(TranslucencyPass.AFTER_DOF)
                && translucencyDepthStages.contains(TranslucencyPass.AFTER_DOF)
                && translucency != null) {
            return translucency;
        }
        if (stages.contains(TranslucencyPass.BEFORE_DOF)
                && translucencyDepthStages.contains(TranslucencyPass.BEFORE_DOF)
                && beforeDofTranslucency != null) {
            return beforeDofTranslucency;
        }
        return includeLinear && opaqueParticleDepthWritten ? linearWorld : null;
    }

    private boolean anyLayerReady(EnumSet<TranslucencyPass> stages) {
        for (TranslucencyPass stage : stages) {
            if (layerReady(stage)) return true;
        }
        return false;
    }

    private LumenRenderTarget composeStages(LumenRenderTarget initialScene, EnumSet<TranslucencyPass> stages) {
        LumenRenderTarget scene = initialScene;
        if (PixelTrace.ENABLED) PixelTrace.beforeLayers(scene.getColorTexture());
        if (stages.contains(TranslucencyPass.BEFORE_DOF)) {
            scene = composeTranslucency(scene, TranslucencyPass.BEFORE_DOF);
            scene = composeLocalHighlights(scene, TranslucencyPass.BEFORE_DOF);
        }
        if (stages.contains(TranslucencyPass.AFTER_DOF)) {
            scene = composeTranslucency(scene, TranslucencyPass.AFTER_DOF);
            scene = composeLocalHighlights(scene, TranslucencyPass.AFTER_DOF);
        }
        if (stages.contains(TranslucencyPass.AFTER_MOTION_BLUR)) {
            scene = composeTranslucency(scene, TranslucencyPass.AFTER_MOTION_BLUR);
            scene = composeLocalHighlights(scene, TranslucencyPass.AFTER_MOTION_BLUR);
        }
        return scene;
    }

    public void prepareMaterialSceneColor() {
        LumenGpu.assertOnRenderThread();
        if (!composing) throw new IllegalStateException("Material scene color requires an active scene");
        if (!materialSceneColorReady) {
            materialSceneColor.capture(LumenGpu.getDevice().createCommandEncoder(), linearWorld, false);
            materialSceneColorReady = true;
        }
    }

    public LumenGpuTextureView materialSceneColor() {
        if (!materialSceneColorReady) throw new IllegalStateException("Material scene color has not been prepared for this frame");
        return materialSceneColor.view();
    }

    public void resumeNativeTransparency() {
        LumenGpu.assertOnRenderThread();
        if (!composing || externalSceneOwner()) throw new IllegalStateException("Native transparency requires the current native opaque scene");
        encodeNativeScene(linearWorld, output, false);
        if (linearDepthReady && opaqueParticleDepthWritten) {
            copyDepth(linearWorld, output);
        }
        materialSceneColorReady = false;
        composing = false;
        capturingNative = true;
    }

    public record TranslucencyPassTarget(LumenRenderTarget colorTarget, @Nullable LumenGpuTextureView readOnlyDepth) {
    }

    public TranslucencyPassTarget beginTranslucencyTarget(boolean sceneDepthChanged, boolean useSceneDepth,
                                                          boolean needsOwnedDepth, TranslucencyPass stage) {
        LumenGpu.assertOnRenderThread();
        if (!composing) throw new IllegalStateException("Separate translucency requires an active linear scene");
        LumenTextureTarget layer = ensureTranslucencyLayer(stage);
        boolean ready = layerReady(stage);
        int stageBit = 1 << stage.ordinal();
        if (!needsOwnedDepth && !sceneDepthChanged && !useSceneDepth
                && !opaqueParticleDepthWritten && translucencyWrittenDepth == null && shaderpackFrame == null
                && output != null && output.getDepthTextureView() != null) {
            var sharedOpaqueDepth = LumenGpuTexturePool.currentSceneDepth(output.getDepthTextureView());
            if (sharedOpaqueDepth != null
                    && sharedOpaqueDepth.texture().getWidth(0) == layer.width
                    && sharedOpaqueDepth.texture().getHeight(0) == layer.height) {
                if (!ready) {
                    LumenGpu.getDevice().createCommandEncoder().clearColorTexture(layer.getColorTexture(), TRANSLUCENCY_CLEAR);
                    markLayerReady(stage);
                }
                return new TranslucencyPassTarget(layer, sharedOpaqueDepth);
            }
        }
        if (!ready) {
            LumenGpu.getDevice().createCommandEncoder().clearColorTexture(layer.getColorTexture(), TRANSLUCENCY_CLEAR);
            copyTranslucencyDepth(layer, stage, useSceneDepth);
            translucencyDepthInitialized |= stageBit;
            markLayerReady(stage);
        } else if ((translucencyDepthInitialized & stageBit) == 0 || sceneDepthChanged || useSceneDepth) {
            copyTranslucencyDepth(layer, stage, useSceneDepth);
            translucencyDepthInitialized |= stageBit;
        }
        return new TranslucencyPassTarget(layer, null);
    }

    public LumenRenderTarget beginTranslucency(boolean sceneDepthChanged, boolean useSceneDepth, TranslucencyPass stage) {
        return beginTranslucencyTarget(sceneDepthChanged, useSceneDepth, true, stage).colorTarget();
    }

    private LumenTextureTarget ensureTranslucencyLayer(TranslucencyPass stage) {
        LumenTextureTarget layer = layer(stage);
        LumenGpuFormat format = linearWorld.getColorTexture().getFormat();
        int stageBit = 1 << stage.ordinal();
        if (layer != null && layer.getColorTexture().getFormat() != format) {
            layer.destroyBuffers();
            layer = null;
            clearLayerReady(stage);
            translucencyDepthInitialized &= ~stageBit;
        }
        if (layer == null) {
            long allocStart = NiagaraRuntimeProfiler.begin();
            layer = new LumenTextureTarget("LumenFX " + stage + " translucency", linearWorld.width, linearWorld.height,
                    true, format);
            switch (stage) {
                case BEFORE_DOF -> beforeDofTranslucency = layer;
                case AFTER_DOF -> translucency = layer;
                case AFTER_MOTION_BLUR -> afterMotionBlurTranslucency = layer;
            }
            if (NiagaraRuntimeProfiler.ENABLED) {
                NiagaraRuntimeProfiler.recordEvent(
                        "WorldHdrCapture.translucencyAlloc", stage.name(),
                        linearWorld.width + "x" + linearWorld.height,
                        System.nanoTime() - allocStart, false);
            }
        } else if (layer.width != linearWorld.width || layer.height != linearWorld.height) {
            layer.resize(linearWorld.width, linearWorld.height);
            clearLayerReady(stage);
            translucencyDepthInitialized &= ~stageBit;
        }
        return layer;
    }

    private void markLayerReady(TranslucencyPass stage) {
        switch (stage) {
            case BEFORE_DOF -> beforeDofReady = true;
            case AFTER_DOF -> translucencyReady = true;
            case AFTER_MOTION_BLUR -> afterMotionBlurReady = true;
        }
    }

    private void clearLayerReady(TranslucencyPass stage) {
        switch (stage) {
            case BEFORE_DOF -> beforeDofReady = false;
            case AFTER_DOF -> translucencyReady = false;
            case AFTER_MOTION_BLUR -> afterMotionBlurReady = false;
        }
    }

    public LumenRenderTarget beginTranslucencyModulation(TranslucencyPass stage, LumenRenderTarget colorLayer) {
        LumenGpu.assertOnRenderThread();
        if (!composing || colorLayer != layer(stage) || !layerReady(stage))
            throw new IllegalStateException("Modulation requires the current separate translucency layer");
        return modulationTargets.begin(stage, colorLayer);
    }

    private void copyTranslucencyDepth(LumenRenderTarget target, TranslucencyPass stage, boolean useSceneDepth) {
        if (translucencyWrittenDepth != null && stage != TranslucencyPass.AFTER_MOTION_BLUR) {
            if (translucencyWrittenDepth != target) {
                copyDepth(Objects.requireNonNull(translucencyWrittenDepth.getDepthTexture()),
                        Objects.requireNonNull(target.getDepthTexture()));
            }
            return;
        }
        if (useSceneDepth || opaqueParticleDepthWritten) {
            // A layer that can publish depth must begin with every write already made to the host target.
            ensureLinearDepth();
            copyDepth(Objects.requireNonNull(linearWorld.getDepthTexture()),
                    Objects.requireNonNull(target.getDepthTexture()));
            return;
        }
        var source = particleOpaqueDepth().texture();
        copyDepth(source, Objects.requireNonNull(target.getDepthTexture()));
    }

    private LumenGpuTextureView particleOpaqueDepth() {
        // In the opaque callback, the current linear attachment already contains the opaque pass.
        if (shaderpackFrame != null && !externalOpaquePhase) return shaderpackOpaqueDepth(shaderpackFrame.depth1());
        if (output != null && output.getDepthTextureView() != null) {
            var opaque = LumenGpuTexturePool.currentSceneDepth(output.getDepthTextureView());
            if (opaque != null) return opaque;
        }
        ensureLinearDepth();
        return Objects.requireNonNull(linearWorld.getDepthTextureView());
    }

    private LumenGpuTextureView shaderpackOpaqueDepth(LumenGpuTexture texture) {
        var view = shaderpackOpaqueDepth;
        if (view != null && view.texture() == texture) return view;
        if (view != null) LumenFramePipeline.deferRelease(view);
        shaderpackOpaqueDepth = LumenGpu.getDevice().createTextureView(texture);
        return shaderpackOpaqueDepth;
    }

    /**
     * Returns true only when this frame renders to a native non-floating UNORM display target where
     * LumenFX owns tone encoding (never under external shaderpacks, Iris, Vibrant deferred, or float HDR).
     */
    public boolean canApplyLocalHighlightMapping() {
        if (!composing || externalSceneOwner() || output == null || output.getColorTexture() == null) {
            return false;
        }
        HdrPostProcessCoordinator.State postState = HdrPostProcessCoordinator.resolve(true, false);
        int encodeMode = HdrPostProcessCoordinator.nativeEncodeShaderCode(postState);
        boolean floatDest = isFloatingPointFormat(output.getColorTexture().getFormat());
        return NativeHighlightMapping.canApplyToNativePass(postState.shouldRunLumenTonemap(), encodeMode, floatDest);
    }

    public LumenRenderTarget beginLocalHighlightLightTarget() {
        LumenGpu.assertOnRenderThread();
        if (!composing || linearWorld == null) {
            throw new IllegalStateException("Local highlight lighting requires an active linear scene");
        }
        return localHighlightTargets.beginLightLayer(
                linearWorld.width, linearWorld.height, linearWorld.getColorTexture().getFormat());
    }

    public void finishLocalHighlightLightTarget(LumenRenderTarget lightLayer, HighlightMapping mapping) {
        LumenGpu.assertOnRenderThread();
        if (!composing || linearWorld == null) {
            throw new IllegalStateException("Local highlight lighting requires an active linear scene");
        }
        if (mapping == null || !mapping.enabled()) {
            throw new IllegalArgumentException("Local highlight lighting requires an enabled HighlightMapping");
        }
        LumenRenderTarget composed = composeLocalHighlightLayer(
                linearWorld.getColorTextureView(), lightLayer.getColorTextureView(), null, mapping);
        copyExternalColorTexture(
                composed.getColorTexture(), composed.width, composed.height,
                linearWorld.getColorTexture(), linearWorld.width, linearWorld.height);
    }

    public TranslucencyPassTarget beginLocalHighlightTarget(boolean sceneDepthChanged, boolean useSceneDepth,
                                                            boolean needsOwnedDepth, TranslucencyPass stage,
                                                            HighlightMapping mapping) {
        LumenGpu.assertOnRenderThread();
        if (!composing) throw new IllegalStateException("Local highlight translucency requires an active linear scene");
        if (mapping == null || !mapping.enabled()) {
            throw new IllegalArgumentException("Local highlight target requires an enabled HighlightMapping");
        }
        LumenGpuFormat format = linearWorld.getColorTexture().getFormat();
        var slot = localHighlightTargets.ensureSlot(stage, mapping, linearWorld.width, linearWorld.height, format);
        LumenTextureTarget layer = slot.layer;
        if (!needsOwnedDepth && !sceneDepthChanged && !useSceneDepth
                && !opaqueParticleDepthWritten && translucencyWrittenDepth == null && shaderpackFrame == null
                && output != null && output.getDepthTextureView() != null) {
            var sharedOpaqueDepth = LumenGpuTexturePool.currentSceneDepth(output.getDepthTextureView());
            if (sharedOpaqueDepth != null
                    && sharedOpaqueDepth.texture().getWidth(0) == layer.width
                    && sharedOpaqueDepth.texture().getHeight(0) == layer.height) {
                localHighlightTargets.markReady(stage, slot);
                return new TranslucencyPassTarget(layer, sharedOpaqueDepth);
            }
        }
        if (!slot.ready) {
            localHighlightTargets.markReady(stage, slot);
            copyTranslucencyDepth(layer, stage, useSceneDepth);
            slot.depthInitialized = true;
        } else if (!slot.depthInitialized || sceneDepthChanged || useSceneDepth) {
            copyTranslucencyDepth(layer, stage, useSceneDepth);
            slot.depthInitialized = true;
        }
        return new TranslucencyPassTarget(layer, null);
    }

    public LumenRenderTarget beginLocalHighlightModulation(TranslucencyPass stage, HighlightMapping mapping,
                                                           LumenRenderTarget colorLayer) {
        LumenGpu.assertOnRenderThread();
        if (!composing) throw new IllegalStateException("Local highlight modulation requires an active linear scene");
        return localHighlightTargets.beginModulation(stage, mapping, colorLayer);
    }

    public void noteLocalTranslucencyDepthWrite(TranslucencyPass stage, LumenRenderTarget target) {
        translucencyWrittenDepth = target;
        translucencyDepthStages.add(stage);
    }

    private LumenRenderTarget composeLocalHighlights(LumenRenderTarget scene, TranslucencyPass stage) {
        if (!localHighlightTargets.hasStage(stage)) return scene;
        LumenRenderTarget current = scene;
        for (var active : localHighlightTargets.activeLayers(stage)) {
            current = composeLocalHighlightLayer(current.getColorTextureView(), active.color(), active.modulation(), active.mapping());
        }
        return current;
    }

    private LumenRenderTarget composeLocalHighlightLayer(LumenGpuTextureView scene, LumenGpuTextureView layer,
                                                         @Nullable LumenGpuTextureView modulation, HighlightMapping mapping) {
        boolean useScratch = composedWorld != null && scene.texture() == composedWorld.getColorTexture();
        LumenGpuFormat format = linearWorld.getColorTexture().getFormat();
        LumenTextureTarget destination = ensureCompositionTarget(useScratch, linearWorld.width, linearWorld.height, format);
        boolean hasModulation = modulation != null;
        var pipeline = localHighlightComposites.computeIfAbsent(
                new LocalHighlightCompositeKey(format, hasModulation, mapping),
                WorldHdrCapture::createLocalHighlightComposite);
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        LumenFramePipeline.runFullscreen("LumenFX local highlight translucency composition", pipeline, destination.getColorTextureView(), pass -> {
            pass.bindTexture("SceneSampler", scene, sampler);
            pass.bindTexture("TranslucencySampler", layer, sampler);
            if (hasModulation) {
                pass.bindTexture("ModulationSampler", modulation, sampler);
            }
        });
        return destination;
    }

    static LumenRenderPipeline createLocalHighlightCompositeForTest(LumenGpuFormat format, boolean hasModulation,
                                                                    HighlightMapping mapping) {
        return createLocalHighlightComposite(new LocalHighlightCompositeKey(format, hasModulation, mapping));
    }

    private static LumenRenderPipeline createLocalHighlightComposite(LocalHighlightCompositeKey key) {
        var bindings = LumenBindGroupLayout.builder()
                .withSampler("SceneSampler")
                .withSampler("TranslucencySampler");
        if (key.hasModulation()) {
            bindings.withSampler("ModulationSampler");
        }
        var builder = LumenFramePipeline.fullscreenPipeline(LumenFx.id("post/local_highlight_composite"))
                .withLocation(LumenFx.id("pipeline/local_highlight_composite/"
                        + key.format().name().toLowerCase(Locale.ROOT)
                        + (key.hasModulation() ? "/mod" : "/plain")
                        + key.mapping().pipelineSuffix()))
                .withShaderDefine("LFX_LOCAL_HL_HAS_MODULATION", key.hasModulation() ? 1 : 0)
                .withBindGroupLayout(bindings.build())
                .withColorTargetState(LumenFramePipeline.opaqueColorTarget(key.format()));
        NativeHighlightMapping.applyDefines(builder, key.mapping());
        return builder.build();
    }

    /** Precompiles local highlight composite pipelines only for HighlightMapping configs actually declared by loaded effects. */
    public int prewarmLocalHighlightMappings(Collection<HighlightMapping> mappings, boolean needsModulation) {
        LumenGpu.assertOnRenderThread();
        if (mappings == null || mappings.isEmpty()) return 0;
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        LumenGpuFormat format = linearWorld != null && linearWorld.getColorTexture() != null
                ? linearWorld.getColorTexture().getFormat() : LumenGpuFormat.RGBA16_FLOAT;
        int compiled = 0;
        for (HighlightMapping mapping : mappings) {
            if (mapping == null || !mapping.enabled()) continue;
            var plainKey = new LocalHighlightCompositeKey(format, false, mapping);
            boolean existedPlain = localHighlightComposites.containsKey(plainKey);
            device.precompilePipeline(localHighlightComposites.computeIfAbsent(plainKey, WorldHdrCapture::createLocalHighlightComposite));
            if (!existedPlain) compiled++;
            if (needsModulation) {
                var modKey = new LocalHighlightCompositeKey(format, true, mapping);
                boolean existedMod = localHighlightComposites.containsKey(modKey);
                device.precompilePipeline(localHighlightComposites.computeIfAbsent(modKey, WorldHdrCapture::createLocalHighlightComposite));
                if (!existedMod) compiled++;
            }
        }
        return compiled;
    }

    public void noteTranslucencyDepthWrite(LumenRenderTarget target) {
        translucencyWrittenDepth = target;
        if (target == beforeDofTranslucency) translucencyDepthStages.add(TranslucencyPass.BEFORE_DOF);
        else if (target == translucency) translucencyDepthStages.add(TranslucencyPass.AFTER_DOF);
        else if (target == afterMotionBlurTranslucency) translucencyDepthStages.add(TranslucencyPass.AFTER_MOTION_BLUR);
    }

    public void noteOpaqueParticleDepthWrite() { opaqueParticleDepthWritten = true; }

    private LumenRenderTarget finalDepth() {
        return translucencyWrittenDepth == null ? linearWorld : translucencyWrittenDepth;
    }

    private LumenTextureTarget layer(TranslucencyPass stage) {
        return switch (stage) {
            case BEFORE_DOF -> beforeDofTranslucency;
            case AFTER_DOF -> translucency;
            case AFTER_MOTION_BLUR -> afterMotionBlurTranslucency;
        };
    }

    private boolean layerReady(TranslucencyPass stage) {
        return switch (stage) {
            case BEFORE_DOF -> beforeDofReady;
            case AFTER_DOF -> translucencyReady;
            case AFTER_MOTION_BLUR -> afterMotionBlurReady;
        };
    }

    private LumenRenderTarget composeTranslucency(LumenRenderTarget scene, TranslucencyPass stage) {
        if (!layerReady(stage)) return scene;
        var particles = layer(stage).getColorTextureView();
        var modulation = modulationTargets.color(stage);
        if (PixelTrace.ENABLED) PixelTrace.beforeComposite(scene.getColorTexture(), particles.texture(),
                modulation == null ? null : modulation.texture());
        LumenRenderTarget result;
        if (modulation == null) {
            LumenTranslucencyComposer.composeOntoScene(particles, scene.getColorTextureView());
            result = scene;
        } else {
            result = composeModulatedTranslucency(scene.getColorTextureView(), particles, modulation);
        }
        if (PixelTrace.ENABLED) PixelTrace.afterComposite(result.getColorTexture());
        return result;
    }

    private LumenTextureTarget ensureCompositionTarget(boolean scratch, int width, int height, LumenGpuFormat format) {
        LumenTextureTarget destination = scratch ? compositionScratch : composedWorld;
        if (destination != null && destination.getColorTexture().getFormat() != format) {
            destination.destroyBuffers();
            destination = null;
        }
        if (destination == null) {
            destination = new LumenTextureTarget(
                    scratch ? "LumenFX modulated particle composition scratch" : "LumenFX modulated particle composition",
                    width, height, false, format);
            if (scratch) compositionScratch = destination;
            else composedWorld = destination;
        } else if (destination.width != width || destination.height != height) {
            destination.resize(width, height);
        }
        return destination;
    }

    private LumenRenderTarget composeModulatedTranslucency(LumenGpuTextureView scene, LumenGpuTextureView layer, LumenGpuTextureView modulation) {
        boolean useScratch = composedWorld != null && scene.texture() == composedWorld.getColorTexture();
        LumenGpuFormat format = linearWorld.getColorTexture().getFormat();
        LumenTextureTarget destination = ensureCompositionTarget(useScratch, linearWorld.width, linearWorld.height, format);
        var pipeline = modulationComposites.computeIfAbsent(format, WorldHdrCapture::createModulationComposite);
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        LumenFramePipeline.runFullscreen("LumenFX translucency composition", pipeline, destination.getColorTextureView(), pass -> {
            pass.bindTexture("SceneSampler", scene, sampler);
            pass.bindTexture("TranslucencySampler", layer, sampler);
            pass.bindTexture("ModulationSampler", modulation, sampler);
        });
        return destination;
    }

    private static LumenRenderPipeline createModulationComposite(LumenGpuFormat format) {
        return LumenFramePipeline.fullscreenPipeline(LumenFx.id("post/translucency_composite"))
                .withLocation(LumenFx.id("pipeline/translucency_modulation_" + format.name().toLowerCase(Locale.ROOT)))
                .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("SceneSampler")
                        .withSampler("TranslucencySampler").withSampler("ModulationSampler").build())
                .withColorTargetState(LumenFramePipeline.opaqueColorTarget(format)).build();
    }

    public void finishComposition() {
        LumenGpu.assertOnRenderThread();
        if (!composing) {
            if (!externalSceneOwner()) {
                applyIsolatedNativePostProcess();
            }
            return;
        }
        LumenRenderTarget scene = composeStages(linearWorld, EnumSet.allOf(TranslucencyPass.class));
        encodeNativeScene(scene, output, true);
        outputFrameIndex++;
        if (translucencyWrittenDepth != null || opaqueParticleDepthWritten) {
            if (translucencyWrittenDepth == null) ensureLinearDepth();
            copyDepth(finalDepth(), output);
        }
        decalNormals.finish(sceneSurfaces(), viewPaused);
        closeMotionFrame(true);
        finishFogFrame();
        composing = false;
    }

    private void applyIsolatedNativePostProcess() {
        VfxPostProcesses.Sample sample = VfxPostProcesses.currentSample();
        if (!PostProcessVolumePass.hasActiveEffect(sample)) return;
        LumenRenderTarget destination = output != null ? output : LumenGpu.mainRenderTarget();
        if (destination == null || destination.getColorTextureView() == null
                || destination.width <= 0 || destination.height <= 0) {
            return;
        }
        HdrPostProcessCoordinator.State postState = HdrPostProcessCoordinator.resolve(true, false);
        int encodeMode = HdrPostProcessCoordinator.nativeEncodeShaderCode(postState);
        var highlight = NativeHighlightMapping.resolveForPass(
                postState.shouldRunLumenTonemap(), encodeMode,
                isFloatingPointFormat(destination.getColorTexture().getFormat()));
        LumenTextureTarget staging = postProcessVolume.ensureLinearStaging(destination.width, destination.height);
        transferColor(destination, staging, encodeMode, Transfer.DECODE, NativeHighlightMapping.Settings.OFF);
        HdrPostProcessCoordinator.recordGpuEncodePass(false, encodeMode);
        postProcessVolume.apply(staging, destination, encodeMode, highlight, sample, renderFrameSequence);
    }

    private void finishFogFrame() {
        volumeFrames.keySet().forEach(profile -> volumeFog.get(profile).finishFrame());
    }

    private void encodeNativeScene(LumenRenderTarget scene, LumenRenderTarget destination, boolean applyPostProcess) {
        if (PixelTrace.ENABLED) PixelTrace.beforeEncode(scene.getColorTexture());
        HdrPostProcessCoordinator.State postState = HdrPostProcessCoordinator.resolve(composing, externalSceneOwner());
        if (postState.shouldRunLumenBloom()) {
            HdrPostProcessCoordinator.recordBloomPass();
        }
        int encodeMode = HdrPostProcessCoordinator.nativeEncodeShaderCode(postState);
        if (postState.shouldRunLumenTonemap()) {
            HdrPostProcessCoordinator.recordTonemapPass();
        } else {
            HdrPostProcessCoordinator.recordExternalPostYield();
        }
        var highlight = NativeHighlightMapping.resolveForPass(
                postState.shouldRunLumenTonemap(), encodeMode,
                isFloatingPointFormat(destination.getColorTexture().getFormat()));
        VfxPostProcesses.Sample sample = applyPostProcess ? VfxPostProcesses.currentSample() : null;
        if (PostProcessVolumePass.hasActiveEffect(sample)) {
            HdrPostProcessCoordinator.recordGpuEncodePass(false, encodeMode);
            postProcessVolume.apply(scene, destination, encodeMode, highlight, sample, renderFrameSequence);
        } else {
            transferColor(scene, destination, encodeMode, Transfer.ENCODE, highlight);
        }
        if (PixelTrace.ENABLED) PixelTrace.encoded(destination.getColorTexture());
    }

    public void end() {
        volumeFrames.keySet().forEach(profile -> volumeFog.get(profile).abortFrame());
        decalNormals.end();
        partialDepth = null;
        particleGBuffer = null;
        capturesNiagaraGBuffer = false;
        sceneDecalAo = null;
        surfaceCapture.end();
        closeMotionFrame(false);
        MotionHistory.INSTANCE.endFrame();
        capturingNative = false; composing = false; linearDepthReady = false; output = null; settings = null; worldFog = null;
        projectionCaptured = false; nearClipCaptured = false; translucencyReady = false;
        firstPersonMaterialView = null;
        beforeDofReady = afterMotionBlurReady = false;
        translucencyDepthInitialized = 0;
        translucencyWrittenDepth = null;
        translucencyDepthStages.clear();
        opaqueParticleDepthWritten = false;
        modulationTargets.reset();
        localHighlightTargets.reset();
        fogViewReady = false; volumeFrames.clear(); volumeSceneLighting = false;
        fogCamera = null; fogWorld = fogCameraOwner = null;
        shaderpackFrame = null;
        externalOpaquePhase = false;
        if (shaderpackOpaqueDepth != null) {
            LumenFramePipeline.deferRelease(shaderpackOpaqueDepth);
            shaderpackOpaqueDepth = null;
        }
        if (externalMotionDepth != null) {
            LumenFramePipeline.deferRelease(externalMotionDepth);
            externalMotionDepth = null;
        }
        depthCopy.endFrame();
        sceneLights = List.of();
        sceneComponentLights = List.of();
        sceneDirectionalLights = List.of();
        forwardLightFunctions = null;
        forwardDirectionalShadows = null;
        translucencyDirectionalLights = DirectionalLights.EMPTY;
        translucencyLocalLights = LocalLights.EMPTY;
        fogLocalLights = List.of(); fogLocalShadows = Map.of();
        fogDirectionalMaterial = null;
        fogLightFunctions = null;
        sceneDecals = null;
        materialSceneColorReady = false;
    }

    private int prewarmColorTransfer(LumenGpuDevice device, Transfer transfer, int encoding,
                                     LumenGpuFormat format) {
        return prewarmColorTransfer(device, transfer, encoding, format, NativeHighlightMapping.Settings.OFF);
    }

    private int prewarmColorTransfer(LumenGpuDevice device, Transfer transfer, int encoding,
                                     LumenGpuFormat format, NativeHighlightMapping.Settings highlightMapping) {
        var effective = transfer == Transfer.ENCODE && highlightMapping != null
                ? highlightMapping : NativeHighlightMapping.Settings.OFF;
        var key = new ColorTransfer(transfer, encoding, format, effective);
        boolean existed = colorTransfers.containsKey(key);
        device.precompilePipeline(colorTransfers.computeIfAbsent(key, WorldHdrCapture::colorTransferPipeline));
        return existed ? 0 : 1;
    }

    /**
     * Prewarms auxiliary HDR render targets and transfer/post-process pipelines for the active viewport
     * without disturbing any live capture/composition state.
     */
    public int prewarmAuxiliaryTargets(boolean needsPostProcess, boolean needsTranslucencyStages,
                                       boolean needsModulation, boolean needsVelocity,
                                       boolean needsPartialDepth, boolean needsOpaqueMask) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        var mainTarget = LumenGpu.mainRenderTarget();
        LumenRenderTarget refTarget = output != null ? output : mainTarget;
        int w = linearWorld != null && linearWorld.width > 0 ? linearWorld.width
                : (refTarget != null ? refTarget.width : 0);
        int h = linearWorld != null && linearWorld.height > 0 ? linearWorld.height
                : (refTarget != null ? refTarget.height : 0);
        LumenGpuFormat mainFormat = refTarget != null && refTarget.getColorTexture() != null
                ? refTarget.getColorTexture().getFormat() : LumenGpuFormat.RGBA8_UNORM;
        int compiled = 0;
        compiled += prewarmColorTransfer(device, Transfer.DECODE, 0, LumenGpuFormat.RGBA16_FLOAT);
        compiled += prewarmColorTransfer(device, Transfer.DECODE, 1, LumenGpuFormat.RGBA16_FLOAT);
        compiled += prewarmColorTransfer(device, Transfer.DECODE, 2, LumenGpuFormat.RGBA16_FLOAT);
        var postState = HdrPostProcessCoordinator.resolve(true, externalSceneOwner());
        int encodeMode = HdrPostProcessCoordinator.nativeEncodeShaderCode(postState);
        var nativeHighlight = NativeHighlightMapping.resolveForPass(
                postState.shouldRunLumenTonemap(), encodeMode, isFloatingPointFormat(mainFormat));
        compiled += prewarmColorTransfer(device, Transfer.ENCODE, encodeMode, mainFormat, nativeHighlight);
        if (nativeHighlight.enabled()) {
            compiled += prewarmColorTransfer(device, Transfer.ENCODE, encodeMode, mainFormat, NativeHighlightMapping.Settings.OFF);
        }
        compiled += prewarmColorTransfer(device, Transfer.ENCODE, 1, LumenGpuFormat.RGBA16_FLOAT);
        if (encodeMode != 2) {
            compiled += prewarmColorTransfer(device, Transfer.ENCODE, 2, mainFormat);
        }
        if (needsPostProcess) {
            compiled += postProcessVolume.prewarm();
        }
        if (needsModulation) {
            boolean existed = modulationComposites.containsKey(LumenGpuFormat.RGBA16_FLOAT);
            device.precompilePipeline(modulationComposites.computeIfAbsent(
                    LumenGpuFormat.RGBA16_FLOAT, WorldHdrCapture::createModulationComposite));
            if (!existed) compiled++;
        }
        if (w <= 0 || h <= 0) return compiled;
        if (needsPostProcess || needsTranslucencyStages) {
            postProcessVolume.ensureLinearStaging(w, h);
        }
        boolean idleFrame = !composing && !capturingNative;
        if (needsTranslucencyStages || needsModulation || needsVelocity || needsPartialDepth) {
            LumenGpuFormat linearFormat = linearWorld != null && linearWorld.getColorTexture() != null
                    ? linearWorld.getColorTexture().getFormat() : LumenGpuFormat.RGBA16_FLOAT;
            ensureLinearWorld(w, h, linearFormat);
        }
        if (needsTranslucencyStages && linearWorld != null) {
            ensureTranslucencyLayer(TranslucencyPass.BEFORE_DOF);
            ensureTranslucencyLayer(TranslucencyPass.AFTER_DOF);
            ensureTranslucencyLayer(TranslucencyPass.AFTER_MOTION_BLUR);
            LumenGpuFormat linearFormat = linearWorld.getColorTexture().getFormat();
            ensureCompositionTarget(false, w, h, linearFormat);
            ensureCompositionTarget(true, w, h, linearFormat);
        }
        if (needsModulation && idleFrame && linearWorld != null) {
            LumenGpuFormat linearFormat = linearWorld.getColorTexture().getFormat();
            if (linearFormat != LumenGpuFormat.RGBA16_FLOAT) {
                boolean existed = modulationComposites.containsKey(linearFormat);
                device.precompilePipeline(modulationComposites.computeIfAbsent(
                        linearFormat, WorldHdrCapture::createModulationComposite));
                if (!existed) compiled++;
            }
            try {
                if (needsTranslucencyStages) {
                    for (TranslucencyPass stage : TranslucencyPass.values()) {
                        modulationTargets.begin(stage, ensureTranslucencyLayer(stage));
                    }
                } else {
                    modulationTargets.begin(TranslucencyPass.AFTER_DOF, ensureTranslucencyLayer(TranslucencyPass.AFTER_DOF));
                }
            } finally {
                modulationTargets.reset();
        localHighlightTargets.reset();
            }
        }
        if (needsVelocity && idleFrame && linearWorld != null && linearWorld.getColorTextureView() != null) {
            var colorView = linearWorld.getColorTextureView();
            niagaraVelocityTarget.resolve(colorView, colorView, colorView, false, 0f, 0f, 0f, 0f);
        }
        if (needsPartialDepth && idleFrame) {
            LumenGpuTextureView depthView = refTarget != null && refTarget.width == w && refTarget.height == h
                    && refTarget.getDepthTextureView() != null
                    ? refTarget.getDepthTextureView()
                    : (linearWorld != null ? linearWorld.getDepthTextureView() : null);
            if (depthView != null) {
                niagaraPartialDepth.stageFull(device.createCommandEncoder(), depthView);
            }
        }
        return compiled;
    }

    /**
     * Executes real viewport-sized offscreen depth-copy, scene-color copy, post-process volume, and
     * scene-surface capture clear paths without modifying {@code mainRenderTarget} so first-frame
     * FBO/VAO/descriptor/layout initialization never stalls gameplay.
     */
    public void prewarmExecutionPaths(boolean needsLights, boolean needsPostProcess,
                                      boolean needsSceneColor, boolean needsSceneDepth) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null || externalSceneOwner() || composing || capturingNative) return;
        var mainTarget = LumenGpu.mainRenderTarget();
        if (mainTarget == null || mainTarget.width <= 0 || mainTarget.height <= 0) return;
        int w = mainTarget.width;
        int h = mainTarget.height;
        if (!needsLights && !needsPostProcess && !needsSceneColor && !needsSceneDepth) return;
        try {
            ensureLinearWorld(w, h, LumenGpuFormat.RGBA16_FLOAT);
            if (needsPostProcess) {
                ensureCompositionTarget(false, w, h, LumenGpuFormat.RGBA16_FLOAT);
            }
            var encoder = device.createCommandEncoder();
            if (linearWorld != null && linearWorld.getColorTexture() != null) {
                // Initialize linearWorld color attachment before sampling so Vulkan transitions out of UNDEFINED.
                encoder.clearColorTexture(linearWorld.getColorTexture(), TRANSLUCENCY_CLEAR);
            }
            if (needsLights && linearWorld != null && device.getDeviceInfo().limits().maxColorAttachments() >= 4) {
                try {
                    surfaceCapture.begin(linearWorld, false);
                } finally {
                    surfaceCapture.discardFrame();
                }
            }
            if (needsSceneDepth && mainTarget.getDepthTexture() != null
                    && linearWorld != null && linearWorld.getDepthTexture() != null) {
                try {
                    copyDepth(encoder, mainTarget.getDepthTexture(), linearWorld.getDepthTexture());
                } catch (RuntimeException ignored) {
                    // Fallback-safe when host target exposes a non-copyable depth attachment in headless harnesses.
                }
            }
            if (needsSceneColor && linearWorld != null && linearWorld.getColorTextureView() != null) {
                materialSceneColor.capture(device.createCommandEncoder(), linearWorld, false);
            }
            if (needsPostProcess && linearWorld != null && linearWorld.getColorTextureView() != null
                    && composedWorld != null && composedWorld.getColorTextureView() != null) {
                HdrPostProcessCoordinator.State postState = HdrPostProcessCoordinator.resolve(true, false);
                int encodeMode = HdrPostProcessCoordinator.nativeEncodeShaderCode(postState);
                postProcessVolume.apply(linearWorld, composedWorld, encodeMode,
                        VfxPostProcesses.Sample.IDENTITY, renderFrameSequence);
                device.createCommandEncoder().clearColorTexture(composedWorld.getColorTexture(), TRANSLUCENCY_CLEAR);
            }
        } finally {
            materialSceneColorReady = false;
            linearDepthReady = false;
            composing = false;
            capturingNative = false;
            depthCopy.endFrame();
        }
    }

    public void prewarmPipelines(long generation, boolean surfaceCaptureNeeded, boolean materialResponseNeeded) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return;
        Object deviceId = device.nativeHandle();
        if (prewarmedGeneration == generation && prewarmedDevice == deviceId) return;
        long startNs = System.nanoTime();
        LumenTranslucencyComposer.warmPipelines();
        var mainTarget = LumenGpu.mainRenderTarget();
        int mainWidth = mainTarget != null ? mainTarget.width : 0;
        int mainHeight = mainTarget != null ? mainTarget.height : 0;
        LumenGpuFormat mainFormat = mainTarget != null && mainTarget.getColorTexture() != null
                ? mainTarget.getColorTexture().getFormat() : LumenGpuFormat.RGBA8_UNORM;
        int transferCount = 0;
        var decodeKey0 = new ColorTransfer(Transfer.DECODE, 0, LumenGpuFormat.RGBA16_FLOAT, NativeHighlightMapping.Settings.OFF);
        device.precompilePipeline(colorTransfers.computeIfAbsent(decodeKey0, WorldHdrCapture::colorTransferPipeline));
        transferCount++;
        var decodeKey1 = new ColorTransfer(Transfer.DECODE, 1, LumenGpuFormat.RGBA16_FLOAT, NativeHighlightMapping.Settings.OFF);
        device.precompilePipeline(colorTransfers.computeIfAbsent(decodeKey1, WorldHdrCapture::colorTransferPipeline));
        transferCount++;
        var postState = HdrPostProcessCoordinator.resolve(true, externalSceneOwner());
        int encodeMode = HdrPostProcessCoordinator.nativeEncodeShaderCode(postState);
        var nativeHighlight = NativeHighlightMapping.resolveForPass(
                postState.shouldRunLumenTonemap(), encodeMode, isFloatingPointFormat(mainFormat));
        var encodeKey = new ColorTransfer(Transfer.ENCODE, encodeMode, mainFormat, nativeHighlight);
        device.precompilePipeline(colorTransfers.computeIfAbsent(encodeKey, WorldHdrCapture::colorTransferPipeline));
        transferCount++;
        transferCount += postProcessVolume.prewarm(encodeMode, mainFormat, nativeHighlight);
        if (nativeHighlight.enabled()) {
            LogUtils.getLogger().info("LumenFX native highlight mapping active ({})", nativeHighlight);
        }
        device.precompilePipeline(modulationComposites.computeIfAbsent(LumenGpuFormat.RGBA16_FLOAT, WorldHdrCapture::createModulationComposite));
        transferCount++;
        transferCount += materialSceneColor.prewarm(mainWidth, mainHeight);
        if (!externalSceneOwner() && mainWidth > 0 && mainHeight > 0) {
            ensureLinearWorld(mainWidth, mainHeight, LumenGpuFormat.RGBA16_FLOAT);
            ensureTranslucencyLayer(TranslucencyPass.AFTER_DOF);
            if (composedWorld == null) {
                composedWorld = new LumenTextureTarget("LumenFX HDR composite", mainWidth, mainHeight, false, LumenGpuFormat.RGBA16_FLOAT);
            } else if (composedWorld.width != mainWidth || composedWorld.height != mainHeight) {
                composedWorld.resize(mainWidth, mainHeight);
            }
            if (device.isOpenGl()) {
                // Validate HDR/translucency FBOs during prewarm so the first active VFX frame does not incur GL FBO setup stalls.
                var encoder = device.createCommandEncoder();
                Optional<Vector4fc> clear = Optional.of(TRANSLUCENCY_CLEAR);
                if (linearWorld != null && linearWorld.getColorTextureView() != null) {
                    try (var pass = encoder.createRenderPass(() -> "LumenFX.Prewarm.LinearWorld",
                            linearWorld.getColorTextureView(), clear,
                            linearWorld.getDepthTextureView(), OptionalDouble.of(1.0))) { }
                }
                if (translucency != null && translucency.getColorTextureView() != null) {
                    try (var pass = encoder.createRenderPass(() -> "LumenFX.Prewarm.Translucency",
                            translucency.getColorTextureView(), clear,
                            linearWorld != null ? linearWorld.getDepthTextureView() : null, OptionalDouble.empty())) { }
                }
                if (composedWorld != null && composedWorld.getColorTextureView() != null) {
                    try (var pass = encoder.createRenderPass(() -> "LumenFX.Prewarm.ComposedWorld",
                            composedWorld.getColorTextureView(), clear)) { }
                }
            }
        }
        transferCount += depthCopy.prewarm();
        int surfaceCount = 0;
        if (surfaceCaptureNeeded && !externalSceneOwner()) {
            surfaceCount = surfaceCapture.prewarm(device.standardWorldPipelines(), materialResponseNeeded,
                    mainWidth, mainHeight, linearWorld);
        }
        prewarmedGeneration = generation;
        prewarmedDevice = deviceId;
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        LogUtils.getLogger().info(
                "LumenFX pipeline prewarm [world_hdr]: generation={} backend={} transfers={} surfaceVariants={} in {} ms",
                generation, device.getDeviceInfo().backendName(), transferCount, surfaceCount,
                String.format(Locale.ROOT, "%.2f", elapsedMs));
    }

    public void release() {
        LumenGpu.assertOnRenderThread();
        end();
        if (sceneMeter != null) { sceneMeter.destroyBuffers(); sceneMeter = null; }
        if (encodedWorld != null) { encodedWorld.destroyBuffers(); encodedWorld = null; }
        if (linearWorld != null) { linearWorld.destroyBuffers(); linearWorld = null; }
        if (translucency != null) { translucency.destroyBuffers(); translucency = null; }
        if (beforeDofTranslucency != null) { beforeDofTranslucency.destroyBuffers(); beforeDofTranslucency = null; }
        if (afterMotionBlurTranslucency != null) { afterMotionBlurTranslucency.destroyBuffers(); afterMotionBlurTranslucency = null; }
        if (composedWorld != null) { composedWorld.destroyBuffers(); composedWorld = null; }
        if (compositionScratch != null) { compositionScratch.destroyBuffers(); compositionScratch = null; }
        volumeFog.values().forEach(VolumetricFogTarget::close);
        volumeFog.clear();
        volumeFogWorld = null;
        if (volumeIntegrator != null) { volumeIntegrator.close(); volumeIntegrator = null; }
        geometryMotion.release();
        decalNormals.close();
        surfaceCapture.close();
        niagaraVelocityTarget.close();
        niagaraPartialDepth.close();
        materialSceneColor.close();
        depthCopy.close();
        if (externalTransfer != null) { externalTransfer.close(); externalTransfer = null; }
        if (hostSurfaceReconstructor != null) { hostSurfaceReconstructor.close(); hostSurfaceReconstructor = null; }
        MotionHistory.INSTANCE.reset();
        colorTransfers.clear();
        modulationComposites.clear();
        localHighlightComposites.clear();
        modulationTargets.close();
        localHighlightTargets.close();
        postProcessVolume.close();
        prewarmedGeneration = Long.MIN_VALUE;
        prewarmedDevice = null;
    }
}
