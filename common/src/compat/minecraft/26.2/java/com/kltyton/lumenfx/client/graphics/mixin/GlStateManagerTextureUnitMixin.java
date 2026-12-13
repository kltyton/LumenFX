package com.kltyton.lumenfx.client.graphics.mixin;

import com.kltyton.lumenfx.client.graphics.GlExtendedTextureUnitState;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Extends MC 26.2 {@link GlStateManager} 2D texture-binding tracking past the hardcoded 12-entry
 * {@code TEXTURES} array so pipelines binding 13+ combined texel-buffer and sampler units render
 * cleanly on OpenGL without throwing {@link ArrayIndexOutOfBoundsException}.
 */
@Mixin(GlStateManager.class)
abstract class GlStateManagerTextureUnitMixin {
    @Shadow
    private static int activeTexture;

    @Shadow
    @Final
    private static GlStateManager.TextureState[] TEXTURES;

    @Inject(method = "_activeTexture(I)V", at = @At("TAIL"))
    private static void lumenfx$trackActiveTextureUnit(int texture, CallbackInfo ci) {
        GlExtendedTextureUnitState.INSTANCE.onActiveTexture(activeTexture, TEXTURES.length);
    }

    @WrapMethod(method = "_bindTexture(I)V")
    private static void lumenfx$bindExtendedTextureUnit(int texture, Operation<Void> original) {
        if (activeTexture >= TEXTURES.length) {
            RenderSystem.assertOnRenderThread();
            GlExtendedTextureUnitState.INSTANCE.bindTextureIfExtended(activeTexture, TEXTURES.length, texture);
            return;
        }
        original.call(texture);
    }

    @Inject(method = "_deleteTexture(I)V", at = @At("TAIL"))
    private static void lumenfx$invalidateExtendedTextureUnits(int texture, CallbackInfo ci) {
        GlExtendedTextureUnitState.INSTANCE.onDeleteTexture(texture);
    }
}
