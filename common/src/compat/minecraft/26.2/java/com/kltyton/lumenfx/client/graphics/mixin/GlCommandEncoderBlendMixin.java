package com.kltyton.lumenfx.client.graphics.mixin;

import com.kltyton.lumenfx.client.graphics.GlIndexedBlendState;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.opengl.GlCommandEncoder;
import com.mojang.blaze3d.pipeline.ColorTargetState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Scopes MC 26.2 {@link GlCommandEncoder#applyPipelineState} multi-attachment blend transitions
 * to per-attachment indexed OpenGL calls so auxiliary attachments cannot disable or overwrite attachment 0.
 *
 * <p>Uses priority 1100 so {@code GlDualSourceBlendMixin} (priority 1000) resolves dual-source factors
 * before indexed dispatch executes.</p>
 */
@Mixin(value = GlCommandEncoder.class, priority = 1100)
abstract class GlCommandEncoderBlendMixin {
    @WrapOperation(method = "applyPipelineState", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/opengl/GlStateManager;_enableBlend(I)V"))
    private void lumenfx$scopedEnableBlend(int index, Operation<Void> original,
                                           @Local ColorTargetState[] colorTargetStates) {
        if (colorTargetStates.length <= 1) {
            original.call(index);
            return;
        }
        boolean previous = GlIndexedBlendState.INSTANCE.enterMultiTargetApply();
        try {
            original.call(index);
        } finally {
            GlIndexedBlendState.INSTANCE.exitMultiTargetApply(previous);
        }
    }

    @WrapOperation(method = "applyPipelineState", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/opengl/GlStateManager;_disableBlend(I)V"))
    private void lumenfx$scopedDisableBlend(int index, Operation<Void> original,
                                            @Local ColorTargetState[] colorTargetStates) {
        if (colorTargetStates.length <= 1) {
            original.call(index);
            return;
        }
        boolean previous = GlIndexedBlendState.INSTANCE.enterMultiTargetApply();
        try {
            original.call(index);
        } finally {
            GlIndexedBlendState.INSTANCE.exitMultiTargetApply(previous);
        }
    }

    @WrapOperation(method = "applyPipelineState", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/opengl/GlStateManager;_blendFuncSeparate(IIII)V"))
    private void lumenfx$scopedBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                                                 Operation<Void> original,
                                                 @Local ColorTargetState[] colorTargetStates,
                                                 @Local int attachmentIndex) {
        if (colorTargetStates.length <= 1) {
            original.call(srcRgb, dstRgb, srcAlpha, dstAlpha);
            return;
        }
        if (attachmentIndex == 0) {
            int previous = GlIndexedBlendState.INSTANCE.enterIndexedFunc(0);
            try {
                original.call(srcRgb, dstRgb, srcAlpha, dstAlpha);
            } finally {
                GlIndexedBlendState.INSTANCE.exitIndexedFunc(previous);
            }
            return;
        }
        GlIndexedBlendState.INSTANCE.blendFuncSeparateIndexed(attachmentIndex, srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    @WrapOperation(method = "applyPipelineState", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/opengl/GlStateManager;_blendEquationSeparate(II)V"))
    private void lumenfx$scopedBlendEquationSeparate(int modeRgb, int modeAlpha,
                                                     Operation<Void> original,
                                                     @Local ColorTargetState[] colorTargetStates,
                                                     @Local int attachmentIndex) {
        if (colorTargetStates.length <= 1) {
            original.call(modeRgb, modeAlpha);
            return;
        }
        if (attachmentIndex == 0) {
            int previous = GlIndexedBlendState.INSTANCE.enterIndexedEquation(0);
            try {
                original.call(modeRgb, modeAlpha);
            } finally {
                GlIndexedBlendState.INSTANCE.exitIndexedEquation(previous);
            }
            return;
        }
        GlIndexedBlendState.INSTANCE.blendEquationSeparateIndexed(attachmentIndex, modeRgb, modeAlpha);
    }
}
