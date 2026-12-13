package com.kltyton.lumenfx.client.graphics.mixin;

import com.kltyton.lumenfx.client.graphics.GlExtendedTextureUnitState;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL33C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Extends MC 26.3 RenderPearl's 12-entry OpenGL texture-unit cache without referencing its
 * package-private {@code TextureState} type. Overflow units use the same uncached GL bind path.
 */
@Mixin(GlStateManager.class)
abstract class GlStateManagerTextureUnitMixin {
    @Shadow
    private static int activeTexture;

    @Inject(method = "_activeTexture(I)V", at = @At("TAIL"))
    private static void lumenfx$trackActiveTextureUnit(int texture, CallbackInfo ci) {
        GlExtendedTextureUnitState.INSTANCE.onActiveTexture(
                activeTexture, GlExtendedTextureUnitState.DEFAULT_BASE_UNIT_COUNT);
    }

    @WrapMethod(method = "_bindTexture(I)V")
    private static void lumenfx$bindExtendedTextureUnit(int texture, Operation<Void> original) {
        int baseUnitCount = GlExtendedTextureUnitState.DEFAULT_BASE_UNIT_COUNT;
        if (activeTexture >= baseUnitCount) {
            RenderSystem.assertOnRenderThread();
            GlExtendedTextureUnitState.INSTANCE.bindTextureIfExtended(activeTexture, baseUnitCount, texture);
            return;
        }
        original.call(texture);
    }

    @Inject(method = "_deleteTexture(I)V", at = @At("TAIL"))
    private static void lumenfx$invalidateExtendedTextureUnits(int texture, CallbackInfo ci) {
        GlExtendedTextureUnitState.INSTANCE.onDeleteTexture(texture);
    }
}
