package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderCapabilities;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderPipelineCache;
import java.nio.ByteBuffer;
import java.util.List;
import org.lwjgl.util.shaderc.Shaderc;

/** MC 26.2+ dual Vulkan 1.2 + OpenGL 4.5 SPIR-V compiler via LWJGL Shaderc with persistent cache. */
final class JsonGpuShaderCompiler {
    private JsonGpuShaderCompiler() { }

    static ShaderProgram buildProgram(String name, String body, int workgroupX, List<ShaderBinding> bindings) {
        String vkSrc = "#version 450\n#define LFX_BINDING(b) set = 0, binding = b\n" + body;
        String glSrc = "#version 450\n#define LFX_BINDING(b) binding = b\n" + body;
        byte[] vkSpv = LumenShaderPipelineCache.INSTANCE.getOrCompileBytes("json_gpu_spirv_vk12", name + ".vk.comp", vkSrc,
                () -> compileSpirv(name + ".vk.comp", vkSrc, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2));
        byte[] glSpv = LumenShaderPipelineCache.INSTANCE.getOrCompileBytes("json_gpu_spirv_gl45", name + ".gl.comp", glSrc,
                () -> compileSpirv(name + ".gl.comp", glSrc, Shaderc.shaderc_target_env_opengl, Shaderc.shaderc_env_version_opengl_4_5));
        var builder = ShaderProgram.builder(name)
                .vulkanSpirv(vkSpv)
                .openglSpirv(glSpv)
                .vulkanEntryPoint("main")
                .openglEntryPoint("main")
                .workgroup(workgroupX, 1, 1)
                .capabilities(new ShaderCapabilities(false, false, false, true));
        for (ShaderBinding b : bindings) builder.binding(b);
        return builder.build();
    }

    private static byte[] compileSpirv(String filename, String source, int targetEnv, int envVersion) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0L) throw new IllegalStateException("Failed to initialize Shaderc compiler");
        long options = Shaderc.shaderc_compile_options_initialize();
        if (options == 0L) {
            Shaderc.shaderc_compiler_release(compiler);
            throw new IllegalStateException("Failed to initialize Shaderc options");
        }
        try {
            Shaderc.shaderc_compile_options_set_target_env(options, targetEnv, envVersion);
            Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);
            long result = Shaderc.shaderc_compile_into_spv(compiler, source, Shaderc.shaderc_compute_shader, filename, "main", options);
            if (result == 0L) throw new IllegalStateException("Shaderc returned null result for " + filename);
            try {
                int status = Shaderc.shaderc_result_get_compilation_status(result);
                if (status != Shaderc.shaderc_compilation_status_success) {
                    String err = Shaderc.shaderc_result_get_error_message(result);
                    throw new IllegalStateException("Shaderc compilation failed for " + filename + " (status " + status + "): " + err);
                }
                ByteBuffer bytes = Shaderc.shaderc_result_get_bytes(result);
                if (bytes == null || bytes.remaining() == 0) {
                    throw new IllegalStateException("Shaderc produced empty SPIR-V for " + filename);
                }
                byte[] copy = new byte[bytes.remaining()];
                bytes.get(copy);
                return copy;
            } finally {
                Shaderc.shaderc_result_release(result);
            }
        } finally {
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }
}
