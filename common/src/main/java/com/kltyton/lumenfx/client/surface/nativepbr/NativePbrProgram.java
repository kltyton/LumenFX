package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceException;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Source provenance for native pipelines that may be wrapped again by scene capture.
 * The Blaze3D round trip preserves shader IDs but does not retain precompile callbacks.
 * Render-thread lifetime matches NativePbrPipelines, including toggles and reloads.
 */
public record NativePbrProgram(Identifier id, Identifier family, String vertex, String fragment,
                               String originalFragment) {
    private static final Map<Identifier, NativePbrProgram> PROGRAMS = new HashMap<>();

    void retain() {
        if (PROGRAMS.putIfAbsent(id, this) != null)
            throw new IllegalStateException("Duplicate native PBR shader " + id);
    }

    static void reset() { PROGRAMS.clear(); }

    public static @Nullable NativePbrProgram find(LumenRenderPipeline pipeline) {
        var vertex = pipeline.getVertexShader();
        return vertex.equals(pipeline.getFragmentShader()) ? PROGRAMS.get(vertex) : null;
    }

    LumenShaderSource overlay(LumenShaderSource source) {
        return (name, type) -> !name.equals(id) ? source.get(name, type)
                : type == LumenShaderType.VERTEX ? vertex : fragment;
    }

    /** Compose the lighting step only into the real color pass, never into the material replay. */
    public String lightCapturedColor(String source) {
        String lit = NativePbrShader.captureFragment(source, originalFragment);
        if (lit == source) throw new GlslSourceException("Native PBR scene output changed: " + family);
        return lit;
    }
}
