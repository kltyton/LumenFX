package com.kltyton.lumenfx.client.render.light.forward;

import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraSceneInputs.Atmosphere;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import java.nio.ByteOrder;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Frame-owned forward atmosphere inputs for the native index-zero directional-light path. */
public final class ForwardAtmosphereTransmittanceBinding {
    public static final String SHADER_DEFINE = "LFX_FORWARD_ATMOSPHERE_TRANSMITTANCE";
    public static final String PARAMETERS = "LfxForwardAtmosphereParameters";
    public static final String TRANSMITTANCE = "LfxForwardAtmosphereTransmittance";
    public static final int UNIFORM_BYTES = 3 * 16;

    private ForwardAtmosphereTransmittanceBinding() { }

    public static boolean available(@Nullable Atmosphere atmosphere) {
        return atmosphere != null && atmosphere.atmosphereLightDirection() != null;
    }

    public static void layout(LumenBindGroupLayout.Builder layout) {
        layout.withUniform(PARAMETERS, LumenUniformType.UNIFORM_BUFFER).withSampler(TRANSMITTANCE);
    }

    public static @Nullable LumenGpuBufferSlice write(LumenCommandEncoder encoder, @Nullable Atmosphere atmosphere) {
        if (atmosphere == null) return null;
        var source = atmosphere.atmosphereLightDirection();
        if (source == null) return null;
        int alignment = LumenGpu.getDevice().getDeviceInfo().limits().minUniformOffsetAlignment();
        try (var allocation = encoder.transientMemory().allocateGpuMapped(UNIFORM_BYTES, alignment, LumenGpuBuffer.USAGE_UNIFORM)) {
            var data = allocation.data().order(ByteOrder.nativeOrder());
            data.putFloat(atmosphere.translatedCenterX()).putFloat(atmosphere.translatedCenterY())
                    .putFloat(atmosphere.translatedCenterZ()).putFloat(0f);
            data.putFloat(atmosphere.bottomRadiusKm()).putFloat(atmosphere.topRadiusKm()).putFloat(0f).putFloat(0f);
            data.putFloat((float)source.x).putFloat((float)source.y).putFloat((float)source.z).putFloat(0f);
            return allocation.slice();
        }
    }

    public static void bind(LumenRenderPass pass, @Nullable Atmosphere atmosphere, @Nullable LumenGpuBufferSlice parameters) {
        if (atmosphere == null || atmosphere.atmosphereLightDirection() == null) return;
        pass.setUniform(PARAMETERS, Objects.requireNonNull(parameters,
                "Atmosphere uniforms require a current frame allocation"));
        pass.bindTexture(TRANSMITTANCE, atmosphere.transmittance(),
                LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR));
    }
}
