package com.kltyton.lumenfx.client.compat.iris.mixin;

import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.kltyton.lumenfx.client.surface.adapter.sprite.NativeSpriteSurfaceContext;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.opengl.GlCommandEncoder;
import com.mojang.blaze3d.opengl.GlRenderPass;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.Collection;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** Supplies slot uniforms at Iris's real GL render-pass boundary and restores them after the draw. */
@Mixin(value = GlCommandEncoder.class, remap = false)
abstract class IrisSurfaceRenderPassMixin {
    @WrapMethod(method = "trySetup", remap = false)
    private boolean lumenfx$surfacePass(GlRenderPass pass, Collection<String> dynamicUniforms, Operation<Boolean> original) {
        IrisEntitySurfaceProgram.endDraw();
        boolean setup = original.call(pass, dynamicUniforms);
        if (setup) {
            IrisSurfaceRenderPassAccessor access = (IrisSurfaceRenderPassAccessor) pass;
            GlRenderPipeline pipeline = access.lumenfx$getPipeline();
            int albedo = boundAlbedo(access.lumenfx$getSamplers());
            if (pipeline != null && pipeline.program() != null && albedo > 0) {
                NativeSpriteSurfaceContext.Draw sprite = NativeSpriteSurfaceContext.currentDraw();
                if (sprite == null) {
                    IrisEntitySurfaceProgram.beginDraw(pipeline.program().getProgramId(), albedo);
                } else {
                    IrisEntitySurfaceProgram.beginSpriteDraw(pipeline.program().getProgramId(), sprite.entityId(),
                            sprite.baseTextureId(), sprite.u0(), sprite.v0(),
                            sprite.u1() - sprite.u0(), sprite.v1() - sprite.v0());
                }
            }
        }
        return setup;
    }

    @WrapMethod(method = "executeDraw", remap = false)
    private void lumenfx$draw(GlRenderPass pass, int baseVertex, int firstIndex, int count,
            @Nullable VertexFormat.IndexType indexType, int instances, Operation<Void> original) {
        try { original.call(pass, baseVertex, firstIndex, count, indexType, instances); }
        finally { IrisEntitySurfaceProgram.endDraw(); }
    }

    @WrapMethod(method = "executeDrawMultiple", remap = false)
    private <T> void lumenfx$drawMultiple(GlRenderPass pass, Collection<RenderPass.Draw<T>> draws,
            @Nullable GpuBuffer indices, @Nullable VertexFormat.IndexType indexType,
            Collection<String> dynamicUniforms, T argument, Operation<Void> original) {
        try { original.call(pass, draws, indices, indexType, dynamicUniforms, argument); }
        finally { IrisEntitySurfaceProgram.endDraw(); }
    }

    private static int boundAlbedo(Map<String, GlRenderPass.TextureViewAndSampler> samplers) {
        for (String name : new String[] {"Sampler0", "iris_Sampler0", "tex", "gtexture", "texture", "gcolor", "colortex0", "u_MainSampler"}) {
            GlRenderPass.TextureViewAndSampler binding = samplers.get(name);
            if (binding == null) continue;
            GlTextureView textureView = binding.view();
            if (textureView != null && !textureView.isClosed()) return textureView.texture().glId();
        }
        return 0;
    }
}
