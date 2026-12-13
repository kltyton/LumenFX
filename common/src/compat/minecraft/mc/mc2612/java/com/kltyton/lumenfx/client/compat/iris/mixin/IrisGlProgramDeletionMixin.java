package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.mojang.blaze3d.opengl.GlProgram;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GlProgram.class, remap = false)
abstract class IrisGlProgramDeletionMixin {
    @Inject(method = "close()V", at = @At("HEAD"), remap = false)
    private void lumenfx$forgetDeletedProgram(CallbackInfo ci) {
        IrisEntitySurfaceProgram.removeProgram(((GlProgram) (Object) this).getProgramId());
    }
}
