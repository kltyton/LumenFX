package com.kltyton.lumenfx.client.render.material.blend;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.client.render.gpu.LumenFramePipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Temporary encoded color and coverage for a consecutive run of Gamma particle draws. */
public final class GammaParticleBlendTargets implements AutoCloseable {
    // Integer attachments bypass normalized color blending in the host OpenGL backend.
    public static final LumenGpuFormat COVERAGE_FORMAT = LumenGpuFormat.R8_UINT;
    private final Map<LumenGpuFormat, LumenRenderPipeline> encodePipelines = new HashMap<>();
    private final Map<LumenGpuFormat, LumenRenderPipeline> decodePipelines = new HashMap<>();
    private @Nullable LumenTextureTarget encoded;
    private @Nullable OwnedColorTarget coverage;

    public int prewarm(int width, int height) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        int compiled = 0;
        for (var format : new LumenGpuFormat[]{LumenGpuFormat.RGBA8_UNORM, LumenGpuFormat.RGBA32_FLOAT}) {
            boolean existed = encodePipelines.containsKey(format);
            device.precompilePipeline(encodePipelines.computeIfAbsent(format, colorFormat -> transferPipeline(colorFormat, false)));
            if (!existed) compiled++;
        }
        for (var format : new LumenGpuFormat[]{LumenGpuFormat.RGBA16_FLOAT, LumenGpuFormat.RGBA32_FLOAT}) {
            boolean existed = decodePipelines.containsKey(format);
            device.precompilePipeline(decodePipelines.computeIfAbsent(format, colorFormat -> transferPipeline(colorFormat, true)));
            if (!existed) compiled++;
        }
        if (width > 0 && height > 0) {
            LumenGpuFormat format = encoded != null && encoded.getColorTexture() != null
                    ? encoded.getColorTexture().getFormat() : LumenGpuFormat.RGBA8_UNORM;
            ensureTargets(width, height, format);
        }
        return compiled;
    }

    public LumenRenderTarget begin(LumenRenderTarget linear, boolean floatingPoint) {
        LumenGpu.assertOnRenderThread();
        var format = floatingPoint ? LumenGpuFormat.RGBA32_FLOAT : LumenGpuFormat.RGBA8_UNORM;
        var target = ensureTargets(linear.width, linear.height, format);
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        target.copyDepthFrom(linear);
        var pipeline = encodePipelines.computeIfAbsent(format, colorFormat -> transferPipeline(colorFormat, false));
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        var descriptor = LumenRenderPassDescriptor.create(() -> "LumenFX encode Gamma blend input")
                .withColorAttachment(target.getColorTextureView())
                .withColorAttachment(Objects.requireNonNull(coverage).getColorTextureView())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, target.width, target.height));
        try (var pass = encoder.createRenderPass(descriptor)) {
            pass.setPipeline(pipeline);
            pass.bindTexture("ParticleSceneSampler", linear.getColorTextureView(), sampler);
            pass.draw(3, 1, 0, 0);
        }
        return target;
    }

    private LumenTextureTarget ensureTargets(int width, int height, LumenGpuFormat format) {
        var target = encoded;
        if (target == null || target.width != width || target.height != height
                || target.getColorTexture().getFormat() != format) {
            releaseTargets();
            target = new LumenTextureTarget("LumenFX Gamma blend color and depth", width, height, true, format);
            encoded = target;
            try {
                coverage = new OwnedColorTarget("LumenFX Gamma blend coverage", width, height, COVERAGE_FORMAT);
            } catch (RuntimeException | Error failure) {
                releaseTargets();
                throw failure;
            }
        }
        return target;
    }

    public @Nullable LumenGpuTextureView coverage(LumenRenderTarget target) {
        return target == encoded ? Objects.requireNonNull(coverage).getColorTextureView() : null;
    }

    public void composite(LumenRenderTarget encodedRun, LumenRenderTarget linear, boolean depthWritten) {
        LumenGpu.assertOnRenderThread();
        var selected = Objects.requireNonNull(coverage(encodedRun), "Gamma blend run has no coverage");
        var format = linear.getColorTexture().getFormat();
        var pipeline = decodePipelines.computeIfAbsent(format, colorFormat -> transferPipeline(colorFormat, true));
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        LumenFramePipeline.runFullscreen("LumenFX compose Gamma particle pixels", pipeline, linear.getColorTextureView(), pass -> {
            pass.bindTexture("ParticleSceneSampler", encodedRun.getColorTextureView(), sampler);
            pass.bindTexture("ParticleCoverageSampler", selected, sampler);
        });
        if (depthWritten) linear.copyDepthFrom(encodedRun);
    }

    private static LumenRenderPipeline transferPipeline(LumenGpuFormat format, boolean decode) {
        var bindings = LumenBindGroupLayout.builder().withSampler("ParticleSceneSampler");
        if (decode) bindings.withSampler("ParticleCoverageSampler");
        String operation = decode ? "gamma_blend_to_linear" : "linear_to_gamma_blend";
        var builder = LumenFramePipeline.fullscreenPipeline(LumenFx.id("post/translucency/" + operation))
                .withLocation(LumenFx.id("pipeline/" + operation + "/" + format.name().toLowerCase(Locale.ROOT)))
                .withBindGroupLayout(bindings.build())
                .withColorTargetState(LumenFramePipeline.opaqueColorTarget(format));
        if (!decode) builder.withColorTargetState(1, new LumenColorTargetState(Optional.empty(), COVERAGE_FORMAT, 1));
        return builder.build();
    }

    private void releaseTargets() {
        if (coverage != null) coverage.close();
        if (encoded != null) encoded.destroyBuffers();
        coverage = null;
        encoded = null;
    }

    @Override public void close() {
        releaseTargets();
        encodePipelines.clear();
        decodePipelines.clear();
    }
}
