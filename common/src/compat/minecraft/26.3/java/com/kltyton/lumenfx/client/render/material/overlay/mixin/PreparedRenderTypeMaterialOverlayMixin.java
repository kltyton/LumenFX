package com.kltyton.lumenfx.client.render.material.overlay.mixin;

import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayAccess;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayPipelines;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Both regular and OIT draws bind their transforms here before submitting indexed geometry. */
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

    @Inject(
            method = "draw(Lnet/minecraft/client/renderer/StagedVertexBuffer$ExecuteInfo;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;)V",
            at = @At(value = "INVOKE",
                    target = "Lcom/mojang/renderpearl/api/commands/RenderPass;setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V",
                    shift = At.Shift.AFTER),
            require = 1, allow = 1)
    private void lumenfx$bindOverlayUniform(StagedVertexBuffer.ExecuteInfo info, RenderPass pass,
            RenderPipeline pipeline, CallbackInfo ci) {
        GpuBufferSlice overlay = this.lumenfx$overlayUniform;
        if (overlay != null) {
            pass.setUniform(MaterialSlotOverlayPipelines.UNIFORM_BLOCK_NAME, overlay);
        }
    }
}
