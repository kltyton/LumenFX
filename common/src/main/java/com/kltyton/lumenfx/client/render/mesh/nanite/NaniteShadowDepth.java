package com.kltyton.lumenfx.client.render.mesh.nanite;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.light.shadow.PointShadowMatrices;
import com.kltyton.lumenfx.client.render.light.shadow.ShadowRasterViews;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowMatrices;
import com.kltyton.lumenfx.client.render.texture.ShadowDepthTarget;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteOrder;
import java.util.Optional;

/** Exports covered Nanite depths in the receiver's cube, spot or directional depth domain. */
final class NaniteShadowDepth {
    private static final LumenRenderPipeline PIPELINE = LumenRenderPipeline.builder()
            .withLocation(LumenFx.id("pipeline/nanite/shadow_depth"))
            .withVertexShader(LumenFx.id("post/fullscreen"))
            .withFragmentShader(LumenFx.id("post/nanite/shadow_depth"))
            .withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
            .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.GREATER_THAN_OR_EQUAL, true))
            .withColorTargetState(new LumenColorTargetState(Optional.empty(), LumenGpuFormat.R8_UNORM, 0))
            .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("NaniteVisibleDepth")
                    .withUniform("NaniteShadowProjection", LumenUniformType.UNIFORM_BUFFER).build()).build();

    private NaniteShadowDepth() { }

    static void resolve(LumenCommandEncoder encoder, ShadowDepthTarget target, ShadowRasterViews matrices,
                        int face, LumenGpuTextureView source) {
        var descriptor = target.descriptor(face, () -> "LumenFX Nanite shadow depth");
        float viewToClip22 = 0, bias = 0;
        int mode = 0, x = 0, y = 0;
        if (matrices instanceof DirectionalShadowMatrices directional) {
            var tile = directional.outerTile(face);
            descriptor.withRenderArea(tile);
            bias = directional.casterDepthBias(face);
            mode = 1;
            x = tile.x();
            y = tile.y();
        } else if (matrices instanceof PointShadowMatrices point && point.spot()) {
            viewToClip22 = point.deviceDepthAdd();
            bias = point.spotSettings().casterBias();
            mode = 2;
        }
        draw(encoder, descriptor, source, viewToClip22, bias, mode, x, y);
    }

    static void accumulate(LumenCommandEncoder encoder, ShadowDepthTarget raw, LumenGpuTextureView source) {
        accumulate(encoder, raw.descriptor(0, () -> "LumenFX Nanite raw shadow visibility"), source);
    }

    static void accumulate(LumenCommandEncoder encoder, LumenRenderPassDescriptor target, LumenGpuTextureView source) {
        draw(encoder, target, source, 0, 0, 0, 0, 0);
    }

    private static void draw(LumenCommandEncoder encoder, LumenRenderPassDescriptor descriptor, LumenGpuTextureView source,
                             float viewToClip22, float bias, int mode, int x, int y) {
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice parameters;
        try (var projection = encoder.transientMemory().allocateGpuMapped(32, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            projection.data().order(ByteOrder.nativeOrder()).putFloat(viewToClip22).putFloat(bias).putFloat(0f).putFloat(0f)
                    .putInt(x).putInt(y).putInt(mode).putInt(0);
            parameters = projection.slice();
        }
        try (var pass = encoder.createRenderPass(descriptor)) {
            pass.setPipeline(PIPELINE);
            pass.setUniform("NaniteShadowProjection", parameters);
            pass.bindTexture("NaniteVisibleDepth", source, sampler);
            pass.draw(3, 1, 0, 0);
        }
    }
}
