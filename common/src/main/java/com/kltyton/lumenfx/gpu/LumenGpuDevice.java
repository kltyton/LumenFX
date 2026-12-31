package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompiledPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenMaterialLinks;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.nio.ByteBuffer;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import java.util.List;

/** Backend-agnostic GPU device interface backed by Blaze3D/RenderPearl (26.2/26.3) or LWJGL OpenGL (1.20.1–26.1.2). */
public interface LumenGpuDevice extends AutoCloseable {
    boolean isOpenGl();
    boolean isVulkan();

    /** True only for hosts whose shader and texture reloads precede effect installation. */
    default boolean supportsMaterialReloadPrewarm() { return false; }

    /** Optional nonblocking submission for standard material shaders during a reload. */
    default @Nullable LumenMaterialLinks openMaterialLinks() { return null; }

    LumenDeviceInfo getDeviceInfo();
    LumenCommandEncoder createCommandEncoder();

    LumenGpuSampler createSampler(LumenAddressMode addressU, LumenAddressMode addressV,
                                  LumenFilterMode minFilter, LumenFilterMode magFilter,
                                  int maxAnisotropy, OptionalDouble maxLod);

    LumenGpuTexture createTexture(@Nullable Supplier<String> label, int usage, LumenGpuFormat format,
                                  int width, int height, int depthOrLayers, int mipLevels);

    default LumenGpuTexture createTexture(@Nullable String label, int usage, LumenGpuFormat format,
                                          int width, int height, int depthOrLayers, int mipLevels) {
        return createTexture(label == null ? null : () -> label, usage, format, width, height, depthOrLayers, mipLevels);
    }

    /** Adopts an existing OpenGL texture object (2D / 2D_ARRAY / 3D / CUBE_MAP / CUBE_MAP_ARRAY) as a managed {@link LumenGpuTexture}. */
    default LumenGpuTexture adoptGlTexture(int glId, int glTarget, @Nullable String label, int usage,
                                           @Nullable LumenGpuFormat format, int width, int height,
                                           int depthOrLayers, int mipLevels, boolean owned,
                                           @Nullable Object storageMetadata) {
        throw new UnsupportedOperationException("adoptGlTexture is only supported on OpenGL backends");
    }

    default LumenGpuTexture adoptGlTexture(int glId, int glTarget, @Nullable String label, int usage,
                                           LumenGpuFormat format, int width, int height,
                                           int depthOrLayers, int mipLevels, boolean owned) {
        return adoptGlTexture(glId, glTarget, label, usage, format, width, height, depthOrLayers, mipLevels, owned, null);
    }

    LumenGpuTextureView createTextureView(LumenGpuTexture texture);
    LumenGpuTextureView createTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels);

    /** Creates an sRGB format-aliased view over linear RGBA8 storage (2D or cubemap). */
    default LumenGpuTextureView createSrgbTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels, boolean cube) {
        throw new UnsupportedOperationException("createSrgbTextureView is not supported on this backend");
    }

    /** Creates a single-layer 2D view into a cubemap or 2D array texture. */
    default LumenGpuTextureView createLayerTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels, int layer) {
        return createTextureView(texture, baseMipLevel, mipLevels);
    }

    /** Creates an array-sampling view over a physical 2D array texture. */
    default LumenGpuTextureView createArrayTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels) {
        return createTextureView(texture, baseMipLevel, mipLevels);
    }

    LumenGpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, long size);
    LumenGpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, ByteBuffer initialData);

    LumenRenderTarget createTextureTarget(@Nullable String label, int width, int height,
                                          boolean useDepth, LumenGpuFormat colorFormat);

    default LumenRenderTarget createTextureTarget(@Nullable String label, int width, int height, boolean useDepth) {
        return createTextureTarget(label, width, height, useDepth, LumenGpuFormat.RGBA8_UNORM);
    }

    LumenCompiledPipeline precompilePipeline(LumenRenderPipeline pipeline);
    LumenCompiledPipeline precompilePipeline(LumenRenderPipeline pipeline, LumenShaderSource shaderSource);
    void releasePipeline(LumenRenderPipeline pipeline);
    void clearPipelineCache();

    /** Host world-rendering pipelines eligible for surface-capture variant prewarming on this backend. */
    default List<LumenRenderPipeline> standardWorldPipelines() {
        return List.of();
    }

    /** Underlying native device (e.g., Blaze3D/RenderPearl GpuDevice). */
    default Object nativeHandle() { return this; }

    @Override
    default void close() { }
}
