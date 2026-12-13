package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.kltyton.lumenfx.client.surface.adapter.LegacyModelSurfaceContext;
import net.minecraft.client.model.Model;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Associates Model.renderType texture selection with its owning model before ModelPart.draw. */
@Mixin(Model.class)
abstract class ModelRenderTypeSurfaceMixin {
    @Inject(method = "renderType(Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/client/renderer/RenderType;",
            at = @At("HEAD"))
    private void lumenfx$selectModelTexture(ResourceLocation texture, CallbackInfoReturnable<?> cir) {
        Entity entity = EntitySurfaceRenderContext.currentEntity();
        if (entity != null) LegacyModelSurfaceContext.selectModel(this, entity, texture);
    }
}
