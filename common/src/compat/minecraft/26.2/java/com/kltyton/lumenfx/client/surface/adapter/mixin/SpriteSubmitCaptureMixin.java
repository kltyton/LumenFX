package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.MovingBlockFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Captures entity identity on the concrete vanilla submits before they enter deferred render phases. */
@Mixin(SubmitNodeCollection.class)
abstract class SpriteSubmitCaptureMixin {
    @WrapOperation(method = "submitItem", at = @At(value = "NEW", target = "Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer$Submit;"))
    private ItemFeatureRenderer.Submit lumenfx$captureItem(
            PoseStack.Pose pose, ItemDisplayContext context, int light, int overlay, int outline,
            int[] tints, List<BakedQuad> quads, ItemStackRenderState.FoilType foil,
            Operation<ItemFeatureRenderer.Submit> original) {
        ItemFeatureRenderer.Submit submit = original.call(pose, context, light, overlay, outline, tints, quads, foil);
        NativeSpriteSurfaceContext.captureSubmit(submit);
        return submit;
    }

    @WrapOperation(method = "submitBlockModel", at = @At(value = "NEW", target = "Lnet/minecraft/client/renderer/feature/BlockModelFeatureRenderer$Submit;"))
    private BlockModelFeatureRenderer.Submit lumenfx$captureBlockModel(
            PoseStack.Pose pose, RenderType type, List<BlockStateModelPart> parts, int[] tints,
            int light, int overlay, int tint, PoseStack.Pose decal,
            Operation<BlockModelFeatureRenderer.Submit> original) {
        BlockModelFeatureRenderer.Submit submit = original.call(pose, type, parts, tints, light, overlay, tint, decal);
        NativeSpriteSurfaceContext.captureSubmit(submit);
        return submit;
    }

    @WrapOperation(method = "submitMovingBlock", at = @At(value = "NEW", target = "Lnet/minecraft/client/renderer/feature/MovingBlockFeatureRenderer$Submit;"))
    private MovingBlockFeatureRenderer.Submit lumenfx$captureMovingBlock(
            Matrix4fc pose, MovingBlockRenderState state, int outline,
            Operation<MovingBlockFeatureRenderer.Submit> original) {
        MovingBlockFeatureRenderer.Submit submit = original.call(pose, state, outline);
        NativeSpriteSurfaceContext.captureSubmit(submit);
        return submit;
    }
}
