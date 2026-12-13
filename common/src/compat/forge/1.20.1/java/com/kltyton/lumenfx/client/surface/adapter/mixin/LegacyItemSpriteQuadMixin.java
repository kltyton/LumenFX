package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.LegacySpriteRenderTypeAdapter;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Routes Forge's legacy item quad call while preserving its alpha and existing-color flags. */
@Mixin(ItemRenderer.class)
abstract class LegacyItemSpriteQuadMixin {
    @WrapOperation(method = "renderQuadList", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/vertex/VertexConsumer;putBulkData(Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lnet/minecraft/client/renderer/block/model/BakedQuad;FFFFIIZ)V"))
    private static void lumenfx$routeQuad(VertexConsumer consumer, PoseStack.Pose pose, BakedQuad quad,
            float red, float green, float blue, float alpha, int light, int overlay, boolean readExistingColor,
            Operation<Void> original) {
        original.call(LegacySpriteRenderTypeAdapter.routeConsumer(consumer, quad), pose, quad,
                red, green, blue, alpha, light, overlay, readExistingColor);
    }
}
