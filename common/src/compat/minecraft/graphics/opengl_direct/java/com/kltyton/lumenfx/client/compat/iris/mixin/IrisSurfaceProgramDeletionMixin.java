package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.mojang.blaze3d.platform.GlStateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GlStateManager.class)
abstract class IrisSurfaceProgramDeletionMixin {
    @Inject(method = "glDeleteProgram(I)V", at = @At("HEAD"), remap = false)
    private static void lumenfx$forgetDeletedProgram(int program, CallbackInfo ci) {
        IrisEntitySurfaceProgram.removeProgram(program);
    }
}
