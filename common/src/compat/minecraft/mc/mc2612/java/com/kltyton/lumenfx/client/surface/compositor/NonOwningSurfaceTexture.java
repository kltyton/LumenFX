package com.kltyton.lumenfx.client.surface.compositor;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.jspecify.annotations.Nullable;

/** Non-owning PBR proxy for GPU textures whose lifecycle belongs to the surface slot. */
public final class NonOwningSurfaceTexture extends AbstractTexture {
    public NonOwningSurfaceTexture() {
        setFiltering(true);
    }

    public void attach(@Nullable GpuTexture texture, @Nullable GpuTextureView view) {
        this.texture = texture;
        this.textureView = view;
    }

    public void setFiltering(boolean linear) {
        FilterMode mode = linear ? FilterMode.LINEAR : FilterMode.NEAREST;
        this.sampler = RenderSystem.getSamplerCache().getSampler(
                AddressMode.REPEAT, AddressMode.REPEAT, mode, mode, linear);
    }

    @Override public void close() { }
}
