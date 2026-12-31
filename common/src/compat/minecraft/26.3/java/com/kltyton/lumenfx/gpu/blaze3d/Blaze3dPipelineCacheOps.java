package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.client.graphics.RenderPearlCompat;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenMaterialLinks;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.UniformType;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.GlRenderPipeline;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import org.joml.Vector4fc;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL41C;
import org.jspecify.annotations.Nullable;

/** MC 26.3 RenderPearl version-specific helper operations. */
final class Blaze3dPipelineCacheOps {

    static @Nullable LumenMaterialLinks openMaterialLinks(GpuDevice device) {
        // RenderPearl owns its frontend/backend handle pair and has no adoption API.
        return null;
    }

    static void realizeCompiledOpenGlProgram(
            RenderPearlCompat.CompiledResult compiled) {
        if (compiled == null || !(compiled.pipeline() instanceof FrontendRenderPipeline frontend)
                || !(frontend.backendRenderPipeline() instanceof GlRenderPipeline gl) || gl.isClosed()) return;
        int programId = gl.program().getProgramId();
        if (programId > 0 && GL.getCapabilities().OpenGL41) {
            // Force OpenGL drivers to finish backend shader compilation during prewarm instead of first draw.
            GL20C.glGetProgrami(programId, GL41C.GL_PROGRAM_BINARY_LENGTH);
        }
    }

    static void release(GpuDevice device, RenderPipeline nativePipeline) {
        RenderPearlCompat.releasePipeline(nativePipeline);
    }

    static void clearAll(GpuDevice device) {
        RenderPearlCompat.clearCustomPipelines();
    }

    static void clearColorAndDepthRect(CommandEncoder encoder, GpuTexture color, Vector4fc clearColor,
                                       GpuTexture depth, double clearDepth, int x, int y, int width, int height) {
        encoder.clearColorAndDepthTextures(color, clearColor, depth, clearDepth, x, y, width, height, 0);
    }

    static @Nullable GpuTextureView outputColorOverride() {
        return null;
    }

    static @Nullable GpuTextureView outputDepthOverride() {
        return null;
    }

    static LumenBindGroupLayout fromNativeBindGroup(BindGroupLayout bgl) {
        LumenBindGroupLayout.Builder lb = LumenBindGroupLayout.builder();
        for (var u : bgl.uniforms()) {
            if (u.type() == UniformType.COMBINED_IMAGE_SAMPLER) {
                lb.withSampler(u.name());
            } else {
                LumenUniformType ut = u.type() == UniformType.TEXEL_BUFFER
                        ? LumenUniformType.TEXEL_BUFFER : LumenUniformType.UNIFORM_BUFFER;
                lb.withUniform(u.name(), ut, u.gpuFormat() == null ? null : Blaze3dConversions.fromNative(u.gpuFormat()));
            }
        }
        return lb.build();
    }
}
