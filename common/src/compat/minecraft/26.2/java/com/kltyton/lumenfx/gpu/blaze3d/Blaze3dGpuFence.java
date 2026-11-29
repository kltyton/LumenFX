package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import com.mojang.blaze3d.buffers.GpuFence;

public final class Blaze3dGpuFence implements LumenGpuFence {
    private final GpuFence delegate;

    public Blaze3dGpuFence(GpuFence delegate) {
        this.delegate = delegate;
    }

    @Override public boolean awaitCompletion(long timeoutNanos) { return delegate.awaitCompletion(timeoutNanos); }
    @Override public void close() { delegate.close(); }
}
