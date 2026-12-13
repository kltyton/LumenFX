package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.kltyton.lumenfx.client.surface.adapter.LegacyModelSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;

/** Keeps the live entity identity active through vanilla and custom entity renderer calls. */
@Mixin(EntityRenderDispatcher.class)
abstract class EntityDispatcherSurfaceContextMixin {
    @WrapMethod(method = "render")
    private <E extends Entity> void lumenfx$scopeEntity(E entity, double x, double y, double z,
            float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int packedLight,
            Operation<Void> original) {
        if (entity == null || !EntitySurfaceCoordinator.isEnabled()) {
            original.call(entity, x, y, z, yaw, partialTick, pose, buffers, packedLight);
            return;
        }
        EntitySurfaceRenderContext.push(entity);
        LegacyModelSurfaceContext.beginEntity(entity);
        try {
            original.call(entity, x, y, z, yaw, partialTick, pose, buffers, packedLight);
        } finally {
            LegacyModelSurfaceContext.finishEntity(entity);
            EntitySurfaceRenderContext.pop();
        }
    }
}
