package com.kltyton.lumenfx.client.render.scene.capture.mixin;

import com.kltyton.lumenfx.client.graphics.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.client.render.light.shadow.geometry.WorldShadowPassScope;
import com.kltyton.lumenfx.client.render.scene.capture.SceneSurfacePassAccess;
import com.kltyton.lumenfx.client.render.scene.capture.RenderPassScenePipelineAccess;
import com.kltyton.lumenfx.client.render.scene.surface.PhotonOpaqueMaskCapture;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.UnaryOperator;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Adds material attachments below the host pass's public color contract on MC 26.3 RenderPearl. */
@Mixin(FrontendCommandEncoder.class)
abstract class CommandEncoderSceneCaptureMixin {
    @Unique private @Nullable UnaryOperator<RenderPipeline> lumenfx$pendingPipelines;
    @Unique private Map<String, GpuBufferSlice> lumenfx$pendingUniforms = Map.of();
    @Unique private @Nullable List<RenderPassDescriptor.@Nullable Attachment<Optional<Vector4fc>>> lumenfx$pendingExpandedAttachments;

    @ModifyVariable(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;",
            at = @At("HEAD"), argsOnly = true)
    private RenderPassDescriptor lumenfx$shadowTarget(RenderPassDescriptor original) {
        LumenRenderPassDescriptor wrapped = LumenRenderPassDescriptor.fromRenderPearl(original);
        var halWrapped = com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.fromNative(wrapped);
        var redirected = WorldShadowPassScope.redirect(halWrapped);
        return redirected == halWrapped ? original : com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.toNative(redirected).toRenderPearl();
    }

    @WrapOperation(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;",
            at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/backend/api/CommandEncoderBackend;createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/backend/api/RenderPassBackend;"))
    private RenderPassBackend lumenfx$worldSurfaces(CommandEncoderBackend backend, RenderPassDescriptor descriptor,
                                                    Operation<RenderPassBackend> original) {
        lumenfx$pendingPipelines = null;
        lumenfx$pendingUniforms = Map.of();
        lumenfx$pendingExpandedAttachments = null;
        LumenRenderPassDescriptor wrapped = LumenRenderPassDescriptor.fromRenderPearl(descriptor);
        var halWrapped = com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.fromNative(wrapped);
        var shadow = WorldShadowPassScope.expand(halWrapped);
        if (shadow != null) {
            lumenfx$pendingPipelines = p -> com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.toNative(
                    shadow.pipelines().apply(com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.fromNative(p)));
            Map<String, GpuBufferSlice> nativeUniforms = new java.util.HashMap<>();
            shadow.uniforms().forEach((k, v) -> nativeUniforms.put(k, com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.toNative(v)));
            lumenfx$pendingUniforms = nativeUniforms;
            return original.call(backend, descriptor);
        }
        var expansion = SceneSurfaceCapture.expand(halWrapped);
        if (expansion == null) expansion = PhotonOpaqueMaskCapture.expand(halWrapped);
        if (expansion == null) return original.call(backend, descriptor);
        RenderPassDescriptor expandedNative = com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.toNative(expansion.descriptor()).toRenderPearl();
        var halPipeOp = expansion.pipeline();
        lumenfx$pendingPipelines = p -> com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.toNative(
                halPipeOp.apply(com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.fromNative(p)));
        lumenfx$pendingExpandedAttachments = expandedNative.colorAttachments();
        return original.call(backend, expandedNative);
    }

    @Inject(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;",
            at = @At("RETURN"))
    private void lumenfx$attachSceneCapture(RenderPassDescriptor descriptor, CallbackInfoReturnable<RenderPass> cir) {
        UnaryOperator<RenderPipeline> pipelines = lumenfx$pendingPipelines;
        Map<String, GpuBufferSlice> uniforms = lumenfx$pendingUniforms;
        var expandedAttachments = lumenfx$pendingExpandedAttachments;
        lumenfx$pendingPipelines = null;
        lumenfx$pendingUniforms = Map.of();
        lumenfx$pendingExpandedAttachments = null;
        if (pipelines == null && uniforms.isEmpty() && expandedAttachments == null) return;
        RenderPass pass = cir.getReturnValue();
        if (pass instanceof SceneSurfacePassAccess access) {
            access.lumenfx$configureSceneCapture(pipelines, uniforms);
            if (expandedAttachments != null && pass instanceof RenderPassScenePipelineAccess expandedAccess) {
                expandedAccess.lumenfx$setExpandedColorAttachments(expandedAttachments);
            }
        }
    }
}
