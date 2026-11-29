package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.mojang.blaze3d.opengl.GlSampler;
import com.mojang.blaze3d.textures.GpuSampler;
import java.util.OptionalDouble;

/** Thin wrapper exposing a MC 26.2/26.3 Blaze3D GpuSampler through {@link LumenGpuSampler}. */
public final class Blaze3dGpuSampler implements LumenGpuSampler {
    private final GpuSampler delegate;

    public Blaze3dGpuSampler(GpuSampler delegate) {
        this.delegate = delegate;
    }

    public GpuSampler unwrap() { return delegate; }

    @Override public LumenAddressMode getAddressModeU() { return Blaze3dConversions.fromNative(delegate.getAddressModeU()); }
    @Override public LumenAddressMode getAddressModeV() { return Blaze3dConversions.fromNative(delegate.getAddressModeV()); }
    @Override public LumenFilterMode getMinFilter() { return Blaze3dConversions.fromNative(delegate.getMinFilter()); }
    @Override public LumenFilterMode getMagFilter() { return Blaze3dConversions.fromNative(delegate.getMagFilter()); }
    @Override public int getMaxAnisotropy() { return delegate.getMaxAnisotropy(); }
    @Override public OptionalDouble getMaxLod() { return delegate.getMaxLod(); }
    @Override public int glHandle() { return delegate instanceof GlSampler gl ? gl.getId() : 0; }
    @Override public Object nativeHandle() { return delegate; }
    @Override public void close() { delegate.close(); }
    @Override public boolean equals(Object obj) {
        return this == obj || (obj instanceof Blaze3dGpuSampler other && delegate == other.delegate);
    }
    @Override public int hashCode() { return System.identityHashCode(delegate); }
}
