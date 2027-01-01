package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import java.util.List;

/** Uses the target's existing compute compiler. Only pass trusted, application-authored shader source. */
public final class GpuProgramCompiler {
    private GpuProgramCompiler() {}

    /** Body uses LFX_BINDING(n), no version directive and a one-dimensional workgroup. */
    public static ShaderProgram compile(String name, String body, int groupSize, List<ShaderBinding> bindings) {
        return JsonGpuShaderCompiler.buildProgram(name, body, groupSize, List.copyOf(bindings));
    }
}
