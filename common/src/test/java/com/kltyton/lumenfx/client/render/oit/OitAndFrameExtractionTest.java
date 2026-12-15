package com.kltyton.lumenfx.client.render.oit;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.client.compat.vibrant.VibrantVisualsCompat;
import com.kltyton.lumenfx.client.render.frame.VfxExtractedFrame;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.effect.render.MaterialFog;
import com.kltyton.lumenfx.effect.render.TranslucencyPass;
import com.kltyton.lumenfx.client.render.gpu.LumenGpuTexturePool;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class OitAndFrameExtractionTest {

    @AfterEach
    void cleanup() {
        LumenOitCoordinator.INSTANCE.endFrame();
        LumenGpuTexturePool.resetFrameDepth();
        VibrantVisualsCompat.setHostVibrantModeDetected(false);
    }

    @Test
    void coordinatesMutuallyExclusiveOitStagesAndEligibilityRules() {
        MaterialDefinition alphaMat = new MaterialDefinition(
                Identifier.parse("lumenfx:core/color"),
                Map.of(),
                MaterialDefinition.Blend.ALPHA,
                new MaterialDepth(MaterialDepth.Compare.LESS_EQUAL, false),
                false,
                new float[4],
                RenderSettings.STANDARD,
                MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF);
        assertTrue(VfxExtractedFrame.isNativeOitEligible(alphaMat, false));
        assertFalse(VfxExtractedFrame.isNativeOitEligible(alphaMat, true));

        LumenOitCoordinator coord = LumenOitCoordinator.INSTANCE;
        coord.beginFrame(7L, null);
        assertEquals(7L, coord.activeFrameSequence());
        assertEquals(LumenOitCoordinator.Stage.INACTIVE, coord.currentStage());
        assertFalse(coord.shouldUseNativeOit(false));

        coord.beginOitPass();
        assertTrue(coord.oitExecutedThisFrame());
        assertEquals(LumenOitCoordinator.Stage.DEPTH_BOUNDS, coord.currentStage());

        coord.enterStage(LumenOitCoordinator.Stage.TRANSMITTANCE);
        assertFalse(coord.oitBatchesConsumed());

        coord.enterStage(LumenOitCoordinator.Stage.ACCUMULATE);
        assertTrue(coord.oitBatchesConsumed());

        coord.endOitPass();
        assertEquals(LumenOitCoordinator.Stage.COMPLETED, coord.currentStage());
    }

    @Test
    void vibrantHostModeBypassesVanillaOitRouting() {
        VibrantVisualsCompat.setHostVibrantModeDetected(true);
        assertFalse(LumenOitCoordinator.INSTANCE.shouldUseNativeOit(false));
    }

    @Test
    void opaqueDepthCaptureDemandTracksDeferredPostEntityCapture() {
        LumenGpuTexturePool.resetFrameDepth();
        assertFalse(LumenGpuTexturePool.isSceneDepthRequested());

        LumenGpuTexturePool.requestSceneDepth();
        assertTrue(LumenGpuTexturePool.isSceneDepthRequested());

        LumenGpuTexturePool.resetFrameDepth();
        assertFalse(LumenGpuTexturePool.isSceneDepthRequested());
    }
}
