package com.kltyton.lumenfx.client.compat.iris;

/** Direct GL uses the cached optional Iris/Oculus API, including on 26.1.2. */
public final class IrisParticleRenderScope {
    private IrisParticleRenderScope() {}

    public static boolean isShadowPass() {
        return IrisBridge.isRenderingShadowPass();
    }
}
