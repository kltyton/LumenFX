package com.kltyton.lumenfx.client.render.compute;

import com.mojang.blaze3d.systems.BackendCreationException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;

import static org.junit.jupiter.api.Assertions.*;

class VulkanEnabledFeaturesTest {
    @Test
    void enablesIndependentAttachmentsWithoutChangingOtherDeviceFeatures() throws Exception {
        try (var stack = MemoryStack.stackPush()) {
            var supported = VkPhysicalDeviceFeatures.calloc(stack).independentBlend(true);
            var enabled = VkPhysicalDeviceFeatures.calloc(stack).geometryShader(true);
            VulkanEnabledFeatures.requireIndependentBlend(supported, enabled);
            assertTrue(enabled.independentBlend());
            assertTrue(enabled.geometryShader());
            assertFalse(enabled.dualSrcBlend());
        }
    }

    @Test
    void unsupportedDeviceReturnsToTheNativeBackendSelectionLoop() {
        try (var stack = MemoryStack.stackPush()) {
            var supported = VkPhysicalDeviceFeatures.calloc(stack);
            var enabled = VkPhysicalDeviceFeatures.calloc(stack);
            var failure = assertThrows(BackendCreationException.class,
                    () -> VulkanEnabledFeatures.requireIndependentBlend(supported, enabled));
            assertEquals(BackendCreationException.Reason.VULKAN_MISSING_FEATURE, failure.getReason());
            assertEquals(List.of("independentBlend"), failure.getMissingCapabilities());
            assertFalse(enabled.independentBlend());
            supported.independentBlend(true);
            assertThrows(BackendCreationException.class,
                    () -> VulkanEnabledFeatures.requireIndependentBlend(supported, null));
        }
    }
}
