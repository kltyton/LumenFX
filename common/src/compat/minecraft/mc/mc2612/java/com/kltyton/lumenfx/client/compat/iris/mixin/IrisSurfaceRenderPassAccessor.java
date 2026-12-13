package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlTextureView;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlRenderPass", remap = false)
interface IrisSurfaceRenderPassAccessor {
    @Accessor("pipeline") GlRenderPipeline lumenfx$getPipeline();
    @Accessor("samplers") Map<String, GlRenderPass.TextureViewAndSampler> lumenfx$getSamplers();
}
