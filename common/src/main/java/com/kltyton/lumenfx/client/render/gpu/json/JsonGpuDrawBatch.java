package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.EffectMesh;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.render.material.MaterialParametersOverride;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * One GPU-simulated, GPU-packed, per-material indirect draw batch produced by
 * {@link JsonGpuSimulationEngine} and consumed directly by {@code EffectGpuRenderer}.
 */
public record JsonGpuDrawBatch(
        EffectMesh.Key meshKey,
        MaterialDefinition material,
        EffectMesh.Kind kind,
        int widthSegments,
        int sortOrder,
        boolean receivesDecals,
        LumenGpuBufferSlice vertexBuffer,
        LumenGpuBufferSlice drawCommand,
        int maxInstances,
        double sortDistance,
        int poolOrder,
        @Nullable MaterialParametersOverride materialParameters
) {
    public JsonGpuDrawBatch(
            EffectMesh.Key meshKey,
            MaterialDefinition material,
            EffectMesh.Kind kind,
            int widthSegments,
            int sortOrder,
            boolean receivesDecals,
            LumenGpuBufferSlice vertexBuffer,
            LumenGpuBufferSlice drawCommand,
            int maxInstances,
            double sortDistance,
            int poolOrder
    ) {
        this(meshKey, material, kind, widthSegments, sortOrder, receivesDecals, vertexBuffer, drawCommand,
                maxInstances, sortDistance, poolOrder, null);
    }

    public JsonGpuDrawBatch {
        Objects.requireNonNull(meshKey, "meshKey");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(vertexBuffer, "vertexBuffer");
        Objects.requireNonNull(drawCommand, "drawCommand");
    }

    public int verticesPerInstance() {
        return kind == EffectMesh.Kind.SPRITE ? 6 : widthSegments * 6;
    }
}
