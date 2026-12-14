package com.kltyton.lumenfx.client.render.texture.virtual;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.parameter.NiagaraRuntimeVirtualTexture.Material;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTextureMaterialPass.Raster;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePageRenderer.Format;
import com.kltyton.lumenfx.api.client.parameter.RuntimeVirtualTexturePageRenderer.Request;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;
import com.kltyton.lumenfx.compat.LumenCollections;

/** Copies the blended material channels into their final uncompressed page storage. */
final class RuntimeVirtualTextureCopies {
    private record Key(Material material, int layer, LumenGpuFormat format) { }
    private final Map<Key, LumenRenderPipeline> pipelines = new HashMap<>();

    Raster pack(LumenCommandEncoder encoder, Request request, List<LumenGpuTextureView> inputs) {
        var material = request.definition().material();
        if (inputs.size() != RuntimeVirtualTextureWriterLayout.rasterLayers(material))
            throw new IllegalArgumentException("RVT source MRT count does not match " + material);
        if (LumenCollections.first(request.layers()).format() == Format.G16) return new Raster(inputs, () -> { });
        var views = new ArrayList<LumenGpuTextureView>(request.layers().size());
        Runnable release = () -> views.forEach(view -> {
            var texture = view.texture();
            try { view.close(); } finally { texture.close(); }
        });
        var device = LumenGpu.getDevice();
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        int size = request.view().pixelSize();
        boolean srgb = device.isOpenGl() && GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB);
        if (srgb) GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);
        try {
            for (int layer = 0; layer < request.layers().size(); layer++) {
                LumenGpuFormat format = request.layers().get(layer).format() == Format.RGB565 ? LumenGpuFormat.R16_UINT : LumenGpuFormat.RGBA8_UNORM;
                var target = device.createTexture("LumenFX RVT final material layer",
                        LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_COPY_SRC, format, size, size, 1, 1);
                LumenGpuTextureView view;
                try { view = device.createTextureView(target); }
                catch (RuntimeException | Error failure) { target.close(); throw failure; }
                views.add(view);
                var pipeline = pipelines.computeIfAbsent(new Key(material, layer, format), RuntimeVirtualTextureCopies::pipeline);
                try (var pass = encoder.createRenderPass(() -> "LumenFX RVT copy material channels", view, Optional.empty())) {
                    pass.setPipeline(pipeline);
                    for (int index = 0; index < inputs.size(); index++)
                        pass.bindTexture("RvtRaster" + index, inputs.get(index), sampler);
                    pass.draw(3, 1, 0, 0);
                }
            }
            return new Raster(views, release);
        } catch (RuntimeException | Error failure) {
            LumenGpu.queueFencedTask(release);
            throw failure;
        } finally {
            if (srgb) GL11C.glEnable(GL30C.GL_FRAMEBUFFER_SRGB);
        }
    }

    private static LumenRenderPipeline pipeline(Key key) {
        var bindings = LumenBindGroupLayout.builder();
        int layers = RuntimeVirtualTextureWriterLayout.rasterLayers(key.material());
        for (int layer = 0; layer < layers; layer++) bindings.withSampler("RvtRaster" + layer);
        return LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/rvt/material_copy_" + key.material().ordinal()
                        + "_" + key.layer() + "_" + (key.format() == LumenGpuFormat.R16_UINT ? "565" : "rgba")))
                .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/rvt_material_copy"))
                .withShaderDefine("LFX_RVT_LAYOUT", key.material().ordinal()).withShaderDefine("LFX_RVT_COPY_LAYER", key.layer())
                .withShaderDefine("LFX_RVT_RASTER_LAYERS", layers).withShaderDefine("LFX_RVT_RGB565", key.format() == LumenGpuFormat.R16_UINT ? 1 : 0)
                .withBindGroupLayout(bindings.build()).withCull(false).withDepthStencilState(Optional.empty())
                .withColorTargetState(new LumenColorTargetState(Optional.empty(), key.format(), LumenColorTargetState.WRITE_ALL))
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build();
    }

    void clear() { pipelines.clear(); }
}
