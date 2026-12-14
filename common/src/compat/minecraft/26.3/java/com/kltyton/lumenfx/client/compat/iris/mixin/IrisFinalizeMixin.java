package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.IrisCompat;
import com.kltyton.lumenfx.client.compat.iris.particle.KbrIrisParticlePipelines;
import com.kltyton.lumenfx.client.event.ClientVfxEvents;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dGpuTexture;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.uniforms.CapturedRenderingState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Publishes opaque and final scene boundaries on Iris 1.12+ across both Vulkan and OpenGL backends. */
@Mixin(IrisRenderingPipeline.class)
abstract class IrisFinalizeMixin {
    @Inject(method = "beginLevelRendering", at = @At("RETURN"), remap = false)
    private void lumenfx$beginLevelFrame(CallbackInfo callback) {
        IrisRenderingPipeline self = (IrisRenderingPipeline) (Object) this;
        KbrIrisParticlePipelines.register(self);
        var targets = ((IrisRenderingPipelineAccessor) (Object) self).lumenfx$renderTargets();
        if (targets != null && targets.getDepthTexture() != null) {
            WorldHdrCapture.INSTANCE.syncExternalMotionDepth(new Blaze3dGpuTexture(targets.getDepthTexture()));
        }
    }

    @Inject(
            method = "beginTranslucents",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/irisshaders/iris/targets/RenderTargets;copyPreTranslucentDepth()V",
                    shift = At.Shift.BEFORE
            ),
            remap = false
    )
    private void lumenfx$opaqueScene(CallbackInfo callback) {
        if (!ClientVfxEvents.hasShaderpackOpaqueWork(CapturedRenderingState.INSTANCE.getGbufferModelView())) {
            return;
        }
        IrisCompat.afterOpaque((IrisRenderingPipeline) (Object) this);
        var backend = Iris.getRenderBackend();
        if (backend != null) {
            backend.resetBindings();
        }
    }

    @Inject(
            method = "finalizeLevelRendering",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/irisshaders/iris/pipeline/CompositeRenderer;renderAll()V",
                    shift = At.Shift.BEFORE
            ),
            remap = false
    )
    private void lumenfx$beforeComposite(CallbackInfo callback) {
        IrisCompat.beforeComposite((IrisRenderingPipeline) (Object) this);
        var backend = Iris.getRenderBackend();
        if (backend != null) {
            backend.resetBindings();
        }
    }
}
