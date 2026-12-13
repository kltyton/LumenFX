package com.kltyton.lumenfx.client.render.decal;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.scene.surface.NativeMaterialResponse;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceCapture.Surfaces;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.jspecify.annotations.Nullable;

/** Composes a native decal projection depth from real world coverage and opaque particle geometry. */
public final class ParticleDecalDepth implements AutoCloseable {
    private record Variant(LumenRenderPipeline base, boolean receivesDecals) { }
    private static final AtomicLong NEXT = new AtomicLong();
    private final Map<Variant, LumenRenderPipeline> pipelines = new HashMap<>();
    private @Nullable LumenTextureTarget geometry;
    private @Nullable OwnedColorTarget mask;

    public int prewarm(int width, int height) {
        LumenGpu.assertOnRenderThread();
        if (LumenGpu.tryGetDevice() == null || width <= 0 || height <= 0) return 0;
        if (geometry == null || geometry.width != width || geometry.height != height
                || mask == null || mask.width != width || mask.height != height) {
            resize(width, height);
            return 1;
        }
        return 0;
    }

    public LumenRenderPassDescriptor begin(LumenCommandEncoder encoder, LumenRenderTarget scene, Surfaces surfaces) {
        if (geometry == null || geometry.width != scene.width || geometry.height != scene.height) resize(scene.width, scene.height);
        var position = Objects.requireNonNull(geometry);
        var coverage = Objects.requireNonNull(mask);
        position.copyDepthFrom(scene);
        encoder.copyTextureToTexture(surfaces.positionDepth().texture(), position.getColorTexture(), 0, 0, 0, 0, 0, scene.width, scene.height);
        var response = Objects.requireNonNull(surfaces.materialResponse(), "Native decals require the world coverage mask");
        encoder.copyTextureToTexture(response.base().texture(), coverage.getColorTexture(), 0, 0, 0, 0, 0, scene.width, scene.height);
        return descriptor(scene);
    }

    public LumenRenderPassDescriptor descriptor(LumenRenderTarget scene) {
        var position = Objects.requireNonNull(geometry);
        var coverage = Objects.requireNonNull(mask);
        return LumenRenderPassDescriptor.create(() -> "LumenFX particle decal receiver depth")
                .withColorAttachment(scene.getColorTextureView()).withColorAttachment(position.getColorTextureView())
                .withColorAttachment(coverage.getColorTextureView()).withDepthAttachment(Objects.requireNonNull(position.getDepthTextureView()))
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, scene.width, scene.height));
    }

    public Surfaces projection(Surfaces world) {
        var response = Objects.requireNonNull(world.materialResponse());
        return new Surfaces(world.albedo(), world.normalAmbient(), Objects.requireNonNull(geometry).getColorTextureView(),
                world.width(), world.height(), new NativeMaterialResponse(Objects.requireNonNull(mask).getColorTextureView(),
                response.zero(), response.unit()));
    }

    public LumenRenderTarget depthTarget() { return Objects.requireNonNull(geometry); }

    public LumenRenderPipeline pipeline(LumenRenderPipeline base, boolean receivesDecals, LumenShaderSource shaders) {
        return pipelines.computeIfAbsent(new Variant(base, receivesDecals), variant -> create(variant, shaders));
    }

    private static LumenRenderPipeline create(Variant variant, LumenShaderSource shaders) {
        var base = variant.base();
        var id = LumenFx.id("pipeline/particle_decal_depth/" + NEXT.getAndIncrement());
        var pipeline = base.toBuilder().withLocation(id).withFragmentShader(id)
                .withColorTargetState(0, new LumenColorTargetState(Optional.empty(), base.getColorTargetStates()[0].format(), 0))
                .withColorTargetState(1, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA32_FLOAT, LumenColorTargetState.WRITE_ALL))
                .withColorTargetState(2, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA16_FLOAT, LumenColorTargetState.WRITE_ALL))
                .withShaderDefine("LFX_PARTICLE_DECAL_RECEIVER", variant.receivesDecals() ? 16392 : 16384)
                .build();
        String original = Objects.requireNonNull(shaders.get(base.getFragmentShader(), LumenShaderType.FRAGMENT));
        int insertion = GlslSourceScanner.header(original).insertionIndex();
        String source = original.substring(0, insertion) + """

                layout(location=1) out vec4 lfxDecalReceiverDepth;
                layout(location=2) out vec4 lfxDecalReceiverMask;
                #define main lfxDecalReceiverMain
                """ + original.substring(insertion) + """

                #undef main
                void main() {
                    lfxDecalReceiverMain();
                    float depth = gl_FragCoord.z;
                #if LFX_MATERIAL_WRITES_DEPTH
                    depth = lfxMaterialDeviceZ;
                #elif LFX_NANITE_MATERIAL
                    depth = lfxNaniteGeometry.deviceDepth;
                #endif
                    lfxDecalReceiverDepth = vec4(0.0, 0.0, float(LFX_PARTICLE_DECAL_RECEIVER), depth);
                    lfxDecalReceiverMask = vec4(0.0, 0.0, 0.0, 1.0);
                }
                """;
        if (!LumenGpu.getDevice().precompilePipeline(pipeline, (shader, stage) ->
                shader.equals(id) && stage == LumenShaderType.FRAGMENT ? source : shaders.get(shader, stage)).isValid())
            throw new IllegalStateException("Particle decal receiver depth pipeline failed to compile: " + base.getLocation());
        return pipeline;
    }

    private void resize(int width, int height) {
        var nextMask = new OwnedColorTarget("LumenFX particle decal receiver mask", width, height, LumenGpuFormat.RGBA16_FLOAT);
        LumenTextureTarget next;
        try { next = new LumenTextureTarget("LumenFX particle decal receiver geometry", width, height, true, LumenGpuFormat.RGBA32_FLOAT); }
        catch (RuntimeException | Error failure) { nextMask.closeOnFailure(failure); throw failure; }
        releaseTargets();
        geometry = next;
        mask = nextMask;
    }

    private void releaseTargets() {
        if (geometry != null) { geometry.destroyBuffers(); geometry = null; }
        if (mask != null) { mask.close(); mask = null; }
    }

    @Override public void close() {
        releaseTargets();
        pipelines.clear();
    }
}
