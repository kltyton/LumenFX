package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Defers registered {@code WorldSurfaceOverlay} passes until Iris/Oculus completes its final
 * colour write while world depth remains live.
 */
@Mixin(value = IrisRenderingPipeline.class, remap = false)
abstract class IrisWorldOverlayCompositeMixin {
    @Inject(method = "beginLevelRendering", at = @At("HEAD"))
    private void lumenfx$beginWorldOverlay(CallbackInfo callback) {
        WorldSurfaceOverlayRuntime.beginShaderpackWorld();
    }

    @Inject(method = "finalizeLevelRendering", at = @At("RETURN"))
    private void lumenfx$finishWorldOverlay(CallbackInfo callback) {
        WorldSurfaceOverlayRuntime.finishShaderpackWorld();
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void lumenfx$discardWorldOverlay(CallbackInfo callback) {
        WorldSurfaceOverlayRuntime.cancelShaderpackWorld();
    }
}
