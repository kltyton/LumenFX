package com.kltyton.lumenfx.client.render.pass;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import org.jspecify.annotations.Nullable;

/**
 * Per-frame on-demand opaque scene depth capture taken after translucent entities and before water/glass.
 */
public final class SceneDepthSnapshot {
    // Translucency either binds this snapshot read-only as depth or copies it into an owned layer.
    private static final TextureSnapshotCopy COPY = new TextureSnapshotCopy("LumenFX opaque scene depth snapshot",
            LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_COPY_SRC);
    private static boolean demanded;
    private static boolean capturedThisFrame;

    private SceneDepthSnapshot() { }

    public static void demand() {
        demanded = true;
    }

    public static boolean isDemanded() {
        return demanded;
    }

    public static void capture() {
        if (!demanded || capturedThisFrame) return;
        LumenGpu.assertOnRenderThread();
        var main = LumenGpu.mainRenderTarget();
        if (main == null) return;
        var depthView = main.getDepthTextureView();
        if (depthView == null || depthView.isClosed()) return;
        if (COPY.copyOf(LumenGpu.getDevice().createCommandEncoder(), depthView) != null) {
            capturedThisFrame = true;
        }
    }

    public static @Nullable LumenGpuTextureView view(@Nullable LumenGpuTextureView currentDepth) {
        if (!capturedThisFrame) return null;
        var snapped = COPY.view();
        if (snapped == null || currentDepth == null || currentDepth.isClosed()) return snapped;
        if (snapped.texture().getWidth(0) != currentDepth.texture().getWidth(0)
                || snapped.texture().getHeight(0) != currentDepth.texture().getHeight(0)) {
            return null;
        }
        return snapped;
    }

    public static void endFrame() {
        demanded = false;
        capturedThisFrame = false;
    }

    public static void release() {
        endFrame();
        COPY.close();
    }
}
