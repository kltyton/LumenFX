/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.lowdragmc.photon.Photon;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;

import javax.annotation.Nullable;

/**
 * Pre-FX copies of the current target's colour/depth for {@code SamplerScene*}, taken
 * on demand per stage. Needs {@code COPY_SRC} on the source; colour falls back to a sampling draw, depth has no
 * fallback. Outside a render pass only.
 */
public final class PhotonSceneCapture {

    private static final PhotonTextureCopy COLOR = new PhotonTextureCopy("Photon scene capture");
    private static final PhotonTextureCopy DEPTH = new PhotonTextureCopy("Photon scene depth capture");

    private PhotonSceneCapture() {
    }

    /** Null when the target cannot be copied. */
    @Nullable
    public static LumenGpuTextureView captureColor(LumenGpuTextureView target) {
        return COLOR.copyOf(target);
    }

    /** Null when the target cannot be copied. */
    @Nullable
    public static LumenGpuTextureView captureDepth(LumenGpuTextureView target) {
        return DEPTH.copyOf(target);
    }

    // ---- the 26.1 depth convention, for legacy custom shaders ----------------------------------------

    @Nullable
    private static LumenGpuTexture legacyDepth;
    @Nullable
    private static LumenGpuTextureView legacyDepthView;
    @Nullable
    private static LumenRenderPipeline legacyDepthPipeline;

    /** {@code 1 - depth} in R32F for legacy shaders; pairs with {@code PhotonEngineUniforms.legacySlice()}. */
    public static LumenGpuTextureView legacyDepth(LumenGpuTextureView depthCapture) {
        var source = depthCapture.texture();
        var w = source.getWidth(0);
        var h = source.getHeight(0);
        if (legacyDepth == null || legacyDepth.getWidth(0) != w || legacyDepth.getHeight(0) != h) {
            if (legacyDepthView != null) legacyDepthView.close();
            if (legacyDepth != null) legacyDepth.close();
            var device = LumenGpu.getDevice();
            legacyDepth = device.createTexture(() -> "Photon legacy scene depth",
                    LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_RENDER_ATTACHMENT, LumenGpuFormat.R32_FLOAT,
                    w, h, 1, 1);
            legacyDepthView = device.createTextureView(legacyDepth);
        }
        if (legacyDepthPipeline == null) {
            legacyDepthPipeline = PhotonFullscreenPass.builder(Photon.id("core/photon_legacy_depth"))
                    .withLocation(Photon.id("pipeline/legacy_depth"))
                    .withBindGroupLayout(LumenBindGroupLayout.builder()
                            .withSampler("InSampler").build())
                    .withColorTargetState(PhotonFullscreenPass.opaqueTarget(LumenGpuFormat.R32_FLOAT))
                    .build();
        }
        var nearest = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        PhotonFullscreenPass.draw("Photon legacy scene depth", legacyDepthPipeline, legacyDepthView, null,
                pass -> pass.bindTexture("InSampler", depthCapture, nearest));
        return legacyDepthView;
    }

    public static LumenGpuSampler sampler() {
        return LumenGpu.getSamplerCache().getSampler(
                LumenAddressMode.CLAMP_TO_EDGE, LumenAddressMode.CLAMP_TO_EDGE,
                LumenFilterMode.NEAREST, LumenFilterMode.NEAREST, false);
    }
}
