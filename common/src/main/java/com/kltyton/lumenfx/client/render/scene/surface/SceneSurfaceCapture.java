package com.kltyton.lumenfx.client.render.scene.surface;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/** Material attachments share the host draw's actual depth, clipping and callbacks. */
public final class SceneSurfaceCapture implements AutoCloseable {
    /** Normal RGB carries transmission and W native AO; geometry stores view XY, reception bits and device depth. */
    public record Surfaces(LumenGpuTextureView albedo, LumenGpuTextureView normalAmbient, LumenGpuTextureView positionDepth, int width, int height,
                           @Nullable NativeMaterialResponse materialResponse) {
        public Surfaces(LumenGpuTextureView albedo, LumenGpuTextureView normalAmbient, LumenGpuTextureView positionDepth, int width, int height) {
            this(albedo, normalAmbient, positionDepth, width, height, null);
        }
    }
    public record Expansion(LumenRenderPassDescriptor descriptor, UnaryOperator<LumenRenderPipeline> pipeline) { }
    private static final AtomicLong NEXT = new AtomicLong();
    private static @Nullable SceneSurfaceCapture active;
    private record Variant(LumenRenderPipeline pipeline, boolean materialResponse) { }
    private final Map<Variant, LumenRenderPipeline> variants = new java.util.HashMap<>();
    private @Nullable SceneSurfaceShaderAdapter shaders;
    private LumenTextureTarget albedo, normals, positions;
    private @Nullable LumenTextureTarget responseBase, responseZero, responseUnit;
    private LumenRenderTarget source;
    private boolean frame;
    private boolean materialResponse;

    public void begin(LumenRenderTarget scene) {
        begin(scene, false);
    }

    public void begin(LumenRenderTarget scene, boolean materialResponse) {
        LumenGpu.assertOnRenderThread();
        if (active != null) throw new IllegalStateException("World surface capture is already active");
        resize(scene.width, scene.height);
        if (materialResponse) resizeResponse(scene.width, scene.height);
        this.materialResponse = materialResponse;
        source = scene; frame = true; active = this;
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        var clear = new Vector4f();
        encoder.clearColorTexture(albedo.getColorTexture(), clear);
        encoder.clearColorTexture(normals.getColorTexture(), clear);
        encoder.clearColorTexture(positions.getColorTexture(), clear);
        if (materialResponse) {
            encoder.clearColorTexture(responseBase.getColorTexture(), clear);
            encoder.clearColorTexture(responseZero.getColorTexture(), clear);
            encoder.clearColorTexture(responseUnit.getColorTexture(), clear);
        }
    }

    public void end() { if (active == this) active = null; }
    public void discardFrame() { end(); frame = false; }
    public @Nullable Surfaces surfaces() {
        return !frame ? null : new Surfaces(albedo.getColorTextureView(), normals.getColorTextureView(), positions.getColorTextureView(), source.width, source.height,
                !materialResponse ? null : new NativeMaterialResponse(responseBase.getColorTextureView(), responseZero.getColorTextureView(), responseUnit.getColorTextureView()));
    }

    static boolean matchesSourceTargets(
            @Nullable LumenGpuTexture passColor,
            @Nullable LumenGpuTexture passDepth,
            @Nullable LumenGpuTexture sourceColor,
            @Nullable LumenGpuTexture sourceDepth
    ) {
        return passColor != null && passDepth != null
                && sourceColor != null && sourceDepth != null
                && Objects.equals(passColor, sourceColor)
                && Objects.equals(passDepth, sourceDepth);
    }

    public static @Nullable Expansion expand(LumenRenderPassDescriptor descriptor) {
        SceneSurfaceCapture capture = active;
        if (capture == null || capture.source == null || descriptor.depthAttachment == null
                || descriptor.colorAttachments.size() != 1) return null;
        var color = com.kltyton.lumenfx.compat.LumenCollections.first(descriptor.colorAttachments);
        if (color == null || color.textureView() == null || descriptor.depthAttachment.textureView() == null) return null;
        if (!matchesSourceTargets(
                color.textureView().texture(),
                descriptor.depthAttachment.textureView().texture(),
                capture.source.getColorTexture(),
                capture.source.getDepthTexture())) return null;
        int attachments = capture.materialResponse ? 7 : 4;
        if (LumenGpu.getDevice().getDeviceInfo().limits().maxColorAttachments() < attachments)
            throw new IllegalStateException("World material capture requires " + attachments + " color attachments");
        var expanded = LumenRenderPassDescriptor.create(descriptor.label()).withColorAttachment(color.textureView(), color.clearValue())
                .withDepthAttachment(descriptor.depthAttachment.textureView(), descriptor.depthAttachment.clearValue())
                .withRenderArea(Objects.requireNonNull(descriptor.renderArea));
        Optional<org.joml.Vector4fc> clear = color.clearValue().isPresent() || descriptor.depthAttachment.clearValue().isPresent()
                ? Optional.of(new Vector4f()) : Optional.empty();
        expanded.withColorAttachment(capture.albedo.getColorTextureView(), clear)
                .withColorAttachment(capture.normals.getColorTextureView(), clear)
                .withColorAttachment(capture.positions.getColorTextureView(), clear);
        if (capture.materialResponse) expanded.withColorAttachment(capture.responseBase.getColorTextureView(), clear)
                .withColorAttachment(capture.responseZero.getColorTextureView(), color.clearValue())
                .withColorAttachment(capture.responseUnit.getColorTextureView(), color.clearValue());
        return new Expansion(expanded, capture::variant);
    }

    private LumenRenderPipeline variant(LumenRenderPipeline host) {
        var key = new Variant(host, materialResponse);
        LumenRenderPipeline cached = variants.get(key);
        if (cached != null) return cached;
        var color = host.getColorTargetState();
        var blend = color.blendFunction();
        boolean colorWrites = (color.writeMask() & 7) != 0;
        boolean affineBlend = !materialResponse || !colorWrites || NativeSurfaceResponseContract.isAffineBlend(blend);
        boolean opaque = blend.isEmpty() && host.getDepthStencilState() != null && colorWrites;
        boolean transmission = affineBlend && colorWrites && (blend.equals(Optional.of(LumenBlendFunction.TRANSLUCENT))
                || blend.equals(Optional.of(LumenBlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA)));
        var mode = !affineBlend ? SceneSurfaceShaderAdapter.Mode.IGNORE
                : opaque ? SceneSurfaceShaderAdapter.Mode.OPAQUE
                : transmission ? SceneSurfaceShaderAdapter.Mode.TRANSMISSION : SceneSurfaceShaderAdapter.Mode.IGNORE;
        if (shaders == null) shaders = new SceneSurfaceShaderAdapter(LumenGpu.defaultShaderSource());
        var set = shaders.create(host, mode, materialResponse);
        var builder = host.toBuilder()
                .withLocation(LumenRenderPipeline.derivedLocation(host, "pipeline/scene_surface/" + NEXT.getAndIncrement()))
                .withVertexShader(set.vertex()).withFragmentShader(set.fragment())
                .withColorTargetState(0, color)
                .withColorTargetState(1, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA32_FLOAT, opaque ? LumenColorTargetState.WRITE_ALL : 0))
                .withColorTargetState(2, new LumenColorTargetState(transmission ? blend : Optional.empty(),
                        LumenGpuFormat.RGBA32_FLOAT, opaque ? LumenColorTargetState.WRITE_ALL : transmission ? 7 : 0))
                .withColorTargetState(3, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA32_FLOAT, opaque ? LumenColorTargetState.WRITE_ALL : 0));
        if (materialResponse) {
            builder.withColorTargetState(4, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA32_FLOAT, opaque ? 15 : 0));
            for (int i = 5; i < 7; i++) builder.withColorTargetState(i,
                    new LumenColorTargetState(affineBlend ? blend : Optional.empty(), LumenGpuFormat.RGBA32_FLOAT, affineBlend ? color.writeMask() : 0));
        }
        LumenRenderPipeline pipeline = builder.build();
        if (!LumenGpu.getDevice().precompilePipeline(pipeline, set.source()).isValid())
            throw new IllegalArgumentException("World surface pipeline failed to compile: " + host.getLocation());
        variants.put(key, pipeline); return pipeline;
    }

    private void resize(int width, int height) {
        if (albedo == null) {
            albedo = new LumenTextureTarget("LumenFX surface base", width, height, false, LumenGpuFormat.RGBA32_FLOAT);
            try {
                normals = new LumenTextureTarget("LumenFX surface normal and AO", width, height, false, LumenGpuFormat.RGBA32_FLOAT);
                positions = new LumenTextureTarget("LumenFX surface position", width, height, false, LumenGpuFormat.RGBA32_FLOAT);
            } catch (RuntimeException | Error error) { close(); throw error; }
        } else if (albedo.width != width || albedo.height != height) {
            albedo.resize(width, height); normals.resize(width, height); positions.resize(width, height);
        }
    }

    private void resizeResponse(int width, int height) {
        if (responseBase == null) {
            try {
                responseBase = new LumenTextureTarget("LumenFX material texture base", width, height, false, LumenGpuFormat.RGBA32_FLOAT);
                responseZero = new LumenTextureTarget("LumenFX material zero response", width, height, false, LumenGpuFormat.RGBA32_FLOAT);
                responseUnit = new LumenTextureTarget("LumenFX material unit response", width, height, false, LumenGpuFormat.RGBA32_FLOAT);
            } catch (RuntimeException | Error error) { close(); throw error; }
        } else if (responseBase.width != width || responseBase.height != height) {
            responseBase.resize(width, height); responseZero.resize(width, height); responseUnit.resize(width, height);
        }
    }

    @Override public void close() {
        end(); frame = false; source = null;
        if (albedo != null) albedo.destroyBuffers();
        if (normals != null) normals.destroyBuffers();
        if (positions != null) positions.destroyBuffers();
        if (responseBase != null) responseBase.destroyBuffers();
        if (responseZero != null) responseZero.destroyBuffers();
        if (responseUnit != null) responseUnit.destroyBuffers();
        responseBase = responseZero = responseUnit = null; materialResponse = false;
        albedo = normals = positions = null; shaders = null; variants.clear();
    }
}
