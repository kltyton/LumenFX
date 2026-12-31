package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.IrisSurfaceCompat;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrRuntime;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.kltyton.lumenfx.client.surface.adapter.sprite.LegacySpriteRenderTypeAdapter;
import com.kltyton.lumenfx.client.surface.adapter.sprite.SpriteRoutingVertexConsumer;
import com.kltyton.lumenfx.client.surface.adapter.deferred.DeferredModelMaterial;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Retains the selected source RenderType so each BakedQuad can use an identity-separated batch. */
@Mixin(MultiBufferSource.BufferSource.class)
abstract class LegacyBufferSourceSurfaceMixin {
    @ModifyVariable(method = "getBuffer", at = @At("HEAD"), argsOnly = true)
    private RenderType lumenfx$trackDeferredModel(RenderType selected) {
        // Native shaders consume the normal RenderType texture and atlas, without Iris wrappers.
        if (NativePbrRuntime.active() || !IrisSurfaceCompat.isShaderPackInUse()) return selected;
        var owner = EntitySurfaceRenderContext.currentEntity();
        return owner == null || !EntitySurfaceCoordinator.isEnabled() ? selected : DeferredModelMaterial.route(owner, selected);
    }

    @ModifyReturnValue(method = "getBuffer", at = @At("RETURN"))
    private VertexConsumer lumenfx$routeEntityAtlasQuad(VertexConsumer original, RenderType renderType) {
        if (NativePbrRuntime.active() || !IrisSurfaceCompat.isShaderPackInUse()
                || !EntitySurfaceRenderContext.hasActiveEntity() || !EntitySurfaceCoordinator.isEnabled()
                || LegacySpriteRenderTypeAdapter.isRouted(renderType)) return original;
        return new SpriteRoutingVertexConsumer((MultiBufferSource.BufferSource) (Object) this,
                renderType, original);
    }
}
