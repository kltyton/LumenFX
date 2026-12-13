package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.kltyton.lumenfx.client.surface.adapter.sprite.LegacySpriteSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.minecraft.client.renderer.ShaderInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Brackets legacy Oculus draws using Forge's SRG name for ShaderInstance.apply(). */
@Mixin(value = ExtendedShader.class, remap = false)
abstract class IrisExtendedShaderSurfaceDrawMixin {
    @Inject(method = "m_173363_()V", at = @At("TAIL"), remap = false)
    private void lumenfx$bindEntitySurface(CallbackInfo ci) {
        int programId = ((ShaderInstance) (Object) this).getId();
        var sprite = LegacySpriteSurfaceContext.current();
        if (sprite == null) IrisEntitySurfaceProgram.beginDraw(programId);
        else IrisEntitySurfaceProgram.beginSpriteDraw(programId, sprite.entityId(), sprite.baseTextureId(),
                sprite.u0(), sprite.v0(), sprite.u1() - sprite.u0(), sprite.v1() - sprite.v0());
    }
}

@Mixin(BufferUploader.class)
abstract class IrisBufferUploaderSurfaceDrawMixin {
    @WrapMethod(method = "drawWithShader")
    private static void lumenfx$restoreEntitySurface(BufferBuilder.RenderedBuffer buffer,
            Operation<Void> original) {
        try { original.call(buffer); }
        finally { IrisEntitySurfaceProgram.endDraw(); }
    }
}
