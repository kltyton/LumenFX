package com.kltyton.lumenfx.client.render.light.shadow;

import com.kltyton.lumenfx.client.render.light.shadow.PointShadowSceneRenderer.VolumeShadow;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import java.nio.ByteOrder;
import org.jspecify.annotations.Nullable;

/** Shares the native local-light depth comparison inputs across volume consumers. */
public final class VolumeLocalShadowBindings implements AutoCloseable {
    public enum Kind {
        NONE, CUBE, SPOT;

        public static Kind of(@Nullable VolumeShadow shadow) {
            return shadow == null ? NONE : shadow.matrices().spot() ? SPOT : CUBE;
        }

        public void configure(LumenRenderPipeline.Builder pipeline, LumenBindGroupLayout.Builder bindings) {
            if (this == NONE) return;
            pipeline.withShaderDefine(this == SPOT ? "LFX_VOLUME_SPOT_SHADOW" : "LFX_VOLUME_CUBE_SHADOW");
            bindings.withUniform("VolumeLocalShadow", LumenUniformType.UNIFORM_BUFFER).withSampler("VolumeLocalShadowDepth");
        }
    }

    private @Nullable LumenGpuSampler cubeSampler;

    public static LumenGpuBufferSlice uniforms(LumenCommandEncoder encoder, VolumeShadow shadow, int alignment) {
        float inverseSize = 1f / shadow.depth().size();
        try (var mapped = encoder.transientMemory().allocateGpuMapped(PointShadowMatrices.BYTES + 32, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            var data = mapped.data().order(ByteOrder.nativeOrder());
            shadow.matrices().writeSampling(data);
            float bias = shadow.matrices().spot() ? shadow.matrices().spotSettings().casterBias() : .03f * 512f * inverseSize;
            data.putFloat(inverseSize).putFloat(bias);
            shadow.matrices().writeLinearDepth(data);
            data.putFloat(shadow.strength()).putInt(0).putLong(0);
            return mapped.slice();
        }
    }

    public void bind(LumenRenderPass pass, VolumeShadow shadow, LumenGpuBufferSlice uniforms) {
        LumenGpuSampler sampler;
        if (shadow.matrices().spot()) sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        else {
            if (cubeSampler == null) cubeSampler = PointShadowSampler.create();
            sampler = cubeSampler;
        }
        pass.setUniform("VolumeLocalShadow", uniforms);
        pass.bindTexture("VolumeLocalShadowDepth", shadow.depth().sampled(), sampler);
    }

    @Override public void close() {
        if (cubeSampler != null) { cubeSampler.close(); cubeSampler = null; }
    }
}
