package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenTransientMemory;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.mojang.blaze3d.systems.CommandEncoder;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

/** Thin wrapper forwarding {@link LumenCommandEncoder} to MC 26.2/26.3 CommandEncoder. */
public final class Blaze3dCommandEncoder implements LumenCommandEncoder {
    private final CommandEncoder encoder;
    private final Blaze3dTransientMemory transientMemory;

    public Blaze3dCommandEncoder(CommandEncoder encoder) {
        this.encoder = encoder;
        this.transientMemory = new Blaze3dTransientMemory(encoder.transientMemory());
    }

    @Override public void submit() { encoder.submit(); }
    @Override public LumenTransientMemory transientMemory() { return transientMemory; }

    @Override
    public LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor) {
        return new Blaze3dRenderPass(encoder.createRenderPass(label, Blaze3dConversions.toNative(color), clearColor));
    }

    @Override
    public LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor,
                                            @Nullable LumenGpuTextureView depth, OptionalDouble clearDepth) {
        return new Blaze3dRenderPass(encoder.createRenderPass(
                label, Blaze3dConversions.toNative(color), clearColor,
                depth == null ? null : Blaze3dConversions.toNative(depth), clearDepth));
    }

    @Override
    public LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor,
                                            @Nullable LumenGpuTextureView depth, OptionalDouble clearDepth,
                                            LumenRenderPass.RenderArea area) {
        return new Blaze3dRenderPass(encoder.createRenderPass(
                label, Blaze3dConversions.toNative(color), clearColor,
                depth == null ? null : Blaze3dConversions.toNative(depth), clearDepth,
                Blaze3dConversions.toNative(area)));
    }

    @Override
    public LumenRenderPass createRenderPass(LumenRenderPassDescriptor descriptor) {
        return new Blaze3dRenderPass(encoder.createRenderPass(Blaze3dConversions.toNative(descriptor)));
    }

    @Override
    public void clearColorTexture(LumenGpuTexture texture, Vector4fc color) {
        encoder.clearColorTexture(Blaze3dConversions.toNative(texture), color);
    }

    @Override
    public void clearDepthTexture(LumenGpuTexture texture, double depth) {
        encoder.clearDepthTexture(Blaze3dConversions.toNative(texture), depth);
    }

    @Override
    public void clearColorAndDepthTextures(LumenGpuTexture color, Vector4fc clearColor, LumenGpuTexture depth, double clearDepth) {
        encoder.clearColorAndDepthTextures(Blaze3dConversions.toNative(color), clearColor,
                Blaze3dConversions.toNative(depth), clearDepth);
    }

    @Override
    public void clearColorAndDepthTextures(LumenGpuTexture color, Vector4fc clearColor, LumenGpuTexture depth, double clearDepth,
                                           int x, int y, int width, int height) {
        Blaze3dPipelineCacheOps.clearColorAndDepthRect(encoder, Blaze3dConversions.toNative(color), clearColor,
                Blaze3dConversions.toNative(depth), clearDepth, x, y, width, height);
    }

    @Override
    public void writeToBuffer(LumenGpuBufferSlice slice, ByteBuffer data) {
        encoder.writeToBuffer(Blaze3dConversions.toNative(slice), data);
    }

    @Override
    public void copyToBuffer(LumenGpuBufferSlice source, LumenGpuBufferSlice destination) {
        encoder.copyToBuffer(Blaze3dConversions.toNative(source), Blaze3dConversions.toNative(destination));
    }

    @Override
    public void writeToTexture(LumenGpuTexture texture, ByteBuffer data, int mipLevel, int depthOrLayer,
                               int x, int y, int width, int height) {
        encoder.writeToTexture(Blaze3dConversions.toNative(texture), data, mipLevel, depthOrLayer, x, y, width, height);
    }

    @Override
    public void copyBufferToTexture(LumenGpuBufferSlice source, int srcX, int srcY, int srcRowLength, int srcImageHeight,
                                    LumenGpuTexture destination, int mipLevel, int dstX, int dstY, int dstZ, int width, int height) {
        encoder.copyBufferToTexture(Blaze3dConversions.toNative(source), srcX, srcY, srcRowLength, srcImageHeight,
                Blaze3dConversions.toNative(destination), mipLevel, dstX, dstY, dstZ, width, height);
    }

    @Override
    public void copyTextureToBuffer(LumenGpuTexture source, LumenGpuBuffer destination, long offset, Runnable callback, int mipLevel) {
        encoder.copyTextureToBuffer(Blaze3dConversions.toNative(source), Blaze3dConversions.toNative(destination),
                offset, callback, mipLevel);
    }

    @Override
    public void copyTextureToBuffer(LumenGpuTexture source, LumenGpuBuffer destination, long offset, Runnable callback,
                                    int mipLevel, int x, int y, int width, int height) {
        encoder.copyTextureToBuffer(Blaze3dConversions.toNative(source), Blaze3dConversions.toNative(destination),
                offset, callback, mipLevel, x, y, width, height);
    }

    @Override
    public void copyTextureToTexture(LumenGpuTexture source, LumenGpuTexture destination, int mipLevel,
                                     int dstX, int dstY, int srcX, int srcY, int width, int height) {
        encoder.copyTextureToTexture(Blaze3dConversions.toNative(source), Blaze3dConversions.toNative(destination),
                mipLevel, dstX, dstY, srcX, srcY, width, height);
    }

    @Override
    public LumenGpuFence createFence() {
        return new Blaze3dGpuFence(encoder.createFence());
    }

    @Override public Object nativeHandle() { return encoder; }
}
