package com.kltyton.lumenfx.client.render.material.overlay.mixin;

import com.kltyton.lumenfx.client.compat.iris.IrisParticleRenderScope;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayAccess;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayPipelines;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.IndexType;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.RenderPass;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Binds the uploaded {@code LumenMaterialOverlay} uniform buffer slice on the active Blaze3D
 * {@link RenderPass} (both OpenGL and Vulkan) whenever a LumenFX overlay {@link PreparedRenderType} draws.
 */
@Mixin(PreparedRenderType.class)
abstract class PreparedRenderTypeMaterialOverlayMixin implements MaterialSlotOverlayAccess {
    @Unique
    private @Nullable GpuBufferSlice lumenfx$overlayUniform;

    @Override
    public @Nullable GpuBufferSlice lumenfx$getOverlayUniform() {
        return this.lumenfx$overlayUniform;
    }

    @Override
    public void lumenfx$setOverlayUniform(@Nullable GpuBufferSlice slice) {
        this.lumenfx$overlayUniform = slice;
    }

    // The translucent overlay adds color without writing depth. The underlying model supplies
    // the shadow caster. Iris cannot substitute an entity shader for this custom uniform layout.
    @WrapMethod(method = "drawFromBuffer(Lcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/IndexType;III)V")
    private void lumenfx$drawColorOverlay(GpuBuffer vertices, GpuBuffer indices, IndexType type,
                                           int first, int count, int base, Operation<Void> original) {
        if (lumenfx$overlayUniform == null) {
            original.call(vertices, indices, type, first, count, base);
        } else if (!IrisParticleRenderScope.isShadowPass()) {
            IrisParticleRenderScope.withParticlePrograms(() ->
                    original.call(vertices, indices, type, first, count, base));
        }
    }

    @WrapOperation(
            method = "drawFromBuffer(Lcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/buffers/GpuBuffer;Lcom/mojang/blaze3d/IndexType;III)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/systems/RenderPass;setUniform(Ljava/lang/String;Lcom/mojang/blaze3d/buffers/GpuBufferSlice;)V"))
    private void lumenfx$bindOverlayUniform(
            RenderPass pass, String name, GpuBufferSlice slice, Operation<Void> original) {
        original.call(pass, name, slice);
        GpuBufferSlice overlay = this.lumenfx$overlayUniform;
        if (overlay != null) {
            pass.setUniform(MaterialSlotOverlayPipelines.UNIFORM_BLOCK_NAME, overlay);
        }
    }
}
