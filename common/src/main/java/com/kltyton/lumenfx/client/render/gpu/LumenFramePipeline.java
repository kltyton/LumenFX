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
 * LumenFX frame-level pass helpers: fullscreen triangle pipelines, viewport-clamped
 * scissor pass opening, and end-of-frame deferred disposal queue.
 */
public final class LumenFramePipeline {
    private static final Logger LOG = LoggerFactory.getLogger(LumenFramePipeline.class);
    public static final Identifier FULLSCREEN_VERTEX = LumenFx.id("post/fullscreen");

    private static final ArrayDeque<AutoCloseable> PENDING_CLOSES = new ArrayDeque<>();

    private LumenFramePipeline() { }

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

    public static @Nullable LumenScissorState clampedScissor(int viewportW, int viewportH) {
        LumenScissorState current = LumenGpu.getScissorStateForRenderTypeDraws();
        if (current == null || !current.enabled()) {
            return null;
        }
        int maxW = Math.max(0, viewportW);
        int maxH = Math.max(0, viewportH);
        int x0 = Math.max(0, Math.min(current.x(), maxW));
        int y0 = Math.max(0, Math.min(current.y(), maxH));
        int x1 = Math.max(x0, Math.min(current.x() + current.width(), maxW));
        int y1 = Math.max(y0, Math.min(current.y() + current.height(), maxH));
        LumenScissorState result = new LumenScissorState();
        result.enable(x0, y0, x1 - x0, y1 - y0);
        return result;
    }

    public static boolean isScissorCollapsed(@Nullable LumenScissorState scissor) {
        if (scissor == null || !scissor.enabled()) return false;
        return scissor.width() <= 0 || scissor.height() <= 0;
    }

    public static LumenRenderPass beginPass(LumenCommandEncoder encoder, LumenRenderPassDescriptor descriptor,
                                            @Nullable LumenScissorState scissor) {
        return applyScissor(encoder.createRenderPass(descriptor), scissor);
    }

    public static LumenRenderPass beginPass(LumenCommandEncoder encoder, String passName,
                                            LumenGpuTextureView color, @Nullable LumenGpuTextureView depth,
                                            @Nullable LumenScissorState scissor) {
        LumenRenderPass pass = (depth == null)
                ? encoder.createRenderPass(() -> passName, color, Optional.empty())
                : encoder.createRenderPass(() -> passName, color, Optional.empty(), depth, OptionalDouble.empty());
        return applyScissor(pass, scissor);
    }

    private static LumenRenderPass applyScissor(LumenRenderPass pass, @Nullable LumenScissorState scissor) {
        if (scissor != null && scissor.enabled()) {
            pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
        }
        return pass;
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
