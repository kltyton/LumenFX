package com.kltyton.lumenfx.client.render.hdr;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.VfxPostProcesses;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.client.render.gpu.LumenFramePipeline;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;

/**
 * Fullscreen screen-space post-process pass applying active Unreal-style PostProcessComponent
 * overrides ({@code ColorGamma}, {@code SceneFringeIntensity}, {@code VignetteIntensity},
 * {@code FilmGrainIntensity}) in linear scene color space before final output encoding.
 */
final class PostProcessVolumePass implements AutoCloseable {
    static final float ACTIVE_EPSILON = 1.0e-4f;
    private static final int UNIFORM_BYTES = 48; // 3 x vec4 (std140)
    private static final float MIN_GAMMA = 0.01f;
    private static final float MAX_GAMMA = 16.0f;

    private record PipelineKey(int encoding, LumenGpuFormat format) { }

    private final Map<PipelineKey, LumenRenderPipeline> pipelines = new HashMap<>();
    private @Nullable LumenTextureTarget linearStaging;

    /** Returns true when the blended post-process sample has a non-identity visual effect to apply. */
    static boolean hasActiveEffect(VfxPostProcesses.@Nullable Sample sample) {
        if (sample == null || sample.activeCount() <= 0
                || !Float.isFinite(sample.maxBlendWeight()) || sample.maxBlendWeight() <= ACTIVE_EPSILON) {
            return false;
        }
        float weight = clamp01(sample.maxBlendWeight());
        if (sample.hasColorGammaOverride()) {
            float r = sanitizeGamma(sample.colorGammaR());
            float g = sanitizeGamma(sample.colorGammaG());
            float b = sanitizeGamma(sample.colorGammaB());
            float a = sanitizeGamma(sample.colorGammaA());
            if (Math.abs(r * a - 1.0f) > ACTIVE_EPSILON
                    || Math.abs(g * a - 1.0f) > ACTIVE_EPSILON
                    || Math.abs(b * a - 1.0f) > ACTIVE_EPSILON) {
                return true;
            }
        }
        if (sample.hasSceneFringeOverride() && finiteNonNegative(sample.sceneFringeIntensity()) > ACTIVE_EPSILON) {
            return true;
        }
        if (sample.hasVignetteOverride() && finiteNonNegative(sample.vignetteIntensity()) * weight > ACTIVE_EPSILON) {
            return true;
        }
        return finiteNonNegative(sample.filmGrainIntensity()) > ACTIVE_EPSILON;
    }

    /**
     * Applies the active post-process volume sample from a linear scene texture into {@code destination}
     * with the requested display/handoff {@code encoding} ({@code 0}=linear, {@code 1}=sRGB, {@code 2}=gamma 2.2).
     */
    void apply(LumenRenderTarget linearSource, LumenRenderTarget destination, int encoding,
               VfxPostProcesses.Sample sample, long frameSequence) {
        LumenGpu.assertOnRenderThread();
        var input = Objects.requireNonNull(linearSource.getColorTextureView(), "Post-process source color view");
        var target = Objects.requireNonNull(destination.getColorTextureView(), "Post-process target color view");
        var pipeline = pipelines.computeIfAbsent(
                new PipelineKey(encoding, target.texture().getFormat()), PostProcessVolumePass::createPipeline);
        var device = LumenGpu.getDevice();
        var encoder = device.createCommandEncoder();
        int alignment = device.getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice paramsSlice;
        try (var uniform = encoder.transientMemory().allocateGpuMapped(UNIFORM_BYTES, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            writeUniforms(uniform.data().order(ByteOrder.nativeOrder()), sample, frameSequence);
            paramsSlice = uniform.slice();
        }
        var linearSampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR);
        LumenFramePipeline.runFullscreen("LumenFX post-process volume", pipeline, target, pass -> {
            pass.setUniform("PostProcessVolumeParams", paramsSlice);
            pass.bindTexture("WorldSampler", input, linearSampler);
        });
    }

    /** Allocates or resizes the color-only linear staging buffer used when no HDR scene capture is active. */
    LumenTextureTarget ensureLinearStaging(int width, int height) {
        LumenGpu.assertOnRenderThread();
        if (linearStaging != null && linearStaging.getColorTexture() != null
                && linearStaging.getColorTexture().getFormat() != LumenGpuFormat.RGBA16_FLOAT) {
            linearStaging.destroyBuffers();
            linearStaging = null;
        }
        if (linearStaging == null) {
            linearStaging = new LumenTextureTarget("LumenFX post-process linear staging", width, height,
                    false, LumenGpuFormat.RGBA16_FLOAT);
        } else if (linearStaging.width != width || linearStaging.height != height) {
            linearStaging.resize(width, height);
        }
        return linearStaging;
    }

    /**
     * Eagerly initializes transient uniform storage, sampler state, and fullscreen post-process
     * pipelines for all encode modes ({@code 0}=linear, {@code 1}=sRGB, {@code 2}=gamma 2.2)
     * across both the active main target format and HDR {@code RGBA16_FLOAT}.
     */
    public int prewarm() {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        var mainTarget = LumenGpu.mainRenderTarget();
        LumenGpuFormat mainFormat = mainTarget != null && mainTarget.getColorTexture() != null
                ? mainTarget.getColorTexture().getFormat() : LumenGpuFormat.RGBA8_UNORM;
        int compiled = 0;
        for (int encodeMode = 0; encodeMode <= 2; encodeMode++) {
            compiled += prewarmPipeline(device, encodeMode, mainFormat);
            if (mainFormat != LumenGpuFormat.RGBA16_FLOAT) {
                compiled += prewarmPipeline(device, encodeMode, LumenGpuFormat.RGBA16_FLOAT);
            }
        }
        int alignment = device.getDeviceInfo().limits().minUniformOffsetAlignment();
        var encoder = device.createCommandEncoder();
        try (var uniform = encoder.transientMemory().allocateGpuMapped(UNIFORM_BYTES, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            uniform.data().order(ByteOrder.nativeOrder());
        }
        LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR);
        return compiled;
    }

    int prewarm(int encodeMode, LumenGpuFormat outputFormat) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        return prewarmPipeline(device, encodeMode, outputFormat);
    }

    private int prewarmPipeline(LumenGpuDevice device, int encodeMode, LumenGpuFormat outputFormat) {
        var key = new PipelineKey(encodeMode, outputFormat);
        boolean existed = pipelines.containsKey(key);
        device.precompilePipeline(pipelines.computeIfAbsent(key, PostProcessVolumePass::createPipeline));
        return existed ? 0 : 1;
    }

    @Override
    public void close() {
        if (linearStaging != null) {
            linearStaging.destroyBuffers();
            linearStaging = null;
        }
        pipelines.clear();
    }

    private static LumenRenderPipeline createPipeline(PipelineKey key) {
        return LumenFramePipeline.fullscreenPipeline(LumenFx.id("post/post_process_volume"))
                .withLocation(LumenFx.id("pipeline/post_process_volume/" + key.encoding() + "/" + key.format().ordinal()))
                .withShaderDefine("LFX_WORLD_ENCODING", key.encoding())
                .withBindGroupLayout(LumenBindGroupLayout.builder()
                        .withUniform("PostProcessVolumeParams", LumenUniformType.UNIFORM_BUFFER)
                        .withSampler("WorldSampler")
                        .build())
                .withColorTargetState(LumenFramePipeline.opaqueColorTarget(key.format()))
                .build();
    }

    static void writeUniforms(ByteBuffer buffer, VfxPostProcesses.Sample sample, long frameSequence) {
        float weight = clamp01(sample.maxBlendWeight());
        float gammaR = sample.hasColorGammaOverride() ? sanitizeGamma(sample.colorGammaR()) : 1.0f;
        float gammaG = sample.hasColorGammaOverride() ? sanitizeGamma(sample.colorGammaG()) : 1.0f;
        float gammaB = sample.hasColorGammaOverride() ? sanitizeGamma(sample.colorGammaB()) : 1.0f;
        float gammaA = sample.hasColorGammaOverride() ? sanitizeGamma(sample.colorGammaA()) : 1.0f;
        float sceneFringe = sample.hasSceneFringeOverride() ? finiteNonNegative(sample.sceneFringeIntensity()) : 0.0f;
        // Sample.IDENTITY.vignetteIntensity() is 0.4 (Unreal default); scale overridden vignette by maxBlendWeight
        // so fading blendWeight -> 0 smoothly converges to exact 0 pixel difference on vanilla Minecraft scenes.
        float vignette = sample.hasVignetteOverride() ? finiteNonNegative(sample.vignetteIntensity()) * weight : 0.0f;
        float filmGrain = finiteNonNegative(sample.filmGrainIntensity());
        float filmGrainTexel = Math.max(1.0f, finiteOr(sample.filmGrainTexelSize(), 1.0f));
        float frameSeed = (float) (frameSequence & 1023L);

        buffer.putFloat(gammaR).putFloat(gammaG).putFloat(gammaB).putFloat(gammaA);
        buffer.putFloat(sceneFringe).putFloat(vignette).putFloat(filmGrain).putFloat(filmGrainTexel);
        buffer.putFloat(frameSeed).putFloat(0.0f).putFloat(0.0f).putFloat(0.0f);
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value) || value <= 0.0f) return 0.0f;
        return Math.min(value, 1.0f);
    }

    private static float finiteNonNegative(float value) {
        return Float.isFinite(value) && value > 0.0f ? value : 0.0f;
    }

    private static float finiteOr(float value, float fallback) {
        return Float.isFinite(value) ? value : fallback;
    }

    private static float sanitizeGamma(float value) {
        if (!Float.isFinite(value)) return 1.0f;
        return Math.max(MIN_GAMMA, Math.min(MAX_GAMMA, value));
    }
}
