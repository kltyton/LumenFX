package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.CustomGeometryMaterials;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Custom renderers can cache their RenderType before an entity is visible. Resolve it while
 * the submitting entity is still known, before deferred geometry from different owners batches.
 */
@Mixin(SubmitNodeCollection.class)
abstract class CustomGeometrySurfaceMixin {
    @ModifyVariable(method = "submitCustomGeometry(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/rendertype/RenderType;Lnet/minecraft/client/renderer/SubmitNodeCollector$CustomGeometryRenderer;)V",
            at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private RenderType lumenfx$bindCustomGeometry(RenderType source) {
        return CustomGeometryMaterials.resolve(source);
    }
}
