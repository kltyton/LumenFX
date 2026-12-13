package com.kltyton.lumenfx.client.graphics.mixin;

import com.kltyton.lumenfx.client.graphics.GlExtendedTextureUnitState;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.opengl.GlCommandEncoder;
import com.mojang.blaze3d.opengl.GlRenderPass;
import java.util.Collection;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Restores {@code GL_TEXTURE0} via {@code GlStateManager._activeTexture} whenever
 * {@link GlCommandEncoder#trySetup} exits (normally or exceptionally) with an active texture unit
 * beyond the host {@code GlStateManager.TEXTURES} array, keeping Blaze3D's active-unit cache and
 * native {@code GL_ACTIVE_TEXTURE} safe for subsequent vanilla and third-party mod calls.
 */
@Mixin(GlCommandEncoder.class)
abstract class GlCommandEncoderTextureUnitMixin {
    @WrapMethod(method = "trySetup")
    private boolean lumenfx$restoreActiveTextureUnitAfterSetup(
            GlRenderPass pass, Collection<String> dirtyUniforms, Operation<Boolean> original) {
        try {
            return original.call(pass, dirtyUniforms);
        } finally {
            GlExtendedTextureUnitState.INSTANCE.restoreUnit0IfExtended();
        }
    }
}
