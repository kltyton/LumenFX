package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

/** Direct OpenGL color + optional depth render target (owned offscreen target or wrapped MC RenderTarget). */
public final class DirectGlRenderTarget extends LumenRenderTarget {
    private final String label;
    private final LumenGpuFormat colorFormat;
    private final boolean owned;
    private @Nullable DirectGlTexture colorTexture;
    private @Nullable DirectGlTextureView colorView;
    private @Nullable DirectGlTexture depthTexture;
    private @Nullable DirectGlTextureView depthView;

    public static DirectGlRenderTarget createOwned(String label, int width, int height,
                                                   boolean useDepth, LumenGpuFormat colorFormat) {
        DirectGlRenderTarget target = new DirectGlRenderTarget(label, width, height, useDepth, colorFormat, true);
        target.createBuffers(width, height);
        return target;
    }

    public static DirectGlRenderTarget wrapExternal(String label, int width, int height,
                                                    int colorGlId, int depthGlId) {
        return wrapExternal(label, width, height, colorGlId, depthGlId, 0);
    }

    public static DirectGlRenderTarget wrapExternal(String label, int width, int height,
                                                    int colorGlId, int depthGlId, int externalFboId) {
        DirectGlRenderTarget target = new DirectGlRenderTarget(label, width, height, depthGlId != 0, LumenGpuFormat.RGBA8_UNORM, false);
        if (colorGlId != 0) {
            target.colorTexture = DirectGlTexture.wrapExternal(colorGlId, label + " color",
                    LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING
                            | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST,
                    LumenGpuFormat.RGBA8_UNORM, width, height, externalFboId);
            target.colorView = new DirectGlTextureView(target.colorTexture, 0, 1);
        }
        if (depthGlId != 0) {
            target.depthTexture = DirectGlTexture.wrapExternal(depthGlId, label + " depth",
                    LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING
                            | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST,
                    LumenGpuFormat.D32_FLOAT, width, height, externalFboId);
            target.depthView = new DirectGlTextureView(target.depthTexture, 0, 1);
        }
        return target;
    }

    private DirectGlRenderTarget(String label, int width, int height, boolean useDepth, LumenGpuFormat colorFormat, boolean owned) {
        super(width, height, useDepth);
        this.label = label == null ? "lumenfx_target" : label;
        this.colorFormat = colorFormat;
        this.owned = owned;
    }

    @Override public int width() { return width; }
    @Override public int height() { return height; }
    @Override public boolean useDepth() { return useDepth; }

    @Override
    public void resize(int newWidth, int newHeight) {
        if (!owned) return;
        if (this.width == newWidth && this.height == newHeight && colorTexture != null) return;
        destroyBuffers();
        createBuffers(newWidth, newHeight);
    }

    @Override
    public void createBuffers(int newWidth, int newHeight) {
        if (!owned) return;
        destroyBuffers();
        this.width = Math.max(1, newWidth);
        this.height = Math.max(1, newHeight);
        int colorUsage = LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING
                | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST;
        this.colorTexture = DirectGlTexture.createOwned(label + " color", colorUsage, colorFormat, this.width, this.height, 1, 1);
        this.colorView = new DirectGlTextureView(this.colorTexture, 0, 1);
        if (useDepth) {
            this.depthTexture = DirectGlTexture.createOwned(label + " depth", colorUsage,
                    LumenGpuFormat.D32_FLOAT, this.width, this.height, 1, 1);
            this.depthView = new DirectGlTextureView(this.depthTexture, 0, 1);
        }
    }

    @Override
    public void destroyBuffers() {
        if (!owned) return;
        if (colorView != null) { colorView.close(); colorView = null; }
        if (colorTexture != null) { colorTexture.close(); colorTexture = null; }
        if (depthView != null) { depthView.close(); depthView = null; }
        if (depthTexture != null) { depthTexture.close(); depthTexture = null; }
    }

    @Override
    public void copyDepthFrom(LumenRenderTarget other) {
        LumenGpuTexture srcDepth = other.getDepthTexture();
        if (srcDepth == null || depthTexture == null) return;
        DirectGlFramebufferCache.blitDepth(srcDepth.glHandle(), other.width(), other.height(),
                depthTexture.glHandle(), width, height);
    }

    @Override
    public void blitAndBlendToTexture(LumenGpuTextureView destinationColor, @Nullable LumenGpuTextureView destinationDepth) {
        if (colorTexture == null) return;
        DirectGlFramebufferCache.blitColor(colorTexture.glHandle(), width, height,
                destinationColor.glHandle(), destinationColor.getWidth(0), destinationColor.getHeight(0));
    }

    @Override public @Nullable LumenGpuTexture getColorTexture() { return colorTexture; }
    @Override public @Nullable LumenGpuTextureView getColorTextureView() { return colorView; }
    @Override public @Nullable LumenGpuTexture getDepthTexture() { return depthTexture; }
    @Override public @Nullable LumenGpuTextureView getDepthTextureView() { return depthView; }
}
