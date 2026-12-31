package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.LumenFx;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.shaders.ShaderType;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

public final class NativePbrPipelines {
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> CACHE = new IdentityHashMap<>();
    private static long sequence;

    private NativePbrPipelines() {}

    public static void reset() { CACHE.clear(); }

    public static RenderPipeline select(RenderPipeline host) {
        if (!NativePbrBindings.ready() || !NativePbrShader.supports(
                host.getFragmentShader().getNamespace(), host.getFragmentShader().getPath())
                || !host.getVertexShader().equals(host.getFragmentShader())) return host;
        return CACHE.computeIfAbsent(host, NativePbrPipelines::create);
    }

    private static RenderPipeline create(RenderPipeline original) {
        var source = Minecraft.getInstance().getShaderManager();
        String vs = source.getShader(original.getVertexShader(), ShaderType.VERTEX);
        String fs = source.getShader(original.getFragmentShader(), ShaderType.FRAGMENT);
        String vertex = NativePbrShader.vertex(vs), fragment = NativePbrShader.fragment(fs, false);
        if (vs == vertex || fs == fragment) return original;
        Identifier id = LumenFx.id("native_pbr/" + ++sequence);
        var names = new ArrayList<>(original.getSamplers());
        names.add("LfxPbrNormal");
        names.add("LfxPbrSpecular");
        RenderPipeline variant = new Variant(original, id, List.copyOf(names));
        var compiled = RenderSystem.getDevice().precompilePipeline(variant, (name, type) ->
                !name.equals(id) ? source.getShader(name, type) : type == ShaderType.VERTEX ? vertex : fragment);
        if (!compiled.isValid()) {
            NativePbrRuntime.LOG.error("Native PBR compilation failed for {}", original.getLocation());
            return original;
        }
        return variant;
    }

    private static final class Variant extends RenderPipeline {
        Variant(RenderPipeline base, Identifier id, List<String> names) {
            super(id, id, id, base.getShaderDefines(), names, base.getUniforms(), base.getColorTargetState(),
                    base.getDepthStencilState(), base.getPolygonMode(), base.isCull(), base.getVertexFormat(),
                    base.getVertexFormatMode(), base.getSortKey());
        }
    }
}
