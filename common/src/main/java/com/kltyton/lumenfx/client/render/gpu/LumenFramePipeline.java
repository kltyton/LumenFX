package com.kltyton.lumenfx.client.render.gpu;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenPolygonMode;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.ArrayDeque;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * LumenFX frame-level pass helpers: fullscreen triangle pipelines, zero-allocation
 * viewport clip regions, and end-of-frame deferred disposal queue.
 */
public final class LumenFramePipeline {
    private static final Logger LOG = LoggerFactory.getLogger(LumenFramePipeline.class);
    public static final Identifier FULLSCREEN_VERTEX = LumenFx.id("post/fullscreen");

    private static final ArrayDeque<AutoCloseable> PENDING_CLOSES = new ArrayDeque<>();

    /** Immutable render-target clip region avoiding per-draw scissor allocations on unclipped world passes. */
    public record ViewportClip(boolean clipped, int x, int y, int width, int height) {
        public static final ViewportClip UNCLIPPED = new ViewportClip(false, 0, 0, 0, 0);
        public static final ViewportClip EMPTY = new ViewportClip(true, 0, 0, 0, 0);

        public static ViewportClip intersectTarget(int targetWidth, int targetHeight) {
            if (targetWidth <= 0 || targetHeight <= 0) return EMPTY;
            LumenScissorState active = LumenGpu.getScissorStateForRenderTypeDraws();
            if (active == null || !active.enabled()) return UNCLIPPED;
            int minX = Math.max(0, active.x());
            int minY = Math.max(0, active.y());
            int maxX = Math.min(targetWidth, active.x() + active.width());
            int maxY = Math.min(targetHeight, active.y() + active.height());
            if (maxX <= minX || maxY <= minY) return EMPTY;
            return new ViewportClip(true, minX, minY, maxX - minX, maxY - minY);
        }

        public static ViewportClip fromScissor(@Nullable LumenScissorState scissor) {
            if (scissor == null || !scissor.enabled()) return UNCLIPPED;
            if (scissor.width() <= 0 || scissor.height() <= 0) return EMPTY;
            return new ViewportClip(true, scissor.x(), scissor.y(), scissor.width(), scissor.height());
        }

        public boolean isVisible() {
            return !clipped || (width > 0 && height > 0);
        }

        public @Nullable LumenScissorState toScissorState() {
            if (!clipped) return null;
            var state = new LumenScissorState();
            state.enable(x, y, width, height);
            return state;
        }

        public LumenRenderPass openPass(LumenCommandEncoder encoder, LumenRenderPassDescriptor descriptor) {
            LumenRenderPass pass = encoder.createRenderPass(descriptor);
            if (clipped) pass.enableScissor(x, y, width, height);
            return pass;
        }

        public LumenRenderPass openPass(LumenCommandEncoder encoder, String passName,
                                        LumenGpuTextureView color, @Nullable LumenGpuTextureView depth) {
            LumenRenderPass pass = (depth == null)
                    ? encoder.createRenderPass(() -> passName, color, Optional.empty())
                    : encoder.createRenderPass(() -> passName, color, Optional.empty(), depth, OptionalDouble.empty());
            if (clipped) pass.enableScissor(x, y, width, height);
            return pass;
        }
    }

    public static LumenRenderPipeline.Builder fullscreenPipeline(Identifier fragmentShader) {
        var builder = LumenRenderPipeline.builder();
        builder.withFragmentShader(fragmentShader);
        builder.withVertexShader(FULLSCREEN_VERTEX);
        builder.withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES);
        builder.withPolygonMode(LumenPolygonMode.FILL);
        builder.withDepthStencilState(Optional.empty());
        builder.withCull(false);
        return builder;
    }

    public static LumenColorTargetState opaqueColorTarget(LumenGpuFormat format) {
        return new LumenColorTargetState(Optional.empty(), format, LumenColorTargetState.WRITE_ALL);
    }

    public static void runFullscreen(String passName, LumenRenderPipeline pipeline,
                                     LumenGpuTextureView colorTarget, Consumer<LumenRenderPass> binder) {
        LumenGpu.assertOnRenderThread();
        LumenCommandEncoder encoder = LumenGpu.getDevice().createCommandEncoder();
        try (LumenRenderPass pass = encoder.createRenderPass(() -> passName, colorTarget, Optional.empty())) {
            pass.setPipeline(pipeline);
            binder.accept(pass);
            pass.draw(3, 1, 0, 0);
        }
    }

    public static void deferRelease(@Nullable AutoCloseable handle) {
        if (handle == null) return;
        synchronized (PENDING_CLOSES) {
            PENDING_CLOSES.addLast(handle);
        }
    }

    public static void flushDeferredReleases() {
        for (;;) {
            AutoCloseable next;
            synchronized (PENDING_CLOSES) {
                next = PENDING_CLOSES.pollFirst();
            }
            if (next == null) break;
            try {
                next.close();
            } catch (Exception err) {
                LOG.warn("Deferred GPU handle close failed", err);
            }
        }
    }
}
