package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteBuffer;
import org.jspecify.annotations.Nullable;

/**
 * Optional Vulkan backend extension service registered ONLY on MC 26.2 / 26.3 targets.
 * Remains {@code null} on OpenGL-only MC versions (1.20.1 / 1.21.1 / 26.1.2) so shared engine
 * code never imports {@code com.mojang.blaze3d.vulkan.*} or LWJGL Vulkan classes.
 */
public interface LumenVulkanBridge {
    final class Holder {
        private static volatile @Nullable LumenVulkanBridge instance;
        public static void install(@Nullable LumenVulkanBridge bridge) { instance = bridge; }
        public static @Nullable LumenVulkanBridge get() { return instance; }
    }

    static @Nullable LumenVulkanBridge get() { return Holder.get(); }
    static void install(@Nullable LumenVulkanBridge bridge) { Holder.install(bridge); }

    static LumenVulkanBridge require() {
        LumenVulkanBridge bridge = Holder.get();
        if (bridge == null) {
            throw new IllegalStateException("Vulkan bridge is not available on this OpenGL-only backend");
        }
        return bridge;
    }

    boolean supportsHardwareMotionLog(LumenGpuDevice device);
    boolean supportsDualSourceBlend(LumenGpuDevice device);
    boolean supportsFragmentStoresAndAtomics(LumenGpuDevice device);
    int max3DTextureSize(LumenGpuDevice device);
    int maxCubeTextureSize(LumenGpuDevice device);
    float supportedSamplerLodBias(LumenGpuDevice device);
    void releasePipeline(LumenRenderPipeline pipeline);

    /** Rotate transient transfer allocations between reload batches, outside a render pass. */
    void submitTextureTransfers(LumenGpuDevice device);

    /** Checks optimal-tiling VK format features for linear sampling + transfer-dst (used by energy tables & RVT). */
    boolean supportsOptimalSampleFilterTransfer(LumenGpuDevice device, int vkFormat);

    /** Creates the Vulkan ComputeRuntime instance (returned as Object to keep HAL independent of client.render). */
    Object createComputeRuntime(LumenGpuDevice device);

    /** Checks whether a TextureStorageFormat supports Vulkan 3D grid storage + filtering. */
    boolean supportsGridFormat(LumenGpuDevice device, Object textureStorageFormat);

    /** Creates the Vulkan ComputeVolume instance from a ComputeVolume.Payload. */
    Object createComputeVolume(LumenGpuDevice device, String label, Object payload);

    /** Creates a 2D-array Vulkan storage VkImageView over a cubemap color texture. */
    long createCubeStorageView(LumenGpuDevice device, LumenGpuTexture texture, LumenGpuFormat format);

    /** Destroys a Vulkan VkImageView on the Vulkan command encoder's deferred destroy queue. */
    void destroyImageView(LumenGpuDevice device, long imageView);

    /** Copies all 6 depth faces between two Vulkan cubemap depth textures. */
    void copyCubeDepth(LumenGpuDevice device, LumenGpuTexture source, LumenGpuTexture destination, int size);

    /** Copies all 6 depth faces of a Vulkan cubemap into 6 atlas rectangles on a 2D depth texture. */
    void copyCubeDepthToAtlas(LumenGpuDevice device, LumenGpuTexture source, LumenGpuTexture destination, int size, int[] x, int[] y);

    /** Uploads a PreparedTexture in its native compressed/uncompressed format onto Vulkan. */
    LumenGpuTexture uploadNativeTexture(LumenGpuDevice device, Object preparedTexture, Object nativeTextureStorage);

    /** Creates a sampled view for a Vulkan native source texture (or default view if not a SourceVulkanTexture). */
    LumenGpuTextureView createNativeTextureView(LumenGpuDevice device, LumenGpuTexture texture);

    /** Creates a raster array view for a ComputeTexture whose backing image may be a SourceVulkanTexture. */
    LumenGpuTextureView createNativeRasterArrayView(LumenGpuDevice device, Object computeTexture);

    /** Wraps an uploaded Vulkan array source texture as a ComputeTexture. */
    Object wrapUploadedNativeArray(LumenGpuDevice device, LumenGpuTexture texture);

    /** Allocates a physical Vulkan virtual-texture tile atlas. */
    LumenGpuTexture createNativeTileAtlas(LumenGpuDevice device, String label, int size, Object nativeTextureStorage, boolean linear);

    /** Uploads one tile into a Vulkan native tile atlas. */
    void writeNativeTile(LumenGpuDevice device, LumenGpuTexture atlas, int x, int y, int size, ByteBuffer pixels);
}
