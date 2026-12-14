package com.kltyton.lumenfx.client.render.mesh.nanite;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import com.kltyton.lumenfx.compat.LumenCollections;

/** Evaluates a material against its hardware triangle before depth selects the visible primitive. */
public final class NaniteProgrammableRasterPipelines {
    public static final String BLUE_NOISE = "LfxNaniteScalarBlueNoise";
    private static final AtomicLong NEXT = new AtomicLong();
    private record Key(LumenRenderPipeline base, boolean topDown, boolean ditherMask) { }
    private final Map<Key, LumenRenderPipeline> variants = new HashMap<>();

    public LumenRenderPipeline get(LumenRenderPipeline base, boolean topDown, boolean ditherMask, LumenShaderSource shaders) {
        return variants.computeIfAbsent(new Key(base, topDown, ditherMask), key -> create(key, shaders));
    }

    private static LumenRenderPipeline create(Key key, LumenShaderSource shaders) {
        var base = key.base();
        var id = LumenFx.id("pipeline/nanite/programmable_raster_" + NEXT.getAndIncrement());
        var snippet = new LumenRenderPipeline.Snippet(Optional.empty(), Optional.empty(), Optional.of(base.getShaderDefines()), Optional.empty(),
                new LumenColorTargetState[LumenColorTargetState.MAX_COLOR_TARGETS], 0, Optional.empty(), Optional.empty(), Optional.empty(),
                new LumenVertexFormat[16], Optional.empty());
        var builder = LumenRenderPipeline.builder(snippet).withLocation(id)
                .withVertexShader(LumenFx.id("post/nanite/hardware_visibility")).withFragmentShader(id)
                .withPrimitiveTopology(base.getPrimitiveTopology()).withCull(false)
                .withColorTargetState(new LumenColorTargetState(Optional.empty(), LumenGpuFormat.R32_UINT, LumenColorTargetState.WRITE_ALL))
                .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.GREATER_THAN_OR_EQUAL, true))
                .withShaderDefine("LFX_NANITE_RASTER_MATERIAL", 1).withBindGroupLayout(NaniteVisibilityTarget.HARDWARE_INPUTS);
        if (key.topDown()) builder.withShaderDefine("LFX_NANITE_TEXTURE_Y_DOWN");
        for (var layout : base.getBindGroupLayouts())
            builder.withBindGroupLayout(layout == NaniteMaterialGeometry.LAYOUT ? NaniteMaterialGeometry.RASTER_LAYOUT : layout);
        if (key.ditherMask()) builder.withBindGroupLayout(LumenBindGroupLayout.builder().withSampler(BLUE_NOISE).build());

        var pipeline = builder.build();
        String original = Objects.requireNonNull(shaders.get(base.getFragmentShader(), LumenShaderType.FRAGMENT));
        var source = GlslSourceScanner.scan(original, pipeline.getShaderDefines());
        if (source.outputs().size() != 1 || source.mains().size() != 1)
            throw new IllegalArgumentException("Nanite programmable raster requires a single opaque material output");
        var output = LumenCollections.first(source.outputs());
        if (!output.type().equals("vec4") || output.array() || output.declarators() != 1)
            throw new IllegalArgumentException("Invalid Nanite opaque material output");
        int insertion = source.header().insertionIndex();
        String fragment = original.substring(0, insertion) + "\n#define main lfxNaniteRasterMain\n"
                + original.substring(insertion, output.start()) + "vec4 " + output.name() + ";"
                + original.substring(output.end()) + """
                \n#undef main
                layout(location = 0) out uint lfxNaniteRasterId;
                void main() {
                    lfxNaniteRasterMain();
                    lfxNaniteRasterId = primitiveData.x;
                }
                """;
        if (!LumenGpu.getDevice().precompilePipeline(pipeline, (shader, stage) ->
                shader.equals(id) && stage == LumenShaderType.FRAGMENT ? fragment : shaders.get(shader, stage)).isValid())
            throw new IllegalStateException("Nanite programmable raster pipeline failed to compile: " + base.getLocation());
        return pipeline;
    }

    public void clear() { variants.clear(); }
}
