package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntityRenderStateSurfaceAccess;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Scopes the currently submitting entity onto {@link EntitySurfaceRenderContext} around
 * {@link EntityRenderDispatcher#submit} so custom player/mob model renderers (YSM, OpenYSM,
 * GeckoLib, Bedrock renderers) inherit dynamic PBR surface resolution seamlessly.
 */
@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherSurfaceMixin {
    @WrapMethod(method = "submit")
    private void lumenfx$scopeSurfaceEntity(
            EntityRenderState renderState,
            CameraRenderState camera,
            double x,
            double y,
            double z,
            PoseStack poseStack,
            SubmitNodeCollector submitNodeCollector,
            Operation<Void> original) {
        if (!EntitySurfaceCoordinator.isEnabled() || renderState == null) {
            original.call(renderState, camera, x, y, z, poseStack, submitNodeCollector);
            return;
        }
        EntityRenderStateSurfaceAccess access = (EntityRenderStateSurfaceAccess) renderState;
        int entityId = access.lumenfx$getSurfaceEntityId();
        if (entityId < 0) {
            original.call(renderState, camera, x, y, z, poseStack, submitNodeCollector);
            return;
        }
        EntitySurfaceRenderContext.push(renderState, entityId, access.lumenfx$getSurfacePlayerName());
        try {
            original.call(renderState, camera, x, y, z, poseStack, submitNodeCollector);
        } finally {
            EntitySurfaceRenderContext.pop();
        }
    }
}
