package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenMaterialLinks;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlRenderPipeline;
import com.mojang.blaze3d.opengl.GlShaderModule;
import com.mojang.blaze3d.pipeline.BindGroupLayout;
import com.mojang.blaze3d.pipeline.CompiledRenderPipeline;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.shaders.UniformType;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.glsl.IntermediaryShaderModule;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import net.minecraft.resources.Identifier;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL41C;

/** MC 26.2 Blaze3D version-specific helper operations. */
final class Blaze3dPipelineCacheOps {

    static @Nullable LumenMaterialLinks openMaterialLinks(GpuDevice device) {
        return device.backend instanceof GlDevice gl ? GlMaterialLinks.open(gl) : null;
    }

    static void realizeCompiledOpenGlProgram(@Nullable CompiledRenderPipeline compiled) {
        if (!(compiled instanceof GlRenderPipeline gl) || !gl.isValid()) return;
        int programId = gl.program().getProgramId();
        if (programId > 0 && GL.getCapabilities().OpenGL41) {
            // Force OpenGL drivers (e.g., NVIDIA) to finalize backend shader compilation during prewarm instead of first draw.
            GL20C.glGetProgrami(programId, GL41C.GL_PROGRAM_BINARY_LENGTH);
        }
    }

    static void release(GpuDevice device, RenderPipeline nativePipeline) {
        if (device.backend instanceof GlDevice gl) {
            var compiled = gl.pipelineCache.remove(nativePipeline);
            if (compiled == null) return;
            var shaders = takeUnused(gl.shaderCache, gl.pipelineCache.keySet(), nativePipeline,
                    (key, candidate) -> key.defines().equals(candidate.getShaderDefines())
                            && key.id().equals(shaderOf(candidate, key.type())));
            RenderSystem.queueFencedTask(() -> {
                if (compiled.isValid()) compiled.program().close();
                for (var module : shaders) if (module != GlShaderModule.INVALID_SHADER) module.close();
            });
        } else if (device.backend instanceof VulkanDevice vulkan) {
            var compiled = vulkan.pipelineCache.remove(nativePipeline);
            if (compiled == null) return;
            var shaders = takeUnused(vulkan.shaderCache, vulkan.pipelineCache.keySet(), nativePipeline,
                    (key, candidate) -> key.defines().equals(candidate.getShaderDefines())
                            && key.id().equals(shaderOf(candidate, key.type())));
            RenderSystem.queueFencedTask(() -> {
                compiled.destroy();
                for (var module : shaders) if (module != IntermediaryShaderModule.INVALID) module.close();
            });
        }
    }

    static void clearAll(GpuDevice device) {
        device.clearPipelineCache();
    }

    static void clearColorAndDepthRect(CommandEncoder encoder, GpuTexture color, Vector4fc clearColor,
                                       GpuTexture depth, double clearDepth, int x, int y, int width, int height) {
        encoder.clearColorAndDepthTextures(color, clearColor, depth, clearDepth, x, y, width, height);
    }

    static @Nullable GpuTextureView outputColorOverride() {
        return RenderSystem.outputColorTextureOverride;
    }

    static @Nullable GpuTextureView outputDepthOverride() {
        return RenderSystem.outputDepthTextureOverride;
    }

    static LumenBindGroupLayout fromNativeBindGroup(BindGroupLayout bgl) {
        LumenBindGroupLayout.Builder lb = LumenBindGroupLayout.builder();
        for (String s : bgl.getSamplers()) lb.withSampler(s);
        for (var u : bgl.getUniforms()) {
            LumenUniformType ut = u.type() == UniformType.TEXEL_BUFFER
                    ? LumenUniformType.TEXEL_BUFFER : LumenUniformType.UNIFORM_BUFFER;
            lb.withUniform(u.name(), ut, u.gpuFormat() == null ? null : Blaze3dConversions.fromNative(u.gpuFormat()));
        }
        return lb.build();
    }

    private static <Key, Module> ArrayList<Module> takeUnused(Map<Key, Module> shaders, Set<RenderPipeline> remaining,
                                                              RenderPipeline retired, BiPredicate<Key, RenderPipeline> uses) {
        var modules = new ArrayList<Module>();
        var entries = shaders.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            var key = entry.getKey();
            if (!uses.test(key, retired) || remaining.stream().anyMatch(p -> uses.test(key, p))) continue;
            modules.add(entry.getValue());
            entries.remove();
        }
        return modules;
    }

    private static Identifier shaderOf(RenderPipeline pipeline, ShaderType type) {
        return type == ShaderType.VERTEX ? pipeline.getVertexShader() : pipeline.getFragmentShader();
    }
}
