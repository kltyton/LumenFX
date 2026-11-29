package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import org.lwjgl.opengl.GL11C;

/** Direct OpenGL view over a subresource range (or glTextureView alias) of a {@link DirectGlTexture}. */
public final class DirectGlTextureView implements LumenGpuTextureView {
    private final DirectGlTexture texture;
    private final int baseMipLevel;
    private final int mipLevels;
    private final int fboMipLevel;
    private final int selectedLayer;
    private final boolean samplesArray;
    private final boolean srgbAlias;
    private int aliasGlId;
    private boolean closed;

    public DirectGlTextureView(DirectGlTexture texture, int baseMipLevel, int mipLevels) {
        this(texture, baseMipLevel, mipLevels, baseMipLevel, -1, false, false, 0);
    }

    DirectGlTextureView(DirectGlTexture texture, int baseMipLevel, int mipLevels,
                        int fboMipLevel, int selectedLayer, boolean samplesArray,
                        boolean srgbAlias, int aliasGlId) {
        this.texture = texture;
        this.baseMipLevel = baseMipLevel;
        this.mipLevels = mipLevels;
        this.fboMipLevel = fboMipLevel;
        this.selectedLayer = selectedLayer;
        this.samplesArray = samplesArray;
        this.srgbAlias = srgbAlias;
        this.aliasGlId = aliasGlId;
    }

    @Override public LumenGpuTexture texture() { return texture; }
    public DirectGlTexture glTexture() { return texture; }
    @Override public int baseMipLevel() { return baseMipLevel; }
    @Override public int mipLevels() { return mipLevels; }
    @Override public int getWidth(int mipLevel) { return texture.getWidth(baseMipLevel + mipLevel); }
    @Override public int getHeight(int mipLevel) { return texture.getHeight(baseMipLevel + mipLevel); }
    @Override public int glHandle() { return aliasGlId != 0 ? aliasGlId : texture.glHandle(); }
    @Override public int glFboMipLevel() { return fboMipLevel; }
    @Override public int selectedImageLayer() { return selectedLayer; }
    @Override public boolean samplesImageArray() { return samplesArray; }
    @Override public boolean isSrgbAlias() { return srgbAlias; }
    @Override public boolean isClosed() { return closed || texture.isClosed(); }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        int released = aliasGlId;
        aliasGlId = 0;
        if (released != 0) {
            LumenGpu.queueFencedTask(() -> GL11C.glDeleteTextures(released));
        }
    }
}
