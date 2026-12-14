package com.kltyton.lumenfx.client.render.light.shadow.geometry;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowCaster;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Preserves particle coverage while applying shadow winding and projected depth. */
public final class ParticleShadowPipelines {
    public enum Winding { BOTH, FRONT, BACK }
    private static final AtomicLong NEXT = new AtomicLong();
    private static final Identifier CPU_MESH_VERTEX = LumenFx.id("core/instance_mesh");
    private static final Identifier GPU_MESH_VERTEX = LumenFx.id("core/niagara_gpu_mesh");
    private static final Identifier CPU_SPRITE_VERTEX = LumenFx.id("core/instance_sprite");
    private static final Identifier GPU_SPRITE_VERTEX = LumenFx.id("core/niagara_gpu_sprite");
    private static final Identifier CPU_RIBBON_VERTEX = LumenFx.id("core/instance_ribbon");
    private static final Identifier GPU_RIBBON_VERTEX = LumenFx.id("core/niagara_gpu_ribbon");
    private static final LumenBindGroupLayout CPU_RIBBON_BASIS = LumenBindGroupLayout.builder()
            .withUniform("NiagaraExtraInfo", LumenUniformType.UNIFORM_BUFFER)
            .withUniform("NiagaraExtraData", LumenUniformType.TEXEL_BUFFER, LumenGpuFormat.R32_FLOAT).build();
    private record Variant(LumenRenderPipeline base, Winding winding, boolean spot, boolean directional,
                           boolean cpuRibbonBasis, boolean addCpuRibbonBindings) { }
    private final Map<Variant, LumenRenderPipeline> variants = new HashMap<>();

    public LumenRenderPipeline get(LumenRenderPipeline base, Winding winding, boolean spot, boolean directional,
                              boolean cpuRibbonBasis, boolean extraBindings, LumenShaderSource shaders) {
        if (winding == Winding.BOTH && !spot && !directional) return base;
        return variants.computeIfAbsent(new Variant(base, winding, spot, directional, cpuRibbonBasis, cpuRibbonBasis && !extraBindings),
                variant -> create(variant, shaders));
    }

    private static LumenRenderPipeline create(Variant variant, LumenShaderSource shaders) {
        var base = variant.base();
        var id = LumenFx.id("pipeline/point_shadow_particle_winding/" + NEXT.getAndIncrement());
        var builder = base.toBuilder().withLocation(id).withFragmentShader(id);
        String normalDefine = variant.directional() ? vertexNormalDefine(base, variant.cpuRibbonBasis()) : null;
        if (variant.spot()) builder.withBindGroupLayout(SpotShadowCaster.LAYOUT);
        if (variant.directional()) {
            builder.withBindGroupLayout(DirectionalShadowCaster.LAYOUT);
            if (normalDefine != null) builder.withShaderDefine(normalDefine);
            else builder.withVertexShader(id);
            if (variant.addCpuRibbonBindings()) builder.withBindGroupLayout(CPU_RIBBON_BASIS);
        }
        var pipeline = builder.build();
        String source = Objects.requireNonNull(shaders.get(base.getFragmentShader(), LumenShaderType.FRAGMENT));
        String coverage = switch (variant.winding()) {
            case BOTH -> "";
            case FRONT -> "    if (!gl_FrontFacing) discard;\n";
            case BACK -> "    if (gl_FrontFacing) discard;\n";
        };
        String wrapped;
        if (variant.spot()) wrapped = SpotShadowCaster.fragment(source, coverage);
        else if (variant.directional() && normalDefine == null) wrapped = DirectionalShadowCaster.fragment(source, coverage);
        else {
            int insertion = GlslSourceScanner.header(source).insertionIndex();
            wrapped = source.substring(0, insertion) + "\n#define LFX_SHADOW_DEPTH_PASS 1\n#define main lfxShadowMaterialMain\n"
                    + source.substring(insertion) + "\n#undef main\nvoid main() {\n"
                    + coverage + "    lfxShadowMaterialMain();\n}\n";
        }
        if (!LumenGpu.getDevice().precompilePipeline(pipeline, (shader, stage) -> {
            if (!shader.equals(id)) return shaders.get(shader, stage);
            if (stage == LumenShaderType.VERTEX)
                return DirectionalShadowCaster.vertex(Objects.requireNonNull(shaders.get(base.getVertexShader(), stage)), false);
            return wrapped;
        }).isValid())
            throw new IllegalStateException("Particle point shadow pipeline failed to compile: " + base.getLocation());
        return pipeline;
    }

    public static @Nullable String vertexNormalDefine(LumenRenderPipeline base, boolean cpuRibbonBasis) {
        var shader = base.getVertexShader();
        var defines = base.getShaderDefines().values();
        if ("1".equals(defines.get("LFX_NANITE_MATERIAL"))) return null;
        if (shader.equals(CPU_MESH_VERTEX) || shader.equals(GPU_MESH_VERTEX) || "1".equals(defines.get("LFX_KIND_MESH")))
            return "LFX_CSM_PARTICLE_MESH";
        if (shader.equals(CPU_SPRITE_VERTEX) || shader.equals(GPU_SPRITE_VERTEX) || "1".equals(defines.get("LFX_KIND_SPRITE")))
            return "LFX_CSM_PARTICLE_SPRITE";
        boolean gpuRibbon = shader.equals(GPU_RIBBON_VERTEX)
                || "1".equals(defines.get("LFX_KIND_RIBBON"))
                && ("1".equals(defines.get("LFX_GPU_NIAGARA")) || hasUniform(base, "NiagaraRibbonData"));
        boolean cpuRibbon = shader.equals(CPU_RIBBON_VERTEX) || "1".equals(defines.get("LFX_KIND_RIBBON"));
        if (gpuRibbon || cpuRibbon && (cpuRibbonBasis || "1".equals(defines.get("LFX_MATERIAL_BASIS"))))
            return "LFX_CSM_PARTICLE_RIBBON";
        return null;
    }

    private static boolean hasUniform(LumenRenderPipeline base, String uniformName) {
        for (var layout : base.getBindGroupLayouts()) {
            for (var uniform : layout.getUniforms()) {
                if (uniformName.equals(uniform.name())) return true;
            }
        }
        return false;
    }

    public void clear() { variants.clear(); }
}
