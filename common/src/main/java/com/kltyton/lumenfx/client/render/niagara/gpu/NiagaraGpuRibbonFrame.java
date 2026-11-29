package com.kltyton.lumenfx.client.render.niagara.gpu;

import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.render.SpriteCoverage;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;

/** GPU-generated ribbon geometry and particle data for one renderer and view. */
public record NiagaraGpuRibbonFrame(MaterialDefinition material, int sortOrder, SpriteCoverage coverage, double depth, boolean disableCull,
                                    LumenGpuBufferSlice uniforms, LumenGpuBuffer floatData, LumenGpuBuffer halfData,
                                    LumenGpuBuffer sorted, LumenGpuBuffer groups, LumenGpuBuffer packed, LumenGpuBuffer tangents,
                                    LumenGpuBuffer indirect, LumenGpuBuffer sliceVertices, LumenGpuBuffer indices,
                                     LumenGpuBufferSlice drawArguments, boolean receivesDecals,
                                     com.kltyton.lumenfx.client.render.scene.material.@org.jspecify.annotations.Nullable MaterialPrimitiveFrame materialPrimitive,
                                     boolean firstPerson, boolean readsPartialDepth) {
    public NiagaraGpuRibbonFrame withPointShadowIndices(NiagaraGpuRibbonIndices.Output output) {
        return new NiagaraGpuRibbonFrame(material, sortOrder, coverage, depth, disableCull, uniforms, floatData, halfData,
                sorted, groups, packed, tangents, output.indirectArguments(), sliceVertices, output.indices(),
                output.indirectArguments().slice(3L * Integer.BYTES, 5L * Integer.BYTES),
                receivesDecals, materialPrimitive, firstPerson, readsPartialDepth);
    }

    public NiagaraGpuRibbonFrame(MaterialDefinition material, int sortOrder, SpriteCoverage coverage, double depth, boolean disableCull,
                                 LumenGpuBufferSlice uniforms, LumenGpuBuffer floatData, LumenGpuBuffer halfData,
                                 LumenGpuBuffer sorted, LumenGpuBuffer groups, LumenGpuBuffer packed, LumenGpuBuffer tangents,
                                 LumenGpuBuffer indirect, LumenGpuBuffer sliceVertices, LumenGpuBuffer indices, LumenGpuBufferSlice drawArguments,
                                 boolean receivesDecals, com.kltyton.lumenfx.client.render.scene.material.@org.jspecify.annotations.Nullable MaterialPrimitiveFrame primitive) {
        this(material, sortOrder, coverage, depth, disableCull, uniforms, floatData, halfData, sorted, groups, packed, tangents,
                indirect, sliceVertices, indices, drawArguments, receivesDecals, primitive, false, false);
    }
    public NiagaraGpuRibbonFrame(MaterialDefinition material, int sortOrder, SpriteCoverage coverage, double depth, boolean disableCull,
                                 LumenGpuBufferSlice uniforms, LumenGpuBuffer floatData, LumenGpuBuffer halfData,
                                 LumenGpuBuffer sorted, LumenGpuBuffer groups, LumenGpuBuffer packed, LumenGpuBuffer tangents,
                                 LumenGpuBuffer indirect, LumenGpuBuffer sliceVertices, LumenGpuBuffer indices, LumenGpuBufferSlice drawArguments,
                                 boolean receivesDecals) {
        this(material, sortOrder, coverage, depth, disableCull, uniforms, floatData, halfData, sorted, groups, packed, tangents,
                indirect, sliceVertices, indices, drawArguments, receivesDecals, null);
    }
    public NiagaraGpuRibbonFrame(MaterialDefinition material, int sortOrder, SpriteCoverage coverage, double depth, boolean disableCull,
                                 LumenGpuBufferSlice uniforms, LumenGpuBuffer floatData, LumenGpuBuffer halfData,
                                 LumenGpuBuffer sorted, LumenGpuBuffer groups, LumenGpuBuffer packed, LumenGpuBuffer tangents,
                                 LumenGpuBuffer indirect, LumenGpuBuffer sliceVertices, LumenGpuBuffer indices, LumenGpuBufferSlice drawArguments) {
        this(material, sortOrder, coverage, depth, disableCull, uniforms, floatData, halfData, sorted, groups, packed, tangents,
                indirect, sliceVertices, indices, drawArguments, true);
    }
}
