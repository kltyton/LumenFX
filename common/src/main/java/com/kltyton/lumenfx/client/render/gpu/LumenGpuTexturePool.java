package com.kltyton.lumenfx.client.render.gpu;

import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import org.jspecify.annotations.Nullable;

/**
 * Manages reusable offscreen staging textures and the per-frame opaque scene depth slot.
 */
public final class LumenGpuTexturePool {
    private enum DepthPhase { IDLE, PENDING, READY }

    private record TextureSpec(int width, int height, LumenGpuFormat format) {
        static TextureSpec of(LumenGpuTexture tex) {
            return new TextureSpec(Math.max(1, tex.getWidth(0)), Math.max(1, tex.getHeight(0)), tex.getFormat());
        }
    }

    private static final class FrameDepthSlot {
        private final StagingTexture buffer = new StagingTexture(
                "LumenFX scene depth slot",
                LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_COPY_SRC);
        private DepthPhase phase = DepthPhase.IDLE;

        void markPending() {
            if (phase == DepthPhase.IDLE) {
                phase = DepthPhase.PENDING;
            }
        }

        boolean isPendingOrReady() {
            return phase != DepthPhase.IDLE;
        }

        void populateFromMainTarget() {
            if (phase != DepthPhase.PENDING) return;
            LumenGpu.assertOnRenderThread();
            var target = LumenGpu.mainRenderTarget();
            var liveDepth = target == null ? null : target.getDepthTextureView();
            if (liveDepth == null || liveDepth.isClosed()) return;
            var encoder = LumenGpu.getDevice().createCommandEncoder();
            if (buffer.stageFull(encoder, liveDepth) != null) {
                phase = DepthPhase.READY;
            }
        }

        @Nullable LumenGpuTextureView resolveIfMatching(@Nullable LumenGpuTextureView referenceDepth) {
            if (phase != DepthPhase.READY) return null;
            var stored = buffer.currentView();
            if (stored == null) return null;
            if (referenceDepth != null && !referenceDepth.isClosed()) {
                TextureSpec expected = TextureSpec.of(referenceDepth.texture());
                TextureSpec actual = TextureSpec.of(stored.texture());
                if (expected.width() != actual.width() || expected.height() != actual.height()) {
                    return null;
                }
            }
            return stored;
        }

        void clearFrameState() {
            phase = DepthPhase.IDLE;
        }

        void destroy() {
            phase = DepthPhase.IDLE;
            buffer.close();
        }
    }

    private static final FrameDepthSlot SCENE_DEPTH = new FrameDepthSlot();

    /** Reserve storage only. A depth copy is still required before the view can be resolved. */
    public static void prewarmSceneDepth() {
        LumenGpu.assertOnRenderThread();
        if (SCENE_DEPTH.isPendingOrReady()) return;
        var target = LumenGpu.mainRenderTarget();
        var depth = target == null ? null : target.getDepthTextureView();
        if (depth == null || depth.isClosed() || depth.texture().isClosed()) return;
        SCENE_DEPTH.buffer.ensureAllocated(TextureSpec.of(depth.texture()));
    }

    public static void requestSceneDepth() { SCENE_DEPTH.markPending(); }
    public static boolean isSceneDepthRequested() { return SCENE_DEPTH.isPendingOrReady(); }
    public static void captureMainSceneDepth() { SCENE_DEPTH.populateFromMainTarget(); }
    public static @Nullable LumenGpuTextureView currentSceneDepth(@Nullable LumenGpuTextureView expectedDepth) {
        return SCENE_DEPTH.resolveIfMatching(expectedDepth);
    }
    public static void resetFrameDepth() { SCENE_DEPTH.clearFrameState(); }
    public static void disposeSceneDepth() { SCENE_DEPTH.destroy(); }

    /** Owned GPU staging buffer resized lazily whenever source dimensions or format change. */
    public static final class StagingTexture implements AutoCloseable {
        private final String label;
        private final int usageFlags;
        private @Nullable TextureSpec spec;
        private @Nullable LumenGpuTexture texture;
        private @Nullable LumenGpuTextureView view;

        public StagingTexture(String label) {
            this(label, 0);
        }

        public StagingTexture(String label, int extraUsageFlags) {
            this.label = label;
            this.usageFlags = LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_TEXTURE_BINDING | extraUsageFlags;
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
            TextureSpec desired = TextureSpec.of(src);
            ensureAllocated(desired);

            int copyW = Math.min(desired.width(), x1) - x0;
            int copyH = Math.min(desired.height(), y1) - y0;
            if (x0 < 0 || y0 < 0 || copyW <= 0 || copyH <= 0 || texture == null) return null;
            encoder.copyTextureToTexture(src, texture, 0, x0, y0, x0, y0, copyW, copyH);
            return view;
        }

        private void ensureAllocated(TextureSpec desired) {
            if (texture != null && !texture.isClosed() && desired.equals(spec)) {
                return;
            }
            if (view != null && !view.isClosed()) LumenFramePipeline.deferRelease(view);
            if (texture != null && !texture.isClosed()) LumenFramePipeline.deferRelease(texture);
            var device = LumenGpu.getDevice();
            texture = device.createTexture(() -> label, usageFlags, desired.format(), desired.width(), desired.height(), 1, 1);
            view = device.createTextureView(texture);
            spec = desired;
        }

        public @Nullable LumenGpuTextureView currentView() {
            return (view != null && !view.isClosed()) ? view : null;
        }

        @Override
        public void close() {
            if (view != null && !view.isClosed()) view.close();
            if (texture != null && !texture.isClosed()) texture.close();
            view = null;
            texture = null;
            spec = null;
        }
    }
}
