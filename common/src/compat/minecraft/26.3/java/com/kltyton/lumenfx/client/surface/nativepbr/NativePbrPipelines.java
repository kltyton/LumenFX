package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.graphics.RenderPearlCompat;
import com.kltyton.lumenfx.client.render.scene.capture.SceneSurfacePassAccess;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.BindGroupLayout;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.UniformType;
import java.util.IdentityHashMap;
import net.minecraft.resources.Identifier;

/** Keep RenderPearl's full host layout, including Sodium's terrain push constants. */
public final class NativePbrPipelines {
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> CACHE = new IdentityHashMap<>();
    private static long sequence;

    private NativePbrPipelines() {}

    static void reset() { CACHE.clear(); }

    public static RenderPipeline select(RenderPipeline host) {
        if (!NativePbrBindings.ready()) return host;
        Identifier shader = RenderPearlCompat.fragmentShader(host);
        if (shader == null || !NativePbrShader.supports(shader.getNamespace(), shader.getPath())
                || !shader.equals(RenderPearlCompat.vertexShader(host))) return host;
        return CACHE.computeIfAbsent(host, NativePbrPipelines::create);
    }

    private static RenderPipeline create(RenderPipeline host) {
        var source = RenderPearlCompat.activeShaderSource();
        if (source == null) return host;
        Identifier base = RenderPearlCompat.vertexShader(host);
        String vs = source.getShader(base, ShaderType.VERTEX);
        String fs = source.getShader(base, ShaderType.FRAGMENT);
        String vertex = NativePbrShader.vertex(vs), fragment = NativePbrShader.fragment(fs, false);
        if (vertex == vs || fragment == fs) {
            NativePbrRuntime.LOG.warn("Leaving incompatible PBR host unchanged: {}", host.getLocation());
            return host;
        }
        long key = ++sequence;
        Identifier id = LumenFx.id("native_pbr/" + key);
        var variant = RenderPearlCompat.toBuilder(host)
                .withLocation(SceneSurfacePassAccess.derivedPipelineLocation(host, "pipeline/native_pbr/" + key))
                .withVertexShader(id).withFragmentShader(id)
                .withBindGroupLayout(BindGroupLayout.builder()
                        .withUniform("LfxPbrNormal", UniformType.COMBINED_IMAGE_SAMPLER)
                        .withUniform("LfxPbrSpecular", UniformType.COMBINED_IMAGE_SAMPLER).build()).build();
        var compiled = RenderPearlCompat.precompilePipeline(RenderSystem.getDevice(), variant,
                (name, type) -> !name.equals(id) ? source.getShader(name, type)
                        : type == ShaderType.VERTEX ? vertex : fragment);
        if (!compiled.isValid()) {
            NativePbrRuntime.LOG.error("Native PBR compilation failed for {}", host.getLocation());
            return host;
        }
        return variant;
    }
}
