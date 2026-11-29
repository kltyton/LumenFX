package com.kltyton.lumenfx.client.render.niagara.gpu;

import com.kltyton.lumenfx.client.simulation.niagara.gpu.NiagaraGpuCountEstimate;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;

/** Renderer access is independent of simulation buffer rotation, writes and persistent-ID ownership. */
public interface NiagaraGpuParticleView {
    NiagaraGpuDataBuffer current();
    LumenGpuBufferSlice countBuffer();
    int currentCountOffset();
    NiagaraGpuCountEstimate estimate();
}
