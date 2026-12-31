package com.kltyton.lumenfx.client.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenPolygonMode;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

final class ParticlePipelineKeyTest {
    private static LumenRenderPipeline.Builder particle(String id) {
        return LumenRenderPipeline.builder().withLocation("test:pipeline/" + id)
                .withVertexShader("test:sprite").withFragmentShader("test:material/" + id)
                .withCull(false).withPolygonMode(LumenPolygonMode.FILL)
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withColorTargetState(LumenColorTargetState.DEFAULT);
    }

    private static ParticlePipelineKey key(LumenRenderPipeline pipeline) {
        return ParticlePipelineKey.of(pipeline, (id, type) -> {
            assertEquals(pipeline.getFragmentShader(), id);
            assertEquals(LumenShaderType.FRAGMENT, type);
            return "void main() {}";
        });
    }

    @Test
    void comparesExpandedSourceAndPreservesDistinctLogicalIds() {
        var a = particle("a").build();
        var b = particle("b").build();
        assertEquals(key(a), key(b));
        assertNotEquals(a.getLocation(), b.getLocation());
        assertNotEquals(a.getFragmentShader(), b.getFragmentShader());
        assertNotEquals(key(a), ParticlePipelineKey.of(b, (id, type) -> "void main() {discard;}"));
        assertNull(ParticlePipelineKey.of(b, (id, type) -> null));
        assertNull(ParticlePipelineKey.of(b, (id, type) -> "  "));
        assertNull(ParticlePipelineKey.of(b, (id, type) -> "int file = __FILE__;"));
    }

    @Test
    void differentGraphicsStateOrProgramUsesItsOwnLink() {
        var expected = key(particle("base").build());
        var variants = List.of(
                particle("vertex").withVertexShader("test:mesh"),
                particle("define").withShaderDefine("LFX_LINEAR_TARGET", 1),
                particle("flag").withShaderDefine("LFX_PARTICLE_GAMMA_TARGET"),
                particle("layouts").withBindGroupLayout(LumenBindGroupLayout.FOG),
                particle("target").withColorTargetState(new LumenColorTargetState(
                        Optional.empty(), LumenGpuFormat.RGBA16_FLOAT, 7)),
                particle("gap").withColorTargetState(2, LumenColorTargetState.DEFAULT),
                particle("depth").withDepthStencilState(LumenDepthStencilState.DEFAULT),
                particle("polygon").withPolygonMode(LumenPolygonMode.WIREFRAME),
                particle("cull").withCull(true),
                particle("vertex_format").withVertexBinding(0, LumenVertexFormat.builder()
                        .addAttribute("Position", LumenGpuFormat.R32_FLOAT).build()),
                particle("topology").withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLE_STRIP));
        for (var variant : variants) {
            var pipeline = variant.build();
            assertNotEquals(expected, key(pipeline), pipeline.getLocation().toString());
        }
    }
}
