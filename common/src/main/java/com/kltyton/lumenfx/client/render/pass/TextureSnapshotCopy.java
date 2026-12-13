package com.kltyton.lumenfx.client.render.pass;

import com.kltyton.lumenfx.client.render.frame.FrameResourceReleaser;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import org.jspecify.annotations.Nullable;

/**
 * Reusable owned GPU texture snapshot that clones a source color or depth texture for safe sampling.
 */
public final class TextureSnapshotCopy implements AutoCloseable {
    private final String label;
    private final int extraUsage;

    private @Nullable LumenGpuTexture texture;
    private @Nullable LumenGpuTextureView view;

    public TextureSnapshotCopy(String label) {
        this(label, 0);
    }

    public TextureSnapshotCopy(String label, int extraUsage) {
        this.label = label;
        this.extraUsage = extraUsage;
    }

    public @Nullable LumenGpuTextureView copyOf(LumenCommandEncoder encoder, @Nullable LumenGpuTextureView source) {
        return copyRegion(encoder, source, 0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE);
    }

    /** Only the copied rectangle is valid for sampling until the next transfer. */
    public @Nullable LumenGpuTextureView copyRegion(LumenCommandEncoder encoder, @Nullable LumenGpuTextureView source,
                                                    int x, int y, int right, int top) {
        if (source == null || source.isClosed()) return null;
        LumenGpuTexture srcTex = source.texture();
        if (srcTex.isClosed()) return null;
        int width = Math.max(1, srcTex.getWidth(0));
        int height = Math.max(1, srcTex.getHeight(0));
        LumenGpuFormat format = srcTex.getFormat();

        if (texture == null || texture.isClosed()
                || texture.getWidth(0) != width || texture.getHeight(0) != height
                || texture.getFormat() != format) {
            releaseDeferred();
            int usage = LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_TEXTURE_BINDING | extraUsage;
            var device = LumenGpu.getDevice();
            texture = device.createTexture(() -> label, usage, format, width, height, 1, 1);
            view = device.createTextureView(texture);
        }

        int w = Math.min(width, right) - x;
        int h = Math.min(height, top) - y;
        if (x < 0 || y < 0 || w <= 0 || h <= 0) return null;
        encoder.copyTextureToTexture(srcTex, texture, 0, x, y, x, y, w, h);
        return view;
    }

    public @Nullable LumenGpuTextureView view() {
        return view != null && !view.isClosed() ? view : null;
    }

    private void releaseDeferred() {
        if (view != null && !view.isClosed()) FrameResourceReleaser.closeAtFrameEnd(view);
        if (texture != null && !texture.isClosed()) FrameResourceReleaser.closeAtFrameEnd(texture);
        view = null;
        texture = null;
    }

    @Override
    public void close() {
        if (view != null && !view.isClosed()) view.close();
        view = null;
        if (texture != null && !texture.isClosed()) texture.close();
        texture = null;
    }
}
