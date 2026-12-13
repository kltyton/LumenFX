package com.kltyton.lumenfx.client.render.material.overlay.mixin;

import com.kltyton.lumenfx.api.client.material.MaterialSlotOverlayState;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayAccess;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayRegistry;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Carries the evaluated {@link MaterialSlotOverlayState} on LumenFX overlay {@link RenderType}
 * instances and uploads the corresponding GPU uniform slice during {@link RenderType#prepare()}.
 */
@Mixin(RenderType.class)
abstract class RenderTypeMaterialOverlayMixin implements MaterialSlotOverlayAccess {
    @Unique
    private @Nullable MaterialSlotOverlayState lumenfx$overlayState;

    @Override
    public @Nullable MaterialSlotOverlayState lumenfx$getOverlayState() {
        return this.lumenfx$overlayState;
    }

    @Override
    public void lumenfx$setOverlayState(@Nullable MaterialSlotOverlayState state) {
        this.lumenfx$overlayState = state;
    }

    @Inject(method = "prepare", at = @At("RETURN"))
    private void lumenfx$attachOverlayUniform(CallbackInfoReturnable<PreparedRenderType> cir) {
        MaterialSlotOverlayState state = this.lumenfx$overlayState;
        if (state == null) {
            return;
        }
        PreparedRenderType prepared = cir.getReturnValue();
        if (prepared != null) {
            GpuBufferSlice slice = MaterialSlotOverlayRegistry.uploadUniform(state);
            ((MaterialSlotOverlayAccess) (Object) prepared).lumenfx$setOverlayUniform(slice);
        }
    }
}
