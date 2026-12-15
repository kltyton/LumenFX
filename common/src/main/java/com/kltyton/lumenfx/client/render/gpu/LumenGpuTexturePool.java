package com.kltyton.lumenfx.client.render.gpu;

import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import org.jspecify.annotations.Nullable;

/**
 * Reusable GPU texture staging buffers and on-demand main-scene opaque depth snapshot management.
 */
public final class LumenGpuTexturePool {
    private static final StagingTexture MAIN_SCENE_DEPTH = new StagingTexture(
            "LumenFX opaque scene depth snapshot",
            LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_COPY_SRC);
    private static boolean sceneDepthRequested;
    private static boolean sceneDepthReady;

    private LumenGpuTexturePool() { }

    public static void requestSceneDepth() {
        sceneDepthRequested = true;
    }

    public static boolean isSceneDepthRequested() {
        return sceneDepthRequested;
    }

    public static void captureMainSceneDepth() {
        if (!sceneDepthRequested || sceneDepthReady) return;
        LumenGpu.assertOnRenderThread();
        var main = LumenGpu.mainRenderTarget();
        if (main == null) return;
        var depthView = main.getDepthTextureView();
        if (depthView == null || depthView.isClosed()) return;
        if (MAIN_SCENE_DEPTH.stageFull(LumenGpu.getDevice().createCommandEncoder(), depthView) != null) {
            sceneDepthReady = true;
        }
    }

    public static @Nullable LumenGpuTextureView currentSceneDepth(@Nullable LumenGpuTextureView expectedDepth) {
        if (!sceneDepthReady) return null;
        var captured = MAIN_SCENE_DEPTH.currentView();
        if (captured == null || expectedDepth == null || expectedDepth.isClosed()) return captured;
        if (captured.texture().getWidth(0) != expectedDepth.texture().getWidth(0)
                || captured.texture().getHeight(0) != expectedDepth.texture().getHeight(0)) {
            return null;
        }
        return captured;
    }

    public static void resetFrameDepth() {
        sceneDepthRequested = false;
        sceneDepthReady = false;
    }

    public static void disposeSceneDepth() {
        resetFrameDepth();
        MAIN_SCENE_DEPTH.close();
    }

    /** Owned GPU texture buffer that dynamically matches source dimensions and format for safe sampling. */
    public static final class StagingTexture implements AutoCloseable {
        private final String debugName;
        private final int additionalUsage;
        private @Nullable LumenGpuTexture backingTexture;
        private @Nullable LumenGpuTextureView backingView;

        public StagingTexture(String debugName) {
            this(debugName, 0);
        }

        public StagingTexture(String debugName, int additionalUsage) {
            this.debugName = debugName;
            this.additionalUsage = additionalUsage;
        }

        public @Nullable LumenGpuTextureView stageFull(LumenCommandEncoder encoder,
                                                       @Nullable LumenGpuTextureView source) {
            return stageRect(encoder, source, 0, 0, Integer.MAX_VALUE, Integer.MAX_VALUE);
        }

        public @Nullable LumenGpuTextureView stageRect(LumenCommandEncoder encoder,
                                                       @Nullable LumenGpuTextureView source,
                                                       int x0, int y0, int x1, int y1) {
            if (source == null || source.isClosed()) return null;
            LumenGpuTexture src = source.texture();
            if (src.isClosed()) return null;
            int width = Math.max(1, src.getWidth(0));
            int height = Math.max(1, src.getHeight(0));
            LumenGpuFormat format = src.getFormat();

            if (backingTexture == null || backingTexture.isClosed()
                    || backingTexture.getWidth(0) != width
                    || backingTexture.getHeight(0) != height
                    || backingTexture.getFormat() != format) {
                if (backingView != null && !backingView.isClosed()) LumenFramePipeline.deferRelease(backingView);
                if (backingTexture != null && !backingTexture.isClosed()) LumenFramePipeline.deferRelease(backingTexture);
                var device = LumenGpu.getDevice();
                int usage = LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_TEXTURE_BINDING | additionalUsage;
                backingTexture = device.createTexture(() -> debugName, usage, format, width, height, 1, 1);
                backingView = device.createTextureView(backingTexture);
            }

            int copyW = Math.min(width, x1) - x0;
            int copyH = Math.min(height, y1) - y0;
            if (x0 < 0 || y0 < 0 || copyW <= 0 || copyH <= 0) return null;
            encoder.copyTextureToTexture(src, backingTexture, 0, x0, y0, x0, y0, copyW, copyH);
            return backingView;
        }

        public @Nullable LumenGpuTextureView currentView() {
            return backingView != null && !backingView.isClosed() ? backingView : null;
        }

        @Override
        public void close() {
            if (backingView != null && !backingView.isClosed()) backingView.close();
            backingView = null;
            if (backingTexture != null && !backingTexture.isClosed()) backingTexture.close();
            backingTexture = null;
        }
    }
}
