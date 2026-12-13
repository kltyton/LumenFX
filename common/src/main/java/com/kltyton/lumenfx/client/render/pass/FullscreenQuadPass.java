package com.kltyton.lumenfx.client.render.pass;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenPolygonMode;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Optional;
import java.util.function.Consumer;
import net.minecraft.resources.Identifier;

/**
 * Procedural full-screen triangle render pass helper backed by {@code lumenfx:post/fullscreen}.
 */
public final class FullscreenQuadPass {
    public static final Identifier VERTEX_SHADER = LumenFx.id("post/fullscreen");

    private FullscreenQuadPass() { }

    public static LumenRenderPipeline.Builder builder(Identifier fragmentShader) {
        return LumenRenderPipeline.builder()
                .withVertexShader(VERTEX_SHADER)
                .withFragmentShader(fragmentShader)
                .withCull(false)
                .withPolygonMode(LumenPolygonMode.FILL)
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withDepthStencilState(Optional.empty());
    }

    public static LumenColorTargetState opaqueTarget(LumenGpuFormat format) {
        return new LumenColorTargetState(Optional.empty(), format, LumenColorTargetState.WRITE_ALL);
    }

    public static void draw(String label, LumenRenderPipeline pipeline, LumenGpuTextureView target,
                            Consumer<LumenRenderPass> binder) {
        LumenGpu.assertOnRenderThread();
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        try (var pass = encoder.createRenderPass(() -> label, target, Optional.empty())) {
            pass.setPipeline(pipeline);
            binder.accept(pass);
            pass.draw(3, 1, 0, 0);
        }
    }
}
