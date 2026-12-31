package com.kltyton.lumenfx.client.compat.iris.mixin;

import net.irisshaders.iris.vulkan.VulkanImage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Iris exposes a VkImageView for sampling, but vkCmdCopyImage needs the underlying VkImage. */
@Mixin(value = VulkanImage.class, remap = false)
public interface IrisVulkanImageAccessor {
    @Accessor("image")
    long lumenfx$image();
}
