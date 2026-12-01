package com.kltyton.lumenfx.client.render.oit;

import com.kltyton.lumenfx.client.compat.iris.IrisParticleRenderScope;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.mojang.renderpearl.api.commands.RenderPass;
import java.util.List;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderer;
import net.minecraft.client.renderer.feature.FeatureRendererType;
import net.minecraft.client.renderer.oit.OitStage;
import org.jspecify.annotations.Nullable;

/**
 * MC 26.3 RenderPearl {@link FeatureRenderer} bridging LumenFX's immutable
 * {@link com.kltyton.lumenfx.client.render.frame.VfxExtractedFrame} into vanilla Wavelet OIT stages
 * ({@link OitStage#DEPTH_BOUNDS}, {@link OitStage#TRANSMITTANCE}, {@link OitStage#ACCUMULATE}).
 * Automatically yields during shadow passes or when an external Iris/shaderpack owns scene composition.
 */
public final class LumenOitFeatureRenderer implements FeatureRenderer<LumenOitSubmit> {
    public static final FeatureRendererType<LumenOitSubmit> TYPE = FeatureRendererType.create("lumenfx:oit_vfx");

    static {
        LumenOitCoordinator.INSTANCE.setBackendOitSupported(true);
    }

    @Override
    public void prepareGroup(FeatureFrameContext context, List<LumenOitSubmit> submits, boolean strictlyOrdered) {
        if (submits.isEmpty() || IrisParticleRenderScope.isShadowPass() || WorldHdrCapture.INSTANCE.externalSceneOwner()) {
            return;
        }
        LumenOitSubmit latest = submits.get(submits.size() - 1);
        LumenOitCoordinator.INSTANCE.beginFrame(latest.extractedFrame().frameSequence(), latest.extractedFrame());
    }

    @Override
    public void executeGroup(FeatureFrameContext context, @Nullable OitStage oitStage, RenderPass pass,
                             int groupIndex, List<LumenOitSubmit> submits, boolean strictlyOrdered) {
        if (submits.isEmpty() || IrisParticleRenderScope.isShadowPass() || WorldHdrCapture.INSTANCE.externalSceneOwner()) {
            return;
        }
        if (oitStage == null) {
            return;
        }
        LumenOitCoordinator.Stage mapped = mapStage(oitStage);
        LumenOitCoordinator.INSTANCE.enterStage(mapped);
    }

    public static LumenOitCoordinator.Stage mapStage(OitStage stage) {
        return switch (stage) {
            case DEPTH_BOUNDS -> LumenOitCoordinator.Stage.DEPTH_BOUNDS;
            case TRANSMITTANCE -> LumenOitCoordinator.Stage.TRANSMITTANCE;
            case ACCUMULATE -> LumenOitCoordinator.Stage.ACCUMULATE;
        };
    }
}
