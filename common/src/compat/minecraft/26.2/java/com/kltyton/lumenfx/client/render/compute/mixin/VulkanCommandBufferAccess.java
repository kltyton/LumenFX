package com.kltyton.lumenfx.client.render.compute.mixin;

import com.mojang.blaze3d.vulkan.VulkanCommandEncoder;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Exposes {@link VulkanCommandEncoder}'s active frame command buffer ({@code currentCommandBuffer})
 * across MC 26.2 and MC 26.3 so Vulkan compute dispatches, buffer fills, and image clears execute
 * in strict submission order after {@code writeToBuffer} uploads and before {@code drawIndirect}.
 */
@Mixin(VulkanCommandEncoder.class)
public interface VulkanCommandBufferAccess {
    @Invoker("commandBuffer")
    VkCommandBuffer lumenfx$commandBuffer();
}
