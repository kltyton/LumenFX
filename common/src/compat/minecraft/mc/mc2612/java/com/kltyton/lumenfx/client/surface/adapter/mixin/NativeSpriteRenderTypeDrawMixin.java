package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteRenderTypeAdapter;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext.Draw;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;

/** Keeps sprite identity alive from the split RenderType through its real deferred draw. */
@Mixin(RenderType.class)
abstract class NativeSpriteRenderTypeDrawMixin {
    @WrapMethod(method = "draw")
    private void lumenfx$scopeSpriteDraw(MeshData mesh, Operation<Void> original) {
        Draw draw = NativeSpriteRenderTypeAdapter.drawFor((RenderType) (Object) this);
        if (draw == null) {
            original.call(mesh);
            return;
        }
        NativeSpriteSurfaceContext.push(draw);
        try {
            original.call(mesh);
        } finally {
            NativeSpriteSurfaceContext.pop();
        }
    }
}
