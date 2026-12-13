package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.render.motion.MotionHistory;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteQuadVertexConsumer;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSubmitAccess;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.SheetedDecalTextureGenerator;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Re-resolves each model-part quad's sprite while keeping builder selection inside MotionHistory. */
@Mixin(BlockModelFeatureRenderer.class)
abstract class BlockModelSpriteQuadMixin extends RenderTypeFeatureRenderer<BlockModelFeatureRenderer.Submit> {
    @ModifyArg(method = "buildGroup", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/feature/BlockModelFeatureRenderer;putPartQuads(Lnet/minecraft/client/renderer/block/dispatch/BlockStateModelPart;Lcom/mojang/blaze3d/vertex/PoseStack$Pose;Lcom/mojang/blaze3d/vertex/QuadInstance;I[ILcom/mojang/blaze3d/vertex/VertexConsumer;)V"), index = 5)
    private VertexConsumer lumenfx$routeBlockModelQuads(VertexConsumer consumer,
            @Local BlockModelFeatureRenderer.Submit submit) {
        if (!((Object)submit instanceof NativeSpriteSubmitAccess access)
                || access.lumenfx$nativeSpriteSnapshot() == null) {
            return consumer;
        }
        return new NativeSpriteQuadVertexConsumer(consumer, submit, submit.renderType(), type -> {
            boolean active = MotionHistory.INSTANCE.beginSubmit(submit);
            try {
                VertexConsumer routed = getVertexBuilder(type);
                return submit.sheetedDecalPose() == null
                        ? routed
                        : new SheetedDecalTextureGenerator(routed, submit.sheetedDecalPose(), 1.0F);
            } finally {
                if (active) MotionHistory.INSTANCE.endSubmit();
            }
        });
    }
}
