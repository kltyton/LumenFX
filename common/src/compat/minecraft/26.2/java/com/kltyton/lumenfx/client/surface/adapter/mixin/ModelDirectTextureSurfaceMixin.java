package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import net.minecraft.client.model.Model;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Resolves direct model textures before the model asks its render-type factory for a batch. */
@Mixin(Model.class)
abstract class ModelDirectTextureSurfaceMixin {
    @ModifyVariable(
            method = "renderType(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/rendertype/RenderType;",
            at = @At("HEAD"),
            argsOnly = true,
            ordinal = 0
    )
    private Identifier lumenfx$redirectDirectModelTexture(Identifier texture) {
        if (texture == null || !EntitySurfaceRenderContext.hasActiveEntity() || !EntitySurfaceCoordinator.isEnabled()) {
            return texture;
        }
        return EntitySurfaceCoordinator.resolveActiveContextTexture(texture);
    }
}
