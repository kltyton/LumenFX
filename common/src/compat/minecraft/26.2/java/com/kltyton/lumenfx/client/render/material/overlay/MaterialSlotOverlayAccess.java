package com.kltyton.lumenfx.client.render.material.overlay;

import com.kltyton.lumenfx.api.client.material.MaterialSlotOverlayState;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import org.jspecify.annotations.Nullable;

/** Internal bridge implemented via Mixin on MC 26.2 {@code RenderType} and {@code PreparedRenderType}. */
public interface MaterialSlotOverlayAccess {
    default @Nullable MaterialSlotOverlayState lumenfx$getOverlayState() {
        return null;
    }

    default void lumenfx$setOverlayState(@Nullable MaterialSlotOverlayState state) {
    }

    default @Nullable GpuBufferSlice lumenfx$getOverlayUniform() {
        return null;
    }

    default void lumenfx$setOverlayUniform(@Nullable GpuBufferSlice slice) {
    }
}
