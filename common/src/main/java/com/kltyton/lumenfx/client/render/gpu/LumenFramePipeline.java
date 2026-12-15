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
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shared render-frame GPU pass utilities: fullscreen triangle pipelines, scissor-clamped
 * pass creation, and deferred end-of-frame disposal for transient GPU objects.
 */
public final class LumenFramePipeline {
    private static final Logger LOGGER = LoggerFactory.getLogger(LumenFramePipeline.class);
    public static final Identifier FULLSCREEN_VERTEX = LumenFx.id("post/fullscreen");

    private static final Object DISPOSAL_LOCK = new Object();
    private static final List<AutoCloseable> DEFERRED_DISPOSALS = new ArrayList<>();

    private LumenFramePipeline() { }

    public static LumenRenderPipeline.Builder fullscreenPipeline(Identifier fragmentShader) {
        return LumenRenderPipeline.builder()
                .withVertexShader(FULLSCREEN_VERTEX)
                .withFragmentShader(fragmentShader)
                .withCull(false)
                .withPolygonMode(LumenPolygonMode.FILL)
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withDepthStencilState(Optional.empty());
    }

    public static LumenColorTargetState opaqueColorTarget(LumenGpuFormat format) {
        return new LumenColorTargetState(Optional.empty(), format, LumenColorTargetState.WRITE_ALL);
    }

    public static void runFullscreen(String label, LumenRenderPipeline pipeline, LumenGpuTextureView target,
                                     Consumer<LumenRenderPass> bind) {
        LumenGpu.assertOnRenderThread();
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        try (var pass = encoder.createRenderPass(() -> label, target, Optional.empty())) {
            pass.setPipeline(pipeline);
            bind.accept(pass);
            pass.draw(3, 1, 0, 0);
        }
    }

    public static @Nullable LumenScissorState clampedScissor(int targetWidth, int targetHeight) {
        LumenScissorState active = LumenGpu.getScissorStateForRenderTypeDraws();
        if (active == null || !active.enabled()) return null;
        int minX = Math.max(0, active.x());
        int minY = Math.max(0, active.y());
        int maxX = Math.min(targetWidth, active.x() + active.width());
        int maxY = Math.min(targetHeight, active.y() + active.height());
        LumenScissorState clamped = new LumenScissorState();
        clamped.enable(minX, minY, Math.max(0, maxX - minX), Math.max(0, maxY - minY));
        return clamped;
    }

    public static boolean isScissorCollapsed(@Nullable LumenScissorState scissor) {
        return scissor != null && scissor.enabled() && (scissor.width() <= 0 || scissor.height() <= 0);
    }

    public static LumenRenderPass beginPass(LumenCommandEncoder encoder, LumenRenderPassDescriptor descriptor,
                                            @Nullable LumenScissorState scissor) {
        LumenRenderPass pass = encoder.createRenderPass(descriptor);
        if (scissor != null && scissor.enabled()) {
            pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
        }
        return pass;
    }

    public static LumenRenderPass beginPass(LumenCommandEncoder encoder, String label,
                                            LumenGpuTextureView color, @Nullable LumenGpuTextureView depth,
                                            @Nullable LumenScissorState scissor) {
        LumenRenderPass pass = depth != null
                ? encoder.createRenderPass(() -> label, color, Optional.empty(), depth, OptionalDouble.empty())
                : encoder.createRenderPass(() -> label, color, Optional.empty());
        if (scissor != null && scissor.enabled()) {
            pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
        }
        return pass;
    }

    public static void deferRelease(@Nullable AutoCloseable resource) {
        if (resource == null) return;
        synchronized (DISPOSAL_LOCK) {
            DEFERRED_DISPOSALS.add(resource);
        }
    }

    public static void flushDeferredReleases() {
        List<AutoCloseable> toClose;
        synchronized (DISPOSAL_LOCK) {
            if (DEFERRED_DISPOSALS.isEmpty()) return;
            toClose = new ArrayList<>(DEFERRED_DISPOSALS);
            DEFERRED_DISPOSALS.clear();
        }
        for (AutoCloseable resource : toClose) {
            try {
                resource.close();
            } catch (Exception ex) {
                LOGGER.warn("Failed closing deferred LumenFX GPU resource", ex);
            }
        }
    }
}
