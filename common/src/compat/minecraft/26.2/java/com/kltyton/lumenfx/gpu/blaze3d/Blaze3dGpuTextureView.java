package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.client.render.texture.layer.TextureLayerView;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vulkan.VulkanGpuTextureView;

/** Thin wrapper exposing a MC 26.2/26.3 Blaze3D GpuTextureView through {@link LumenGpuTextureView}. */
public final class Blaze3dGpuTextureView implements LumenGpuTextureView {
    private final GpuTextureView delegate;
    private final Blaze3dGpuTexture texture;

    public Blaze3dGpuTextureView(GpuTextureView delegate) {
        this.delegate = delegate;
        this.texture = new Blaze3dGpuTexture(delegate.texture());
    }

    public GpuTextureView unwrap() { return delegate; }

    @Override public LumenGpuTexture texture() { return texture; }
    @Override public int baseMipLevel() { return delegate.baseMipLevel(); }
    @Override public int mipLevels() { return delegate.mipLevels(); }
    @Override public int getWidth(int mipLevel) { return delegate.getWidth(mipLevel); }
    @Override public int getHeight(int mipLevel) { return delegate.getHeight(mipLevel); }
    @Override public boolean isClosed() { return delegate.isClosed(); }

    @Override
    public int glHandle() {
        return delegate instanceof GlTextureView gl ? gl.glId() : texture.glHandle();
    }

    @Override
    public int glFboMipLevel() {
        return delegate instanceof GlTextureView gl ? gl.fboMipLevel() : delegate.baseMipLevel();
    }

    @Override
    public int selectedImageLayer() {
        return delegate instanceof TextureLayerView layer ? layer.selectedImageLayer() : -1;
    }

    @Override
    public boolean samplesImageArray() {
        return delegate instanceof TextureLayerView layer && layer.samplesImageArray();
    }

    @Override
    public boolean isSrgbAlias() {
        return delegate instanceof Blaze3dGpuDevice.SrgbViewMarker;
    }

    @Override
    public long vkImageViewHandle() {
        return delegate instanceof VulkanGpuTextureView vk ? vk.vkImageView() : 0L;
    }

    @Override public Object nativeHandle() { return delegate; }
    @Override public void close() { delegate.close(); }
    @Override public boolean equals(Object obj) {
        return this == obj || (obj instanceof Blaze3dGpuTextureView other && delegate == other.delegate);
    }
    @Override public int hashCode() { return System.identityHashCode(delegate); }
}
