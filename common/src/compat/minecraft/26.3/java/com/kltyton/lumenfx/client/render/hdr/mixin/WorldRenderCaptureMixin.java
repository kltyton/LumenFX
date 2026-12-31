package com.kltyton.lumenfx.client.render.hdr.mixin;

import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.graphics.RenderPearlCompat;
import com.kltyton.lumenfx.client.playback.EffectTeardown;
import com.kltyton.lumenfx.client.render.gpu.RendererShutdown;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ProjectionMatrixBuffer;
import net.minecraft.client.renderer.fog.FogRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.joml.Matrix4f;
import com.kltyton.lumenfx.client.event.ClientVfxEvents;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dRenderTarget;

/** Opens and closes the particle frame around the world render. */
@Mixin(GameRenderer.class)
abstract class WorldRenderCaptureMixin {
    @Shadow @Final private RenderTarget mainRenderTarget;
    @Shadow @Final private FogRenderer fogRenderer;

    @WrapMethod(method = "renderLevel")
    private void lumenfx$capture(Operation<Void> original) {
        var capture = WorldHdrCapture.INSTANCE;
        VfxEngine.INSTANCE.ensureRenderResources();
        long previousBoundary = VfxEngine.INSTANCE.beginSceneFrame();
        var previousEffects = ClientVfxEvents.beginSceneEffects();
        try {
            capture.begin(new Blaze3dRenderTarget(mainRenderTarget),
                    VfxEngine.INSTANCE.viewSettings(),
                    Blaze3dConversions.fromNative(fogRenderer.getBuffer(FogRenderer.FogMode.WORLD)));
            var gameState = ((GameRenderer)(Object)this).gameRenderState();
            var camState = gameState.levelRenderState.cameraRenderState;
            var winState = gameState.windowRenderState;
            capture.captureFirstPersonView(camState.hudFov, winState.width, winState.height,
                    camState.projectionMatrix, camState.viewRotationMatrix,
                    gameState.optionsRenderState.cameraType.isFirstPerson() && !camState.isPanoramicMode);
            original.call();
        } finally {
            try { capture.end(); }
            finally {
                try { ClientVfxEvents.endSceneEffects(previousEffects); }
                finally { VfxEngine.INSTANCE.endSceneFrame(previousBoundary); }
            }
        }
    }

    @WrapOperation(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private GpuBufferSlice lumenfx$worldProjection(ProjectionMatrixBuffer buffer, Matrix4f projection,
                                                   Operation<GpuBufferSlice> original) {
        WorldHdrCapture.INSTANCE.prepareProjection(projection, Minecraft.getInstance().isPaused());
        return original.call(buffer, projection);
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void lumenfx$closeTargets(CallbackInfo callback) {
        try (var teardown = new EffectTeardown()) {
            teardown.run(RendererShutdown::release);
            // Explicitly compiled pipelines do not belong to RenderSystem.currentPipelineCache.
            teardown.run(RenderPearlCompat::clearCustomPipelines);
        }
    }
}
