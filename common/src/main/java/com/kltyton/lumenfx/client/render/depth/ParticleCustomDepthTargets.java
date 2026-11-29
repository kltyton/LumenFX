package com.kltyton.lumenfx.client.render.depth;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraSceneInputs;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/** Native custom depth plus independently writable stencil bits resolved to the source RG8_UINT layout. */
public final class ParticleCustomDepthTargets implements AutoCloseable {
    private record Seed(boolean depth, boolean stencil, boolean writesStencil) { }
    private static final LumenRenderPipeline RESOLVE = LumenRenderPipeline.builder()
            .withLocation(LumenFx.id("pipeline/custom_depth/resolve_stencil"))
            .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/custom_depth/resolve_stencil"))
            .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("StencilLow").withSampler("StencilHigh").build())
            .withColorTargetState(new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RG8_UINT, LumenColorTargetState.WRITE_ALL))
            .withDepthStencilState(Optional.empty()).withCull(false).withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES).build();
    private final Map<Seed, LumenRenderPipeline> seedPipelines = new HashMap<>();
    private @Nullable LumenTextureTarget depth;
    private @Nullable OwnedColorTarget stencilLow, stencilHigh, packedStencil;

    public boolean hasStencil() { return packedStencil != null; }
    public LumenGpuTextureView depth() { return Objects.requireNonNull(Objects.requireNonNull(depth).getDepthTextureView()); }
    public @Nullable LumenGpuTextureView stencil() { return packedStencil == null ? null : packedStencil.getColorTextureView(); }

    public LumenRenderPassDescriptor begin(LumenCommandEncoder encoder, LumenRenderTarget scene, NiagaraSceneInputs inputs, boolean stencil) {
        ensure(scene.width, scene.height, stencil);
        var sourceDepth = source(inputs, NiagaraSceneInputs.Texture.CUSTOM_DEPTH, scene);
        var sourceStencil = stencil ? source(inputs, NiagaraSceneInputs.Texture.CUSTOM_STENCIL, scene) : null;
        var raster = Objects.requireNonNull(depth);
        var zero = new Vector4f();
        encoder.clearColorTexture(Objects.requireNonNull(raster.getColorTexture()), zero);
        if (sourceDepth == null && sourceStencil == null) {
            encoder.clearDepthTexture(Objects.requireNonNull(raster.getDepthTexture()), 0);
            if (stencil) {
                encoder.clearColorTexture(Objects.requireNonNull(stencilLow).getColorTexture(), zero);
                encoder.clearColorTexture(Objects.requireNonNull(stencilHigh).getColorTexture(), zero);
            }
        } else {
            var key = new Seed(sourceDepth != null, sourceStencil != null, stencil);
            var pipeline = seedPipelines.computeIfAbsent(key, ParticleCustomDepthTargets::seedPipeline);
            try (var pass = encoder.createRenderPass(descriptor("LumenFX custom depth host inputs"))) {
                var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
                pass.setPipeline(pipeline);
                if (sourceDepth != null) pass.bindTexture("HostCustomDepth", sourceDepth, sampler);
                if (sourceStencil != null) pass.bindTexture("HostCustomStencil", sourceStencil, sampler);
                pass.draw(3, 1, 0, 0);
            }
        }
        return descriptor("LumenFX particle custom depth");
    }

    public void resolveStencil(LumenCommandEncoder encoder) {
        var target = packedStencil;
        if (target == null) return;
        try (var pass = encoder.createRenderPass(LumenRenderPassDescriptor.create(() -> "LumenFX pack custom stencil")
                .withColorAttachment(target.getColorTextureView())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, target.width, target.height)))) {
            var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
            pass.setPipeline(RESOLVE);
            pass.bindTexture("StencilLow", Objects.requireNonNull(stencilLow).getColorTextureView(), sampler);
            pass.bindTexture("StencilHigh", Objects.requireNonNull(stencilHigh).getColorTextureView(), sampler);
            pass.draw(3, 1, 0, 0);
        }
    }

    public LumenRenderPassDescriptor descriptor(String name) {
        var raster = Objects.requireNonNull(depth);
        var descriptor = LumenRenderPassDescriptor.create(() -> name).withColorAttachment(raster.getColorTextureView())
                .withDepthAttachment(Objects.requireNonNull(raster.getDepthTextureView()), OptionalDouble.empty())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, raster.width, raster.height));
        if (hasStencil()) descriptor.withColorAttachment(Objects.requireNonNull(stencilLow).getColorTextureView())
                .withColorAttachment(Objects.requireNonNull(stencilHigh).getColorTextureView());
        return descriptor;
    }

    private static LumenRenderPipeline seedPipeline(Seed key) {
        var bindings = LumenBindGroupLayout.builder();
        var pipeline = LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/custom_depth/seed_"
                        + (key.depth() ? "depth" : "empty") + (key.stencil() ? "_stencil" : key.writesStencil() ? "_zero_stencil" : "")))
                .withVertexShader(LumenFx.id("post/fullscreen")).withFragmentShader(LumenFx.id("post/custom_depth/seed"))
                .withColorTargetState(0, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.R8_UNORM, 0))
                .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.ALWAYS_PASS, true)).withCull(false)
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES);
        if (key.depth()) {
            pipeline.withShaderDefine("LFX_HOST_CUSTOM_DEPTH");
            bindings.withSampler("HostCustomDepth");
        }
        if (key.stencil()) {
            pipeline.withShaderDefine("LFX_HOST_CUSTOM_STENCIL");
            bindings.withSampler("HostCustomStencil");
        }
        if (key.writesStencil()) {
            pipeline.withShaderDefine("LFX_WRITE_CUSTOM_STENCIL");
            for (int i = 1; i <= 2; i++) pipeline.withColorTargetState(i,
                    new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA8_UNORM, LumenColorTargetState.WRITE_ALL));
        }
        return pipeline.withBindGroupLayout(bindings.build()).build();
    }

    private static @Nullable LumenGpuTextureView source(NiagaraSceneInputs inputs, NiagaraSceneInputs.Texture field, LumenRenderTarget scene) {
        var view = inputs.textures().get(field);
        if (view != null && (view.getWidth(0) != scene.width || view.getHeight(0) != scene.height))
            throw new IllegalArgumentException("Custom depth scene input has a different viewport: " + field);
        return view;
    }

    private void ensure(int width, int height, boolean stencil) {
        if (depth != null && depth.width == width && depth.height == height && stencil == hasStencil()) return;
        LumenTextureTarget next = null;
        OwnedColorTarget low = null, high = null, packed = null;
        try {
            next = new LumenTextureTarget("LumenFX custom depth raster", width, height, true, LumenGpuFormat.R8_UNORM);
            if (stencil) {
                low = new OwnedColorTarget("LumenFX custom stencil low bits", width, height, LumenGpuFormat.RGBA8_UNORM);
                high = new OwnedColorTarget("LumenFX custom stencil high bits", width, height, LumenGpuFormat.RGBA8_UNORM);
                packed = new OwnedColorTarget("LumenFX custom stencil", width, height, LumenGpuFormat.RG8_UINT);
            }
        } catch (RuntimeException | Error failure) {
            if (next != null) next.destroyBuffers();
            if (low != null) low.closeOnFailure(failure);
            if (high != null) high.closeOnFailure(failure);
            if (packed != null) packed.closeOnFailure(failure);
            throw failure;
        }
        close();
        depth = next; stencilLow = low; stencilHigh = high; packedStencil = packed;
    }

    @Override public void close() {
        if (depth != null) { depth.destroyBuffers(); depth = null; }
        if (stencilLow != null) { stencilLow.close(); stencilLow = null; }
        if (stencilHigh != null) { stencilHigh.close(); stencilHigh = null; }
        if (packedStencil != null) { packedStencil.close(); packedStencil = null; }
    }
}
