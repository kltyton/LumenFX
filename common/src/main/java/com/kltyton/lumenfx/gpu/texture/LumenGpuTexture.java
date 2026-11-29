package com.kltyton.lumenfx.gpu.texture;

import org.jspecify.annotations.Nullable;

/** Backend-agnostic GPU texture resource. */
public interface LumenGpuTexture extends AutoCloseable {
    int USAGE_COPY_DST = 1;
    int USAGE_COPY_SRC = 2;
    int USAGE_TEXTURE_BINDING = 4;
    int USAGE_RENDER_ATTACHMENT = 8;
    int USAGE_CUBEMAP_COMPATIBLE = 16;
    /** Extended storage-image bit (matches ComputeUsage.STORAGE_IMAGE on Blaze3D/Vulkan and image2D on DirectGL). */
    int USAGE_STORAGE = 1 << 5;

    int getWidth(int mipLevel);
    int getHeight(int mipLevel);
    int getDepthOrLayers();
    int getMipLevels();
    LumenGpuFormat getFormat();
    int usage();
    String getLabel();
    boolean isClosed();

    /** Native OpenGL texture ID when running on an OpenGL backend, or 0 otherwise. */
    default int glHandle() { return 0; }

    /** Native OpenGL texture target (e.g. GL_TEXTURE_2D / GL_TEXTURE_2D_ARRAY / GL_TEXTURE_3D / GL_TEXTURE_CUBE_MAP). */
    default int glTarget() { return 0x0DE1; }

    /** True when this texture represents a 3D volume texture. */
    default boolean isVolume() { return glTarget() == 0x806F; }

    /** True when this texture represents a cubemap array texture. */
    default boolean isCubeArray() { return glTarget() == 0x9009; }

    /** Optional sample-only native storage descriptor (e.g. NativeTextureStorage) for block-compressed/custom formats. */
    default @Nullable Object sampledStorageMetadata() { return null; }

    /** Underlying backend object (e.g., Blaze3D/RenderPearl GpuTexture) for backend-specific bridges. */
    default Object nativeHandle() { return this; }

    @Override
    void close();
}
