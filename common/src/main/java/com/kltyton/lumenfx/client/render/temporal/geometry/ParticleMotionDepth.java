package com.kltyton.lumenfx.client.render.temporal.geometry;

import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** Writable velocity depth copied before translucent velocity draws, without changing the color pass depth. */
public final class ParticleMotionDepth implements AutoCloseable {
    private final TranslucentMotionReplayLog replayLog = new TranslucentMotionReplayLog();
    private final TranslucentMotionStepReplay stepReplay = new TranslucentMotionStepReplay();
    private @Nullable LumenGpuTexture texture;
    private @Nullable LumenGpuTextureView view;
    private @Nullable LumenGpuTexture preColorTexture;
    private @Nullable LumenGpuTextureView preColorView;
    private @Nullable LumenGpuTexture motionSnapshotTexture;
    private @Nullable LumenGpuTextureView motionSnapshotView;
    private boolean copied;
    private boolean preColorCaptured;

    public void beginFrame() {
        copied = false;
        preColorCaptured = false;
    }

    public boolean isActive() { return copied; }

    public LumenGpuTextureView attachment(LumenCommandEncoder encoder, LumenRenderTarget scene) {
        LumenGpu.assertOnRenderThread();
        var source = scene.getDepthTexture();
        if (source == null) throw new IllegalStateException("Particle velocity requires scene depth");
        if (texture == null || texture.getWidth(0) != scene.width || texture.getHeight(0) != scene.height
                || texture.getFormat() != source.getFormat()) {
            closeDepthTarget();
            texture = LumenGpu.getDevice().createTexture("LumenFX particle velocity depth",
                    LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_COPY_SRC
                            | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING,
                    source.getFormat(), scene.width, scene.height, 1, 1);
            try { view = LumenGpu.getDevice().createTextureView(texture); }
            catch (RuntimeException | Error error) { texture.close(); texture = null; throw error; }
        }
        if (!copied) {
            com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture.INSTANCE.copyDepth(encoder, source, texture);
            copied = true;
        }
        return Objects.requireNonNull(view);
    }

    /** Snapshots the color target's depth strictly before a translucent pass that guards or replays velocity depth. */
    public void snapshotPreColorDepth(LumenCommandEncoder encoder, LumenRenderTarget scene) {
        LumenGpu.assertOnRenderThread();
        if (!copied) {
            preColorCaptured = false;
            return;
        }
        var source = scene.getDepthTexture();
        if (source == null || texture == null
                || texture.getWidth(0) != scene.width || texture.getHeight(0) != scene.height
                || texture.getFormat() != source.getFormat()) {
            preColorCaptured = false;
            return;
        }
        if (preColorTexture == null
                || preColorTexture.getWidth(0) != scene.width
                || preColorTexture.getHeight(0) != scene.height
                || preColorTexture.getFormat() != source.getFormat()) {
            closePreColorTarget();
            preColorTexture = LumenGpu.getDevice().createTexture("LumenFX translucent pre-color depth",
                    LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_COPY_SRC
                            | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING,
                    source.getFormat(), scene.width, scene.height, 1, 1);
            try { preColorView = LumenGpu.getDevice().createTextureView(preColorTexture); }
            catch (RuntimeException | Error error) { preColorTexture.close(); preColorTexture = null; throw error; }
        }
        com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture.INSTANCE.copyDepth(encoder, source, preColorTexture);
        preColorCaptured = true;
    }

    /**
     * Executes tiled, overflow-proof ordered translucent motion replay (OpenGL 4.3+ / Vulkan with
     * {@code fragmentStoresAndAtomics && geometryShader}).
     */
    public boolean executeTranslucentMotionLog(
            LumenCommandEncoder encoder, LumenRenderTarget scene,
            GeometryMotionRenderer.CoverageTargets targets,
            @Nullable LumenScissorState scissor,
            List<TranslucentMotionReplayLog.DrawSpec> draws,
            long maxPrimitives,
            BiConsumer<LumenRenderPass, TranslucentMotionReplayLog.DrawCursor> captureDrawer,
            Consumer<LumenScissorState> singlePixelOverflowFallback) {
        LumenGpu.assertOnRenderThread();
        if (!copied || !preColorCaptured || view == null || preColorView == null || texture == null
                || texture.getWidth(0) != scene.width || texture.getHeight(0) != scene.height
                || targets.width() != scene.width || targets.height() != scene.height) {
            throw new IllegalStateException("Translucent motion log requires active velocity depth and pre-color depth snapshot");
        }
        LumenGpuTextureView existingMotionView = snapshotMotionDepth(encoder, scene);
        if (existingMotionView == null) return true;
        return replayLog.executeTiled(encoder, targets, view, preColorView, existingMotionView,
                scissor, draws, maxPrimitives, captureDrawer, singlePixelOverflowFallback);
    }

    /** Initializes the pure GLSL 330 per-primitive step replay depth target from pre-color depth. */
    public void beginTranslucentStepReplay(LumenCommandEncoder encoder, LumenRenderTarget scene) {
        LumenGpu.assertOnRenderThread();
        if (!copied || !preColorCaptured || preColorTexture == null
                || preColorTexture.getWidth(0) != scene.width
                || preColorTexture.getHeight(0) != scene.height) {
            throw new IllegalStateException("Translucent step replay requires active velocity depth and pre-color depth snapshot");
        }
        stepReplay.beginGroup(encoder, preColorTexture, scene.width, scene.height);
    }

    /** Executes one non-self-overlapping primitive step on the pure GLSL 330 fallback path. */
    public void runTranslucentStepPrimitive(LumenCommandEncoder encoder, LumenRenderTarget scene,
                                            GeometryMotionRenderer.CoverageTargets targets,
                                            MaterialDepth.Compare compare, boolean writesColorDepth,
                                            int instanceBase, int indirectOffsetUints, boolean indirectGuard,
                                            @Nullable LumenScissorState scissor,
                                            BiConsumer<LumenRenderPass, LumenGpuBufferSlice> drawPrimitive) {
        LumenGpu.assertOnRenderThread();
        if (!copied || view == null || texture == null
                || texture.getWidth(0) != targets.width() || texture.getHeight(0) != targets.height()) {
            return;
        }
        stepReplay.runPrimitiveStep(encoder, scene, targets, view,
                () -> snapshotMotionDepth(encoder, scene),
                compare, writesColorDepth, instanceBase, indirectOffsetUints, indirectGuard, scissor, drawPrimitive);
    }

    private @Nullable LumenGpuTextureView snapshotMotionDepth(LumenCommandEncoder encoder, LumenRenderTarget scene) {
        if (texture == null) return null;
        if (motionSnapshotTexture == null
                || motionSnapshotTexture.getWidth(0) != scene.width
                || motionSnapshotTexture.getHeight(0) != scene.height
                || motionSnapshotTexture.getFormat() != texture.getFormat()) {
            closeMotionSnapshotTarget();
            motionSnapshotTexture = LumenGpu.getDevice().createTexture("LumenFX translucent motion depth snapshot",
                    LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_TEXTURE_BINDING,
                    texture.getFormat(), scene.width, scene.height, 1, 1);
            try { motionSnapshotView = LumenGpu.getDevice().createTextureView(motionSnapshotTexture); }
            catch (RuntimeException | Error error) { motionSnapshotTexture.close(); motionSnapshotTexture = null; throw error; }
        }
        encoder.copyTextureToTexture(texture, motionSnapshotTexture, 0, 0, 0, 0, 0, scene.width, scene.height);
        return motionSnapshotView;
    }

    public @Nullable LumenGpuTextureView preColorView() { return preColorCaptured ? preColorView : null; }

    public void clearPreColorCapture() { preColorCaptured = false; }

    public LumenGpuTextureView resolveDepth(LumenGpuTextureView opaqueDepth) { return copied ? Objects.requireNonNull(view) : opaqueDepth; }

    private void closeDepthTarget() {
        if (view != null) view.close();
        if (texture != null) texture.close();
        view = null;
        texture = null;
    }

    private void closePreColorTarget() {
        if (preColorView != null) preColorView.close();
        if (preColorTexture != null) preColorTexture.close();
        preColorView = null;
        preColorTexture = null;
    }

    private void closeMotionSnapshotTarget() {
        if (motionSnapshotView != null) motionSnapshotView.close();
        if (motionSnapshotTexture != null) motionSnapshotTexture.close();
        motionSnapshotView = null;
        motionSnapshotTexture = null;
    }

    @Override public void close() {
        replayLog.close();
        stepReplay.close();
        closeDepthTarget();
        closePreColorTarget();
        closeMotionSnapshotTarget();
        copied = false;
        preColorCaptured = false;
    }
}
