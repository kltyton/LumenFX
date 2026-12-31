package com.kltyton.lumenfx.client.render.compute;

import com.mojang.blaze3d.systems.BackendCreationException;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkPhysicalDeviceFeatures;

/**
 * Records the optional {@code VkPhysicalDeviceFeatures} actually enabled on the logical Vulkan device
 * when {@code vkCreateDevice} succeeds.
 */
public final class VulkanEnabledFeatures {
    private static volatile boolean recorded;
    private static volatile boolean fragmentStoresAndAtomics;
    private static volatile boolean geometryShader;

    /**
     * Scene capture preserves the host blend and independently masks the material attachments.
     * Resource packs can require these pipelines after device creation, including on world load.
     * Report a missing capability while the host can still select its next graphics backend.
     */
    public static void requireIndependentBlend(VkPhysicalDeviceFeatures supported,
                                                @Nullable VkPhysicalDeviceFeatures enabled)
            throws BackendCreationException {
        if (enabled == null || !supported.independentBlend()) {
            throw new BackendCreationException("LumenFX scene capture requires Vulkan independentBlend",
                    BackendCreationException.Reason.VULKAN_MISSING_FEATURE, List.of("independentBlend"));
        }
        enabled.independentBlend(true);
    }

    public static void record(boolean fragmentStoresAndAtomicsEnabled, boolean geometryShaderEnabled) {
        fragmentStoresAndAtomics = fragmentStoresAndAtomicsEnabled;
        geometryShader = geometryShaderEnabled;
        recorded = true;
    }

    public static boolean isRecorded() {
        return recorded;
    }

    public static boolean fragmentStoresAndAtomics() {
        return fragmentStoresAndAtomics;
    }

    public static boolean geometryShader() {
        return geometryShader;
    }

    public static void resetForTesting() {
        recorded = false;
        fragmentStoresAndAtomics = false;
        geometryShader = false;
    }
}
