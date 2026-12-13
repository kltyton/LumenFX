package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntityRenderStateSurfaceAccess;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Redirects matched living entities' base texture {@link Identifier} inside
 * {@link LivingEntityRenderer#getRenderType} to their pooled dynamic PBR surface slot while leaving
 * unmatched entities and shadow passes completely untouched.
 */
@Mixin(LivingEntityRenderer.class)
abstract class LivingEntityRendererSurfaceMixin<S extends LivingEntityRenderState> {
    @WrapOperation(
            method = "getRenderType",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/entity/LivingEntityRenderer;getTextureLocation(Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;)Lnet/minecraft/resources/Identifier;"
            )
    )
    private Identifier lumenfx$redirectLivingEntityTexture(
            LivingEntityRenderer<?, S, ?> instance,
            S state,
            Operation<Identifier> original) {
        Identifier baseTexture = original.call(instance, state);
        if (baseTexture == null || !EntitySurfaceCoordinator.isEnabled()) {
            return baseTexture;
        }
        EntityRenderStateSurfaceAccess access = (EntityRenderStateSurfaceAccess) state;
        return EntitySurfaceCoordinator.resolveEntityTexture(
                state,
                access.lumenfx$getSurfaceEntityId(),
                access.lumenfx$getSurfacePlayerName(),
                baseTexture);
    }
}
