package com.kltyton.lumenfx.client.render.mesh.nanite;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.depth.HierarchicalSceneDepth;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.Optional;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/** Builds a current-view furthest HZB from the coarse Nanite depth pass. */
final class NanitePrimedHzb implements AutoCloseable {
    private static final LumenRenderPipeline BASE = LumenRenderPipeline.builder()
            .withLocation(LumenFx.id("pipeline/nanite/primed_hzb"))
            .withVertexShader(LumenFx.id("post/fullscreen"))
            .withFragmentShader(LumenFx.id("post/nanite/primed_hzb"))
            .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("CoarseDepth").withSampler("SceneDepth")
                    .withUniform("NanitePrimeProjection", LumenUniformType.UNIFORM_BUFFER).build())
            .withColorTargetState(new LumenColorTargetState(Optional.empty(), LumenGpuFormat.R16_FLOAT, LumenColorTargetState.WRITE_ALL))
            .withDepthStencilState(Optional.empty()).withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build();

    private record Target(LumenGpuTexture depth, LumenGpuTextureView view, OwnedColorTarget color) implements AutoCloseable {
        @Override public void close() {
            try { view.close(); }
            finally {
                try { depth.close(); }
                finally { color.close(); }
            }
        }
    }

    private final HierarchicalSceneDepth hierarchy = new HierarchicalSceneDepth();
    private @Nullable Target coarse;

    LumenGpuTextureView begin(LumenCommandEncoder encoder, int width, int height) {
        var target = coarse;
        if (target == null || target.view().getWidth(0) != width || target.view().getHeight(0) != height) {
            var device = LumenGpu.getDevice();
            var depth = device.createTexture("LumenFX Nanite prime depth", LumenGpuTexture.USAGE_RENDER_ATTACHMENT
                    | LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_COPY_DST, LumenGpuFormat.D32_FLOAT, width, height, 1, 1);
            LumenGpuTextureView view = null;
            try {
                view = device.createTextureView(depth);
                coarse = new Target(depth, view, new OwnedColorTarget("LumenFX Nanite prime raster", width, height, LumenGpuFormat.R8_UNORM));
            } catch (RuntimeException | Error failure) {
                if (view != null) view.close();
                depth.close();
                throw failure;
            }
            if (target != null) target.close();
            target = coarse;
        }
        encoder.clearDepthTexture(target.depth(), 0);
        return target.view();
    }

    void accumulate(LumenCommandEncoder encoder, LumenGpuTextureView depth) {
        var target = Objects.requireNonNull(coarse);
        var color = target.color();
        NaniteShadowDepth.accumulate(encoder, LumenRenderPassDescriptor.create(() -> "LumenFX Nanite prime depth accumulation")
                .withColorAttachment(Objects.requireNonNull(color.getColorTextureView())).withDepthAttachment(target.view())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, color.width, color.height)), depth);
    }

    HierarchicalSceneDepth.View finish(LumenCommandEncoder encoder, LumenGpuTextureView sceneDepth, Matrix4fc projection,
                                       boolean zeroToOne, boolean topDown, boolean sampleScene, float biasCm) {
        var source = Objects.requireNonNull(coarse).view();
        var point = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice uniform;
        try (var block = encoder.transientMemory().allocateGpuMapped(32, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            block.data().order(ByteOrder.nativeOrder()).putFloat(projection.m22()).putFloat(projection.m32())
                    .putFloat(projection.m23()).putFloat(projection.m33())
                    .putFloat(biasCm * 0.01f).putFloat(zeroToOne ? 1 : 0).putFloat(sampleScene ? 1 : 0)
                    .putFloat(topDown ? 1 : 0);
            uniform = block.slice();
        }
        return hierarchy.buildFurthestFromBase(encoder, source.getWidth(0), source.getHeight(0), base -> {
            try (var pass = encoder.createRenderPass(() -> "LumenFX Nanite primed HZB base", base, Optional.empty())) {
                pass.setPipeline(BASE);
                pass.setUniform("NanitePrimeProjection", uniform);
                pass.bindTexture("CoarseDepth", source, point);
                pass.bindTexture("SceneDepth", sampleScene ? sceneDepth : source, point);
                pass.draw(3, 1, 0, 0);
            }
        });
    }

    @Override public void close() {
        var target = coarse;
        coarse = null;
        try { hierarchy.close(); }
        finally { if (target != null) target.close(); }
    }
}
