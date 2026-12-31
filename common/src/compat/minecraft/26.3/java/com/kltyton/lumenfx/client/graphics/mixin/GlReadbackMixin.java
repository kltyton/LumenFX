package com.kltyton.lumenfx.client.graphics.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.backend.opengl.GlCommandEncoder;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import org.lwjgl.opengl.GL30C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The encoder reuses its private read FBO for depth probes and subsequent color captures. */
@Mixin(GlCommandEncoder.class)
abstract class GlReadbackMixin {
    @Inject(method = "copyTextureToBuffer(Lcom/mojang/renderpearl/api/textures/GpuTexture;"
            + "Lcom/mojang/renderpearl/api/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;_readPixels(IIIIIIJ)V",
                    shift = At.Shift.AFTER))
    private void lumenfx$restoreColorReadBuffer(CallbackInfo ci, @Local(argsOnly = true) GpuTexture source) {
        // RenderPearl selects GL_NONE for depth. Restore the FBO default before it is unbound.
        if (source.getFormat().hasDepthAspect()) {
            GlStateManager._glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        }
    }
}
