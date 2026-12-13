package com.kltyton.lumenfx.client.surface.compositor;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.AddressMode;
import com.mojang.blaze3d.textures.FilterMode;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.jspecify.annotations.Nullable;

/**
 * Custom {@link AbstractTexture} subclass representing a pooled dynamic entity PBR albedo output.
 *
 * <p>Because it is a distinct {@link AbstractTexture} subclass registered with Iris's public
 * {@code PBRTextureLoaderRegistry}, Iris automatically tracks its GL ID via {@code TextureTracker}
 * and binds the paired {@link #normalProxy()} and {@link #specularProxy()} to shaderpack
 * {@code normals} and {@code specular} samplers without any shaderpack GLSL modification.</p>
 */
public final class DynamicSurfaceAlbedoTexture extends AbstractTexture {
    private final NonOwningSurfaceTexture normalProxy = new NonOwningSurfaceTexture();
    private final NonOwningSurfaceTexture specularProxy = new NonOwningSurfaceTexture();

    public DynamicSurfaceAlbedoTexture() {
        setFiltering(false);
    }

    public void attach(
            @Nullable GpuTexture albedo,
            @Nullable GpuTextureView albedoView,
            @Nullable GpuTexture normal,
            @Nullable GpuTextureView normalView,
            @Nullable GpuTexture specular,
            @Nullable GpuTextureView specularView,
            boolean crispPixelAlbedo) {
        this.texture = albedo;
        this.textureView = albedoView;
        this.normalProxy.attach(normal, normalView);
        this.specularProxy.attach(specular, specularView);
        setFiltering(crispPixelAlbedo);
    }

    public void setFiltering(boolean crispPixelAlbedo) {
        // Preserve exact vanilla entity pixel-art & alpha-cutout sharpness for ALL resolutions
        // (64px..1024px+): NEAREST min/mag with no un-premultiplied mipmap bleed on cutout edges.
        if (crispPixelAlbedo) {
            this.sampler = RenderSystem.getSamplerCache()
                    .getSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.NEAREST, FilterMode.NEAREST, false);
        } else {
            this.sampler = RenderSystem.getSamplerCache()
                    .getSampler(AddressMode.REPEAT, AddressMode.REPEAT, FilterMode.LINEAR, FilterMode.LINEAR, true);
        }
    }

    public NonOwningSurfaceTexture normalProxy() {
        return normalProxy;
    }

    public NonOwningSurfaceTexture specularProxy() {
        return specularProxy;
    }

    public boolean isAttached() {
        return this.texture != null && this.textureView != null;
    }

    @Override
    public void close() {
        // Non-owning: DynamicSurfaceSlot explicitly closes backing GpuTextures and notifies Iris.
        this.texture = null;
        this.textureView = null;
        this.normalProxy.attach(null, null);
        this.specularProxy.attach(null, null);
    }
}
