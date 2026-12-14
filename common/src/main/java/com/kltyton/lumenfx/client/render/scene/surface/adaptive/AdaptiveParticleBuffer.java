package com.kltyton.lumenfx.client.render.scene.surface.adaptive;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeTexture;
import com.kltyton.lumenfx.client.render.texture.layer.TextureLayerViews;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.compat.LumenCollections;
import com.kltyton.lumenfx.compat.LumenMath;

/** Per-pixel packed closure words. Color-attachment writes obey the same late depth test as scene color. */
public final class AdaptiveParticleBuffer implements AutoCloseable {
    public static final LumenGpuFormat FORMAT = LumenGpuFormat.RGBA32_UINT;
    public static final String SAMPLER = "LfxAdaptiveParticleWords";
    public static final int WORDS_PER_LAYER = 4;
    private static final LumenRenderPipeline CLEAR = LumenRenderPipeline.builder()
            .withLocation(LumenFx.id("pipeline/adaptive_substrate_clear"))
            .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/adaptive_substrate_clear"))
            .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).withCull(false)
            .withDepthStencilState(Optional.empty())
            .withColorTargetState(new LumenColorTargetState(Optional.empty(), FORMAT, LumenColorTargetState.WRITE_ALL)).build();

    public record Replay(int firstLayer, List<LumenGpuTextureView> layers, LumenGpuTextureView depth) {
        public LumenRenderPassDescriptor descriptor() {
            var result = LumenRenderPassDescriptor.create(() -> "LumenFX adaptive material words");
            for (var layer : layers) result.withColorAttachment(layer);
            return result.withDepthAttachment(depth)
                    .withRenderArea(new LumenRenderPass.RenderArea(0, 0, depth.getWidth(0), depth.getHeight(0)));
        }
    }

    public record Frame(LumenGpuTextureView sampled, List<Replay> replays) { }

    private record Allocation(ComputeTexture words, LumenGpuTextureView sampled, List<LumenGpuTextureView> layers,
                              LumenGpuTexture depth, LumenGpuTextureView depthView) implements AutoCloseable {
        boolean matches(LumenGpuTexture sceneDepth, int layers) {
            return words.width() == sceneDepth.getWidth(0) && words.height() == sceneDepth.getHeight(0)
                    && words.layers() >= layers && depth.getFormat() == sceneDepth.getFormat();
        }

        @Override public void close() {
            depthView.close();
            depth.close();
            layers.forEach(LumenGpuTextureView::close);
            sampled.close();
            words.close();
        }
    }

    private @Nullable Allocation allocation;

    public Frame begin(LumenCommandEncoder encoder, LumenRenderTarget scene, int wordCount) {
        var sceneDepth = Objects.requireNonNull(scene.getDepthTexture(), "Adaptive materials require the opaque depth target");
        int layers = LumenMath.ceilDiv(wordCount, WORDS_PER_LAYER);
        if (allocation == null || !allocation.matches(sceneDepth, layers)) {
            Allocation next = create(sceneDepth, layers);
            if (allocation != null) allocation.close();
            allocation = next;
        }
        var storage = Objects.requireNonNull(allocation);
        var header = LumenCollections.first(storage.layers());
        try (var pass = encoder.createRenderPass(LumenRenderPassDescriptor.create(() -> "LumenFX adaptive material header")
                .withColorAttachment(header)
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, header.getWidth(0), header.getHeight(0))))) {
            pass.setPipeline(CLEAR);
            pass.draw(3, 1, 0, 0);
        }
        int limit = LumenGpu.getDevice().getDeviceInfo().limits().maxColorAttachments();
        List<Replay> replays = new ArrayList<>(LumenMath.ceilDiv(layers, limit));
        for (int layer = 0; layer < layers; layer += limit) {
            replays.add(new Replay(layer, storage.layers().subList(layer, Math.min(layers, layer + limit)), storage.depthView()));
        }
        return new Frame(storage.sampled(), List.copyOf(replays));
    }

    public static void copyDepth(LumenCommandEncoder encoder, LumenRenderTarget scene, Replay replay) {
        WorldHdrCapture.INSTANCE.copyDepth(
                encoder, Objects.requireNonNull(scene.getDepthTexture()), replay.depth().texture());
    }

    private static Allocation create(LumenGpuTexture sceneDepth, int layers) {
        var device = LumenGpu.getDevice();
        int width = sceneDepth.getWidth(0), height = sceneDepth.getHeight(0);
        try (var runtime = ComputeRuntime.create(device)) {
            var words = runtime.createColorTargetArray("LumenFX adaptive material words", FORMAT, width, height, layers, false, false);
            LumenGpuTextureView sampled = null, depthView = null;
            LumenGpuTexture depth = null;
            List<LumenGpuTextureView> views = new ArrayList<>(layers);
            try {
                sampled = TextureLayerViews.createArray(device, words);
                for (int layer = 0; layer < layers; layer++) views.add(TextureLayerViews.createLayer(device, words.texture(), layer, 0));
                depth = device.createTexture("LumenFX adaptive material replay depth",
                        LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_RENDER_ATTACHMENT,
                        sceneDepth.getFormat(), width, height, 1, 1);
                depthView = device.createTextureView(depth);
                return new Allocation(words, sampled, List.copyOf(views), depth, depthView);
            } catch (RuntimeException | Error failure) {
                if (depthView != null) depthView.close();
                if (depth != null) depth.close();
                views.forEach(LumenGpuTextureView::close);
                if (sampled != null) sampled.close();
                words.close();
                throw failure;
            }
        }
    }

    @Override public void close() {
        if (allocation != null) {
            allocation.close();
            allocation = null;
        }
    }
}
