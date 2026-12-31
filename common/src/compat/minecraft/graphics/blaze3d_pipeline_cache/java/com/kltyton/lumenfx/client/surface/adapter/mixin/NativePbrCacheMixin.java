package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrPipelines;
import com.mojang.blaze3d.systems.GpuDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * ShaderManager can flush the device before the material reload listener runs.
 * No reload event covers that interval. Recompile on the next draw with our source
 * provider instead of asking the host to load a generated shader from resources.
 */
@Mixin(GpuDevice.class)
abstract class NativePbrCacheMixin {
    @Inject(method = "clearPipelineCache()V", at = @At("HEAD"))
    private void lumenfx$invalidateNativePbr(CallbackInfo ci) {
        NativePbrPipelines.reset();
    }
}
