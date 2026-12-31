package com.kltyton.lumenfx.client.surface.compositor;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.jspecify.annotations.Nullable;

/**
 * Non-owning {@link AbstractTexture} proxy exposing a pooled GPU normal or specular texture to
 * Iris's {@code PBRTextureHolder}.
 *
 * <p>Iris's {@code PBRTextureManager.closeHolder()} invokes {@link #close()} on held normal and
 * specular textures whenever shaders reload or clear. Overriding {@link #close()} as a no-op
 * ensures Iris never destroys GPU textures whose lifecycle is owned by {@link DynamicSurfaceSlot}.</p>
 */
public final class NonOwningSurfaceTexture extends AbstractTexture {
    public NonOwningSurfaceTexture() {
        this.sampler = RenderSystem.getSamplerCache()
                .getSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.LINEAR, FilterMode.LINEAR, true);
    }

    public void attach(@Nullable GpuTexture gpuTexture, @Nullable GpuTextureView view) {
        this.texture = gpuTexture;
        this.textureView = view;
    }

    public boolean isAttached() {
        return texture != null && !texture.isClosed() && textureView != null && !textureView.isClosed();
    }

    @Override
    public void close() {
        // Intentionally non-owning: DynamicSurfaceSlot manages GPU texture destruction.
    }
}
