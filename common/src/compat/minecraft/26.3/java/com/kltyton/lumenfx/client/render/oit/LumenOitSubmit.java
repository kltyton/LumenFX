package com.kltyton.lumenfx.client.render.oit;

import com.kltyton.lumenfx.client.render.frame.VfxExtractedFrame;
import java.util.Objects;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.feature.submit.SubmitNode;

/**
 * MC 26.3 RenderPearl {@link SubmitNode} carrying an immutable {@link VfxExtractedFrame} into
 * {@link LumenOitFeatureRenderer} for native Wavelet OIT execution.
 */
public final class LumenOitSubmit implements SubmitNode {
    private final VfxExtractedFrame extractedFrame;

    public LumenOitSubmit(VfxExtractedFrame extractedFrame) {
        this.extractedFrame = Objects.requireNonNull(extractedFrame, "extractedFrame");
    }

    public VfxExtractedFrame extractedFrame() {
        return extractedFrame;
    }

    @Override
    public FeatureRendererType<LumenOitSubmit> featureType() {
        return LumenOitFeatureRenderer.TYPE;
    }
}
