package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.IrisGlRenderPassSamplerAccess;
import com.mojang.blaze3d.opengl.GlRenderPass;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks the OpenGL texture ID bound to {@code Sampler0} directly in Java memory so
 * {@code IrisEntitySurfaceProgram.beginDraw} never calls synchronous {@code glGetInteger}.
 */
@Mixin(GlRenderPass.class)
abstract class IrisGlRenderPassSamplerMixin implements IrisGlRenderPassSamplerAccess {
    @Unique
    private int lumenfx$sampler0GlId;

    @Inject(method = "bindTexture", at = @At("HEAD"), require = 0)
    private void lumenfx$captureSampler0(
            String name, @Nullable GpuTextureView textureView, @Nullable GpuSampler sampler, CallbackInfo ci) {
        if ("Sampler0".equals(name)) {
            if (sampler != null && textureView != null && textureView.texture() instanceof GlTexture gl) {
                this.lumenfx$sampler0GlId = gl.glId();
            } else {
                this.lumenfx$sampler0GlId = 0;
            }
        }
    }

    @Override
    public int lumenfx$sampler0GlId() {
        return this.lumenfx$sampler0GlId;
    }
}
