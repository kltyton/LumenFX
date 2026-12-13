package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.mojang.blaze3d.opengl.GlTextureView;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads the public view component from RenderPass's nested sampler binding record. */
@Mixin(targets = "com.mojang.blaze3d.opengl.GlRenderPass$TextureViewAndSampler", remap = false)
interface IrisSurfaceTextureViewAndSamplerAccessor {
    @Accessor("view") GlTextureView lumenfx$getView();
}
