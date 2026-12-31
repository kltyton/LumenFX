package com.kltyton.lumenfx.client.render.decal;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture.Surfaces;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/** Resolves native decal material reception before additional direct lights and emissive decals. */
public final class NativeDecalMaterialResolver implements AutoCloseable {
    private record Formats(LumenGpuFormat scene, LumenGpuFormat albedo, LumenGpuFormat normal) { }
    private record Variant(boolean screenOcclusion, boolean particleProjection) { }
    private final DecalReceiverView view = new DecalReceiverView();
    private final Map<Variant, LumenRenderPipeline> pipelines = new HashMap<>();
    private @Nullable LumenRenderTarget scratchScene, scratchAlbedo, scratchNormal;
    private @Nullable Formats formats;

    public int prewarm(int width, int height, LumenGpuFormat sceneFormat, LumenGpuFormat albedoFormat,
                       LumenGpuFormat normalFormat) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null || width <= 0 || height <= 0) return 0;
        prepareTargets(width, height, new Formats(sceneFormat, albedoFormat, normalFormat));
        int compiled = 0;
        for (boolean screenOcclusion : new boolean[] { false, true }) {
            for (boolean particleProjection : new boolean[] { false, true }) {
                var variant = new Variant(screenOcclusion, particleProjection);
                boolean existed = pipelines.containsKey(variant);
                var pipeline = pipelines.computeIfAbsent(variant, this::pipeline);
                if (!existed) {
                    device.precompilePipeline(pipeline);
                    compiled++;
                }
            }
        }
        return compiled;
    }

    public void resolve(LumenGpuTextureView encodedScene, Surfaces surface, DecalBuffers.Frame decals,
                        LumenRenderTarget target, Matrix4fc modelView) {
        resolve(encodedScene, surface, decals, target, modelView, null);
    }

    public void resolve(LumenGpuTextureView encodedScene, Surfaces surface, DecalBuffers.Frame decals,
                        LumenRenderTarget target, Matrix4fc modelView, @Nullable LumenGpuTextureView particleProjection) {
        resolve(encodedScene, surface, decals, target, modelView, particleProjection, null);
    }

    public void resolveAmbient(LumenGpuTextureView encodedScene, Surfaces surface, DecalBuffers.Frame decals,
                               LumenRenderTarget target, Matrix4fc modelView, @Nullable LumenGpuTextureView particleProjection,
                               LumenGpuTextureView ambient) {
        resolve(encodedScene, surface, decals, target, modelView, particleProjection, ambient);
    }

    private void resolve(LumenGpuTextureView encodedScene, Surfaces surface, DecalBuffers.Frame decals,
                         LumenRenderTarget target, Matrix4fc modelView, @Nullable LumenGpuTextureView particleProjection,
                         @Nullable LumenGpuTextureView ambient) {
        LumenGpu.assertOnRenderThread();
        var response = Objects.requireNonNull(surface.materialResponse(), "Native decals require captured material responses");
        if (surface.width() != target.width || surface.height() != target.height
                || decals.width() != target.width || decals.height() != target.height)
            throw new IllegalArgumentException("Native decal material and scene dimensions differ");
        prepareTargets(target.width, target.height, new Formats(target.getColorTexture().getFormat(),
                surface.albedo().texture().getFormat(), surface.normalAmbient().texture().getFormat()));
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        boolean screenOcclusion = ambient != null;
        var pipeline = pipelines.computeIfAbsent(new Variant(screenOcclusion, particleProjection != null), this::pipeline);
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice uniformSlice;
        try (var uniforms = encoder.transientMemory().allocateGpuMapped(DecalReceiverView.UNIFORM_BYTES, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            view.write(modelView, uniforms.data().order(ByteOrder.nativeOrder()), 0);
            uniformSlice = uniforms.slice();
        }
        var descriptor = LumenRenderPassDescriptor.create(() -> "LumenFX native decal material")
                .withColorAttachment(Objects.requireNonNull(scratchScene).getColorTextureView())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, target.width, target.height));
        if (!screenOcclusion) descriptor.withColorAttachment(Objects.requireNonNull(scratchAlbedo).getColorTextureView())
                .withColorAttachment(Objects.requireNonNull(scratchNormal).getColorTextureView());
        try (var pass = encoder.createRenderPass(descriptor)) {
            pass.setPipeline(pipeline);
            pass.setUniform("DecalReceiverView", uniformSlice);
            var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
            pass.bindTexture("LinearScene", target.getColorTextureView(), sampler);
            pass.bindTexture("EncodedScene", encodedScene, sampler);
            pass.bindTexture("SurfaceAlbedo", surface.albedo(), sampler);
            if (!screenOcclusion) pass.bindTexture("SurfaceNormalAmbient", surface.normalAmbient(), sampler);
            pass.bindTexture("SurfaceGeometry", surface.positionDepth(), sampler);
            pass.bindTexture("MaterialBase", response.base(), sampler);
            pass.bindTexture("MaterialZero", response.zero(), sampler);
            pass.bindTexture("MaterialUnit", response.unit(), sampler);
            pass.bindTexture("DBufferColor", decals.color(), sampler);
            if (!screenOcclusion) pass.bindTexture("DBufferNormal", decals.normal(), sampler);
            if (particleProjection != null) pass.bindTexture("DecalProjectionGeometry", particleProjection, sampler);
            if (ambient != null) pass.bindTexture("DecalScreenOcclusion", ambient, sampler);
            pass.draw(3, 1, 0, 0);
        }
        encoder.copyTextureToTexture(Objects.requireNonNull(scratchScene).getColorTexture(), target.getColorTexture(), 0, 0, 0, 0, 0, target.width, target.height);
        if (!screenOcclusion) {
            encoder.copyTextureToTexture(Objects.requireNonNull(scratchAlbedo).getColorTexture(), surface.albedo().texture(), 0, 0, 0, 0, 0, target.width, target.height);
            encoder.copyTextureToTexture(Objects.requireNonNull(scratchNormal).getColorTexture(), surface.normalAmbient().texture(), 0, 0, 0, 0, 0, target.width, target.height);
        }
    }

    private LumenRenderPipeline pipeline(Variant variant) {
        Formats layout = Objects.requireNonNull(formats);
        var bindings = LumenBindGroupLayout.builder().withUniform("DecalReceiverView", LumenUniformType.UNIFORM_BUFFER)
                .withSampler("LinearScene").withSampler("EncodedScene").withSampler("SurfaceAlbedo").withSampler("SurfaceGeometry")
                .withSampler("MaterialBase").withSampler("MaterialZero").withSampler("MaterialUnit")
                .withSampler("DBufferColor");
        if (variant.screenOcclusion()) bindings.withSampler("DecalScreenOcclusion");
        else bindings.withSampler("SurfaceNormalAmbient").withSampler("DBufferNormal");
        if (variant.particleProjection()) bindings.withSampler("DecalProjectionGeometry");
        String path = (variant.screenOcclusion() ? "screen_ao" : "base") + (variant.particleProjection() ? "_particle_depth" : "");
        var builder = LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/native_decal_material/" + path))
                .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/native_decal_material"))
                .withBindGroupLayout(bindings.build())
                .withColorTargetState(0, new LumenColorTargetState(Optional.empty(), layout.scene(), LumenColorTargetState.WRITE_ALL))
                .withDepthStencilState(Optional.empty()).withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES);
        if (variant.screenOcclusion()) builder.withShaderDefine("LFX_DECAL_SCREEN_AO");
        else builder.withColorTargetState(1, new LumenColorTargetState(Optional.empty(), layout.albedo(), LumenColorTargetState.WRITE_ALL))
                .withColorTargetState(2, new LumenColorTargetState(Optional.empty(), layout.normal(), LumenColorTargetState.WRITE_ALL));
        if (variant.particleProjection()) builder.withShaderDefine("LFX_DECAL_PARTICLE_PROJECTION");
        return builder.build();
    }

    private void prepareTargets(int width, int height, Formats layout) {
        boolean layoutChanged = !layout.equals(formats);
        if (!layoutChanged && scratchScene != null && scratchScene.width == width && scratchScene.height == height) return;
        OwnedColorTarget nextScene = null, nextAlbedo = null, nextNormal = null;
        try {
            nextScene = new OwnedColorTarget("LumenFX received scene", width, height, layout.scene());
            nextAlbedo = new OwnedColorTarget("LumenFX received material", width, height, layout.albedo());
            nextNormal = new OwnedColorTarget("LumenFX received normal and material AO", width, height, layout.normal());
        }
        catch (RuntimeException | Error error) {
            if (nextScene != null) nextScene.closeOnFailure(error);
            if (nextAlbedo != null) nextAlbedo.closeOnFailure(error);
            if (nextNormal != null) nextNormal.closeOnFailure(error);
            throw error;
        }
        destroyTargets();
        scratchScene = nextScene; scratchAlbedo = nextAlbedo; scratchNormal = nextNormal; formats = layout;
        if (layoutChanged) pipelines.clear();
    }

    private void destroyTargets() {
        if (scratchScene != null) scratchScene.destroyBuffers();
        if (scratchAlbedo != null) scratchAlbedo.destroyBuffers();
        if (scratchNormal != null) scratchNormal.destroyBuffers();
        scratchScene = scratchAlbedo = scratchNormal = null;
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        destroyTargets(); formats = null; pipelines.clear();
    }
}
