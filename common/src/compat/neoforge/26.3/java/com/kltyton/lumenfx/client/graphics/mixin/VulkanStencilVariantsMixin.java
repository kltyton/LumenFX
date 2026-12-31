package com.kltyton.lumenfx.client.graphics.mixin;

import com.kltyton.lumenfx.client.graphics.StencilVariants;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import org.lwjgl.vulkan.VK12;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * NeoForge 26.3 adds two stencil variants but inherits RenderPearl's two-handle destroy().
 * Finish only that exact destruction sequence after queued commands complete, for LumenFX
 * privately compiled pipelines. Vanilla and Fabric do not allocate these variants.
 */
@Mixin(VulkanRenderPipeline.class)
abstract class VulkanStencilVariantsMixin implements StencilVariants.Owner {
    @Unique private StencilVariants lumenfx$variants;

    @Override
    public void lumenfx$trackStencilVariants() {
        var pipeline = (VulkanRenderPipeline) (Object) this;
        lumenfx$variants = new StencilVariants(pipeline.withoutDepthPipeline(), pipeline.withDepthPipeline(),
                pipeline.withStencilPipeline(), pipeline.withDepthStencilPipeline());
    }

    @ModifyArg(method = "destroy", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkDestroyPipeline(Lorg/lwjgl/vulkan/VkDevice;JLorg/lwjgl/vulkan/VkAllocationCallbacks;)V"),
            index = 1, require = 0)
    private long lumenfx$observeDestruction(long handle) {
        if (lumenfx$variants != null) lumenfx$variants.observe(handle);
        return handle;
    }

    @Inject(method = "destroy", at = @At("RETURN"), require = 0)
    private void lumenfx$finishStencilVariants(CallbackInfo callback) {
        StencilVariants variants = lumenfx$variants;
        if (variants == null) return;
        lumenfx$variants = null;
        var device = ((VulkanRenderPipeline) (Object) this).device().vkDevice();
        variants.finish(handle -> VK12.vkDestroyPipeline(device, handle, null));
    }
}
