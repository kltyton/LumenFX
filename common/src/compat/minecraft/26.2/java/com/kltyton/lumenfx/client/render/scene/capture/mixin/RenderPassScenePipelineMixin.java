package com.kltyton.lumenfx.client.render.scene.capture.mixin;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrBindings;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrPipelines;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.GpuSampler;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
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
        return lumenfx$select(CapturePipelineFormats.adapt(shadow, colorAttachments));
    }

    @Unique private boolean lumenfx$materialBound;
    @Unique private GpuTextureView lumenfx$albedo;
    @Unique private GpuSampler lumenfx$albedoSampler;

    @Unique
    private RenderPipeline lumenfx$select(RenderPipeline host) {
        RenderPipeline selected = NativePbrPipelines.select(host);
        lumenfx$materialBound = selected != host;
        return selected;
    }

    @Inject(method = "setPipeline", at = @At("RETURN"))
    private void lumenfx$refreshMaterial(CallbackInfo ci) {
        if (lumenfx$materialBound) lumenfx$bindMaterial();
    }

    @Inject(method = "bindTexture", at = @At("RETURN"))
    private void lumenfx$texture(String name, GpuTextureView view, GpuSampler sampler, CallbackInfo ci) {
        if (!NativePbrBindings.ready() || !("Sampler0".equals(name) || "u_BlockTex".equals(name))) return;
        lumenfx$albedo = view;
        lumenfx$albedoSampler = sampler;
        if (lumenfx$materialBound) lumenfx$bindMaterial();
    }

    @Unique
    private void lumenfx$bindMaterial() {
        if (lumenfx$albedo == null || lumenfx$albedoSampler == null) return;
        var pair = NativePbrBindings.get(lumenfx$albedo);
        var pass = (RenderPass) (Object) this;
        pass.bindTexture("LfxPbrNormal", pair.normal(), lumenfx$albedoSampler);
        pass.bindTexture("LfxPbrSpecular", pair.specular(), lumenfx$albedoSampler);
    }
}
