package com.kltyton.lumenfx.client.render;

import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenPolygonMode;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import java.util.Arrays;
import java.util.List;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Same device and shader generation, after the host has resolved resource packs and expanded imports. */
record ParticlePipelineKey(Identifier vertex, String fragment, LumenShaderDefines defines,
                           List<LumenBindGroupLayout> layouts, List<LumenColorTargetState> targets,
                           @Nullable LumenDepthStencilState depthStencil, LumenPolygonMode polygon,
                           boolean cull, List<LumenVertexFormat> vertices, LumenPrimitiveTopology topology) {
    static @Nullable ParticlePipelineKey of(LumenRenderPipeline pipeline, LumenShaderSource shaders) {
        var fragment = shaders.get(pipeline.getFragmentShader(), LumenShaderType.FRAGMENT);
        if (fragment == null || fragment.isBlank() || fragment.contains("__FILE__")) return null;
        // Both getters clone the arrays. Unused attachment and vertex slots may be null.
        return new ParticlePipelineKey(pipeline.getVertexShader(), fragment, pipeline.getShaderDefines(),
                pipeline.getBindGroupLayouts(), Arrays.asList(pipeline.getColorTargetStates()),
                pipeline.getDepthStencilState(), pipeline.getPolygonMode(), pipeline.isCull(),
                Arrays.asList(pipeline.getVertexFormatBindings()), pipeline.getPrimitiveTopology());
    }
}
