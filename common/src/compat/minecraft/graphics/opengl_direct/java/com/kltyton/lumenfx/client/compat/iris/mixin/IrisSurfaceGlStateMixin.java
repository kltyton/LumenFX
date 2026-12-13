package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.state.LegacyIrisSurfaceGlState;
import com.mojang.blaze3d.platform.GlStateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GlStateManager.class)
abstract class IrisSurfaceGlStateMixin {
    @Inject(method = "_bindTexture(I)V", at = @At("TAIL"), remap = false)
    private static void lumenfx$trackBoundTexture(int textureId, CallbackInfo ci) {
        LegacyIrisSurfaceGlState.observeActiveTextureBind(textureId);
    }

    @Inject(method = "_activeTexture(I)V", at = @At("TAIL"), remap = false)
    private static void lumenfx$trackActiveTexture(int texture, CallbackInfo ci) {
        LegacyIrisSurfaceGlState.recordActiveTexture(texture);
    }
}
