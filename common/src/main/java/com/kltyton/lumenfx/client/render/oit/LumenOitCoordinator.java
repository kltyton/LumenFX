package com.kltyton.lumenfx.client.render.oit;

import com.kltyton.lumenfx.client.render.frame.VfxExtractedFrame;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackCompat;

/**
 * Coordinates native MC 26.3 Wavelet OIT execution with LumenFX's HDR / post-OIT composition and
 * Iris/shaderpack external scene ownership. Guarantees mutually exclusive routing so batches
 * rendered inside native OIT stages are never double-drawn after OIT finishes, and automatically
 * yields native OIT whenever a shaderpack owns external composition.
 */
public final class LumenOitCoordinator {
    public enum Stage {
        INACTIVE,
        DEPTH_BOUNDS,
        TRANSMITTANCE,
        ACCUMULATE,
        COMPLETED
    }

    public static final LumenOitCoordinator INSTANCE = new LumenOitCoordinator();

    private volatile boolean backendOitSupported;
    private long activeFrameSequence = -1L;
    private Stage currentStage = Stage.INACTIVE;
    private boolean oitExecutedThisFrame;
    private boolean oitBatchesConsumed;
    private @Nullable VfxExtractedFrame extractedFrame;

    /** Registers whether the active Minecraft host backend exposes native Wavelet OIT stages (MC 26.3+). */
    public void setBackendOitSupported(boolean supported) {
        this.backendOitSupported = supported;
    }

    /** Returns true when the active host backend supports native OIT (independent of per-frame execution). */
    public boolean isBackendOitSupported() {
        return backendOitSupported;
    }

    public synchronized void beginFrame(long frameSequence, @Nullable VfxExtractedFrame frame) {
        if (this.extractedFrame != null && this.extractedFrame != frame) {
            this.extractedFrame.release();
        }
        this.activeFrameSequence = frameSequence;
        this.currentStage = Stage.INACTIVE;
        this.oitExecutedThisFrame = false;
        this.oitBatchesConsumed = false;
        this.extractedFrame = frame;
    }

    public synchronized void beginOitPass() {
        this.oitExecutedThisFrame = true;
        this.currentStage = Stage.DEPTH_BOUNDS;
    }

    public synchronized void enterStage(Stage stage) {
        this.currentStage = stage;
        if (stage == Stage.ACCUMULATE) {
            this.oitBatchesConsumed = true;
        }
    }

    public synchronized void endOitPass() {
        this.currentStage = Stage.COMPLETED;
    }

    public synchronized void endFrame() {
        this.currentStage = Stage.INACTIVE;
        if (this.extractedFrame != null) {
            this.extractedFrame.release();
            this.extractedFrame = null;
        }
    }

    /** Returns true when MC 26.3 native OIT is active and no external shaderpack or Vibrant host owns composition. */
    public synchronized boolean shouldUseNativeOit(boolean shaderpackOwnsScene) {
        return !shaderpackOwnsScene
                && !ShaderpackCompat.shouldBypassVanillaOit()
                && extractedFrame != null && extractedFrame.hasOitWork();
    }

    public synchronized boolean oitExecutedThisFrame() { return oitExecutedThisFrame; }
    public synchronized boolean oitBatchesConsumed() { return oitBatchesConsumed; }
    public synchronized Stage currentStage() { return currentStage; }
    public synchronized long activeFrameSequence() { return activeFrameSequence; }
    public synchronized @Nullable VfxExtractedFrame extractedFrame() { return extractedFrame; }
}
