package com.kltyton.lumenfx.client.render.light.subsurface;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Classifies 8×8 AFIS tiles and builds the native six-level irradiance chain when enough tiles are present. */
final class BurleyIrradianceMips implements AutoCloseable {
    private static final LumenGpuFormat IRRADIANCE = LumenGpuFormat.RGBA16_FLOAT;
    private static final LumenGpuFormat COUNT = LumenGpuFormat.R32_FLOAT;
    private static final String CONTROLS = "LfxBurleyMipSettings";
    private static final LumenRenderPipeline CLASSIFY = pipeline("afis_tile_count", COUNT,
            LumenBindGroupLayout.builder().withSampler("LfxSubsurfaceSelection").withSampler("LfxSubsurfaceProfiles"));
    private static final LumenRenderPipeline REDUCE = pipeline("sum_tile_count", COUNT, LumenBindGroupLayout.builder().withSampler("InputCount"));
    private static final LumenRenderPipeline GENERATE = pipeline("irradiance_mip", IRRADIANCE, LumenBindGroupLayout.builder()
            .withSampler("ParentIrradiance").withSampler("AfisTileCount").withUniform(CONTROLS, LumenUniformType.UNIFORM_BUFFER));

    record Frame(LumenGpuTextureView irradiance, LumenGpuTextureView count, LumenGpuBufferSlice controls) { }
    private record Storage(LumenGpuTexture texture, LumenGpuTextureView full, List<LumenGpuTextureView> levels) implements AutoCloseable {
        @Override public void close() {
            try {
                try { levels.forEach(LumenGpuTextureView::close); }
                finally { full.close(); }
            } finally { texture.close(); }
        }
    }

    private final List<OwnedColorTarget> countTargets = new ArrayList<>();
    private @Nullable Storage storage;

    @Nullable Frame build(LumenCommandEncoder encoder, LumenGpuTextureView irradiance, LumenGpuTextureView selection, LumenGpuTextureView profiles, int threshold) {
        int width = irradiance.getWidth(0), height = irradiance.getHeight(0);
        int tilesX = com.kltyton.lumenfx.compat.LumenMath.ceilDiv(width, 8), tilesY = com.kltyton.lumenfx.compat.LumenMath.ceilDiv(height, 8);
        int levels = Math.min(6, Integer.SIZE - Integer.numberOfLeadingZeros(Math.max(width, height)));
        if (levels < 2 || (long) tilesX * tilesY < threshold) return null;
        var nearest = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        var linear = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR);
        var count = countTarget(0, tilesX, tilesY).getColorTextureView();
        try (var pass = encoder.createRenderPass(() -> "LumenFX AFIS tile classification", count, Optional.empty())) {
            pass.setPipeline(CLASSIFY);
            pass.bindTexture("LfxSubsurfaceSelection", selection, nearest);
            pass.bindTexture("LfxSubsurfaceProfiles", profiles, nearest);
            pass.draw(3, 1, 0, 0);
        }
        int index = 1;
        while (tilesX > 1 || tilesY > 1) {
            tilesX = com.kltyton.lumenfx.compat.LumenMath.ceilDiv(tilesX, 2);
            tilesY = com.kltyton.lumenfx.compat.LumenMath.ceilDiv(tilesY, 2);
            var reduced = countTarget(index++, tilesX, tilesY).getColorTextureView();
            try (var pass = encoder.createRenderPass(() -> "LumenFX AFIS tile count reduction", reduced, Optional.empty())) {
                pass.setPipeline(REDUCE);
                pass.bindTexture("InputCount", count, nearest);
                pass.draw(3, 1, 0, 0);
            }
            count = reduced;
        }

        var pyramid = storage(width, height, levels);
        encoder.copyTextureToTexture(irradiance.texture(), pyramid.texture(), 0, 0, 0, 0, 0, width, height);
        LumenGpuBufferSlice controls;
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var mapped = encoder.transientMemory().allocateGpuMapped(16, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            mapped.data().order(ByteOrder.nativeOrder()).putInt(threshold).putInt(levels - 1).putInt(0).putInt(0);
            controls = mapped.slice();
        }
        for (int level = 1; level < levels; ++level) {
            try (var pass = encoder.createRenderPass(() -> "LumenFX Burley irradiance mip", pyramid.levels().get(level), Optional.empty())) {
                pass.setPipeline(GENERATE);
                pass.setUniform(CONTROLS, controls);
                pass.bindTexture("ParentIrradiance", pyramid.levels().get(level - 1), linear);
                pass.bindTexture("AfisTileCount", count, nearest);
                pass.draw(3, 1, 0, 0);
            }
        }
        return new Frame(pyramid.full(), count, controls);
    }

    private OwnedColorTarget countTarget(int index, int width, int height) {
        var previous = index < countTargets.size() ? countTargets.get(index) : null;
        if (previous != null && previous.width == width && previous.height == height) return previous;
        var next = new OwnedColorTarget("LumenFX AFIS tile count " + index, width, height, COUNT);
        if (previous == null) countTargets.add(next);
        else {
            countTargets.set(index, next);
            previous.close();
        }
        return next;
    }

    private Storage storage(int width, int height, int levels) {
        var previous = storage;
        if (previous != null && previous.full().getWidth(0) == width && previous.full().getHeight(0) == height) return previous;
        var device = LumenGpu.getDevice();
        var texture = device.createTexture("LumenFX Burley irradiance pyramid",
                LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_COPY_DST,
                IRRADIANCE, width, height, 1, levels);
        LumenGpuTextureView full = null;
        var views = new ArrayList<LumenGpuTextureView>(levels);
        try {
            full = device.createTextureView(texture);
            for (int level = 0; level < levels; ++level) views.add(device.createTextureView(texture, level, 1));
            storage = new Storage(texture, full, List.copyOf(views));
        } catch (RuntimeException | Error failure) {
            try {
                try { views.forEach(LumenGpuTextureView::close); }
                finally { if (full != null) full.close(); }
            } finally { texture.close(); }
            throw failure;
        }
        if (previous != null) previous.close();
        return storage;
    }

    private static LumenRenderPipeline pipeline(String name, LumenGpuFormat format, LumenBindGroupLayout.Builder bindings) {
        return LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/subsurface/" + name))
                .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/subsurface/" + name))
                .withBindGroupLayout(bindings.build())
                .withColorTargetState(new LumenColorTargetState(Optional.empty(), format, LumenColorTargetState.WRITE_ALL))
                .withDepthStencilState(Optional.empty()).withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build();
    }

    @Override public void close() {
        countTargets.forEach(OwnedColorTarget::close);
        countTargets.clear();
        var previous = storage;
        storage = null;
        if (previous != null) previous.close();
    }
}
