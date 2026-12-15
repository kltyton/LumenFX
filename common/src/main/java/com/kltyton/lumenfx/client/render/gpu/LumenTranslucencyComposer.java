package com.kltyton.lumenfx.client.render.gpu;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/**
 * Offscreen translucency layer blend conversion and remaining-transmittance compositing pass.
 */
public final class LumenTranslucencyComposer {
    private static final LumenBlendFunction TRANSMITTANCE_COMPOSITE_BLEND = new LumenBlendFunction(
            LumenBlendFactor.ONE, LumenBlendFactor.SRC_ALPHA,
            LumenBlendFactor.ZERO, LumenBlendFactor.ONE);

    private static final Map<LumenGpuFormat, LumenRenderPipeline> PIPELINE_CACHE = new ConcurrentHashMap<>();

    private LumenTranslucencyComposer() { }

    public static boolean supportsOffscreenLayer(@Nullable LumenBlendFunction blend) {
        if (blend == null) return false;
        if (blend.color().op() != LumenBlendOp.ADD || blend.alpha().op() != LumenBlendOp.ADD) {
            return false;
        }
        LumenBlendFactor dst = blend.color().destFactor();
        return dst == LumenBlendFactor.ONE || dst == LumenBlendFactor.ONE_MINUS_SRC_ALPHA;
    }

    public static LumenBlendFunction toTransmittanceBlend(LumenBlendFunction authored) {
        LumenBlendFactor colorDst = authored.color().destFactor();
        LumenBlendFactor alphaDst = colorDst == LumenBlendFactor.ONE
                ? LumenBlendFactor.ONE
                : LumenBlendFactor.ONE_MINUS_SRC_ALPHA;
        return new LumenBlendFunction(
                authored.color().sourceFactor(), colorDst, authored.color().op(),
                LumenBlendFactor.ZERO, alphaDst, LumenBlendOp.ADD);
    }

    public static void composeOntoScene(LumenGpuTextureView layer, LumenGpuTextureView scene) {
        LumenGpuFormat format = scene.texture().getFormat();
        LumenRenderPipeline pipeline = PIPELINE_CACHE.computeIfAbsent(format, LumenTranslucencyComposer::compilePipeline);
        var nearest = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        LumenFramePipeline.runFullscreen("LumenFX translucency transmittance composite", pipeline, scene, pass ->
                pass.bindTexture("TranslucencyLayer", layer, nearest));
    }

    public static void warmPipelines() {
        var device = LumenGpu.tryGetDevice();
        if (device == null) return;
        var main = LumenGpu.mainRenderTarget();
        LumenGpuFormat mainFormat = main != null && main.getColorTexture() != null
                ? main.getColorTexture().getFormat() : LumenGpuFormat.RGBA8_UNORM;
        device.precompilePipeline(PIPELINE_CACHE.computeIfAbsent(mainFormat, LumenTranslucencyComposer::compilePipeline));
        if (mainFormat != LumenGpuFormat.RGBA16_FLOAT) {
            device.precompilePipeline(PIPELINE_CACHE.computeIfAbsent(
                    LumenGpuFormat.RGBA16_FLOAT, LumenTranslucencyComposer::compilePipeline));
        }
    }

    private static LumenRenderPipeline compilePipeline(LumenGpuFormat format) {
        return LumenFramePipeline.fullscreenPipeline(LumenFx.id("post/translucency/layer_composite"))
                .withLocation(LumenFx.id("pipeline/transmittance_composite_" + format.name().toLowerCase(Locale.ROOT)))
                .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("TranslucencyLayer").build())
                .withColorTargetState(new LumenColorTargetState(
                        Optional.of(TRANSMITTANCE_COMPOSITE_BLEND), format, LumenColorTargetState.WRITE_ALL))
                .build();
    }
}
