package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderCapabilities;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import java.util.List;

/** OpenGL 4.3+ direct GLSL compute compiler for MC 1.20.1 / 1.21.1 / 26.1.2 (no Shaderc dependency). */
final class JsonGpuShaderCompiler {
    private JsonGpuShaderCompiler() { }

    static ShaderProgram buildProgram(String name, String body, int workgroupX, List<ShaderBinding> bindings) {
        String glSrc = "#version 430 core\n#define LFX_BINDING(b) binding = b\n" + body;
        var builder = ShaderProgram.builder(name)
                .openglGlsl(glSrc)
                .workgroup(workgroupX, 1, 1)
                .capabilities(new ShaderCapabilities(false, false, false, true));
        for (ShaderBinding b : bindings) builder.binding(b);
        return builder.build();
    }
}
