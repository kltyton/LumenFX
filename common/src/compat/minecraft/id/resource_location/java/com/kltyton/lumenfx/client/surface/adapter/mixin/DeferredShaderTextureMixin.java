package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.deferred.DeferredTextureScope;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Desc;

/** Runs on the render thread, including queued RenderSystem texture updates. */
@Mixin(RenderSystem.class)
abstract class DeferredShaderTextureMixin {
    @ModifyVariable(target = @Desc(value = "_setShaderTexture", args = {int.class, ResourceLocation.class}),
            at = @At("HEAD"), argsOnly = true, index = 1, remap = false)
    private static ResourceLocation lumenfx$resolveDeferredDiffuse(ResourceLocation texture, int sampler, ResourceLocation original) {
        return DeferredTextureScope.diffuse(sampler, texture);
    }
}
