package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.MovingBlockFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Carries the current entity to each deferred draw, including translucent and outline submissions. */
@Mixin({ItemFeatureRenderer.Submit.class, BlockModelFeatureRenderer.Submit.class, MovingBlockFeatureRenderer.Submit.class})
abstract class SpriteSubmitConstructedMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void lumenfx$captureSpriteSubmit(CallbackInfo ci) {
        NativeSpriteSurfaceContext.captureSubmit(this);
    }
}
