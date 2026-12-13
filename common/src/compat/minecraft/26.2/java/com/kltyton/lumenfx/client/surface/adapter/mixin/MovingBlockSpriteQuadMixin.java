package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSubmitScope;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.feature.MovingBlockFeatureRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Keeps moving-block submit identity through its captured quad lambdas and routes every baked sprite. */
@Mixin(MovingBlockFeatureRenderer.class)
abstract class MovingBlockSpriteQuadMixin {
    @WrapOperation(method = {"lambda$buildGroup$0", "lambda$buildGroup$1"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/MovingBlockFeatureRenderer;putBakedQuad(Lcom/mojang/blaze3d/vertex/PoseStack;FFFLnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;Lnet/minecraft/client/renderer/chunk/ChunkSectionLayer;I)V"))
    private void lumenfx$scopeMovingQuad(MovingBlockFeatureRenderer instance, PoseStack pose, float x, float y,
            float z, BakedQuad quad, QuadInstance data, ChunkSectionLayer layer, int outline,
            Operation<Void> original, @Local(argsOnly = true) MovingBlockFeatureRenderer.Submit submit) {
        NativeSpriteSubmitScope.push(submit);
        try {
            original.call(instance, pose, x, y, z, quad, data, layer, outline);
        } finally {
            NativeSpriteSubmitScope.pop();
        }
    }

    @WrapOperation(method = "putBakedQuad", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/MovingBlockFeatureRenderer;getVertexBuilder(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"))
    private VertexConsumer lumenfx$routeMovingQuad(MovingBlockFeatureRenderer instance, RenderType type,
            Operation<VertexConsumer> original, @Local(argsOnly = true) BakedQuad quad) {
        Object submit = NativeSpriteSubmitScope.current();
        return original.call(instance, NativeSpriteSurfaceContext.renderTypeFor(
                submit, type, quad.materialInfo().sprite()));
    }
}
