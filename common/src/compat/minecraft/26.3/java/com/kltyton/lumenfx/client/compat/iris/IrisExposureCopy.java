package com.kltyton.lumenfx.client.compat.iris;

import com.kltyton.lumenfx.client.compat.iris.mixin.IrisVulkanImageAccessor;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import net.irisshaders.iris.gl.texture.TextureType;
import net.irisshaders.iris.vulkan.VulkanCommandBridge;
import net.irisshaders.iris.vulkan.VulkanImage;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageCopy;

/** Copies the pack's RG16F exposure pair between passes, on Iris's active Vulkan command buffer. */
public final class IrisExposureCopy {
    private IrisExposureCopy() {}

    /** The caller identifies the RG16F image from the pack declaration. Iris retains ownership. */
    public static void copy(VulkanImage source, LumenGpuTexture destination) {
        long image = ((IrisVulkanImageAccessor) source).lumenfx$image();
        if (image == VK12.VK_NULL_HANDLE || source.getType() != TextureType.TEXTURE_2D
                || source.getWidth() < 1 || source.getHeight() < 1) {
            throw new IllegalArgumentException("Expected an open 2D Iris exposure image");
        }
        if (destination.isClosed() || destination.getFormat() != LumenGpuFormat.RG16_FLOAT
                || destination.getWidth(0) != 1 || destination.getHeight(0) != 1
                || destination.getDepthOrLayers() != 1 || (destination.usage() & LumenGpuTexture.USAGE_COPY_DST) == 0
                || !(Blaze3dConversions.toNative(destination) instanceof VulkanGpuTexture target)
                || target.vkImage() == image) {
            throw new IllegalArgumentException("Expected a separate writable 1x1 RG16F Vulkan exposure texture");
        }
        VkCommandBuffer command = VulkanCommandBridge.commandBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCopy.Buffer region = exposureRegion(stack);
            // Iris storage writes precede this read. Publish the copy to subsequent shader draws
            // and finish reading before the pack overwrites its exposure for the following frame.
            VulkanCommandEncoder.memoryBarrier(command, stack);
            VK12.vkCmdCopyImage(command, image, VK12.VK_IMAGE_LAYOUT_GENERAL,
                    target.vkImage(), VK12.VK_IMAGE_LAYOUT_GENERAL, region);
            VulkanCommandEncoder.memoryBarrier(command, stack);
        }
    }

    static VkImageCopy.Buffer exposureRegion(MemoryStack stack) {
        VkImageCopy.Buffer region = VkImageCopy.calloc(1, stack);
        region.srcSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        region.dstSubresource().aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT).layerCount(1);
        region.extent().set(1, 1, 1);
        return region;
    }
}
