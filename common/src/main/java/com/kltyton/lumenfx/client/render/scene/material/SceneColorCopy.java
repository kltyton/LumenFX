package com.kltyton.lumenfx.client.render.scene.material;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.texture.NativeColorFormats;
import com.kltyton.lumenfx.client.render.texture.NativeColorTarget;
import com.kltyton.lumenfx.client.resource.texture.TextureStorageFormat;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureStorage;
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
        long capProfStart = com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler.begin();
        boolean allocated = false;
        if (target == null || width != source.width || height != source.height) {
            long allocStart = com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler.begin();
            var next = new NativeColorTarget("LumenFX material scene color", source.width, source.height, false);
            if (target != null) target.close();
            target = next;
            width = source.width;
            height = source.height;
            allocated = true;
            if (com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler.ENABLED) {
                com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler.recordEvent(
                        "SceneColorCopy.targetAlloc", "scene_color",
                        source.width + "x" + source.height,
                        System.nanoTime() - allocStart, false);
            }
        }
        LumenRenderPipeline pipeline = pipeline(srgb, target.storage());
        try (var pass = encoder.createRenderPass(() -> "LumenFX material scene color copy", target.view(), Optional.empty())) {
            pass.setPipeline(pipeline);
            pass.bindTexture("SceneSampler", source.getColorTextureView(), LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST));
            pass.draw(3, 1, 0, 0);
        }
        com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler.record(
                "SceneColorCopy.capture", "scene_color", source.width + "x" + source.height, capProfStart, !allocated);
    }

    /** Precompiles linear and sRGB scene-color copy pipelines so refractive materials do not compile on first combat playback. */
    public int prewarm() {
        return prewarm(0, 0);
    }

    /** Precompiles pipelines and optionally pre-allocates the native scene-color render target for the given viewport dimensions. */
    public int prewarm(int prewarmWidth, int prewarmHeight) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        NativeTextureStorage storage;
        if (prewarmWidth > 0 && prewarmHeight > 0) {
            if (target == null || width != prewarmWidth || height != prewarmHeight) {
                var next = new NativeColorTarget("LumenFX material scene color", prewarmWidth, prewarmHeight, false);
                if (target != null) target.close();
                target = next;
                width = prewarmWidth;
                height = prewarmHeight;
            }
            storage = target.storage();
            if (device.isOpenGl()) {
                var encoder = device.createCommandEncoder();
                try (var pass = encoder.createRenderPass(() -> "LumenFX.Prewarm.SceneColor", target.view(), Optional.empty())) { }
            }
        } else {
            storage = target != null ? target.storage() : new NativeTextureStorage(TextureStorageFormat.BGRA8, false);
        }
        device.precompilePipeline(pipeline(false, storage));
        device.precompilePipeline(pipeline(true, storage));
        return 2;
    }

    private LumenRenderPipeline pipeline(boolean srgb, NativeTextureStorage storage) {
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
            NativeColorFormats.register(pipeline, storage);
            if (srgb) srgbPipeline = pipeline;
            else linearPipeline = pipeline;
        }
        return pipeline;
    }

    public LumenGpuTextureView view() { return Objects.requireNonNull(target, "Material scene color has not been captured").view(); }

    @Override public void close() {
        if (target != null) { target.close(); target = null; }
        linearPipeline = srgbPipeline = null;
        width = height = 0;
    }
}
