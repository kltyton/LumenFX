package com.kltyton.lumenfx.client.render.light.shadow.geometry;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.light.shadow.directional.DirectionalShadowCaster;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Optional;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/** Host geometry retains its shaders, coverage, bindings and callbacks while only real depth writers cast. */
public final class WorldShadowPipelines {
    private static final AtomicLong NEXT = new AtomicLong();
    private static final Identifier ENTITY_VERTEX = Identifier.withDefaultNamespace("core/entity");
    private record Variant(LumenRenderPipeline host, boolean spot, boolean directional) { }
    private final Map<Variant, LumenRenderPipeline> variants = new HashMap<>();
    private final Set<LumenRenderPipeline> prepared = Collections.newSetFromMap(new IdentityHashMap<>());

    public LumenRenderPipeline get(LumenRenderPipeline host, boolean spot, boolean directional) {
        if (prepared.contains(host)) return host;
        LumenRenderPipeline result = variants.computeIfAbsent(new Variant(host, spot, directional), WorldShadowPipelines::create);
        prepared.add(result);
        return result;
    }

    private static LumenRenderPipeline create(Variant variant) {
        var host = variant.host();
        var depth = host.getDepthStencilState();
        boolean writesDepth = depth != null && depth.writeDepth();
        var id = LumenRenderPipeline.derivedLocation(
                host, "pipeline/point_shadow_world/" + NEXT.getAndIncrement());
        var builder = host.toBuilder().withLocation(id)
                .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.GREATER_THAN_OR_EQUAL, writesDepth))
                .withColorTargetState(0, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.R8_UNORM, 0));
        for (int i = 1; i < host.getColorTargetStates().length; i++) builder.withUnusedColorTargetState(i);
        if ((!variant.spot() && !variant.directional()) || !writesDepth) return builder.build();
        boolean entityNormal = host.getVertexShader().equals(ENTITY_VERTEX);
        if (variant.spot()) builder.withFragmentShader(id).withBindGroupLayout(SpotShadowCaster.LAYOUT);
        if (variant.directional()) {
            builder.withVertexShader(id).withBindGroupLayout(DirectionalShadowCaster.LAYOUT);
            if (!entityNormal) builder.withFragmentShader(id);
        }
        var pipeline = builder.build();
        var shaders = LumenGpu.defaultShaderSource();
        if (!LumenGpu.getDevice().precompilePipeline(pipeline, (shader, stage) -> {
            if (!shader.equals(id)) return shaders.get(shader, stage);
            if (stage == LumenShaderType.VERTEX)
                return DirectionalShadowCaster.vertex(Objects.requireNonNull(shaders.get(host.getVertexShader(), stage)), entityNormal);
            String source = Objects.requireNonNull(shaders.get(host.getFragmentShader(), stage));
            return variant.spot() ? SpotShadowCaster.fragment(source, "") : DirectionalShadowCaster.fragment(source, "");
        }).isValid())
            throw new IllegalStateException("Failed to prepare projected world caster " + host.getLocation());
        return pipeline;
    }

    public void clear() { variants.clear(); prepared.clear(); }
}
