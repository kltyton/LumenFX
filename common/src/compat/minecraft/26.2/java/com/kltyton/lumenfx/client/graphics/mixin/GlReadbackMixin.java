package com.kltyton.lumenfx.client.graphics.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.opengl.DirectStateAccess;
import com.mojang.blaze3d.opengl.GlCommandEncoder;
import com.mojang.blaze3d.textures.GpuTexture;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** MC 26.2 binds even depth-only copies to COLOR_ATTACHMENT0, producing an incomplete read FBO. */
@Mixin(GlCommandEncoder.class)
abstract class GlReadbackMixin {
    @WrapOperation(method = "copyTextureToBuffer(Lcom/mojang/blaze3d/textures/GpuTexture;"
            + "Lcom/mojang/blaze3d/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/opengl/DirectStateAccess;bindFrameBufferTextures(IIIII)V"))
    private void lumenfx$attachReadSource(DirectStateAccess dsa, int fbo, int color, int depth, int level,
            int target, Operation<Void> original, @Local(argsOnly = true) GpuTexture source) {
        if (source.getFormat().hasDepthAspect()) {
            original.call(dsa, fbo, 0, color, level, target);
            GL11C.glReadBuffer(GL11C.GL_NONE);
        } else {
            original.call(dsa, fbo, color, depth, level, target);
        }
    }

    @WrapOperation(method = "copyTextureToBuffer(Lcom/mojang/blaze3d/textures/GpuTexture;"
            + "Lcom/mojang/blaze3d/buffers/GpuBuffer;JLjava/lang/Runnable;IIIII)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/opengl/GlStateManager;_glFramebufferTexture2D(IIIII)V"))
    private void lumenfx$detachReadSource(int target, int attachment, int textureTarget, int texture, int level,
            Operation<Void> original, @Local(argsOnly = true) GpuTexture source) {
        if (source.getFormat().hasDepthAspect()) {
            original.call(target, GL30C.GL_DEPTH_ATTACHMENT, textureTarget, texture, level);
            GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        } else {
            original.call(target, attachment, textureTarget, texture, level);
        }
    }
}
