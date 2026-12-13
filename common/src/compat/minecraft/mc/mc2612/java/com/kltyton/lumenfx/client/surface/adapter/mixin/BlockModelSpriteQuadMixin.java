package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeBlockSpriteRenderContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.feature.BlockFeatureRenderer;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Routes each block-model quad by its material sprite before that quad is emitted. */
@Mixin(BlockFeatureRenderer.class)
abstract class BlockModelSpriteQuadMixin {
    @WrapOperation(method = "renderBlockModelSubmits", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/BlockFeatureRenderer;putPartQuads(Lnet/minecraft/client/renderer/block/dispatch/BlockStateModelPart;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/QuadInstance;[ILcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private void lumenfx$scopeBlockSpriteSubmit(BlockStateModelPart part, PoseStack.Pose pose,
            QuadInstance quadInstance, int[] tints, VertexConsumer consumer, VertexConsumer outlineConsumer,
            Operation<Void> original, @Local(argsOnly = true) MultiBufferSource.BufferSource buffers,
            @Local(argsOnly = true) OutlineBufferSource outlines,
            @Local SubmitNodeStorage.BlockModelSubmit submit) {
        NativeBlockSpriteRenderContext.push(submit, buffers, outlines);
        try {
            original.call(part, pose, quadInstance, tints, consumer, outlineConsumer);
        } finally {
            NativeBlockSpriteRenderContext.pop();
        }
    }

    @WrapOperation(method = "putPartQuads", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/BlockFeatureRenderer;putQuad(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/resources/model/geometry/BakedQuad;Lcom/mojang/blaze3d/vertex/QuadInstance;[ILcom/mojang/blaze3d/vertex/VertexConsumer;Lcom/mojang/blaze3d/vertex/VertexConsumer;)V"))
    private static void lumenfx$routeBlockSpriteQuad(PoseStack.Pose pose, BakedQuad quad,
            QuadInstance quadInstance, int[] tints, VertexConsumer consumer, VertexConsumer outlineConsumer,
            Operation<Void> original) {
        original.call(pose, quad, quadInstance, tints,
                NativeBlockSpriteRenderContext.route(quad, consumer, false),
                outlineConsumer == null ? null : NativeBlockSpriteRenderContext.route(quad, outlineConsumer, true));
    }
}
