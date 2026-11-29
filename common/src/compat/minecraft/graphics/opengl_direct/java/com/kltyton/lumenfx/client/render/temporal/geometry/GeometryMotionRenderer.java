package com.kltyton.lumenfx.client.render.temporal.geometry;

import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/** OpenGL-direct counterpart for MC 26.2+ host geometry motion vector capture. */
public final class GeometryMotionRenderer implements AutoCloseable {
    public record CoverageTargets(LumenGpuTextureView previousNdc, LumenGpuTextureView depthCoverage,
                                  @Nullable LumenGpuTextureView motionOffset, int width, int height) { }

    public @Nullable CoverageTargets coverageTargets() { return null; }
    public @Nullable LumenGpuTextureView motionOffset() { return null; }
    public @Nullable LumenGpuTextureView previousNdc() { return null; }
    public @Nullable LumenGpuTextureView coverageDepth() { return null; }
    public @Nullable LumenGpuTextureView velocityDepth(LumenGpuTextureView sceneDepth) { return sceneDepth; }
    public boolean hasFrameHistory() { return false; }
    public boolean hasParticleDepth() { return false; }
    public @Nullable LumenGpuTextureView particleDepth(LumenCommandEncoder encoder, LumenRenderTarget scene) { return null; }
    public void snapshotTranslucentPreColorDepth(LumenCommandEncoder encoder, LumenRenderTarget scene) { }
    public @Nullable LumenGpuTextureView translucentPreColorDepth() { return null; }
    public void clearTranslucentPreColorDepth() { }
    public boolean executeTranslucentMotionLog(
            LumenCommandEncoder encoder, LumenRenderTarget scene,
            CoverageTargets targets, @Nullable LumenScissorState scissor,
            List<TranslucentMotionReplayLog.DrawSpec> draws, long capacity,
            BiConsumer<LumenRenderPass, TranslucentMotionReplayLog.DrawCursor> draw,
            Consumer<LumenScissorState> onOverflow) { return false; }
    public void beginTranslucentStepReplay(LumenCommandEncoder encoder, LumenRenderTarget scene) { }
    public void runTranslucentStepPrimitive(
            LumenCommandEncoder encoder, LumenRenderTarget scene,
            CoverageTargets targets, MaterialDepth.Compare compare,
            boolean writesColorDepth, int instanceBase, int indirectOffsetUints, boolean indirectGuard,
            @Nullable LumenScissorState scissor, BiConsumer<LumenRenderPass, LumenGpuBufferSlice> draw) { }
    public void recordParticleHistory(boolean valid) { }
    public void prepare(List<?> draws, LumenRenderTarget scene, @Nullable Object world, @Nullable Object cameraOwner, long cut) { }
    public void prepare(List<?> draws, @Nullable LumenGpuTextureView depth, int width, int height,
                        @Nullable Object world, @Nullable Object cameraOwner, long cut) { }
    public void updateSceneDepth(@Nullable LumenGpuTextureView depth) { }
    public void holdFrame() { }
    public void commitFrame() { }
    public void discardFrame() { }
    public void release() { }

    @Override
    public void close() { release(); }
}
