package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dLumenGpuBackend;

/** Auto-registers MC 26.2/26.3 Blaze3D/RenderPearl as the active {@link LumenGpu} backend. */
public final class LumenGpuBootstrap {
    private LumenGpuBootstrap() { }

    public static void ensureInstalled() {
        Blaze3dLumenGpuBackend.ensureInstalled();
    }
}
