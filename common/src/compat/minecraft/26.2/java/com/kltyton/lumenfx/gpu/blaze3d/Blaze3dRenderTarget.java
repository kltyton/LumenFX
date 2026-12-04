package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.jspecify.annotations.Nullable;

/** Thin wrapper exposing a MC 26.2/26.3 Blaze3D RenderTarget through {@link LumenRenderTarget}. */
public final class Blaze3dRenderTarget extends LumenRenderTarget {
    private final RenderTarget delegate;

    public Blaze3dRenderTarget(RenderTarget delegate) {
        super(delegate.width, delegate.height, delegate.getDepthTexture() != null);
        this.delegate = delegate;
    }

    public RenderTarget unwrap() { return delegate; }

    @Override public int width() { return delegate.width; }
    @Override public int height() { return delegate.height; }
    @Override public boolean useDepth() { return delegate.getDepthTexture() != null; }
    @Override public void resize(int width, int height) {
        delegate.resize(width, height);
        this.width = delegate.width;
        this.height = delegate.height;
    }
    @Override public void destroyBuffers() { delegate.destroyBuffers(); }
    @Override public void copyDepthFrom(LumenRenderTarget other) {
        delegate.copyDepthFrom((RenderTarget) other.nativeHandle());
    }
    @Override public void createBuffers(int width, int height) {
        delegate.createBuffers(width, height);
        this.width = delegate.width;
        this.height = delegate.height;
    }

    @Override
    public void blitAndBlendToTexture(LumenGpuTextureView destinationColor, @Nullable LumenGpuTextureView destinationDepth) {
        delegate.blitAndBlendToTexture(
                Blaze3dConversions.toNative(destinationColor),
                destinationDepth == null ? null : Blaze3dConversions.toNative(destinationDepth)
        );
    }

    @Override
    public @Nullable LumenGpuTexture getColorTexture() {
        GpuTexture tex = delegate.getColorTexture();
        return tex == null ? null : new Blaze3dGpuTexture(tex);
    }

    @Override
    public @Nullable LumenGpuTextureView getColorTextureView() {
        GpuTextureView view = delegate.getColorTextureView();
        return view == null ? null : new Blaze3dGpuTextureView(view);
    }

    @Override
    public @Nullable LumenGpuTexture getDepthTexture() {
        GpuTexture tex = delegate.getDepthTexture();
        return tex == null ? null : new Blaze3dGpuTexture(tex);
    }

    @Override
    public @Nullable LumenGpuTextureView getDepthTextureView() {
        GpuTextureView view = delegate.getDepthTextureView();
        return view == null ? null : new Blaze3dGpuTextureView(view);
    }

    @Override public Object nativeHandle() { return delegate; }
    @Override public boolean equals(Object obj) {
        return this == obj || (obj instanceof Blaze3dRenderTarget other && delegate == other.delegate);
    }
    @Override public int hashCode() { return System.identityHashCode(delegate); }
}
