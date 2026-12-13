package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.LegacySpriteRenderTypeAdapter;
import com.kltyton.lumenfx.client.surface.adapter.sprite.LegacySpriteSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;

/** Keeps the routed sprite identity active while the shared batch reaches the real GPU draw. */
@Mixin(MultiBufferSource.BufferSource.class)
abstract class LegacyBufferSourceDrawMixin {
    @WrapMethod(method = "endBatch(Lnet/minecraft/client/renderer/RenderType;)V")
    private void lumenfx$scopeSpriteBatch(RenderType renderType, Operation<Void> original) {
        var draw = LegacySpriteRenderTypeAdapter.drawFor(renderType);
        if (draw == null) {
            original.call(renderType);
            return;
        }
        LegacySpriteSurfaceContext.push(draw);
        try {
            original.call(renderType);
        } finally {
            LegacySpriteSurfaceContext.pop();
        }
    }
}
