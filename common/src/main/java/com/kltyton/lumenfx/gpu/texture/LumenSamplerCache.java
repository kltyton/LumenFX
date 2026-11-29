package com.kltyton.lumenfx.gpu.texture;

import com.kltyton.lumenfx.gpu.LumenGpu;
import java.util.OptionalDouble;
import org.jspecify.annotations.Nullable;

/** Cached immutable sampler bank covering all AddressMode/FilterMode/mip combinations. */
public final class LumenSamplerCache implements AutoCloseable {
    private final @Nullable LumenGpuSampler[] samplers = new LumenGpuSampler[32];

    public LumenGpuSampler getSampler(LumenAddressMode u, LumenAddressMode v,
                                      LumenFilterMode min, LumenFilterMode mag, boolean mipmaps) {
        int key = (u.ordinal() << 4) | (v.ordinal() << 3) | (min.ordinal() << 2)
                | (mag.ordinal() << 1) | (mipmaps ? 1 : 0);
        LumenGpuSampler existing = samplers[key];
        if (existing != null) return existing;
        LumenGpuSampler created = LumenGpu.getDevice().createSampler(
                u, v, min, mag, 1, mipmaps ? OptionalDouble.empty() : OptionalDouble.of(0.0));
        samplers[key] = created;
        return created;
    }

    public LumenGpuSampler getClampToEdge(LumenFilterMode filter) {
        return getClampToEdge(filter, false);
    }

    public LumenGpuSampler getClampToEdge(LumenFilterMode filter, boolean mipmaps) {
        return getSampler(LumenAddressMode.CLAMP_TO_EDGE, LumenAddressMode.CLAMP_TO_EDGE, filter, filter, mipmaps);
    }

    public LumenGpuSampler getRepeat(LumenFilterMode filter) {
        return getRepeat(filter, false);
    }

    public LumenGpuSampler getRepeat(LumenFilterMode filter, boolean mipmaps) {
        return getSampler(LumenAddressMode.REPEAT, LumenAddressMode.REPEAT, filter, filter, mipmaps);
    }

    @Override
    public void close() {
        for (int i = 0; i < samplers.length; i++) {
            if (samplers[i] != null) {
                samplers[i].close();
                samplers[i] = null;
            }
        }
    }
}
