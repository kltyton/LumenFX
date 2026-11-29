package com.kltyton.lumenfx.client.render.scene.atmosphere;

import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraSceneInputs;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.nio.ByteOrder;
import java.nio.ByteBuffer;

/** Binds the current camera volume to the base pass fog stage selected by the material. */
public record AerialPerspectiveBinding(NiagaraSceneInputs.AerialPerspective volume, LumenGpuBufferSlice parameters) {
    static final int VIEW_BYTES = 176;
    public static final String DEFINE = "LFX_AERIAL_PERSPECTIVE";
    private static final String PARAMETERS = "ParticleAerialPerspective";
    private static final String SAMPLER = "ParticleAerialPerspectiveSampler";

    public static AerialPerspectiveBinding prepare(LumenCommandEncoder encoder, NiagaraSceneInputs.AerialPerspective volume) {
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var uniform = encoder.transientMemory().allocateGpuMapped(VIEW_BYTES, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            writeView(uniform.data().order(ByteOrder.nativeOrder()), volume);
            return new AerialPerspectiveBinding(volume, uniform.slice());
        }
    }

    static void writeView(ByteBuffer data, NiagaraSceneInputs.AerialPerspective volume) {
        int start = data.position();
        volume.worldToClip().get(start, data);
        volume.clipToWorld().get(start + 64, data);
        data.position(start + 128);
        data.putFloat(volume.startKm()).putFloat(1f / volume.depthKm())
                .putFloat(volume.slices()).putFloat(volume.reflection360() ? 2f : volume.orthographic() ? 1f : 0f);
        AtmosphereMaterialLighting.writeVector(data, volume.drawOriginOffsetBlocks(), volume.orthoHeightBlocks());
        AtmosphereMaterialLighting.writeVector(data, volume.cameraOffsetBlocks(), volume.holdout() ? 1f : 0f);
    }

    public static LumenBindGroupLayout layout() {
        return LumenBindGroupLayout.builder().withUniform(PARAMETERS, LumenUniformType.UNIFORM_BUFFER).withSampler(SAMPLER).build();
    }

    public void bind(LumenRenderPass pass) {
        pass.setUniform(PARAMETERS, parameters);
        pass.bindTexture(SAMPLER, volume.volume(), volume.sampler());
    }
}
