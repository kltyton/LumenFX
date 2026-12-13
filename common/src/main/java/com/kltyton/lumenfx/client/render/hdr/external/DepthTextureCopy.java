package com.kltyton.lumenfx.client.render.hdr.external;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.client.render.frame.FrameResourceReleaser;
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
import java.util.OptionalDouble;
import org.jspecify.annotations.Nullable;

/**
 * Copies depth textures safely across host, Iris shaderpack, and internal render targets.
 * Uses Blaze3D {@code copyTextureToTexture} only when formats, dimensions, and copy usage flags
 * all permit it. OpenGL depth blits require matching formats. Format conversion uses a fullscreen
 * depth pass and stages through an owned attachment when the external GL target is copy-only.
 */
public final class DepthTextureCopy implements AutoCloseable {
    public enum Mode {
        NO_OP,
        DIRECT_COPY,
        GL_BLIT,
        SHADER_PASS,
        SHADER_THEN_GL_BLIT,
        UNSUPPORTED
    }

    private @Nullable LumenRenderPipeline shaderPipeline;
    private @Nullable OwnedColorTarget shaderColorSlot;
    private @Nullable LumenGpuTexture shaderDepthSlot;
    private @Nullable LumenGpuTexture cachedSourceTexture;
    private @Nullable LumenGpuTextureView cachedSourceView;
    private @Nullable LumenGpuTexture cachedDestTexture;
    private @Nullable LumenGpuTextureView cachedDestView;

    /**
     * Pure capability-based copy strategy selector, kept free of live GL/Vulkan calls so every
     * external/Iris depth usage-flag combination can be verified deterministically in unit tests.
     */
    public static Mode selectMode(
            LumenGpuFormat sourceFormat, int sourceWidth, int sourceHeight, int sourceUsage, boolean sourceGl,
            LumenGpuFormat destFormat, int destWidth, int destHeight, int destUsage, boolean destGl,
            boolean sameTexture) {
        if (sameTexture) {
            return Mode.NO_OP;
        }
        boolean sameFormat = sourceFormat == destFormat;
        if (sameFormat
                && sourceWidth == destWidth
                && sourceHeight == destHeight
                && (sourceUsage & LumenGpuTexture.USAGE_COPY_SRC) != 0
                && (destUsage & LumenGpuTexture.USAGE_COPY_DST) != 0) {
            return Mode.DIRECT_COPY;
        }
        if (sourceGl && destGl && sameFormat) {
            return Mode.GL_BLIT;
        }
        if ((sourceUsage & LumenGpuTexture.USAGE_TEXTURE_BINDING) != 0) {
            if ((destUsage & LumenGpuTexture.USAGE_RENDER_ATTACHMENT) != 0) {
                return Mode.SHADER_PASS;
            }
            if (sourceGl && destGl) {
                return Mode.SHADER_THEN_GL_BLIT;
            }
        }
        return Mode.UNSUPPORTED;
    }

    public void copy(LumenCommandEncoder encoder, LumenGpuTexture source, LumenGpuTexture destination, GlSceneTransfer glTransfer) {
        LumenGpu.assertOnRenderThread();
        Objects.requireNonNull(encoder, "encoder");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(destination, "destination");
        int sourceWidth = source.getWidth(0);
        int sourceHeight = source.getHeight(0);
        int destWidth = destination.getWidth(0);
        int destHeight = destination.getHeight(0);
        Mode mode = selectMode(
                source.getFormat(), sourceWidth, sourceHeight, source.usage(), source.glHandle() != 0,
                destination.getFormat(), destWidth, destHeight, destination.usage(), destination.glHandle() != 0,
                Objects.equals(source, destination));
        switch (mode) {
            case NO_OP -> { }
            case DIRECT_COPY -> encoder.copyTextureToTexture(
                    source, destination, 0, 0, 0, 0, 0, destWidth, destHeight);
            case GL_BLIT -> glTransfer.transferDepth(
                    source, sourceWidth, sourceHeight, destination, destWidth, destHeight);
            case SHADER_PASS -> copyWithShader(encoder, source, sourceWidth, sourceHeight, destination, destWidth, destHeight);
            case SHADER_THEN_GL_BLIT -> copyViaShaderDepthSlot(encoder, source, sourceWidth, sourceHeight,
                    destination, destWidth, destHeight, glTransfer);
            case UNSUPPORTED -> throw new IllegalStateException(
                    "Cannot copy depth texture '" + source.getLabel() + "' (format=" + source.getFormat()
                            + ", usage=" + source.usage() + ") into '" + destination.getLabel()
                            + "' (format=" + destination.getFormat() + ", usage=" + destination.usage() + ")");
        }
    }

    private void copyViaShaderDepthSlot(LumenCommandEncoder encoder, LumenGpuTexture source, int sourceWidth, int sourceHeight,
                                       LumenGpuTexture destination, int destWidth, int destHeight, GlSceneTransfer glTransfer) {
        LumenGpuTexture previous = null;
        if (shaderDepthSlot == null || shaderDepthSlot.getFormat() != destination.getFormat()
                || shaderDepthSlot.getWidth(0) != destWidth || shaderDepthSlot.getHeight(0) != destHeight) {
            previous = shaderDepthSlot;
            shaderDepthSlot = LumenGpu.getDevice().createTexture(() -> "LumenFX temporary depth copy attachment",
                    LumenGpuTexture.USAGE_RENDER_ATTACHMENT, destination.getFormat(), destWidth, destHeight, 1, 1);
        }
        try {
            copyWithShader(encoder, source, sourceWidth, sourceHeight, shaderDepthSlot, destWidth, destHeight);
            glTransfer.transferDepth(shaderDepthSlot, destWidth, destHeight, destination, destWidth, destHeight);
        } finally {
            if (previous != null) {
                FrameResourceReleaser.closeAtFrameEnd(previous);
            }
        }
    }

    public int prewarm() {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        device.precompilePipeline(ensureShaderPipeline());
        return 1;
    }

    private LumenRenderPipeline ensureShaderPipeline() {
        if (shaderPipeline == null) {
            shaderPipeline = LumenRenderPipeline.builder()
                    .withLocation(LumenFx.id("pipeline/depth/copy"))
                    .withVertexShader(LumenFx.id("post/fullscreen"))
                    .withFragmentShader(LumenFx.id("post/depth/copy_depth"))
                    .withCull(false)
                    .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                    .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.ALWAYS_PASS, true))
                    .withColorTargetState(new LumenColorTargetState(Optional.empty(), LumenGpuFormat.R8_UNORM, 0))
                    .withBindGroupLayout(LumenBindGroupLayout.builder()
                            .withSampler("SourceDepth")
                            .withUniform("DepthCopyInfo", LumenUniformType.UNIFORM_BUFFER)
                            .build())
                    .build();
        }
        return shaderPipeline;
    }

    private void copyWithShader(LumenCommandEncoder encoder, LumenGpuTexture source, int sourceWidth, int sourceHeight,
                                LumenGpuTexture destination, int destWidth, int destHeight) {
        LumenRenderPipeline pipeline = ensureShaderPipeline();
        if (shaderColorSlot == null || shaderColorSlot.width != destWidth || shaderColorSlot.height != destHeight) {
            if (shaderColorSlot != null) {
                FrameResourceReleaser.closeAtFrameEnd(shaderColorSlot);
            }
            shaderColorSlot = new OwnedColorTarget("LumenFX depth copy raster slot", destWidth, destHeight, LumenGpuFormat.R8_UNORM);
        }
        LumenGpuTextureView sourceView = viewForSource(source);
        LumenGpuTextureView destView = viewForDest(destination);
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        LumenGpuBufferSlice info;
        try (var uniform = encoder.transientMemory().allocateGpuMapped(16, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            uniform.data().order(ByteOrder.nativeOrder())
                    .putInt(sourceWidth).putInt(sourceHeight).putInt(destWidth).putInt(destHeight);
            info = uniform.slice();
        }
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        var descriptor = LumenRenderPassDescriptor.create(() -> "LumenFX depth copy")
                .withColorAttachment(Objects.requireNonNull(shaderColorSlot.getColorTextureView()))
                .withDepthAttachment(destView, OptionalDouble.empty())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, destWidth, destHeight));
        try (var pass = encoder.createRenderPass(descriptor)) {
            pass.setPipeline(shaderPipeline);
            pass.setUniform("DepthCopyInfo", info);
            pass.bindTexture("SourceDepth", sourceView, sampler);
            pass.draw(3, 1, 0, 0);
        }
    }

    private LumenGpuTextureView viewForSource(LumenGpuTexture source) {
        if (cachedSourceView != null && Objects.equals(cachedSourceTexture, source) && !cachedSourceView.isClosed()) {
            return cachedSourceView;
        }
        if (cachedSourceView != null && !cachedSourceView.isClosed()) {
            FrameResourceReleaser.closeAtFrameEnd(cachedSourceView);
        }
        cachedSourceTexture = source;
        cachedSourceView = LumenGpu.getDevice().createTextureView(source);
        return cachedSourceView;
    }

    private LumenGpuTextureView viewForDest(LumenGpuTexture destination) {
        if (cachedDestView != null && Objects.equals(cachedDestTexture, destination) && !cachedDestView.isClosed()) {
            return cachedDestView;
        }
        if (cachedDestView != null && !cachedDestView.isClosed()) {
            FrameResourceReleaser.closeAtFrameEnd(cachedDestView);
        }
        cachedDestTexture = destination;
        cachedDestView = LumenGpu.getDevice().createTextureView(destination);
        return cachedDestView;
    }

    public void endFrame() {
        if (cachedSourceView != null && !cachedSourceView.isClosed()) {
            FrameResourceReleaser.closeAtFrameEnd(cachedSourceView);
        }
        if (cachedDestView != null && !cachedDestView.isClosed()) {
            FrameResourceReleaser.closeAtFrameEnd(cachedDestView);
        }
        cachedSourceTexture = null;
        cachedSourceView = null;
        cachedDestTexture = null;
        cachedDestView = null;
    }

    @Override
    public void close() {
        if (cachedSourceView != null && !cachedSourceView.isClosed()) {
            cachedSourceView.close();
        }
        if (cachedDestView != null && !cachedDestView.isClosed()) {
            cachedDestView.close();
        }
        cachedSourceTexture = null;
        cachedSourceView = null;
        cachedDestTexture = null;
        cachedDestView = null;
        if (shaderColorSlot != null) {
            shaderColorSlot.close();
            shaderColorSlot = null;
        }
        if (shaderDepthSlot != null) {
            shaderDepthSlot.close();
            shaderDepthSlot = null;
        }
        shaderPipeline = null;
    }
}
