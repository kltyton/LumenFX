package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.kltyton.lumenfx.client.surface.adapter.deferred.DeferredModelMaterial;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Iris and Oculus override the vanilla buffer getter and choose the final draw order themselves. */
@Mixin(targets = {
        "net.irisshaders.batchedentityrendering.impl.FullyBufferedMultiBufferSource",
        "net.irisshaders.batchedentityrendering.impl.OldFullyBufferedMultiBufferSource"
}, remap = false)
abstract class IrisBatchedModelMaterialMixin {
    @ModifyVariable(method = {"getBuffer", "m_6299_"}, at = @At("HEAD"), argsOnly = true)
    private RenderType lumenfx$keepDeferredMaterial(RenderType type) {
        var owner = EntitySurfaceRenderContext.currentEntity();
        return owner == null || !EntitySurfaceCoordinator.isEnabled() ? type : DeferredModelMaterial.route(owner, type);
    }
}
