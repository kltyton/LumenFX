package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import net.minecraft.resources.Identifier;

final class NativePbrVariant {
    private static long sequence;

    private NativePbrVariant() {}

    static LumenRenderPipeline compile(LumenRenderPipeline host) {
        var source = LumenGpu.defaultShaderSource();
        String vs = source.get(host.getVertexShader(), LumenShaderType.VERTEX);
        String fs = source.get(host.getFragmentShader(), LumenShaderType.FRAGMENT);
        String vertex = NativePbrShader.vertex(vs), fragment = NativePbrShader.fragment(fs, false);
        if (vs == vertex || fs == fragment) {
            NativePbrRuntime.LOG.warn("Leaving incompatible PBR host unchanged: {}", host.getLocation());
            return host;
        }
        long key = ++sequence;
        Identifier id = LumenFx.id("native_pbr/" + key);
        var variant = host.toBuilder().withLocation(LumenRenderPipeline.derivedLocation(host, "pipeline/native_pbr/" + key))
                .withVertexShader(id).withFragmentShader(id)
                .withBindGroupLayout(LumenBindGroupLayout.builder()
                        .withSampler("LfxPbrNormal").withSampler("LfxPbrSpecular").build()).build();
        var program = new NativePbrProgram(id, host.getVertexShader(), vertex, fragment, fs);
        var compiled = LumenGpu.getDevice().precompilePipeline(variant, program.overlay(source));
        if (!compiled.isValid()) {
            NativePbrRuntime.LOG.error("Native PBR compilation failed for {}", host.getLocation());
            return host;
        }
        program.retain();
        return variant;
    }
}
