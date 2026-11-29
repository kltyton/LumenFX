package com.kltyton.lumenfx.client.render.light.function;

import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraSceneInputs.Atmosphere;
import com.kltyton.lumenfx.client.render.scene.atmosphere.AtmosphereMaterialTextures;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.client.render.texture.MaterialTextureBindings;
import com.kltyton.lumenfx.client.render.texture.virtual.MaterialVirtualTextureBindings;
import com.kltyton.lumenfx.client.render.scene.material.MaterialInstanceUniforms;
import com.kltyton.lumenfx.client.render.scene.material.MaterialCollectionUniforms;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendOp;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import org.jspecify.annotations.Nullable;

/** Projects a prepared light-function material into its encoded attenuation surface. */
public final class LightFunctionRenderer implements AutoCloseable {
    private enum Projection { SCREEN, ATLAS, VOLUME, VOLUME_DIRECTIONAL, FOG_DIRECTIONAL }
    private record Key(MaterialDefinition material, LumenGpuFormat format, boolean preserveAttenuation,
                       Projection projection, boolean coloredAtlas) {
        private Key(MaterialDefinition material, LumenGpuFormat format, boolean preserveAttenuation, Projection projection) {
            this(material, format, preserveAttenuation, projection, false);
        }
    }
    public record VolumeMaterial(MaterialDefinition material, LumenGpuBufferSlice frame, LumenGpuBufferSlice view,
                                 @Nullable LumenGpuBufferSlice materialView, LumenGpuTextureView sceneDepth, @Nullable Atmosphere atmosphere) { }
    private static final AtomicLong NEXT = new AtomicLong();
    private final Map<Key, LumenRenderPipeline> pipelines = new HashMap<>();

    public void draw(MaterialDefinition material, LumenRenderTarget target, LumenGpuTextureView sceneDepth,
                     LightFunctionView view, LumenGpuBufferSlice effectFrame, LumenGpuBufferSlice effectView,
                     @Nullable LumenGpuBufferSlice materialView, int x, int y, int width, int height) {
        draw(material, target, sceneDepth, view, effectFrame, effectView, materialView, x, y, width, height, false);
    }

    public void draw(MaterialDefinition material, LumenRenderTarget target, LumenGpuTextureView sceneDepth,
                     LightFunctionView view, LumenGpuBufferSlice effectFrame, LumenGpuBufferSlice effectView,
                     @Nullable LumenGpuBufferSlice materialView, int x, int y, int width, int height, boolean preserveAttenuation) {
        draw(material, target, sceneDepth, view, effectFrame, effectView, materialView, null, x, y, width, height, preserveAttenuation);
    }

    void draw(MaterialDefinition material, LumenRenderTarget target, LumenGpuTextureView sceneDepth,
              LightFunctionView view, LumenGpuBufferSlice effectFrame, LumenGpuBufferSlice effectView,
              @Nullable LumenGpuBufferSlice materialView, @Nullable Atmosphere atmosphere, int x, int y, int width, int height,
              boolean preserveAttenuation) {
        LumenGpu.assertOnRenderThread();
        if (!material.lightFunction()) throw new IllegalArgumentException("Material is not a light function");
        if (width <= 0 || height <= 0) return;
        var device = LumenGpu.getDevice();
        var encoder = device.createCommandEncoder();
        LumenGpuBufferSlice lightUniforms;
        try (var mapped = encoder.transientMemory().allocateGpuMapped(LightFunctionView.BYTES,
                device.getDeviceInfo().limits().minUniformOffsetAlignment(), LumenGpuBuffer.USAGE_UNIFORM)) {
            view.write(mapped.data().order(ByteOrder.nativeOrder()));
            lightUniforms = mapped.slice();
        }
        draw(encoder, material, target, sceneDepth, lightUniforms, effectFrame, effectView, materialView,
                atmosphere, x, y, width, height, preserveAttenuation, false);
    }

    void drawAtlas(LumenCommandEncoder encoder, MaterialDefinition material, LumenRenderTarget target, LumenGpuBufferSlice tile,
                   LumenGpuBufferSlice effectFrame, LumenGpuBufferSlice effectView, @Nullable LumenGpuBufferSlice materialView,
                   @Nullable Atmosphere atmosphere, boolean colored) {
        if (!material.lightFunctionAtlasCompatible()) throw new IllegalArgumentException("Material cannot render into the light-function atlas");
        draw(encoder, material, target, null, tile, effectFrame, effectView, materialView, atmosphere, 0, 0,
                target.width, target.height, false, colored);
    }

    private void draw(LumenCommandEncoder encoder, MaterialDefinition material, LumenRenderTarget target,
                      @Nullable LumenGpuTextureView sceneDepth, LumenGpuBufferSlice lightUniforms, LumenGpuBufferSlice effectFrame,
                      LumenGpuBufferSlice effectView, @Nullable LumenGpuBufferSlice materialView, @Nullable Atmosphere atmosphere,
                      int x, int y, int width, int height,
                      boolean preserveAttenuation, boolean coloredAtlas) {
        boolean atlas = sceneDepth == null;
        var instanceUniforms = MaterialInstanceUniforms.write(encoder, material);
        var collectionUniforms = MaterialCollectionUniforms.INSTANCE.frame(encoder, Minecraft.getInstance().level).prepare(material);
        var key = new Key(material.programDefinition(), target.getColorTexture().getFormat(), preserveAttenuation,
                atlas ? Projection.ATLAS : Projection.SCREEN, coloredAtlas);
        LumenRenderPipeline pipeline = pipelines.computeIfAbsent(key, LightFunctionRenderer::pipeline);
        try (var pass = encoder.createRenderPass(() -> "LumenFX light function", target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(pipeline);
            LumenGpu.bindDefaultUniforms(pass);
            if (!atlas) pass.enableScissor(x, y, width, height);
            pass.setUniform(atlas ? "LightFunctionAtlasTile" : "LightFunctionView", lightUniforms);
            bindMaterial(pass, material, effectFrame, effectView, materialView, atmosphere, sceneDepth, instanceUniforms, collectionUniforms);
            pass.draw(atlas ? 6 : 3, 1, 0, 0);
        }
    }

    public void drawVolume(LumenCommandEncoder encoder, VolumeMaterial material, LumenRenderTarget target, LumenGpuBufferSlice grid,
                           LumenGpuBufferSlice localLight, LumenGpuBufferSlice projection, int slices) {
        drawVolume(encoder, material, target, grid, localLight, projection, slices, false);
    }

    public void drawDirectionalFog(LumenCommandEncoder encoder, VolumeMaterial material, LumenRenderTarget target, LumenGpuBufferSlice projection) {
        var definition = material.material();
        var key = new Key(definition.programDefinition(), target.getColorTexture().getFormat(), false, Projection.FOG_DIRECTIONAL);
        var instanceUniforms = MaterialInstanceUniforms.write(encoder, definition);
        var collectionUniforms = MaterialCollectionUniforms.INSTANCE.frame(encoder, Minecraft.getInstance().level).prepare(definition);
        try (var pass = encoder.createRenderPass(() -> "LumenFX fog directional light function",
                target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(pipelines.computeIfAbsent(key, LightFunctionRenderer::pipeline));
            LumenGpu.bindDefaultUniforms(pass);
            pass.setUniform("LightFunctionFogView", projection);
            bindMaterial(pass, definition, material.frame(), material.view(), material.materialView(), material.atmosphere(), material.sceneDepth(),
                    instanceUniforms, collectionUniforms);
            pass.draw(3, 1, 0, 0);
        }
    }

    public void drawVolume(LumenCommandEncoder encoder, VolumeMaterial material, LumenRenderTarget target, LumenGpuBufferSlice grid,
                           LumenGpuBufferSlice light, LumenGpuBufferSlice projection, int slices, boolean directional) {
        var definition = material.material();
        var key = new Key(definition.programDefinition(), target.getColorTexture().getFormat(), false,
                directional ? Projection.VOLUME_DIRECTIONAL : Projection.VOLUME);
        var instanceUniforms = MaterialInstanceUniforms.write(encoder, definition);
        var collectionUniforms = MaterialCollectionUniforms.INSTANCE.frame(encoder, Minecraft.getInstance().level).prepare(definition);
        try (var pass = encoder.createRenderPass(() -> "LumenFX translucent volume light function",
                target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(pipelines.computeIfAbsent(key, LightFunctionRenderer::pipeline));
            LumenGpu.bindDefaultUniforms(pass);
            pass.setUniform("TranslucencyLightingVolume", grid);
            pass.setUniform(directional ? "TlvDirectionalLight" : "TlvLocalLight", light);
            pass.setUniform("LightFunctionVolumeView", projection);
            bindMaterial(pass, definition, material.frame(), material.view(), material.materialView(), material.atmosphere(), material.sceneDepth(),
                    instanceUniforms, collectionUniforms);
            pass.draw(6, slices, 0, 0);
        }
    }

    private static void bindMaterial(LumenRenderPass pass, MaterialDefinition material, LumenGpuBufferSlice effectFrame,
                                     LumenGpuBufferSlice effectView, @Nullable LumenGpuBufferSlice materialView,
                                     @Nullable Atmosphere atmosphere,
                                     @Nullable LumenGpuTextureView sceneDepth, @Nullable LumenGpuBufferSlice instanceUniforms,
                                     Map<String, LumenGpuBufferSlice> collectionUniforms) {
        pass.setUniform("EffectFrame", effectFrame);
        if (instanceUniforms != null) pass.setUniform("MaterialInstance", instanceUniforms);
        MaterialCollectionUniforms.bind(pass, collectionUniforms);
        pass.setUniform("EffectView", effectView);
        if (material.materialView() != 0)
            pass.setUniform("MaterialView", Objects.requireNonNull(materialView, "Light function needs material view data"));
        AtmosphereMaterialTextures.bind(pass, material.materialView(), atmosphere);
        if (sceneDepth != null)
            pass.bindTexture("SceneDepthSampler", sceneDepth, LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
        MaterialTextureBindings.bind(pass, material, LumenGpu.getSamplerCache().getRepeat(LumenFilterMode.LINEAR, true),
                WorldHdrCapture.INSTANCE.materialViewMipBias());
    }

    private static LumenRenderPipeline pipeline(Key key) {
        MaterialDefinition material = key.material();
        var bindings = LumenBindGroupLayout.builder()
                .withUniform("EffectFrame", LumenUniformType.UNIFORM_BUFFER).withUniform("EffectView", LumenUniformType.UNIFORM_BUFFER);
        switch (key.projection()) {
            case ATLAS -> bindings.withUniform("LightFunctionAtlasTile", LumenUniformType.UNIFORM_BUFFER);
            case SCREEN -> bindings.withUniform("LightFunctionView", LumenUniformType.UNIFORM_BUFFER).withSampler("SceneDepthSampler");
            case FOG_DIRECTIONAL -> bindings.withUniform("LightFunctionFogView", LumenUniformType.UNIFORM_BUFFER).withSampler("SceneDepthSampler");
            case VOLUME, VOLUME_DIRECTIONAL -> bindings.withUniform("LightFunctionVolumeView", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform("TranslucencyLightingVolume", LumenUniformType.UNIFORM_BUFFER)
                    .withUniform(key.projection() == Projection.VOLUME_DIRECTIONAL ? "TlvDirectionalLight" : "TlvLocalLight", LumenUniformType.UNIFORM_BUFFER)
                    .withSampler("SceneDepthSampler");
        }
        if (material.materialView() != 0) bindings.withUniform("MaterialView", LumenUniformType.UNIFORM_BUFFER);
        AtmosphereMaterialTextures.layout(bindings, material.materialView());
        if (material.instanceParameters().byteSize() != 0) bindings.withUniform("MaterialInstance", LumenUniformType.UNIFORM_BUFFER);
        for (var collection : material.materialCollections()) bindings.withUniform(collection.uniform(), LumenUniformType.UNIFORM_BUFFER);
        for (String sampler : new TreeSet<>(material.textures().keySet())) bindings.withSampler(sampler);
        MaterialVirtualTextureBindings.layout(bindings, material.virtualTextureReads(), material.virtualTextureFeedback());
        String vertex = switch (key.projection()) {
            case ATLAS -> "core/light_function_atlas";
            case SCREEN, FOG_DIRECTIONAL -> "post/fullscreen";
            case VOLUME, VOLUME_DIRECTIONAL -> "translucency/inject_lights";
        };
        var pipeline = LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/light_function/" + NEXT.getAndIncrement()))
                .withVertexShader(LumenFx.id(vertex))
                .withFragmentShader(material.fragmentShader())
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).withCull(false).withDepthStencilState(Optional.empty())
                .withColorTargetState(new LumenColorTargetState(key.preserveAttenuation()
                        ? Optional.of(new LumenBlendFunction(LumenBlendFactor.ONE, LumenBlendFactor.ONE, LumenBlendOp.MIN)) : Optional.empty(),
                        key.format(), key.projection() == Projection.VOLUME || key.projection() == Projection.VOLUME_DIRECTIONAL
                                || key.projection() == Projection.FOG_DIRECTIONAL
                                || key.projection() == Projection.ATLAS && key.format() == LumenGpuFormat.R8_UNORM
                                ? 1 : key.preserveAttenuation() ? 12 : 15));
        if (key.projection() == Projection.ATLAS) {
            pipeline.withShaderDefine("LFX_LIGHT_FUNCTION_ATLAS");
            if (key.coloredAtlas()) pipeline.withShaderDefine("LFX_LIGHT_FUNCTION_ATLAS_COLOR");
        }
        if (key.projection() == Projection.VOLUME)
            pipeline.withShaderDefine("LFX_LIGHT_FUNCTION_VOLUME").withShaderDefine("LFX_TLV_LOCAL_LIGHT");
        if (key.projection() == Projection.VOLUME_DIRECTIONAL)
            pipeline.withShaderDefine("LFX_LIGHT_FUNCTION_VOLUME").withShaderDefine("LFX_TLV_DIRECTIONAL_LIGHT");
        if (key.projection() == Projection.FOG_DIRECTIONAL)
            pipeline.withShaderDefine("LFX_LIGHT_FUNCTION_FOG_DIRECTIONAL");
        return pipeline.withBindGroupLayout(com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout.MATRICES_PROJECTION).withBindGroupLayout(bindings.build()).build();
    }

    @Override public void close() { LumenGpu.assertOnRenderThread(); pipelines.clear(); }
}
