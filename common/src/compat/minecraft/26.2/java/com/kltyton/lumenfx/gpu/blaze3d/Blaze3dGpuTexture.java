package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.client.render.compute.VolumeGpuTexture;
import com.kltyton.lumenfx.client.resource.texture.storage.SampledTextureStorage;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.textures.GpuTexture;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL40C;

/** Thin wrapper exposing a MC 26.2/26.3 Blaze3D GpuTexture through {@link LumenGpuTexture}. */
public final class Blaze3dGpuTexture implements LumenGpuTexture {
    private final GpuTexture delegate;

    public Blaze3dGpuTexture(GpuTexture delegate) {
        this.delegate = delegate;
    }

    public GpuTexture unwrap() { return delegate; }

    @Override public int getWidth(int mipLevel) { return delegate.getWidth(mipLevel); }
    @Override public int getHeight(int mipLevel) { return delegate.getHeight(mipLevel); }
    @Override public int getDepthOrLayers() { return delegate.getDepthOrLayers(); }
    @Override public int getMipLevels() { return delegate.getMipLevels(); }
    @Override public LumenGpuFormat getFormat() { return Blaze3dConversions.fromNative(delegate.getFormat()); }
    @Override public int usage() { return delegate.usage(); }
    @Override public String getLabel() { return delegate.getLabel(); }
    @Override public boolean isClosed() { return delegate.isClosed(); }

    @Override
    public int glHandle() {
        return delegate instanceof GlTexture gl ? gl.glId() : 0;
    }

    @Override
    public int glTarget() {
        if (delegate instanceof VolumeGpuTexture) return GL12C.GL_TEXTURE_3D;
        if (delegate instanceof SampledTextureStorage storage && storage.cubeArray()) {
            return GL40C.GL_TEXTURE_CUBE_MAP_ARRAY;
        }
        if ((delegate.usage() & USAGE_CUBEMAP_COMPATIBLE) != 0) return GL13C.GL_TEXTURE_CUBE_MAP;
        if (delegate.getDepthOrLayers() > 1) return GL30C.GL_TEXTURE_2D_ARRAY;
        return GL11C.GL_TEXTURE_2D;
    }

    @Override
    public @Nullable Object sampledStorageMetadata() {
        return delegate instanceof SampledTextureStorage storage ? storage.sampledStorage() : null;
    }

    @Override public Object nativeHandle() { return delegate; }
    @Override public void close() { delegate.close(); }
    @Override public boolean equals(Object obj) {
        return this == obj || (obj instanceof Blaze3dGpuTexture other && delegate == other.delegate);
    }
    @Override public int hashCode() { return System.identityHashCode(delegate); }
}
