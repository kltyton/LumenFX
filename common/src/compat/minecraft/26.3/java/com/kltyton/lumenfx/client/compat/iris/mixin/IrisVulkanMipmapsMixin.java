package com.kltyton.lumenfx.client.compat.iris.mixin;

import java.lang.ref.WeakReference;
import net.irisshaders.iris.vulkan.VulkanColorMipmaps;
import net.irisshaders.iris.vulkan.VulkanDepthMipmaps;
import net.irisshaders.iris.vulkan.VulkanRenderBackend;
import net.irisshaders.iris.vulkan.VulkanSamplerHeap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Iris 1.12.3 keeps mip pipelines on the backend but owns their descriptor
 * layouts on the shader pack's heap. A pack switch retires that heap without
 * notifying the mip caches. Use Iris's deferred destruction before the first
 * mip generation with a replacement heap, including same-format cache hits.
 */
@Mixin(value = VulkanRenderBackend.class, remap = false)
abstract class IrisVulkanMipmapsMixin {
    @Shadow @Final private VulkanColorMipmaps mipmaps;
    @Shadow @Final private VulkanDepthMipmaps depthMipmaps;
    @Shadow public VulkanSamplerHeap activeHeap;

    @Unique private WeakReference<VulkanSamplerHeap> lumenfx$mipHeap;

    @Inject(method = {"generateMipmaps", "generateDepthMips"}, at = @At("HEAD"), require = 2)
    private void lumenfx$checkMipHeap(CallbackInfo callback) {
        VulkanSamplerHeap heap = activeHeap;
        if (heap == null || (lumenfx$mipHeap != null && lumenfx$mipHeap.refersTo(heap))) {
            return;
        }
        if (lumenfx$mipHeap != null) {
            mipmaps.close();
            depthMipmaps.close();
        }
        lumenfx$mipHeap = new WeakReference<>(heap);
    }
}
