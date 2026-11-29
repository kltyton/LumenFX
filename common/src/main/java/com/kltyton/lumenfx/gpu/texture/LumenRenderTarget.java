package com.kltyton.lumenfx.gpu.texture;

import org.jspecify.annotations.Nullable;

/** Backend-agnostic color (+ optional depth) render target matching Blaze3D RenderTarget field ergonomics. */
public abstract class LumenRenderTarget implements AutoCloseable {
    public int width;
    public int height;
    public final boolean useDepth;

    protected LumenRenderTarget(int width, int height, boolean useDepth) {
        this.width = width;
        this.height = height;
        this.useDepth = useDepth;
    }

    public int width() { return width; }
    public int height() { return height; }
    public boolean useDepth() { return useDepth; }

    public abstract void resize(int width, int height);
    public abstract void destroyBuffers();
    public abstract void copyDepthFrom(LumenRenderTarget other);
    public abstract void createBuffers(int width, int height);
    public abstract void blitAndBlendToTexture(LumenGpuTextureView destinationColor, @Nullable LumenGpuTextureView destinationDepth);
    public abstract @Nullable LumenGpuTexture getColorTexture();
    public abstract @Nullable LumenGpuTextureView getColorTextureView();
    public abstract @Nullable LumenGpuTexture getDepthTexture();
    public abstract @Nullable LumenGpuTextureView getDepthTextureView();

    /** Underlying backend RenderTarget when wrapping a host target. */
    public Object nativeHandle() { return this; }

    @Override
    public void close() {
        destroyBuffers();
    }
}
