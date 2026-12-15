package com.kltyton.lumenfx.client.render.mesh.nanite;
import java.util.function.Consumer;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;

/** Rasterizes hardware candidates and resolves both raster paths against the incoming opaque depth. */
final class NaniteVisibilityTarget implements AutoCloseable {
    private static final LumenGpuFormat ID_FORMAT = LumenGpuFormat.R32_UINT;
    private static final String HARDWARE_OFFSETS = "NaniteHardwareOffsets";
    private static final String RESOLVE_OFFSETS = "NaniteResolveOffsets";
    private static final String HARDWARE_POSITIONS = "NaniteHardwarePositions";
    private static final String HARDWARE_IDS = "NaniteHardwarePrimitives";
    private static final String SOFTWARE_DEPTH = "NaniteSoftwareDepth";
    private static final String SOFTWARE_IDS = "NaniteSoftwarePrimitives";
    private static final LumenColorTargetState ID_COLOR = new LumenColorTargetState(Optional.empty(), ID_FORMAT, LumenColorTargetState.WRITE_ALL);
    private static final LumenRenderPipeline CLEAR = LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/nanite/clear_visibility"))
            .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/nanite/clear_visibility"))
            .withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).withColorTargetState(ID_COLOR)
            .withDepthStencilState(Optional.empty()).build();
    private static final LumenRenderPipeline RESOLVE = LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/nanite/resolve_visibility"))
            .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/nanite/resolve_visibility"))
            .withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).withColorTargetState(ID_COLOR)
            .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.ALWAYS_PASS, true))
            .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("HardwareVisibility").withSampler("HardwareDepth")
                    .withUniform(RESOLVE_OFFSETS, LumenUniformType.UNIFORM_BUFFER)
                    .withUniform(SOFTWARE_DEPTH, LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT)
                    .withUniform(SOFTWARE_IDS, LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_UINT).build()).build();
    static final LumenBindGroupLayout HARDWARE_INPUTS = LumenBindGroupLayout.builder().withUniform(HARDWARE_OFFSETS, LumenUniformType.UNIFORM_BUFFER)
            .withUniform(HARDWARE_POSITIONS, LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.RGBA32_FLOAT)
            .withUniform(HARDWARE_IDS, LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.RG32_UINT).build();
    private static final LumenRenderPipeline HARDWARE_UP = hardwarePipeline(false);
    private static final LumenRenderPipeline HARDWARE_DOWN = hardwarePipeline(true);

    record View(LumenGpuTextureView primitives, LumenGpuTextureView depth) { }

    record HardwarePass(Attachments target, NaniteTriangleRaster.Hardware geometry, LumenGpuBufferSlice offsets) {
        LumenRenderPassDescriptor descriptor() {
            LumenGpuTextureView ids = target.idView();
            return LumenRenderPassDescriptor.create(() -> "LumenFX Nanite hardware triangles")
                    .withColorAttachment(ids).withDepthAttachment(target.depthView())
                    .withRenderArea(new LumenRenderPass.RenderArea(0, 0, ids.getWidth(0), ids.getHeight(0)));
        }

        void bind(LumenRenderPass pass) {
            pass.setUniform(HARDWARE_OFFSETS, offsets);
            pass.setUniform(HARDWARE_POSITIONS, geometry.positions().buffer());
            pass.setUniform(HARDWARE_IDS, geometry.primitives().buffer());
        }
    }

    private record Attachments(OwnedColorTarget ids, LumenGpuTexture depth, LumenGpuTextureView depthView) implements AutoCloseable {
        LumenGpuTextureView idView() { return Objects.requireNonNull(ids.getColorTextureView()); }
        boolean matches(int width, int height, LumenGpuFormat format) {
            return ids.width == width && ids.height == height && depth.getFormat() == format;
        }
        @Override public void close() {
            try { depthView.close(); }
            finally {
                try { depth.close(); }
                finally { ids.close(); }
            }
        }
    }

    private @Nullable Attachments hardwareTarget, resolvedTarget;

    View rasterize(LumenCommandEncoder encoder, LumenGpuTextureView opaqueDepth, NaniteTriangleRaster.Output draws,
                   NaniteTriangleRaster.RasterView view, boolean ignoreOpaqueDepth,
                   @Nullable Consumer<HardwarePass> programmable) {
        LumenGpu.assertOnRenderThread();
        if (!opaqueDepth.texture().getFormat().hasDepthAspect() || opaqueDepth.baseMipLevel() != 0)
            throw new IllegalArgumentException("Nanite requires the full opaque depth target");
        int width = view.width(), height = view.height();
        var format = opaqueDepth.texture().getFormat();
        var hardware = ensure(width, height, format, hardwareTarget, "LumenFX Nanite hardware visibility");
        hardwareTarget = hardware;
        if (ignoreOpaqueDepth) encoder.clearDepthTexture(hardware.depth(), 0);
        else WorldHdrCapture.INSTANCE.copyDepth(encoder, opaqueDepth.texture(), hardware.depth());
        try (var pass = encoder.createRenderPass(LumenRenderPassDescriptor.create(() -> "LumenFX clear Nanite visibility")
                .withColorAttachment(hardware.idView()).withRenderArea(new LumenRenderPass.RenderArea(0, 0, width, height)))) {
            pass.setPipeline(CLEAR);
            pass.draw(3, 1, 0, 0);
        }

        var geometry = draws.hardware();
        var hardwareOffsets = offsets(encoder, texelOffset(geometry.positions(), 16), texelOffset(geometry.primitives(), 8), 0);
        var hardwarePass = new HardwarePass(hardware, geometry, hardwareOffsets);
        try (var pass = encoder.createRenderPass(hardwarePass.descriptor())) {
            pass.setPipeline(view.textureOriginTopDown() ? HARDWARE_DOWN : HARDWARE_UP);
            hardwarePass.bind(pass);
            pass.drawIndirect(geometry.bins().hardwareCommand(), 1);
        }
        if (programmable != null) programmable.accept(hardwarePass);

        var software = draws.software();
        if (software == null) return new View(hardware.idView(), hardware.depthView());
        var resolved = ensure(width, height, format, resolvedTarget, "LumenFX Nanite resolved visibility");
        resolvedTarget = resolved;
        var resolveOffsets = offsets(encoder, texelOffset(software.depth(), 4), texelOffset(software.primitives(), 4), width);
        var point = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        try (var pass = encoder.createRenderPass(LumenRenderPassDescriptor.create(() -> "LumenFX resolve Nanite visibility")
                .withColorAttachment(resolved.idView()).withDepthAttachment(resolved.depthView())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, width, height)))) {
            pass.setPipeline(RESOLVE);
            pass.setUniform(RESOLVE_OFFSETS, resolveOffsets);
            pass.setUniform(SOFTWARE_DEPTH, software.depth().buffer());
            pass.setUniform(SOFTWARE_IDS, software.primitives().buffer());
            pass.bindTexture("HardwareVisibility", hardware.idView(), point);
            pass.bindTexture("HardwareDepth", hardware.depthView(), point);
            pass.draw(3, 1, 0, 0);
        }
        return new View(resolved.idView(), resolved.depthView());
    }

    private static LumenRenderPipeline hardwarePipeline(boolean topDown) {
        var pipeline = LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/nanite/hardware_visibility_" + (topDown ? "down" : "up")))
                .withVertexShader(LumenFx.id("post/nanite/hardware_visibility"))
                .withFragmentShader(LumenFx.id("post/nanite/hardware_visibility"))
                .withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).withColorTargetState(ID_COLOR)
                .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.GREATER_THAN_OR_EQUAL, true))
                .withBindGroupLayout(HARDWARE_INPUTS);
        if (topDown) pipeline.withShaderDefine("LFX_NANITE_TEXTURE_Y_DOWN");
        return pipeline.build();
    }

    private static int texelOffset(LumenGpuBufferSlice slice, int bytes) {
        if (slice.offset() % bytes != 0) throw new IllegalArgumentException("Misaligned Nanite texel buffer");
        return Math.toIntExact(slice.offset() / bytes);
    }

    private static LumenGpuBufferSlice offsets(LumenCommandEncoder encoder, int first, int second, int width) {
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var mapped = encoder.transientMemory().allocateGpuMapped(16, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            mapped.data().order(ByteOrder.nativeOrder()).putInt(first).putInt(second).putInt(width).putInt(0);
            return mapped.slice();
        }
    }

    private static Attachments ensure(int width, int height, LumenGpuFormat format, @Nullable Attachments previous, String label) {
        if (previous != null && previous.matches(width, height, format)) return previous;
        var ids = new OwnedColorTarget(label + " primitives", width, height, ID_FORMAT);
        var device = LumenGpu.getDevice();
        LumenGpuTexture depth = null;
        LumenGpuTextureView depthView = null;
        try {
            depth = device.createTexture(label + " depth", LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING
                    | LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_COPY_SRC, format, width, height, 1, 1);
            depthView = device.createTextureView(depth);
        } catch (RuntimeException | Error failure) {
            if (depthView != null) depthView.close();
            if (depth != null) depth.close();
            ids.closeOnFailure(failure);
            throw failure;
        }
        if (previous != null) previous.close();
        return new Attachments(ids, depth, depthView);
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        try { if (resolvedTarget != null) resolvedTarget.close(); }
        finally {
            resolvedTarget = null;
            if (hardwareTarget != null) hardwareTarget.close();
            hardwareTarget = null;
        }
    }
}
