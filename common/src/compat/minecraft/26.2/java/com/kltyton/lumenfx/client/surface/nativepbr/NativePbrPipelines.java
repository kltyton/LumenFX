package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import java.util.IdentityHashMap;

public final class NativePbrPipelines {
    private static final IdentityHashMap<RenderPipeline, RenderPipeline> CACHE = new IdentityHashMap<>();

    private NativePbrPipelines() {}

    public static void reset() {
        CACHE.clear();
        NativePbrProgram.reset();
    }

    public static RenderPipeline select(RenderPipeline host) {
        if (!NativePbrBindings.ready() || !NativePbrShader.supports(
                host.getFragmentShader().getNamespace(), host.getFragmentShader().getPath())
                || !host.getVertexShader().equals(host.getFragmentShader())) return host;
        return CACHE.computeIfAbsent(host, NativePbrPipelines::create);
    }

    private static RenderPipeline create(RenderPipeline original) {
        var host = Blaze3dConversions.fromNative(original);
        var variant = NativePbrVariant.compile(host);
        return variant == host ? original : Blaze3dConversions.toNative(variant);
    }
}
