package com.kltyton.lumenfx.client.render.light.scene;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowRenderer;
import com.kltyton.lumenfx.client.render.scene.surface.OpaqueParticleSurfaces;
import com.kltyton.lumenfx.effect.render.light.scene.SceneDirectionalLight;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/** Shades opaque Niagara receivers with a directional light in source working space. */
public final class DirectionalParticleLighting {
    private static final String VIEW = "LfxDirectionalParticleView";
    private static final int CASCADE_LIMIT = 4;
    private record Variant(LumenGpuFormat format, boolean zeroToOne, boolean shadows, boolean linear, boolean customData) { }
    private final Map<Variant, LumenRenderPipeline> pipelines = new HashMap<>();

    public void draw(LumenCommandEncoder encoder, LumenRenderTarget target, OpaqueParticleSurfaces.Frame receivers,
                     Matrix4fc projection, Matrix4fc modelView, SceneDirectionalLight light,
                     DirectionalShadowRenderer.@Nullable Frame shadows, boolean linear) {
        var device = LumenGpu.getDevice().getDeviceInfo();
        var viewToWorld = modelView.invert(new Matrix4f());
        LumenGpuBufferSlice view;
        try (var mapped = encoder.transientMemory().allocateGpuMapped(176,
                device.limits().minUniformOffsetAlignment(), LumenGpuBuffer.USAGE_UNIFORM)) {
            var bytes = mapped.data().order(ByteOrder.nativeOrder());
            projection.get(0, bytes);
            viewToWorld.get(64, bytes);
            bytes.position(128);
            bytes.putFloat((float) light.direction().x).putFloat((float) light.direction().y)
                    .putFloat((float) light.direction().z).putFloat(light.sourceRadius());
            bytes.putFloat((float) light.color().x).putFloat((float) light.color().y)
                    .putFloat((float) light.color().z).putFloat(light.softSourceRadius());
            bytes.putFloat(light.diffuseScale()).putFloat(light.specularScale()).putFloat(light.lightingChannels()).putFloat(0f);
            view = mapped.slice();
        }
        var shadowData = shadows == null ? null : DirectionalShadowRenderer.uniforms(encoder, shadows, CASCADE_LIMIT);
        var depth = Objects.requireNonNull(target.getDepthTextureView());
        var customData = receivers.customData();
        var variant = new Variant(target.getColorTexture().getFormat(), device.isZZeroToOne(), shadows != null, linear, customData != null);
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        var descriptor = LumenRenderPassDescriptor.create(() -> "LumenFX directional particle lighting")
                .withColorAttachment(target.getColorTextureView())
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, target.width, target.height));
        try (var pass = encoder.createRenderPass(descriptor)) {
            pass.setPipeline(pipelines.computeIfAbsent(variant, DirectionalParticleLighting::pipeline));
            pass.setUniform(VIEW, view);
            pass.bindTexture("DirectionalParticleAlbedo", receivers.scene().albedo(), sampler);
            pass.bindTexture("DirectionalParticleNormal", receivers.scene().normalAmbient(), sampler);
            pass.bindTexture("DirectionalParticleGeometry", receivers.scene().positionDepth(), sampler);
            pass.bindTexture("DirectionalParticleSpecular", receivers.f0Roughness(), sampler);
            pass.bindTexture("DirectionalSceneDepth", depth, sampler);
            if (customData != null) pass.bindTexture("DirectionalParticleCustomData", customData, sampler);
            if (shadowData != null) DirectionalShadowRenderer.bind(pass, shadowData, shadows, depth);
            pass.draw(3, 1, 0, 0);
        }
    }

    private static LumenRenderPipeline pipeline(Variant variant) {
        var bindings = LumenBindGroupLayout.builder().withUniform(VIEW, LumenUniformType.UNIFORM_BUFFER)
                .withSampler("DirectionalParticleAlbedo").withSampler("DirectionalParticleNormal")
                .withSampler("DirectionalParticleGeometry").withSampler("DirectionalParticleSpecular")
                .withSampler("DirectionalSceneDepth");
        if (variant.customData()) bindings.withSampler("DirectionalParticleCustomData");
        if (variant.shadows()) DirectionalShadowRenderer.layout(bindings);
        return LumenRenderPipeline.builder().withLocation(LumenFx.id("pipeline/particle_directional_light/"
                        + Integer.toUnsignedString(variant.hashCode())))
                .withVertexShader(LumenFx.id("post/fullscreen"))
                .withFragmentShader(LumenFx.id("post/lighting/particle_directional_light"))
                .withShaderDefine("LFX_DIRECTIONAL_PARTICLE_ZERO_TO_ONE", variant.zeroToOne() ? 1 : 0)
                .withShaderDefine("LFX_DIRECTIONAL_PARTICLE_SHADOWS", variant.shadows() ? 1 : 0)
                .withShaderDefine("LFX_DIRECTIONAL_PARTICLE_LINEAR", variant.linear() ? 1 : 0)
                .withShaderDefine("LFX_DIRECTIONAL_PARTICLE_CUSTOM", variant.customData() ? 1 : 0)
                .withShaderDefine("LFX_DIRECTIONAL_CASCADE_LIMIT", CASCADE_LIMIT)
                .withBindGroupLayout(bindings.build()).withCull(false).withDepthStencilState(Optional.empty())
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withColorTargetState(new LumenColorTargetState(Optional.of(LumenBlendFunction.ADDITIVE), variant.format(), 7))
                .build();
    }

    public void clear() { pipelines.clear(); }
}
