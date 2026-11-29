package com.kltyton.lumenfx.gpu.texture;

/** Backend-agnostic view into a subresource range of a {@link LumenGpuTexture}. */
public interface LumenGpuTextureView extends AutoCloseable {
    LumenGpuTexture texture();
    int baseMipLevel();
    int mipLevels();
    int getWidth(int mipLevel);
    int getHeight(int mipLevel);
    boolean isClosed();

    /** Native OpenGL texture ID for this view (may differ from base texture for texture views). */
    default int glHandle() { return texture().glHandle(); }

    /** Base mip level for OpenGL FBO attachment / glTextureView subresources (0 when view is an alias). */
    default int glFboMipLevel() { return baseMipLevel(); }

    /** Selected single array/cube layer index, or -1 if this view covers all layers. */
    default int selectedImageLayer() { return -1; }

    /** True when this view samples a 2D array texture as sampler2DArray. */
    default boolean samplesImageArray() { return false; }

    /** True when this view is an sRGB format alias over linear storage. */
    default boolean isSrgbAlias() { return false; }

    /** Native Vulkan VkImageView handle when running on Vulkan, or 0L otherwise. */
    default long vkImageViewHandle() { return 0L; }

    /** Underlying backend object (e.g., Blaze3D/RenderPearl GpuTextureView). */
    default Object nativeHandle() { return this; }

    @Override
    void close();
}
