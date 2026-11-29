package com.kltyton.lumenfx.client.render.scene.material;

import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.client.render.texture.MaterialTextureBindings;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteOrder;
import org.jspecify.annotations.Nullable;

/** A draw consumes one complete parameter snapshot after the host's mapped upload has closed. */
public final class MaterialInstanceUniforms {
    private MaterialInstanceUniforms() { }
    public static @Nullable LumenGpuBufferSlice write(LumenCommandEncoder encoder, MaterialDefinition material) {
        var parameters = material.instanceParameters();
        var state = parameters.publication();
        var dynamics = parameters.dynamicValues();
        var edits = dynamics == null ? null : dynamics.snapshot();
        MaterialTextureBindings.prepare(encoder, material, state, edits);
        if (parameters.byteSize() == 0) return null;
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var mapped = encoder.transientMemory().allocateGpuMapped(parameters.byteSize(), alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            parameters.write(state, edits, mapped.data().order(ByteOrder.nativeOrder()), VfxEngine.INSTANCE::toonProfileIndex);
            return mapped.slice();
        }
    }
}
