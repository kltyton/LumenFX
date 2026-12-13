package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.LegacyModelSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;

/** Captures real outer ModelPart roots while preserving the original animated draw call. */
@Mixin(ModelPart.class)
abstract class ModelPartSurfaceCaptureMixin {
    @WrapMethod(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;II)V")
    private void lumenfx$captureModelPartRoot(PoseStack pose, VertexConsumer consumer, int light, int overlay,
            Operation<Void> original) {
        LegacyModelSurfaceContext.enterPart((ModelPart)(Object)this);
        try {
            original.call(pose, consumer, light, overlay);
        } finally {
            LegacyModelSurfaceContext.exitPart();
        }
    }

    @WrapMethod(method = "render(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;IIFFFF)V")
    private void lumenfx$captureColoredModelPartRoot(PoseStack pose, VertexConsumer consumer, int light, int overlay,
            float red, float green, float blue, float alpha, Operation<Void> original) {
        LegacyModelSurfaceContext.enterPart((ModelPart)(Object)this);
        try {
            original.call(pose, consumer, light, overlay, red, green, blue, alpha);
        } finally {
            LegacyModelSurfaceContext.exitPart();
        }
    }
}
