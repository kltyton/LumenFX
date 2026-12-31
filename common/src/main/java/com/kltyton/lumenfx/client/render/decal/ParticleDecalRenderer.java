package com.kltyton.lumenfx.client.render.decal;

import com.kltyton.lumenfx.client.render.diagnostic.MaterialTrace;

import com.kltyton.lumenfx.client.render.EffectFrame;
import com.kltyton.lumenfx.client.render.niagara.ParticleSceneDepth;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraSceneInputs;
import com.kltyton.lumenfx.api.client.parameter.NiagaraPlatforms;
import com.kltyton.lumenfx.client.render.scene.atmosphere.AtmosphereMaterialLighting;
import com.kltyton.lumenfx.client.render.scene.atmosphere.AtmosphereMaterialTextures;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture.Surfaces;
import com.kltyton.lumenfx.client.render.texture.MaterialTextureBindings;
import com.kltyton.lumenfx.client.render.texture.SpecularProfileBindings;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.client.render.scene.material.MaterialInstanceUniforms;
import com.kltyton.lumenfx.client.render.scene.material.MaterialCollectionUniforms;
import com.kltyton.lumenfx.effect.render.decal.DecalMaterialSettings;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import com.kltyton.lumenfx.client.render.scene.material.MaterialViewUniforms;

/** Sorted scene decals upload once and submit independent material, AO and emissive stages. */
public final class ParticleDecalRenderer implements AutoCloseable {
    private record Draw(DecalScene.Visible decal, LumenGpuBufferSlice primitive, LumenGpuBufferSlice frame,
                        @Nullable LumenGpuBufferSlice instance, Map<String, LumenGpuBufferSlice> collections, float mipBias) { }
    private final DecalScene scene = new DecalScene();
    private final DecalBuffers buffers = new DecalBuffers();
    private final DecalPipelines pipelines = new DecalPipelines();
    private final List<Draw> drawing = new ArrayList<>();
    private final Map<MaterialDefinition, LumenGpuBufferSlice> materialFrames = new IdentityHashMap<>();
    private final Map<MaterialDefinition, LumenGpuBufferSlice> materialInstances = new IdentityHashMap<>();
    private DecalBuffers.@Nullable Frame frame;
    private @Nullable LumenGpuBufferSlice viewUniforms;
    private @Nullable LumenGpuBufferSlice dynamicTransforms;
    private @Nullable LumenGpuBufferSlice materialViewUniforms;
    private @Nullable LumenGpuTextureView sceneDepth;
    private @Nullable LumenGpuTextureView surfaceMask;
    private @Nullable Surfaces shadingSurface;
    private @Nullable LumenGpuTextureView customDepth, customStencil;
    private NiagaraSceneInputs.@Nullable Atmosphere atmosphere;
    private DecalNormalHistory.@Nullable Input normalHistory;
    private boolean customDepthBeforeBasePass;

    public DecalBuffers.@Nullable Frame prepare(EffectFrame effect, Matrix4fc projection, Matrix4fc modelView,
            Quaternionf camera, LumenRenderTarget target, Vec3 cameraWorld, float nearClipCentimeters,
            float preExposure, float mipBias, float resolutionFraction) {
        return prepare(effect, projection, modelView, camera, target, cameraWorld, nearClipCentimeters,
                preExposure, mipBias, resolutionFraction, null);
    }

    public DecalBuffers.@Nullable Frame prepare(EffectFrame effect, Matrix4fc projection, Matrix4fc modelView,
            Quaternionf camera, LumenRenderTarget target, Vec3 cameraWorld, float nearClipCentimeters,
            float preExposure, float mipBias, float resolutionFraction, @Nullable Surfaces surface) {
        return prepare(effect, projection, modelView, camera, target, cameraWorld, nearClipCentimeters,
                preExposure, mipBias, resolutionFraction, surface, surface, NiagaraSceneInputs.EMPTY);
    }

    public DecalBuffers.@Nullable Frame prepare(EffectFrame effect, Matrix4fc projection, Matrix4fc modelView,
            Quaternionf camera, LumenRenderTarget target, Vec3 cameraWorld, float nearClipCentimeters,
            float preExposure, float mipBias, float resolutionFraction, @Nullable Surfaces projectionSurface,
            @Nullable Surfaces shadingSurface, NiagaraSceneInputs sceneInputs) {
        return prepare(effect, projection, modelView, camera, target, cameraWorld, nearClipCentimeters, preExposure,
                mipBias, resolutionFraction, projectionSurface, shadingSurface, sceneInputs, null);
    }

    public DecalBuffers.@Nullable Frame prepare(EffectFrame effect, Matrix4fc projection, Matrix4fc modelView,
            Quaternionf camera, LumenRenderTarget target, Vec3 cameraWorld, float nearClipCentimeters,
            float preExposure, float mipBias, float resolutionFraction, @Nullable Surfaces projectionSurface,
            @Nullable Surfaces shadingSurface, NiagaraSceneInputs sceneInputs, DecalNormalHistory.@Nullable Input normalHistory) {
        LumenGpu.assertOnRenderThread();
        resetFrame();
        if (effect.decals().isEmpty()) { scene.clear(); return null; }
        sceneDepth = Objects.requireNonNull(target.getDepthTextureView(), "Scene decals require the current scene depth");
        bindSceneInputs(sceneInputs, target);
        this.normalHistory = normalHistory;
        if (projectionSurface != null) {
            if (projectionSurface.width() != target.width || projectionSurface.height() != target.height)
                throw new IllegalArgumentException("Decal opaque surfaces and scene dimensions differ");
            sceneDepth = projectionSurface.positionDepth();
            surfaceMask = Objects.requireNonNull(projectionSurface.materialResponse(), "Native decals require captured material responses").base();
            this.shadingSurface = Objects.requireNonNull(shadingSurface, "Native decals require captured scene materials");
        }
        var view = new DecalProjectionView(projection, modelView, cameraWorld, target);
        var visible = scene.prepare(effect.decals(), view, effect.engineTime(), nearClipCentimeters, 1, preExposure);
        if (visible.isEmpty()) return null;
        var device = LumenGpu.getDevice();
        var encoder = device.createCommandEncoder();
        var collectionFrame = MaterialCollectionUniforms.INSTANCE.frame(encoder, Minecraft.getInstance().level);
        int alignment = device.getDeviceInfo().limits().minUniformOffsetAlignment();
        dynamicTransforms = LumenGpu.getDynamicUniforms().writeTransform(new Matrix4f());
        viewUniforms = viewUniforms(encoder, projection, camera, target, alignment);
        int materialViewInputs = visible.stream().mapToInt(decal -> decal.decal().material().materialView()).reduce(0, (a, b) -> a | b);
        materialViewUniforms = materialViewInputs != 0
                ? MaterialViewUniforms.write(encoder, materialViewInputs, cameraWorld,
                        modelView, camera, false, (materialViewInputs & AtmosphereMaterialLighting.VIEW_INPUT) == 0 ? null
                                : AtmosphereMaterialLighting.resolve(sceneInputs.atmosphere(), effect.directionalLights(), NiagaraPlatforms.snapshot())) : null;
        for (var decal : visible) {
            MaterialDefinition material = decal.decal().material();
            var timing = materialFrames.computeIfAbsent(material, ignored -> frameUniforms(encoder, effect, material, mipBias, resolutionFraction, alignment));
            if (!materialInstances.containsKey(material))
                materialInstances.put(material, MaterialInstanceUniforms.write(encoder, material));
            var instance = materialInstances.get(material);
            var collections = collectionFrame.prepare(material);
            try (var mapped = encoder.transientMemory().allocateGpuMapped(DecalProjectionView.UNIFORM_BYTES, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
                view.write(decal.decal(), decal.shading(), mapped.data().order(ByteOrder.nativeOrder()));
                drawing.add(new Draw(decal, mapped.slice(), timing, instance, collections, mipBias));
            }
        }
        buffers.prepare(target.width, target.height, encoder);
        draw(encoder, buffers.descriptor(), DecalPipelines.Stage.DBUFFER, LumenGpuFormat.RGBA8_UNORM);
        int outputs = 0;
        for (Draw decal : drawing) outputs |= settings(decal).outputs();
        frame = buffers.frame(outputs);
        return frame;
    }

    public @Nullable LumenGpuTextureView drawAfterBasePass(LumenRenderTarget target, NiagaraSceneInputs inputs) {
        if (drawing.isEmpty()) return null;
        bindSceneInputs(inputs, target);
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        var area = new LumenRenderPass.RenderArea(0, 0, target.width, target.height);
        if (drawing.stream().anyMatch(draw -> settings(draw).writes(DecalMaterialSettings.EMISSIVE)))
            draw(encoder, LumenRenderPassDescriptor.create(() -> "LumenFX decal emissive")
                    .withColorAttachment(target.getColorTextureView()).withRenderArea(area),
                    DecalPipelines.Stage.EMISSIVE, target.getColorTexture().getFormat());
        if (drawing.stream().noneMatch(draw -> settings(draw).writes(DecalMaterialSettings.AMBIENT_OCCLUSION))) return null;
        var ambient = buffers.prepareAmbientOcclusion(encoder);
        draw(encoder, LumenRenderPassDescriptor.create(() -> "LumenFX decal AO").withColorAttachment(ambient.getColorTextureView())
                .withRenderArea(area), DecalPipelines.Stage.AMBIENT_OCCLUSION, LumenGpuFormat.R8_UNORM);
        return ambient.getColorTextureView();
    }

    private void bindSceneInputs(NiagaraSceneInputs inputs, LumenRenderTarget target) {
        atmosphere = inputs.atmosphere();
        customDepth = sceneTexture(inputs, NiagaraSceneInputs.Texture.CUSTOM_DEPTH, target);
        customStencil = sceneTexture(inputs, NiagaraSceneInputs.Texture.CUSTOM_STENCIL, target);
        customDepthBeforeBasePass = inputs.customDepthBeforeBasePass();
    }

    private void draw(LumenCommandEncoder encoder, LumenRenderPassDescriptor descriptor, DecalPipelines.Stage stage, LumenGpuFormat format) {
        boolean gl = LumenGpu.getDevice().isOpenGl();
        boolean restore = stage == DecalPipelines.Stage.DBUFFER && gl && !GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB);
        if (restore) GL11C.glEnable(GL30C.GL_FRAMEBUFFER_SRGB);
        try (var pass = encoder.createRenderPass(descriptor)) {
            var depthSampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
            var hostSampler = LumenGpu.getSamplerCache().getRepeat(LumenFilterMode.LINEAR, true);
            boolean customAvailable = stage != DecalPipelines.Stage.DBUFFER || customDepthBeforeBasePass;
            var stageCustomDepth = customAvailable ? customDepth : null;
            var stageCustomStencil = customAvailable ? customStencil : null;
            var history = stage == DecalPipelines.Stage.DBUFFER ? normalHistory : null;
            for (Draw draw : drawing) {
                var settings = settings(draw);
                boolean enabled = switch (stage) {
                    case DBUFFER -> settings.writesDBuffer();
                    case EMISSIVE -> settings.writes(DecalMaterialSettings.EMISSIVE);
                    case AMBIENT_OCCLUSION -> settings.writes(DecalMaterialSettings.AMBIENT_OCCLUSION);
                };
                if (!enabled) continue;
                MaterialDefinition material = draw.decal().decal().material();
                long traceStart = MaterialTrace.ENABLED ? MaterialTrace.start(material.fragmentShader()) : 0;
                var pipeline = pipelines.get(material, stage, format, surfaceMask != null, stageCustomDepth != null,
                        stageCustomStencil != null, history != null);
                long resolved = traceStart != 0 ? System.nanoTime() : 0;
                pass.setPipeline(pipeline);
                long bound = traceStart != 0 ? System.nanoTime() : 0;
                LumenGpu.bindDefaultUniforms(pass);
                pass.setUniform("DynamicTransforms", Objects.requireNonNull(dynamicTransforms));
                pass.setUniform("DecalPrimitive", draw.primitive());
                pass.setUniform("EffectFrame", draw.frame());
                if (draw.instance() != null) pass.setUniform("MaterialInstance", draw.instance());
                MaterialCollectionUniforms.bind(pass, draw.collections());
                pass.setUniform("EffectView", Objects.requireNonNull(viewUniforms));
                if (material.materialView() != 0) pass.setUniform("MaterialView", Objects.requireNonNull(materialViewUniforms));
                AtmosphereMaterialTextures.bind(pass, material.materialView(), atmosphere);
                pass.bindTexture("SceneDepthSampler", Objects.requireNonNull(sceneDepth), depthSampler);
                if (stageCustomDepth != null) pass.bindTexture("DecalCustomDepth", stageCustomDepth, depthSampler);
                if (stageCustomStencil != null) pass.bindTexture("DecalCustomStencil", stageCustomStencil, depthSampler);
                if (history != null) {
                    pass.setUniform("DecalReprojectionView", history.view());
                    pass.bindTexture("DecalPreviousNormal", history.normals(),
                            LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR));
                    pass.bindTexture("DecalEarlyVelocity", history.velocity(), depthSampler);
                }
                if (surfaceMask != null) pass.bindTexture("DecalSurfaceMask", surfaceMask, depthSampler);
                if (shadingSurface != null && stage != DecalPipelines.Stage.DBUFFER) {
                    pass.bindTexture("DecalSceneNormal", shadingSurface.normalAmbient(), depthSampler);
                    pass.bindTexture("DecalSceneGeometry", shadingSurface.positionDepth(), depthSampler);
                }
                MaterialTextureBindings.bind(pass, material, hostSampler, draw.mipBias());
                SpecularProfileBindings.bind(pass, !material.specularProfiles().isEmpty());
                long ready = traceStart != 0 ? System.nanoTime() : 0;
                pass.draw(36, 1, 0, 0);
                if (traceStart != 0) MaterialTrace.draw(material.fragmentShader(), pipeline.getLocation(),
                        "decal." + stage, 1, traceStart, resolved, bound, ready, true);
            }
        } finally { if (restore) GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB); }
    }

    private static @Nullable LumenGpuTextureView sceneTexture(NiagaraSceneInputs inputs, NiagaraSceneInputs.Texture slot, LumenRenderTarget target) {
        var texture = inputs.textures().get(slot);
        if (texture != null && (texture.getWidth(0) != target.width || texture.getHeight(0) != target.height))
            throw new IllegalArgumentException("Decal " + slot + " dimensions differ from the scene");
        return texture;
    }

    private static LumenGpuBufferSlice frameUniforms(LumenCommandEncoder encoder, EffectFrame frame, MaterialDefinition material,
            float mipBias, float resolutionFraction, int alignment) {
        try (var mapped = encoder.transientMemory().allocateGpuMapped(48, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            var data = mapped.data().order(ByteOrder.nativeOrder());
            data.putFloat((float)frame.time()).putFloat(mipBias).putFloat((float)frame.realTime()).putFloat((float)frame.engineTime());
            material.writeParameters(data);
            data.putFloat(frame.deltaTime()).putFloat(resolutionFraction).putFloat(1f / resolutionFraction).putFloat(0);
            return mapped.slice();
        }
    }

    private static LumenGpuBufferSlice viewUniforms(LumenCommandEncoder encoder, Matrix4fc projection, Quaternionf camera,
            LumenRenderTarget target, int alignment) {
        Vector3f right = camera.transform(new Vector3f(1, 0, 0)), up = camera.transform(new Vector3f(0, 1, 0));
        boolean gl = LumenGpu.getDevice().isOpenGl();
        float[] depth = ParticleSceneDepth.depthTransform(projection, LumenGpu.getDevice().getDeviceInfo().isZZeroToOne());
        try (var mapped = encoder.transientMemory().allocateGpuMapped(64, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            var data = mapped.data().order(ByteOrder.nativeOrder());
            data.putFloat(right.x).putFloat(right.y).putFloat(right.z).putFloat(gl ? 1 : 0);
            data.putFloat(up.x).putFloat(up.y).putFloat(up.z).putFloat(1f / target.height);
            data.putFloat(1).putFloat(0).putFloat(0).putFloat(1f / target.width);
            for (float value : depth) data.putFloat(value);
            return mapped.slice();
        }
    }

    public int prewarmTargets(int width, int height) {
        return buffers.prewarm(width, height);
    }

    public void enqueuePrewarm(DecalPipelines.Warmup warmup, java.util.Collection<String> priority,
                               Consumer<Runnable> enqueue, Consumer<DecalPipelines.Stats> report) {
        LumenGpu.assertOnRenderThread();
        pipelines.enqueuePrewarm(warmup, priority, enqueue, report);
    }

    public DecalPipelines.Stats prewarmPipelines(DecalPipelines.Warmup warmup, java.util.Collection<String> priority) {
        LumenGpu.assertOnRenderThread();
        return pipelines.prewarm(warmup, priority);
    }

    private static DecalMaterialSettings settings(Draw draw) { return Objects.requireNonNull(draw.decal().decal().material().decalSettings()); }
    public DecalBuffers.@Nullable Frame frame() { return frame; }
    public void resetFrame() { frame = null; sceneDepth = null; surfaceMask = null; shadingSurface = null; customDepth = null; customStencil = null; atmosphere = null; normalHistory = null; viewUniforms = null; dynamicTransforms = null; materialViewUniforms = null; drawing.clear(); materialFrames.clear(); materialInstances.clear(); }
    public void resetScene() { resetFrame(); scene.clear(); }
    @Override public void close() { resetFrame(); scene.clear(); pipelines.clear(); buffers.close(); }
}
