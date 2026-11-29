package com.kltyton.lumenfx.client.render.temporal.velocity;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteOrder;
import java.util.Optional;

/** Resolves visible animated surfaces into the desktop source velocity encoding. */
public final class SceneVelocityTarget implements AutoCloseable {
    private final String label;
    private LumenTextureTarget target;
    private LumenRenderPipeline pipeline;

    public SceneVelocityTarget() { this("LumenFX scene velocity"); }
    public SceneVelocityTarget(String label) { this.label = label; }

    public LumenGpuTextureView resolve(LumenGpuTextureView sceneDepth, LumenGpuTextureView previousNdc,
                                  LumenGpuTextureView coverageDepth, boolean historyValid,
                                  float jitterX, float jitterY, float previousJitterX, float previousJitterY) {
        LumenGpu.assertOnRenderThread();
        int width = sceneDepth.texture().getWidth(0), height = sceneDepth.texture().getHeight(0);
        if (previousNdc.texture().getWidth(0) != width || previousNdc.texture().getHeight(0) != height
                || coverageDepth.texture().getWidth(0) != width || coverageDepth.texture().getHeight(0) != height)
            throw new IllegalArgumentException("Motion coverage and scene depth must share the current viewport");
        if (target == null) target = new LumenTextureTarget(label, width, height, false, LumenGpuFormat.RGBA16_UNORM);
        else if (target.width != width || target.height != height) target.resize(width, height);
        if (pipeline == null) pipeline = pipeline();
        var device = LumenGpu.getDevice();
        var encoder = device.createCommandEncoder();
        int alignment = device.getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice uniforms;
        try (var allocation = encoder.transientMemory().allocateGpuMapped(32, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            var data = allocation.data().order(ByteOrder.nativeOrder());
            data.putFloat(width).putFloat(height).putFloat(device.getDeviceInfo().isZZeroToOne() ? 1 : 0).putFloat(historyValid ? 1 : 0);
            data.putFloat(jitterX).putFloat(jitterY).putFloat(previousJitterX).putFloat(previousJitterY);
            uniforms = allocation.slice();
        }
        try (var pass = encoder.createRenderPass(() -> label, target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(pipeline);
            pass.setUniform("SceneMotion", uniforms);
            var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
            pass.bindTexture("SceneDepthSampler", sceneDepth, sampler);
            pass.bindTexture("PreviousNdcSampler", previousNdc, sampler);
            pass.bindTexture("CoverageDepthSampler", coverageDepth, sampler);
            pass.draw(3, 1, 0, 0);
        }
        return target.getColorTextureView();
    }

    private static LumenRenderPipeline pipeline() {
        var bindings = LumenBindGroupLayout.builder().withUniform("SceneMotion", LumenUniformType.UNIFORM_BUFFER)
                .withSampler("SceneDepthSampler").withSampler("PreviousNdcSampler").withSampler("CoverageDepthSampler");
        return LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/temporal/scene_velocity"))
                .withVertexShader(LumenFx.id("post/fullscreen"))
                .withFragmentShader(LumenFx.id("temporal/scene_velocity"))
                .withBindGroupLayout(bindings.build())
                .withColorTargetState(new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA16_UNORM, LumenColorTargetState.WRITE_ALL))
                .withDepthStencilState(Optional.empty()).withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build();
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        if (target != null) target.destroyBuffers();
        target = null;
    }
}
