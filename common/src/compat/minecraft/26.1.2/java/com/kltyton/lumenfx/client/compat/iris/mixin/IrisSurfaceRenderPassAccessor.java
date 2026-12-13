package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.mojang.blaze3d.opengl.GlRenderPipeline;
import java.util.HashMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.mojang.blaze3d.opengl.GlRenderPass", remap = false)
interface IrisSurfaceRenderPassAccessor {
    @Accessor("pipeline") GlRenderPipeline lumenfx$getPipeline();
    @Accessor("samplers") HashMap<String, Object> lumenfx$getSamplers();
}
