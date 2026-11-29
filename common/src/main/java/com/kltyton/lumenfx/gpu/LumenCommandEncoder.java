package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

/** Backend-agnostic command encoder for render passes, transfers, clears, and fences. */
public interface LumenCommandEncoder {
    void submit();
    LumenTransientMemory transientMemory();

    LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor);

    LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor,
                                     @Nullable LumenGpuTextureView depth, OptionalDouble clearDepth);

    LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor,
                                     @Nullable LumenGpuTextureView depth, OptionalDouble clearDepth,
                                     LumenRenderPass.RenderArea area);

    LumenRenderPass createRenderPass(LumenRenderPassDescriptor descriptor);

    void clearColorTexture(LumenGpuTexture texture, Vector4fc color);
    void clearDepthTexture(LumenGpuTexture texture, double depth);
    void clearColorAndDepthTextures(LumenGpuTexture color, Vector4fc clearColor, LumenGpuTexture depth, double clearDepth);
    void clearColorAndDepthTextures(LumenGpuTexture color, Vector4fc clearColor, LumenGpuTexture depth, double clearDepth,
                                    int x, int y, int width, int height);

    void writeToBuffer(LumenGpuBufferSlice slice, ByteBuffer data);
    void copyToBuffer(LumenGpuBufferSlice source, LumenGpuBufferSlice destination);

    void writeToTexture(LumenGpuTexture texture, ByteBuffer data, int mipLevel, int depthOrLayer,
                        int x, int y, int width, int height);

    void copyBufferToTexture(LumenGpuBufferSlice source, int srcX, int srcY, int srcRowLength, int srcImageHeight,
                             LumenGpuTexture destination, int mipLevel, int dstX, int dstY, int dstZ, int width, int height);

    void copyTextureToBuffer(LumenGpuTexture source, LumenGpuBuffer destination, long offset, Runnable callback, int mipLevel);

    void copyTextureToBuffer(LumenGpuTexture source, LumenGpuBuffer destination, long offset, Runnable callback,
                             int mipLevel, int x, int y, int width, int height);

    void copyTextureToTexture(LumenGpuTexture source, LumenGpuTexture destination, int mipLevel,
                              int dstX, int dstY, int srcX, int srcY, int width, int height);

    LumenGpuFence createFence();

    /** Underlying backend CommandEncoder (e.g., Blaze3D/RenderPearl CommandEncoder). */
    default Object nativeHandle() { return this; }
}
