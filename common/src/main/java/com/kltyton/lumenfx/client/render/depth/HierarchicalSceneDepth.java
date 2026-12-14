package com.kltyton.lumenfx.client.render.depth;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.compat.LumenCollections;

/** Furthest device-depth hierarchy for the current native view. */
public final class HierarchicalSceneDepth implements AutoCloseable {
    private static final LumenRenderPipeline REDUCE = pipeline("furthest_scene_depth", LumenGpuFormat.R16_FLOAT);
    private static final LumenRenderPipeline REDUCE_FULL = pipeline("furthest_scene_depth_full", LumenGpuFormat.R32_FLOAT);
    private static LumenRenderPipeline pipeline(String name, LumenGpuFormat format) {
        return LumenRenderPipeline.builder()
            .withLocation(LumenFx.id("pipeline/" + name))
            .withVertexShader(LumenFx.id("post/fullscreen"))
            .withFragmentShader(LumenFx.id("post/depth/furthest_scene_depth"))
            .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("ParentDepth").build())
            .withColorTargetState(new LumenColorTargetState(Optional.empty(), format, LumenColorTargetState.WRITE_ALL))
            .withDepthStencilState(Optional.empty()).withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build();
    }

    public record View(LumenGpuTextureView depth, float viewportU, float viewportV) { }

    private record Storage(LumenGpuTexture texture, LumenGpuTextureView full, List<LumenGpuTextureView> mips) implements AutoCloseable {
        @Override public void close() {
            try {
                try { mips.forEach(LumenGpuTextureView::close); }
                finally { full.close(); }
            } finally { texture.close(); }
        }
    }

    private final boolean fullPrecision;
    private @Nullable Storage storage;

    public HierarchicalSceneDepth() { this(false); }
    private HierarchicalSceneDepth(boolean fullPrecision) { this.fullPrecision = fullPrecision; }
    public static HierarchicalSceneDepth fullPrecision() { return new HierarchicalSceneDepth(true); }

    public int prewarm(int viewportWidth, int viewportHeight) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        device.precompilePipeline(fullPrecision ? REDUCE_FULL : REDUCE);
        if (viewportWidth > 0 && viewportHeight > 0) {
            int baseWidth = Integer.highestOneBit(Math.max(1, viewportWidth - 1));
            int baseHeight = Integer.highestOneBit(Math.max(1, viewportHeight - 1));
            int levels = Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(baseWidth, baseHeight));
            var allocated = storage(baseWidth, baseHeight, levels);
            if (device.isOpenGl()) {
                var encoder = device.createCommandEncoder();
                for (var mip : allocated.mips()) {
                    try (var pass = encoder.createRenderPass(() -> "LumenFX.Prewarm.HzbMip", mip, Optional.empty())) { }
                }
            }
        }
        return 1;
    }

    public View buildFurthest(LumenCommandEncoder encoder, LumenGpuTextureView source) {
        LumenGpu.assertOnRenderThread();
        int width = source.getWidth(0), height = source.getHeight(0);
        int baseWidth = Integer.highestOneBit(Math.max(1, width - 1));
        int baseHeight = Integer.highestOneBit(Math.max(1, height - 1));
        var output = storage(baseWidth, baseHeight, Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(baseWidth, baseHeight)));
        reduce(encoder, output, source, 0);
        return new View(output.full(), width / (2f * baseWidth), height / (2f * baseHeight));
    }

    public View buildFurthestFromBase(LumenCommandEncoder encoder, int width, int height, Consumer<LumenGpuTextureView> writeBase) {
        LumenGpu.assertOnRenderThread();
        int baseWidth = width == 1 ? 1 : Integer.highestOneBit(width - 1) << 1;
        int baseHeight = height == 1 ? 1 : Integer.highestOneBit(height - 1) << 1;
        int levels = Math.max(1, Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(baseWidth, baseHeight)));
        var output = storage(baseWidth, baseHeight, levels);
        var base = LumenCollections.first(output.mips());
        writeBase.accept(base);
        reduce(encoder, output, base, 1);
        return new View(output.full(), (float)width / baseWidth, (float)height / baseHeight);
    }

    private void reduce(LumenCommandEncoder encoder, Storage output, LumenGpuTextureView source, int firstMip) {
        var point = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        var previous = source;
        for (int i = firstMip; i < output.mips().size(); i++) {
            var mip = output.mips().get(i);
            try (var pass = encoder.createRenderPass(() -> "LumenFX furthest scene depth mip", mip, Optional.empty())) {
                pass.setPipeline(fullPrecision ? REDUCE_FULL : REDUCE);
                pass.bindTexture("ParentDepth", previous, point);
                pass.draw(3, 1, 0, 0);
            }
            previous = mip;
        }
    }

    private Storage storage(int width, int height, int levels) {
        var old = storage;
        if (old != null && old.full().getWidth(0) == width && old.full().getHeight(0) == height
                && old.mips().size() == levels) return old;
        var device = LumenGpu.getDevice();
        var texture = device.createTexture("LumenFX furthest scene depth", LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_RENDER_ATTACHMENT,
                fullPrecision ? LumenGpuFormat.R32_FLOAT : LumenGpuFormat.R16_FLOAT, width, height, 1, levels);
        LumenGpuTextureView full = null;
        var mips = new ArrayList<LumenGpuTextureView>(levels);
        try {
            full = device.createTextureView(texture);
            for (int level = 0; level < levels; level++) mips.add(device.createTextureView(texture, level, 1));
            storage = new Storage(texture, full, List.copyOf(mips));
        } catch (RuntimeException | Error failure) {
            try {
                try { mips.forEach(LumenGpuTextureView::close); }
                finally { if (full != null) full.close(); }
            } finally { texture.close(); }
            throw failure;
        }
        if (old != null) old.close();
        return storage;
    }

    @Override public void close() {
        var old = storage;
        storage = null;
        if (old != null) old.close();
    }
}
