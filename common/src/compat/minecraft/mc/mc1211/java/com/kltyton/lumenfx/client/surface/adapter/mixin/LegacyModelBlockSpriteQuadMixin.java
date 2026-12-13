package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.LegacySpriteRenderTypeAdapter;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Routes block-model quads without replacing the vanilla weighted brightness calculation. */
@Mixin(ModelBlockRenderer.class)
abstract class LegacyModelBlockSpriteQuadMixin {
    @WrapMethod(method = "putQuadData")
    private void lumenfx$routeWeightedQuad(BlockAndTintGetter level, BlockState state, BlockPos pos,
            VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad,
            float red, float green, float blue, float shade, int light0, int light1,
            int light2, int light3, int overlay, Operation<Void> original) {
        original.call(level, state, pos, LegacySpriteRenderTypeAdapter.routeConsumer(consumer, quad), pose,
                quad, red, green, blue, shade, light0, light1, light2, light3, overlay);
    }

    @WrapOperation(method = "renderQuadList", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFII)V"))
    private static void lumenfx$routeFlatQuad(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad,
            float red, float green, float blue, float alpha, int light, int overlay, Operation<Void> original) {
        original.call(LegacySpriteRenderTypeAdapter.routeConsumer(consumer, quad), pose, quad,
                red, green, blue, alpha, light, overlay);
    }
}
