package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.client.render.compute.ComputeTexture;
import com.kltyton.lumenfx.client.render.compute.ComputeVolume;
import com.kltyton.lumenfx.client.render.compute.VulkanComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.VulkanComputeVolume;
import com.kltyton.lumenfx.client.render.compute.VulkanEnabledFeatures;
import com.kltyton.lumenfx.client.render.compute.mixin.VulkanCommandBufferAccess;
import com.kltyton.lumenfx.client.render.texture.layer.TextureLayerViews;
import com.kltyton.lumenfx.client.resource.texture.PreparedTexture;
import com.kltyton.lumenfx.client.resource.texture.TextureMetadata;
import com.kltyton.lumenfx.client.resource.texture.TextureStorageFormat;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureCreation;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureStorage;
import com.kltyton.lumenfx.client.resource.texture.storage.SourceVulkanTexture;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenVulkanBridge;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import com.mojang.blaze3d.vulkan.VulkanConst;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuBuffer;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import com.mojang.blaze3d.vulkan.VulkanUtils;
import java.nio.ByteBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkImageViewUsageCreateInfo;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;
import org.lwjgl.vulkan.VkPhysicalDeviceProperties;

/** MC 26.2 / 26.3 Vulkan implementation of {@link LumenVulkanBridge}. */
public final class Blaze3dVulkanBridge implements LumenVulkanBridge {
    public static final Blaze3dVulkanBridge INSTANCE = new Blaze3dVulkanBridge();

    private static GpuDevice nativeDevice(LumenGpuDevice device) {
        return Blaze3dConversions.toNative(device);
    }

    private static VulkanDevice vulkan(LumenGpuDevice device) {
        GpuDevice nativeDev = nativeDevice(device);
        if (!(nativeDev.backend instanceof VulkanDevice vk)) {
            throw new IllegalStateException("Expected Vulkan backend but got " + nativeDev.backend.getClass().getName());
        }
        return vk;
    }

    @Override
    public boolean supportsHardwareMotionLog(LumenGpuDevice device) {
        if (!device.isVulkan()) return false;
        if (VulkanEnabledFeatures.isRecorded()) {
            return VulkanEnabledFeatures.fragmentStoresAndAtomics() && VulkanEnabledFeatures.geometryShader();
        }
        VulkanDevice vk = vulkan(device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceFeatures supported = VkPhysicalDeviceFeatures.calloc(stack);
            VK12.vkGetPhysicalDeviceFeatures(vk.vkDevice().getPhysicalDevice(), supported);
            return supported.fragmentStoresAndAtomics() && supported.geometryShader();
        }
    }

    @Override
    public boolean supportsDualSourceBlend(LumenGpuDevice device) {
        if (!device.isVulkan()) return false;
        VulkanDevice vk = vulkan(device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceFeatures supported = VkPhysicalDeviceFeatures.calloc(stack);
            VK12.vkGetPhysicalDeviceFeatures(vk.vkDevice().getPhysicalDevice(), supported);
            return supported.dualSrcBlend();
        }
    }

    @Override
    public boolean supportsFragmentStoresAndAtomics(LumenGpuDevice device) {
        if (!device.isVulkan()) return false;
        if (VulkanEnabledFeatures.isRecorded()) {
            return VulkanEnabledFeatures.fragmentStoresAndAtomics();
        }
        VulkanDevice vk = vulkan(device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceFeatures supported = VkPhysicalDeviceFeatures.calloc(stack);
            VK12.vkGetPhysicalDeviceFeatures(vk.vkDevice().getPhysicalDevice(), supported);
            return supported.fragmentStoresAndAtomics();
        }
    }

    @Override
    public int max3DTextureSize(LumenGpuDevice device) {
        VulkanDevice vk = vulkan(device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceProperties(vk.vkDevice().getPhysicalDevice(), properties);
            return properties.limits().maxImageDimension3D();
        }
    }

    @Override
    public int maxCubeTextureSize(LumenGpuDevice device) {
        VulkanDevice vk = vulkan(device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceProperties(vk.vkDevice().getPhysicalDevice(), properties);
            return properties.limits().maxImageDimensionCube();
        }
    }

    @Override
    public float supportedSamplerLodBias(LumenGpuDevice device) {
        VulkanDevice vk = vulkan(device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceProperties properties = VkPhysicalDeviceProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceProperties(vk.vkDevice().getPhysicalDevice(), properties);
            return properties.limits().maxSamplerLodBias();
        }
    }

    @Override
    public void releasePipeline(LumenRenderPipeline pipeline) {
        LumenGpuDevice device = LumenGpu.tryGetDevice();
        if (device != null) {
            device.releasePipeline(pipeline);
        }
    }

    @Override
    public boolean supportsOptimalSampleFilterTransfer(LumenGpuDevice device, int vkFormat) {
        VulkanDevice vk = vulkan(device);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceFormatProperties(vk.vkDevice().getPhysicalDevice(), vkFormat, properties);
            int required = VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT
                    | VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT
                    | VK12.VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
            return (properties.optimalTilingFeatures() & required) == required;
        }
    }

    @Override
    public Object createComputeRuntime(LumenGpuDevice device) {
        GpuDevice nativeDev = nativeDevice(device);
        return new VulkanComputeRuntime(nativeDev, vulkan(device));
    }

    @Override
    public boolean supportsGridFormat(LumenGpuDevice device, Object textureStorageFormat) {
        return VulkanComputeVolume.supportsGridFormat(vulkan(device), (TextureStorageFormat) textureStorageFormat);
    }

    @Override
    public Object createComputeVolume(LumenGpuDevice device, String label, Object payload) {
        return new VulkanComputeVolume(vulkan(device), label, (ComputeVolume.Payload) payload);
    }

    @Override
    public long createCubeStorageView(LumenGpuDevice device, LumenGpuTexture texture, LumenGpuFormat format) {
        VulkanDevice vk = vulkan(device);
        VulkanGpuTexture vkTexture = (VulkanGpuTexture) Blaze3dConversions.toNative(texture);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewUsageCreateInfo usage = VkImageViewUsageCreateInfo.calloc(stack)
                    .sType$Default().usage(VK12.VK_IMAGE_USAGE_STORAGE_BIT);
            VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack)
                    .sType$Default().pNext(usage.address())
                    .image(vkTexture.vkImage())
                    .viewType(VK12.VK_IMAGE_VIEW_TYPE_2D_ARRAY)
                    .format(VulkanConst.toVk(Blaze3dConversions.toNative(format)));
            info.subresourceRange()
                    .aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1)
                    .baseArrayLayer(0).layerCount(6);
            var result = stack.callocLong(1);
            VulkanUtils.crashIfFailure(vk, VK12.vkCreateImageView(vk.vkDevice(), info, null, result),
                    "Failed to create cube storage array view");
            return result.get(0);
        }
    }

    @Override
    public void destroyImageView(LumenGpuDevice device, long imageView) {
        if (imageView == 0L) return;
        VulkanDevice vk = vulkan(device);
        vk.createCommandEncoder().queueForDestroy(() -> VK12.vkDestroyImageView(vk.vkDevice(), imageView, null));
    }

    @Override
    public void copyCubeDepth(LumenGpuDevice device, LumenGpuTexture source, LumenGpuTexture destination, int size) {
        VulkanDevice vk = vulkan(device);
        VulkanGpuTexture vkInput = (VulkanGpuTexture) Blaze3dConversions.toNative(source);
        VulkanGpuTexture vkOutput = (VulkanGpuTexture) Blaze3dConversions.toNative(destination);
        VkCommandBuffer command = ((VulkanCommandBufferAccess) vk.createCommandEncoder()).lumenfx$commandBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanCommandEncoder.memoryBarrier(command, stack);
            VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
            region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_DEPTH_BIT).mipLevel(0).baseArrayLayer(0).layerCount(6);
            region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_DEPTH_BIT).mipLevel(0).baseArrayLayer(0).layerCount(6);
            region.srcOffset().set(0, 0, 0);
            region.dstOffset().set(0, 0, 0);
            region.extent().set(size, size, 1);
            VK12.vkCmdCopyImage(command, vkInput.vkImage(), VK12.VK_IMAGE_LAYOUT_GENERAL,
                    vkOutput.vkImage(), VK12.VK_IMAGE_LAYOUT_GENERAL, region);
            VulkanCommandEncoder.memoryBarrier(command, stack);
        }
    }

    @Override
    public void copyCubeDepthToAtlas(LumenGpuDevice device, LumenGpuTexture source, LumenGpuTexture destination,
                                     int size, int[] x, int[] y) {
        VulkanDevice vk = vulkan(device);
        VulkanGpuTexture vkInput = (VulkanGpuTexture) Blaze3dConversions.toNative(source);
        VulkanGpuTexture vkOutput = (VulkanGpuTexture) Blaze3dConversions.toNative(destination);
        VkCommandBuffer command = ((VulkanCommandBufferAccess) vk.createCommandEncoder()).lumenfx$commandBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanCommandEncoder.memoryBarrier(command, stack);
            VkImageCopy.Buffer regions = VkImageCopy.calloc(6, stack);
            for (int face = 0; face < 6; face++) {
                VkImageCopy region = regions.get(face);
                region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_DEPTH_BIT).mipLevel(0).baseArrayLayer(face).layerCount(1);
                region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_DEPTH_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
                region.srcOffset().set(0, 0, 0);
                region.dstOffset().set(x[face], y[face], 0);
                region.extent().set(size, size, 1);
            }
            VK12.vkCmdCopyImage(command, vkInput.vkImage(), VK12.VK_IMAGE_LAYOUT_GENERAL,
                    vkOutput.vkImage(), VK12.VK_IMAGE_LAYOUT_GENERAL, regions);
            VulkanCommandEncoder.memoryBarrier(command, stack);
        }
    }

    @Override
    public void submitTextureTransfers(LumenGpuDevice device) {
        // This is the same backend encoder used by uploadNativeTexture. Submitting
        // the frontend wrapper here would also end the profiler's current frame.
        vulkan(device).createCommandEncoder().submit();
    }

    @Override
    public LumenGpuTexture uploadNativeTexture(LumenGpuDevice device, Object preparedObj, Object storageObj) {
        VulkanDevice vk = vulkan(device);
        PreparedTexture source = (PreparedTexture) preparedObj;
        NativeTextureStorage storage = (NativeTextureStorage) storageObj;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (source.array() || source.cube()) {
                VkPhysicalDeviceProperties limits = VkPhysicalDeviceProperties.calloc(stack);
                VK12.vkGetPhysicalDeviceProperties(vk.vkDevice().getPhysicalDevice(), limits);
                if ((source.array() || source.cubeArray()) && source.layers() > limits.limits().maxImageArrayLayers()) {
                    throw new IllegalArgumentException("Source texture array exceeds the Vulkan layer limit: " + source.id());
                }
                if ((source.cube() || source.cubeArray()) && source.metadata().width() > limits.limits().maxImageDimensionCube()) {
                    throw new IllegalArgumentException("Source cubemap exceeds the Vulkan face limit: " + source.id());
                }
            }
            VkPhysicalDeviceFeatures features = VkPhysicalDeviceFeatures.calloc(stack);
            VK12.vkGetPhysicalDeviceFeatures(vk.vkDevice().getPhysicalDevice(), features);
            if (storage.format().compressed() && !features.textureCompressionBC()) {
                throw new IllegalStateException("Source texture requires Vulkan textureCompressionBC: " + source.id());
            }
            if (source.cubeArray() && !features.imageCubeArray()) {
                throw new IllegalStateException("Source texture requires Vulkan imageCubeArray: " + source.id());
            }
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            VK12.vkGetPhysicalDeviceFormatProperties(vk.vkDevice().getPhysicalDevice(), storage.vkFormat(), properties);
            int required = VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK12.VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
            if (source.metadata().minMag() != TextureMetadata.FilterMode.POINT
                    || source.metadata().mip() != TextureMetadata.FilterMode.POINT) {
                required |= VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
            }
            if ((properties.optimalTilingFeatures() & required) != required) {
                throw new IllegalStateException("Vulkan source texture format lacks sample/filter/upload support: " + storage);
            }
        }
        SourceVulkanTexture texture = SourceVulkanTexture.create(vk, "LumenFX " + source.id(),
                source.metadata().width(), source.metadata().height(), source.layers(), source.mips().size(),
                source.cube(), source.cubeArray(), storage);
        try {
            VulkanCommandEncoder encoder = vk.createCommandEncoder();
            VkCommandBuffer commands = ((VulkanCommandBufferAccess) encoder).lumenfx$commandBuffer();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                for (int level = 0; level < source.mips().size(); level++) {
                    GpuBufferSlice staging = encoder.transientMemory().uploadStaging(source.mips().get(level).duplicate(),
                            SourceVulkanTexture.uploadAlignment(storage), LumenGpuBuffer.USAGE_COPY_SRC);
                    VkBufferImageCopy.Buffer region = VkBufferImageCopy.calloc(1, stack);
                    region.bufferOffset(staging.offset()).bufferRowLength(0).bufferImageHeight(0);
                    region.imageSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
                            .mipLevel(level).baseArrayLayer(0).layerCount(source.layers());
                    region.imageExtent().set(texture.getWidth(level), texture.getHeight(level), 1);
                    VK12.vkCmdCopyBufferToImage(commands, ((VulkanGpuBuffer) staging.buffer()).vkBuffer(),
                            texture.vkImage(), VK12.VK_IMAGE_LAYOUT_GENERAL, region);
                }
                VulkanCommandEncoder.memoryBarrier(commands, stack);
            }
            return new Blaze3dGpuTexture(texture);
        } catch (RuntimeException error) {
            texture.close();
            throw error;
        }
    }

    @Override
    public LumenGpuTextureView createNativeTextureView(LumenGpuDevice device, LumenGpuTexture texture) {
        if (texture.nativeHandle() instanceof SourceVulkanTexture vkSource) {
            return new Blaze3dGpuTextureView(vkSource.createView(vulkan(device)));
        }
        return device.createTextureView(texture);
    }

    @Override
    public LumenGpuTextureView createNativeRasterArrayView(LumenGpuDevice device, Object computeTextureObj) {
        ComputeTexture array = (ComputeTexture) computeTextureObj;
        if (array.texture().nativeHandle() instanceof SourceVulkanTexture source) {
            return NativeTextureCreation.create(source.sampledStorage(), () -> TextureLayerViews.createArray(device, array));
        }
        return TextureLayerViews.createArray(device, array);
    }

    @Override
    public Object wrapUploadedNativeArray(LumenGpuDevice device, LumenGpuTexture texture) {
        SourceVulkanTexture vk = (SourceVulkanTexture) texture.nativeHandle();
        VulkanDevice backend = vulkan(device);
        long view = vk.createArrayView(backend);
        try {
            return ComputeTexture.sourceArray(texture, view, 0, 0, 0, () -> {
                backend.createCommandEncoder().queueForDestroy(() -> VK12.vkDestroyImageView(backend.vkDevice(), view, null));
                texture.close();
            });
        } catch (RuntimeException | Error failure) {
            backend.createCommandEncoder().queueForDestroy(() -> VK12.vkDestroyImageView(backend.vkDevice(), view, null));
            throw failure;
        }
    }

    @Override
    public LumenGpuTexture createNativeTileAtlas(LumenGpuDevice device, String label, int size,
                                                 Object storageObj, boolean linear) {
        VulkanDevice vk = vulkan(device);
        NativeTextureStorage storage = (NativeTextureStorage) storageObj;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPhysicalDeviceFeatures features = VkPhysicalDeviceFeatures.calloc(stack);
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            var physicalDevice = vk.vkDevice().getPhysicalDevice();
            VK12.vkGetPhysicalDeviceFeatures(physicalDevice, features);
            VK12.vkGetPhysicalDeviceFormatProperties(physicalDevice, storage.vkFormat(), properties);
            int required = VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK12.VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
            if (linear) required |= VK12.VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
            if ((storage.format().compressed() && !features.textureCompressionBC())
                    || (properties.optimalTilingFeatures() & required) != required) {
                throw new IllegalStateException("Virtual texture format is unavailable on this Vulkan device: " + storage);
            }
        }
        return new Blaze3dGpuTexture(SourceVulkanTexture.create(vk, label, size, size, 1, 1, false, storage));
    }

    @Override
    public void writeNativeTile(LumenGpuDevice device, LumenGpuTexture atlas, int x, int y, int size, ByteBuffer pixels) {
        SourceVulkanTexture vk = (SourceVulkanTexture) atlas.nativeHandle();
        VulkanCommandEncoder encoder = vulkan(device).createCommandEncoder();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            GpuBufferSlice staging = encoder.transientMemory().uploadStaging(pixels,
                    SourceVulkanTexture.uploadAlignment(vk.sampledStorage()), LumenGpuBuffer.USAGE_COPY_SRC);
            VkCommandBuffer commands = ((VulkanCommandBufferAccess) encoder).lumenfx$commandBuffer();
            VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
            copy.bufferOffset(staging.offset());
            copy.imageSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).mipLevel(0).baseArrayLayer(0).layerCount(1);
            copy.imageOffset().set(x, y, 0);
            copy.imageExtent().set(size, size, 1);
            VulkanCommandEncoder.memoryBarrier(commands, stack);
            VK12.vkCmdCopyBufferToImage(commands, ((VulkanGpuBuffer) staging.buffer()).vkBuffer(),
                    vk.vkImage(), VK12.VK_IMAGE_LAYOUT_GENERAL, copy);
            VulkanCommandEncoder.memoryBarrier(commands, stack);
        }
    }
}
