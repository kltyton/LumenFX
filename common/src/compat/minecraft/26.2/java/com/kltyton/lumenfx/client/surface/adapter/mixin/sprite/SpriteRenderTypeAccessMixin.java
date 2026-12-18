package com.kltyton.lumenfx.client.surface.adapter.mixin.sprite;

import com.kltyton.lumenfx.client.surface.adapter.sprite.SpriteDrawAccess;
import com.kltyton.lumenfx.client.surface.adapter.sprite.SpriteDrawAccess.Binding;

import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Carries per-sprite context from the prepared RenderType into its eventual draw. */
@Mixin(RenderType.class)
abstract class SpriteRenderTypeAccessMixin implements SpriteDrawAccess {
    @Unique
    private volatile @Nullable Binding lumenfx$spriteBinding;

    @Override
    public void lumenfx$bindSprite(Binding binding) {
        lumenfx$spriteBinding = binding;
    }

    @Inject(method = "prepare", at = @At("RETURN"))
    private void lumenfx$associatePreparedSprite(CallbackInfoReturnable<PreparedRenderType> cir) {
        Binding binding = lumenfx$spriteBinding;
        if (binding != null && cir.getReturnValue() != null) {
            ((SpriteDrawAccess) (Object) cir.getReturnValue()).lumenfx$bindSprite(binding);
        }
    }
}
