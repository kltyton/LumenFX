package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.state.LegacyIrisSurfaceGlState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import org.lwjgl.opengl.GL11C;
@Pseudo
@Mixin(targets = "net.irisshaders.iris.gl.IrisRenderSystem", remap = false)
abstract class IrisRenderSystemSurfaceGlStateMixin {
    @Inject(method = "bindTextureToUnit(III)V", at = @At("TAIL"), remap = false)
    private static void lumenfx$trackTexture(int target, int unit, int textureId, CallbackInfo ci) {
        if (target == GL11C.GL_TEXTURE_2D) {
            LegacyIrisSurfaceGlState.recordTexture(unit, textureId);
        }
    }

    @Inject(method = "bindSamplerToUnit(II)V", at = @At("TAIL"), remap = false)
    private static void lumenfx$trackSampler(int unit, int samplerId, CallbackInfo ci) {
        LegacyIrisSurfaceGlState.recordSampler(unit, samplerId);
    }
}
