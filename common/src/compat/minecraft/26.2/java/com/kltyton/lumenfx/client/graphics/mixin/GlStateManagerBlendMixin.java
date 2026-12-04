package com.kltyton.lumenfx.client.graphics.mixin;

import com.kltyton.lumenfx.client.graphics.GlBooleanStateAccess;
import com.kltyton.lumenfx.client.graphics.GlIndexedBlendState;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.opengl.GlStateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps MC 26.2 {@link GlStateManager} per-attachment blend enable, factor, and equation calls coherent
 * across MRT pipelines, single-target pipelines, and Iris blend overrides without cancelling upstream hooks.
 */
@Mixin(GlStateManager.class)
abstract class GlStateManagerBlendMixin {
    @WrapOperation(method = "_enableBlend(I)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/opengl/GlStateManager$BooleanState;enable()V"))
    private static void lumenfx$enableBlendIndexed(@Coerce Object booleanState, Operation<Void> original,
                                                   @Local(argsOnly = true) int index) {
        GlIndexedBlendState.INSTANCE.runBlendToggle(index, true, (GlBooleanStateAccess) booleanState,
                () -> original.call(booleanState));
    }

    @WrapOperation(method = "_disableBlend(I)V", at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/opengl/GlStateManager$BooleanState;disable()V"))
    private static void lumenfx$disableBlendIndexed(@Coerce Object booleanState, Operation<Void> original,
                                                    @Local(argsOnly = true) int index) {
        GlIndexedBlendState.INSTANCE.runBlendToggle(index, false, (GlBooleanStateAccess) booleanState,
                () -> original.call(booleanState));
    }

    @WrapOperation(method = "glBlendFuncSeparate(IIII)V", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL33C;glBlendFuncSeparate(IIII)V"))
    private static void lumenfx$dispatchBlendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                                                          Operation<Void> original) {
        GlIndexedBlendState.INSTANCE.onGlBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    @Inject(method = "_blendFuncSeparate(IIII)V", at = @At("TAIL"))
    private static void lumenfx$ensureBlendFuncCoherent(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                                                        CallbackInfo ci) {
        GlIndexedBlendState.INSTANCE.ensureBlendFuncCoherent(srcRgb, dstRgb, srcAlpha, dstAlpha);
    }

    @WrapOperation(method = "glBlendEquationSeparate(II)V", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL33C;glBlendEquationSeparate(II)V"))
    private static void lumenfx$dispatchBlendEquationSeparate(int modeRgb, int modeAlpha, Operation<Void> original) {
        GlIndexedBlendState.INSTANCE.onGlBlendEquationSeparate(modeRgb, modeAlpha);
    }

    @Inject(method = "_blendEquationSeparate(II)V", at = @At("TAIL"))
    private static void lumenfx$ensureBlendEquationCoherent(int modeRgb, int modeAlpha, CallbackInfo ci) {
        GlIndexedBlendState.INSTANCE.ensureBlendEquationCoherent(modeRgb, modeAlpha);
    }
}
