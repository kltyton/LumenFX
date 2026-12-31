package com.kltyton.lumenfx.client.compat.iris;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;

import static org.junit.jupiter.api.Assertions.assertEquals;

class IrisExposureCopyTest {
    @Test
    void copiesOnlyTheOriginColorTexelOnTheFirstLayerAndMip() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var region = IrisExposureCopy.exposureRegion(stack);
            assertEquals(1, region.remaining());
            for (var layer : java.util.List.of(region.srcSubresource(), region.dstSubresource())) {
                assertEquals(VK12.VK_IMAGE_ASPECT_COLOR_BIT, layer.aspectMask());
                assertEquals(0, layer.mipLevel());
                assertEquals(0, layer.baseArrayLayer());
                assertEquals(1, layer.layerCount());
            }
            for (var offset : java.util.List.of(region.srcOffset(), region.dstOffset())) {
                assertEquals(0, offset.x());
                assertEquals(0, offset.y());
                assertEquals(0, offset.z());
            }
            assertEquals(1, region.extent().width());
            assertEquals(1, region.extent().height());
            assertEquals(1, region.extent().depth());
        }
    }
}
