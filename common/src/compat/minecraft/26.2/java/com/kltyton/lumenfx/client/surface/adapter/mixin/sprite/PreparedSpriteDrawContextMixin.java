package com.kltyton.lumenfx.client.surface.adapter.mixin.sprite;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteRenderTypeAdapter;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;

/** Restores per-sprite entity identity only while deferred atlas geometry is actually drawn. */
@Mixin(PreparedRenderType.class)
abstract class PreparedSpriteDrawContextMixin {
    @WrapMethod(method = "drawFromBuffer(Lnet/minecraft/client/renderer/StagedVertexBuffer$ExecuteInfo;)V")
    private void lumenfx$withSpriteDrawContext(StagedVertexBuffer.ExecuteInfo info, Operation<Void> original) {
        NativeSpriteSurfaceContext.Draw draw = NativeSpriteRenderTypeAdapter.drawForPrepared(this);
        if (draw == null) {
            original.call(info);
            return;
        }
        NativeSpriteSurfaceContext.push(draw);
        try {
            original.call(info);
        } finally {
            NativeSpriteSurfaceContext.pop();
        }
    }
}
