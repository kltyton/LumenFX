package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Routes each vanilla item quad through the material's own atlas sprite variant. */
@Mixin(ItemFeatureRenderer.class)
abstract class ItemSpriteQuadMixin {
    @WrapOperation(method = "prepareMainSubmit", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer;getVertexBuilder(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer lumenfx$routeMainQuad(ItemFeatureRenderer instance, RenderType type,
            Operation<VertexConsumer> original, @Local(argsOnly = true) ItemFeatureRenderer.Submit submit,
            @Local BakedQuad quad) {
        return original.call(instance, NativeSpriteSurfaceContext.renderTypeFor(
                submit, type, quad.materialInfo().sprite()));
    }

    @WrapOperation(method = "prepareOutlineSubmit", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer;getVertexBuilder(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer lumenfx$routeOutlineQuad(ItemFeatureRenderer instance, RenderType type,
            Operation<VertexConsumer> original, @Local(argsOnly = true) ItemFeatureRenderer.Submit submit,
            @Local BakedQuad quad) {
        return original.call(instance, NativeSpriteSurfaceContext.renderTypeFor(
                submit, type, quad.materialInfo().sprite()));
    }

    @WrapOperation(method = "prepareFoilSubmit", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer;getFoilBuffer(Lnet/minecraft/client/renderer/rendertype/RenderType;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer lumenfx$routeFoilQuad(ItemFeatureRenderer instance, RenderType type,
            PoseStack.Pose decalPose, Operation<VertexConsumer> original,
            @Local(argsOnly = true) ItemFeatureRenderer.Submit submit, @Local BakedQuad quad) {
        return original.call(instance, NativeSpriteSurfaceContext.renderTypeFor(
                submit, type, quad.materialInfo().sprite()), decalPose);
    }
}
