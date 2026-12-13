package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntityRenderStateSurfaceAccess;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Captures the live entity id and player name onto the completed {@link EntityRenderState} when
 * dynamic PBR entity surfaces are enabled. Injecting the final state factory also covers renderer
 * subclasses which override {@code extractRenderState} without calling the base implementation.
 */
@Mixin(EntityRenderer.class)
abstract class EntityRendererSurfaceMixin<T extends Entity, S extends EntityRenderState> {
    @Inject(
            method = "createRenderState(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;",
            at = @At("RETURN")
    )
    private void lumenfx$captureSurfaceIdentity(T entity, float partialTicks,
            CallbackInfoReturnable<S> cir) {
        S state = cir.getReturnValue();
        if (state == null) {
            return;
        }
        // The vanilla base extractor normally writes this field. Set it here too for renderer
        // overrides that produce a valid render state without delegating to that implementation.
        state.entityType = entity.getType();
        EntityRenderStateSurfaceAccess access = (EntityRenderStateSurfaceAccess) state;
        if (!EntitySurfaceCoordinator.isEnabled()) {
            access.lumenfx$setSurfaceEntityId(-1);
            access.lumenfx$setSurfaceUuid(null);
            access.lumenfx$setSurfacePlayerName(null);
            return;
        }
        access.lumenfx$setSurfaceEntityId(entity.getId());
        access.lumenfx$setSurfaceUuid(entity.getUUID());
        access.lumenfx$setSurfacePlayerName(entity instanceof Player player ? player.getGameProfile().name() : null);
    }
}
