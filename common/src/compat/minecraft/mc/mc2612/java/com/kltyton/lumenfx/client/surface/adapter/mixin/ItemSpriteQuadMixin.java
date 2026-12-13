package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Selects the item quad's own sprite-local surface at the 26.1.2 deferred draw boundary. */
@Mixin(ItemFeatureRenderer.class)
abstract class ItemSpriteQuadMixin {
    @WrapOperation(method = "renderItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;getBuffer(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer lumenfx$routeItemQuad(MultiBufferSource.BufferSource buffers, RenderType originalType,
            Operation<VertexConsumer> original, @Local(argsOnly = true) SubmitNodeStorage.ItemSubmit submit,
            @Local BakedQuad quad) {
        RenderType routed = NativeSpriteSurfaceContext.renderTypeFor(
                submit, originalType, quad.materialInfo().sprite());
        return routed == originalType ? original.call(buffers, originalType) : original.call(buffers, routed);
    }

    @WrapOperation(method = "renderItem", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/OutlineBufferSource;getBuffer(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer lumenfx$routeItemOutline(OutlineBufferSource buffers, RenderType originalType,
            Operation<VertexConsumer> original, @Local(argsOnly = true) SubmitNodeStorage.ItemSubmit submit,
            @Local BakedQuad quad) {
        RenderType routed = NativeSpriteSurfaceContext.renderTypeFor(
                submit, originalType, quad.materialInfo().sprite());
        return routed == originalType ? original.call(buffers, originalType) : original.call(buffers, routed);
    }
}
