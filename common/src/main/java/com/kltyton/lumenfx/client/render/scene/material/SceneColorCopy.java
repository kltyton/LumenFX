package com.kltyton.lumenfx.client.render.scene.material;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.texture.NativeColorFormats;
import com.kltyton.lumenfx.client.render.texture.NativeColorTarget;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Objects;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** Encoded scene snapshot shared by material lookups throughout the transparency passes. */
public final class SceneColorCopy implements AutoCloseable {
    private @Nullable NativeColorTarget target;
    private @Nullable LumenRenderPipeline linearPipeline, srgbPipeline;
    private int width, height;

    public void capture(LumenCommandEncoder encoder, LumenRenderTarget source, boolean srgb) {
        LumenGpu.assertOnRenderThread();
        if (target == null || width != source.width || height != source.height) {
            var next = new NativeColorTarget("LumenFX material scene color", source.width, source.height, false);
            if (target != null) target.close();
            target = next;
            width = source.width;
            height = source.height;
        }
        LumenRenderPipeline pipeline = srgb ? srgbPipeline : linearPipeline;
        if (pipeline == null) {
            pipeline = LumenRenderPipeline.builder()
                    .withLocation(LumenFx.id("pipeline/material_scene_color/" + (srgb ? "srgb" : "linear")))
                    .withVertexShader(LumenFx.id("post/fullscreen"))
                    .withFragmentShader(LumenFx.id("post/scene_color_copy"))
                    .withShaderDefine("LFX_SCENE_COLOR_SOURCE_SRGB", srgb ? 1 : 0)
                    .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("SceneSampler").build())
                    .withColorTargetState(new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA8_UNORM, LumenColorTargetState.WRITE_ALL))
                    .withDepthStencilState(Optional.empty()).withCull(false)
                    .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build();
            NativeColorFormats.register(pipeline, target.storage());
            if (srgb) srgbPipeline = pipeline;
            else linearPipeline = pipeline;
        }
        try (var pass = encoder.createRenderPass(() -> "LumenFX material scene color copy", target.view(), Optional.empty())) {
            pass.setPipeline(pipeline);
            pass.bindTexture("SceneSampler", source.getColorTextureView(), LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
            pass.draw(3, 1, 0, 0);
        }
    }

    public LumenGpuTextureView view() { return Objects.requireNonNull(target, "Material scene color has not been captured").view(); }

    @Override public void close() {
        if (target != null) { target.close(); target = null; }
        linearPipeline = srgbPipeline = null;
        width = height = 0;
    }
}
