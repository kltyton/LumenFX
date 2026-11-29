package com.kltyton.lumenfx.gpu.texture;

import java.util.OptionalDouble;

/** Backend-agnostic GPU sampler object. */
public interface LumenGpuSampler extends AutoCloseable {
    LumenAddressMode getAddressModeU();
    LumenAddressMode getAddressModeV();
    LumenFilterMode getMinFilter();
    LumenFilterMode getMagFilter();
    int getMaxAnisotropy();
    OptionalDouble getMaxLod();

    /** Native OpenGL sampler object name when running on an OpenGL backend, or 0 otherwise. */
    default int glHandle() { return 0; }

    /** Underlying backend object (e.g., Blaze3D/RenderPearl GpuSampler) for backend-specific bridges. */
    default Object nativeHandle() { return this; }

    @Override
    void close();
}
