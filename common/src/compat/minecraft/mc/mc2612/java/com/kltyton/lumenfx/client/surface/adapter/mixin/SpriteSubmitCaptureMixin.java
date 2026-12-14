package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import java.util.List;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import net.minecraft.client.renderer.rendertype.RenderType;

/** Binds the live entity identity to 26.1.2's immutable deferred submit records. */
@Mixin(SubmitNodeCollection.class)
abstract class SpriteSubmitCaptureMixin {
    @WrapOperation(method = "submitItem", at = @At(value = "NEW",
            target = "Lnet/minecraft/client/renderer/SubmitNodeStorage$ItemSubmit;"))
    private SubmitNodeStorage.ItemSubmit lumenfx$captureItem(PoseStack.Pose pose, ItemDisplayContext context,
            int light, int overlay, int outline, int[] tints, List<BakedQuad> quads,
            ItemStackRenderState.FoilType foil, Operation<SubmitNodeStorage.ItemSubmit> original) {
        SubmitNodeStorage.ItemSubmit submit = original.call(pose, context, light, overlay, outline, tints, quads, foil);
        NativeSpriteSurfaceContext.captureSubmit(submit);
        return submit;
    }

    @WrapOperation(method = "submitBlockModel", at = @At(value = "NEW",
            target = "Lnet/minecraft/client/renderer/SubmitNodeStorage$BlockModelSubmit;"))
    private SubmitNodeStorage.BlockModelSubmit lumenfx$captureBlockModel(PoseStack.Pose pose,
            RenderType type, List<BlockStateModelPart> parts,
            int[] tints, int light, int overlay, int outline,
            Operation<SubmitNodeStorage.BlockModelSubmit> original) {
        SubmitNodeStorage.BlockModelSubmit submit = original.call(pose, type, parts, tints, light, overlay, outline);
        NativeSpriteSurfaceContext.captureSubmit(submit);
        return submit;
    }

    @WrapOperation(method = "submitMovingBlock", at = @At(value = "NEW",
            target = "Lnet/minecraft/client/renderer/SubmitNodeStorage$MovingBlockSubmit;"))
    private SubmitNodeStorage.MovingBlockSubmit lumenfx$captureMovingBlock(Matrix4fc pose,
            MovingBlockRenderState state, Operation<SubmitNodeStorage.MovingBlockSubmit> original) {
        SubmitNodeStorage.MovingBlockSubmit submit = original.call(pose, state);
        NativeSpriteSurfaceContext.captureSubmit(submit);
        return submit;
    }
}
