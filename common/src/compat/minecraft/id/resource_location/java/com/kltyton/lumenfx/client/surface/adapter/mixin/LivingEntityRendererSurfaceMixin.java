package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.LegacyModelSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Resolves living entity textures at their actual render-type selection site. */
@Mixin(LivingEntityRenderer.class)
abstract class LivingEntityRendererSurfaceMixin<T extends LivingEntity> {
    @WrapOperation(method = "getRenderType", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;getTextureLocation(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/resources/ResourceLocation;"))
    private ResourceLocation lumenfx$resolveLivingTexture(LivingEntityRenderer<T, ?> renderer, Entity entity,
            Operation<ResourceLocation> original) {
        ResourceLocation texture = original.call(renderer, entity);
        LegacyModelSurfaceContext.selectModel(renderer.getModel(), entity, texture);
        return texture == null || !EntitySurfaceCoordinator.isEnabled()
                ? texture : EntitySurfaceCoordinator.resolveTextureForEntity(entity, texture);
    }
}
