package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.LegacyModelSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Scopes top-level ModelPart capture to the actual vanilla base-model draw call. */
@Mixin(LivingEntityRenderer.class)
abstract class LivingEntityModelDrawCaptureMixin {
    @WrapOperation(method = "render(Lnet/minecraft/world/entity/LivingEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/model/EntityModel;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;IIFFFF)V"))
    private void lumenfx$scopeBaseModelDraw(EntityModel<?> model, PoseStack pose, VertexConsumer consumer,
            int light, int overlay, float red, float green, float blue, float alpha, Operation<Void> original) {
        LegacyModelSurfaceContext.ModelDrawScope scope = LegacyModelSurfaceContext.beginModelDraw(model);
        try {
            original.call(model, pose, consumer, light, overlay, red, green, blue, alpha);
        } finally {
            LegacyModelSurfaceContext.endModelDraw(scope);
        }
    }
}
