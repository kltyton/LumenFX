package com.kltyton.lumenfx.client.surface.compositor;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.jspecify.annotations.Nullable;

/** TextureManager and Iris PBR handle for slot-owned composited LabPBR texture outputs. */
public final class DynamicSurfaceAlbedoTexture extends AbstractTexture {
    private final NonOwningSurfaceTexture normalProxy = new NonOwningSurfaceTexture();
    private final NonOwningSurfaceTexture specularProxy = new NonOwningSurfaceTexture();

    public void attach(@Nullable GpuTexture albedo, @Nullable GpuTextureView albedoView,
            @Nullable GpuTexture normal, @Nullable GpuTextureView normalView,
            @Nullable GpuTexture specular, @Nullable GpuTextureView specularView,
            boolean crispPixelAlbedo) {
        this.texture = albedo;
        this.textureView = albedoView;
        normalProxy.attach(normal, normalView);
        specularProxy.attach(specular, specularView);
        normalProxy.setFiltering(true);
        specularProxy.setFiltering(false);
        setFiltering(crispPixelAlbedo);
    }

    public void attach(int albedoId, int normalId, int specularId) {
        if (albedoId == 0) {
            this.texture = null;
            this.textureView = null;
            normalProxy.attach(null, null);
            specularProxy.attach(null, null);
        }
    }

    public void setFiltering(boolean crispPixelAlbedo) {
        FilterMode mode = crispPixelAlbedo ? FilterMode.NEAREST : FilterMode.LINEAR;
        this.sampler = RenderSystem.getSamplerCache().getSampler(
                AddressMode.REPEAT, AddressMode.REPEAT, mode, mode, !crispPixelAlbedo);
    }

    public NonOwningSurfaceTexture normalProxy() { return normalProxy; }
    public NonOwningSurfaceTexture specularProxy() { return specularProxy; }
    public boolean isAttached() { return this.texture != null && this.textureView != null; }

    @Override public void close() {
        this.texture = null;
        this.textureView = null;
        normalProxy.attach(null, null);
        specularProxy.attach(null, null);
    }
}
