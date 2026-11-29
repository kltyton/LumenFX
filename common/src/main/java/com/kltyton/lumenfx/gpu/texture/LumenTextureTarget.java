package com.kltyton.lumenfx.gpu.texture;

import com.kltyton.lumenfx.gpu.LumenGpu;
import org.jspecify.annotations.Nullable;

/** Concrete offscreen texture-backed {@link LumenRenderTarget} delegating to the active {@link LumenGpu} device. */
public class LumenTextureTarget extends LumenRenderTarget {
    private final LumenRenderTarget delegate;

    public LumenTextureTarget(@Nullable String label, int width, int height, boolean useDepth, LumenGpuFormat colorFormat) {
        super(width, height, useDepth);
        this.delegate = LumenGpu.getDevice().createTextureTarget(label, width, height, useDepth, colorFormat);
        this.width = this.delegate.width;
        this.height = this.delegate.height;
    }

    public LumenTextureTarget(@Nullable String label, int width, int height, boolean useDepth) {
        this(label, width, height, useDepth, LumenGpuFormat.RGBA8_UNORM);
    }

    @Override
    public void resize(int newWidth, int newHeight) {
        delegate.resize(newWidth, newHeight);
        this.width = delegate.width;
        this.height = delegate.height;
    }

    @Override public void destroyBuffers() { delegate.destroyBuffers(); }
    @Override public void copyDepthFrom(LumenRenderTarget other) { delegate.copyDepthFrom(other); }

    @Override
    public void createBuffers(int newWidth, int newHeight) {
        delegate.createBuffers(newWidth, newHeight);
        this.width = delegate.width;
        this.height = delegate.height;
    }

    @Override
    public void blitAndBlendToTexture(LumenGpuTextureView destinationColor, @Nullable LumenGpuTextureView destinationDepth) {
        delegate.blitAndBlendToTexture(destinationColor, destinationDepth);
    }

    @Override public @Nullable LumenGpuTexture getColorTexture() { return delegate.getColorTexture(); }
    @Override public @Nullable LumenGpuTextureView getColorTextureView() { return delegate.getColorTextureView(); }
    @Override public @Nullable LumenGpuTexture getDepthTexture() { return delegate.getDepthTexture(); }
    @Override public @Nullable LumenGpuTextureView getDepthTextureView() { return delegate.getDepthTextureView(); }
    @Override public Object nativeHandle() { return delegate.nativeHandle(); }
}
