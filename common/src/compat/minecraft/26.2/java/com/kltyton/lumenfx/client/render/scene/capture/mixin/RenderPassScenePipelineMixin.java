package com.kltyton.lumenfx.client.render.scene.capture.mixin;

import com.kltyton.lumenfx.client.render.light.shadow.geometry.WorldShadowPassScope;
import com.kltyton.lumenfx.client.render.scene.capture.CapturePipelineFormats;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dGpuTextureView;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Selects the private scene or shadow pipeline before the host validates its color attachments. */
@Mixin(RenderPass.class)
abstract class RenderPassScenePipelineMixin {
    @Shadow @Final private List<RenderPassDescriptor.@Nullable Attachment<Optional<Vector4fc>>> colorAttachments;

    @ModifyVariable(method = "setPipeline", at = @At("HEAD"), argsOnly = true)
    private RenderPipeline lumenfx$scenePipeline(RenderPipeline original) {
        List<LumenRenderPassDescriptor.@Nullable Attachment<Optional<Vector4fc>>> halAttachments =
                new ArrayList<>(colorAttachments.size());
        for (var att : colorAttachments) {
            if (att == null || att.textureView() == null) {
                halAttachments.add(null);
            } else {
                halAttachments.add(new LumenRenderPassDescriptor.Attachment<>(
                        new Blaze3dGpuTextureView(att.textureView()), att.clearValue()));
            }
        }
        var halOrig = Blaze3dConversions.fromNative(original);
        var halShadow = WorldShadowPassScope.pipeline(halOrig, halAttachments);
        RenderPipeline shadow = halShadow == halOrig ? original : Blaze3dConversions.toNative(halShadow);
        return CapturePipelineFormats.adapt(shadow, colorAttachments);
    }
}
