package com.kltyton.lumenfx.client.surface.adapter.mixin.sprite;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteRenderTypeAdapter;

import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Carries per-sprite context from the prepared RenderType into its eventual draw. */
@Mixin(RenderType.class)
abstract class SpriteRenderTypeAccessMixin {
    @Inject(method = "prepare", at = @At("RETURN"))
    private void lumenfx$associatePreparedSprite(CallbackInfoReturnable<PreparedRenderType> cir) {
        NativeSpriteSurfaceContext.Draw draw = NativeSpriteRenderTypeAdapter.drawFor((RenderType)(Object)this);
        if (draw != null) {
            NativeSpriteRenderTypeAdapter.associate(cir.getReturnValue(), draw);
        }
    }
}
