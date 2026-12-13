package com.kltyton.lumenfx.client.render.pass;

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
 * Remaining-transmittance offscreen translucency layer blend mapping and fullscreen compositing.
 */
public final class TransmissionBlendPlan {
    private static final LumenBlendFunction COMPOSITE_BLEND = new LumenBlendFunction(
            LumenBlendFactor.ONE, LumenBlendFactor.SRC_ALPHA,
            LumenBlendFactor.ZERO, LumenBlendFactor.ONE);

    private static final Map<LumenGpuFormat, LumenRenderPipeline> COMPOSITE_PIPELINES = new ConcurrentHashMap<>();

    private TransmissionBlendPlan() { }

    public static boolean isLayerSafe(@Nullable LumenBlendFunction blend) {
        if (blend == null) return false;
        if (blend.color().op() != LumenBlendOp.ADD || blend.alpha().op() != LumenBlendOp.ADD) {
            return false;
        }
        LumenBlendFactor dst = blend.color().destFactor();
        return dst == LumenBlendFactor.ONE || dst == LumenBlendFactor.ONE_MINUS_SRC_ALPHA;
    }

    public static LumenBlendFunction transmission(LumenBlendFunction authored) {
        LumenBlendFactor dst = authored.color().destFactor();
        LumenBlendFactor alphaDst = dst == LumenBlendFactor.ONE
                ? LumenBlendFactor.ONE
                : LumenBlendFactor.ONE_MINUS_SRC_ALPHA;
        return new LumenBlendFunction(
                authored.color().sourceFactor(), dst, authored.color().op(),
                LumenBlendFactor.ZERO, alphaDst, LumenBlendOp.ADD);
    }

    public static void compositeTransmission(LumenGpuTextureView layer, LumenGpuTextureView scene) {
        LumenGpuFormat format = scene.texture().getFormat();
        LumenRenderPipeline pipeline = COMPOSITE_PIPELINES.computeIfAbsent(format, TransmissionBlendPlan::buildComposite);
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        FullscreenQuadPass.draw("LumenFX transmission layer composite", pipeline, scene, pass ->
                pass.bindTexture("LayerSampler", layer, sampler));
    }

    public static void preload() {
        var device = LumenGpu.tryGetDevice();
        if (device == null) return;
        var main = LumenGpu.mainRenderTarget();
        LumenGpuFormat mainFormat = main != null && main.getColorTexture() != null
                ? main.getColorTexture().getFormat() : LumenGpuFormat.RGBA8_UNORM;
        device.precompilePipeline(COMPOSITE_PIPELINES.computeIfAbsent(mainFormat, TransmissionBlendPlan::buildComposite));
        if (mainFormat != LumenGpuFormat.RGBA16_FLOAT) {
            device.precompilePipeline(COMPOSITE_PIPELINES.computeIfAbsent(
                    LumenGpuFormat.RGBA16_FLOAT, TransmissionBlendPlan::buildComposite));
        }
    }

    private static LumenRenderPipeline buildComposite(LumenGpuFormat format) {
        return FullscreenQuadPass.builder(LumenFx.id("post/transmission_composite"))
                .withLocation(LumenFx.id("pipeline/transmission_composite_" + format.name().toLowerCase(Locale.ROOT)))
                .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("LayerSampler").build())
                .withColorTargetState(new LumenColorTargetState(
                        Optional.of(COMPOSITE_BLEND), format, LumenColorTargetState.WRITE_ALL))
                .build();
    }
}
