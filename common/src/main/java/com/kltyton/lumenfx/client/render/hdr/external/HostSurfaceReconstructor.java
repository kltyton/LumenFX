package com.kltyton.lumenfx.client.render.hdr.external;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackMaterialSurfaces;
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
import java.util.Objects;
import java.util.Optional;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/** Reconstructs host receiver surfaces from linear scene color and depth for shaderpacks without Complementary GBuffer capture. */
public final class HostSurfaceReconstructor implements AutoCloseable {
    private static final LumenColorTargetState FLOAT = new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA32_FLOAT, LumenColorTargetState.WRITE_ALL);

    private @Nullable LumenRenderPipeline pipeline;
    private @Nullable OwnedColorTarget baseDepth;
    private @Nullable OwnedColorTarget geometry;
    private @Nullable OwnedColorTarget material;

    public ShaderpackMaterialSurfaces reconstruct(LumenRenderTarget linearScene, Matrix4fc materialProjection) {
        LumenGpu.assertOnRenderThread();
        int width = linearScene.width;
        int height = linearScene.height;
        LumenGpuTextureView colorView = Objects.requireNonNull(linearScene.getColorTextureView(), "Host surface reconstruction requires scene color");
        LumenGpuTextureView depthView = Objects.requireNonNull(linearScene.getDepthTextureView(), "Host surface reconstruction requires scene depth");
        ensureTargets(width, height);
        LumenRenderPipeline activePipeline = ensurePipeline();
        var device = LumenGpu.getDevice();
        var encoder = device.createCommandEncoder();
        int alignment = device.getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice uniformSlice;
        try (var uniform = encoder.transientMemory().allocateGpuMapped(64, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            new Matrix4f(materialProjection).invert().get(uniform.data().order(ByteOrder.nativeOrder()));
            uniformSlice = uniform.slice();
        }
        var descriptor = LumenRenderPassDescriptor.create(() -> "LumenFX host surface reconstruction")
                .withColorAttachment(Objects.requireNonNull(baseDepth).getColorTextureView())
                .withColorAttachment(Objects.requireNonNull(geometry).getColorTextureView())
                .withColorAttachment(Objects.requireNonNull(material).getColorTextureView())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, width, height));
        var nearest = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        try (var pass = encoder.createRenderPass(descriptor)) {
            pass.setPipeline(activePipeline);
            pass.setUniform("HostSurfaceReconstructView", uniformSlice);
            pass.bindTexture("SceneColor", colorView, nearest);
            pass.bindTexture("SceneDepth", depthView, nearest);
            pass.draw(3, 1, 0, 0);
        }
        return new ShaderpackMaterialSurfaces(
                baseDepth.getColorTextureView(),
                geometry.getColorTextureView(),
                material.getColorTextureView(),
                null,
                ShaderpackMaterialSurfaces.RawSpecularEncoding.NONE,
                width,
                height,
                materialProjection,
                null,
                ColourEncoding.LINEAR
        );
    }

    private LumenRenderPipeline ensurePipeline() {
        if (pipeline == null) {
            var bindings = LumenBindGroupLayout.builder()
                    .withUniform("HostSurfaceReconstructView", LumenUniformType.UNIFORM_BUFFER)
                    .withSampler("SceneColor")
                    .withSampler("SceneDepth")
                    .build();
            pipeline = LumenRenderPipeline.builder()
                    .withLocation(LumenFx.id("pipeline/host_surface_reconstruct"))
                    .withVertexShader(LumenFx.id("post/fullscreen"))
                    .withFragmentShader(LumenFx.id("post/host_surface_reconstruct"))
                    .withBindGroupLayout(bindings)
                    .withColorTargetState(0, FLOAT)
                    .withColorTargetState(1, FLOAT)
                    .withColorTargetState(2, FLOAT)
                    .withDepthStencilState(Optional.empty())
                    .withCull(false)
                    .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                    .build();
        }
        return pipeline;
    }

    private void ensureTargets(int width, int height) {
        if (baseDepth != null && baseDepth.width == width && baseDepth.height == height) return;
        closeTargets();
        OwnedColorTarget nextBase = null, nextGeo = null, nextMat = null;
        try {
            nextBase = new OwnedColorTarget("LumenFX reconstructed host base and depth", width, height, LumenGpuFormat.RGBA32_FLOAT);
            nextGeo = new OwnedColorTarget("LumenFX reconstructed host geometry", width, height, LumenGpuFormat.RGBA32_FLOAT);
            nextMat = new OwnedColorTarget("LumenFX reconstructed host material", width, height, LumenGpuFormat.RGBA32_FLOAT);
            baseDepth = nextBase;
            geometry = nextGeo;
            material = nextMat;
        } catch (RuntimeException | Error failure) {
            if (nextMat != null) nextMat.closeOnFailure(failure);
            if (nextGeo != null) nextGeo.closeOnFailure(failure);
            if (nextBase != null) nextBase.closeOnFailure(failure);
            throw failure;
        }
    }

    private void closeTargets() {
        if (baseDepth != null) { baseDepth.close(); baseDepth = null; }
        if (geometry != null) { geometry.close(); geometry = null; }
        if (material != null) { material.close(); material = null; }
    }

    @Override
    public void close() {
        LumenGpu.assertOnRenderThread();
        closeTargets();
        pipeline = null;
    }
}
