package com.kltyton.lumenfx.client.render.light.toon;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.scene.surface.OpaqueParticleSurfaces;
import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.client.render.texture.ToonProfileBindings;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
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
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

/** Accumulates component light irradiance and its weighted ramp position before resolving the Toon ramp. */
public final class ToonDiffuseAccumulation implements AutoCloseable {
    public static final LumenColorTargetState ADDITIVE_TARGET = new LumenColorTargetState(
            Optional.of(LumenBlendFunction.ADDITIVE), LumenGpuFormat.RGBA16_FLOAT, 7);

    public record Frame(LumenGpuTextureView diffuse, LumenGpuTextureView weight) {
        public void attach(LumenRenderPassDescriptor descriptor) {
            descriptor.withColorAttachment(diffuse).withColorAttachment(weight);
        }
    }

    private record Targets(OwnedColorTarget diffuse, OwnedColorTarget weight) implements AutoCloseable {
        @Override
        public void close() {
            try { weight.close(); }
            finally { diffuse.close(); }
        }
    }

    private final Map<LumenGpuFormat, LumenRenderPipeline> pipelines = new HashMap<>();
    private @Nullable Targets targets;

    public Frame begin(LumenCommandEncoder encoder, LumenRenderTarget scene, boolean separateProfileDiffuse) {
        int attachments = separateProfileDiffuse ? 4 : 3;
        if (LumenGpu.getDevice().getDeviceInfo().limits().maxColorAttachments() < attachments)
            throw new IllegalStateException("Unified Toon particle lighting requires " + attachments + " color attachments");
        Targets current = targets;
        if (current == null || scene.width != current.diffuse.width || scene.height != current.diffuse.height) {
            var diffuse = new OwnedColorTarget("LumenFX Toon accumulated diffuse", scene.width, scene.height, ADDITIVE_TARGET.format());
            try {
                var weight = new OwnedColorTarget("LumenFX Toon accumulated ramp weight", scene.width, scene.height, ADDITIVE_TARGET.format());
                targets = new Targets(diffuse, weight);
            } catch (RuntimeException | Error failure) {
                diffuse.closeOnFailure(failure);
                throw failure;
            }
            if (current != null) current.close();
            current = targets;
        }
        encoder.clearColorTexture(current.diffuse.getColorTexture(), new Vector4f());
        encoder.clearColorTexture(current.weight.getColorTexture(), new Vector4f());
        return new Frame(current.diffuse.getColorTextureView(), current.weight.getColorTextureView());
    }

    public void resolve(LumenCommandEncoder encoder, LumenRenderTarget scene, OpaqueParticleSurfaces.Frame material, Frame light) {
        var descriptor = LumenRenderPassDescriptor.create(() -> "LumenFX Toon unified diffuse")
                .withColorAttachment(Objects.requireNonNull(scene.getColorTextureView()))
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, scene.width, scene.height));
        try (var pass = encoder.createRenderPass(descriptor)) {
            var format = scene.getColorTexture().getFormat();
            pass.setPipeline(pipelines.computeIfAbsent(format, ToonDiffuseAccumulation::pipeline));
            var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
            pass.bindTexture("ToonDiffuse", light.diffuse(), sampler);
            pass.bindTexture("ToonRampWeight", light.weight(), sampler);
            pass.bindTexture("ToonParticleGeometry", material.scene().positionDepth(), sampler);
            pass.bindTexture("ToonParticleCustom", Objects.requireNonNull(material.customData()), sampler);
            pass.bindTexture("ToonSceneDepth", Objects.requireNonNull(scene.getDepthTextureView()), sampler);
            ToonProfileBindings.bind(pass);
            pass.draw(3, 1, 0, 0);
        }
    }

    private static LumenRenderPipeline pipeline(LumenGpuFormat format) {
        var bindings = LumenBindGroupLayout.builder().withSampler("ToonDiffuse").withSampler("ToonRampWeight")
                .withSampler("ToonParticleGeometry").withSampler("ToonParticleCustom").withSampler("ToonSceneDepth");
        ToonProfileBindings.layout(bindings);
        return LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/toon/diffuse/" + format.ordinal()))
                .withVertexShader(LumenFx.id("post/fullscreen"))
                .withFragmentShader(LumenFx.id("post/lighting/toon_unified_diffuse"))
                .withBindGroupLayout(bindings.build()).withCull(false).withDepthStencilState(Optional.empty())
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withColorTargetState(new LumenColorTargetState(Optional.of(LumenBlendFunction.ADDITIVE), format, 7))
                .build();
    }

    @Override
    public void close() {
        if (targets != null) targets.close();
        targets = null;
        pipelines.clear();
    }
}
