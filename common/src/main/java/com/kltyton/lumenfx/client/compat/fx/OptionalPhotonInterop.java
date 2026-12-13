package com.kltyton.lumenfx.client.compat.fx;

import com.kltyton.lumenfx.platform.LumenPlatform;

/**
 * Pure runtime detection helper for optional coexistence with an externally installed Photon mod.
 * LumenFX ships zero Photon or LDLib2 code and compiles {@code .fx} archives independently via
 * {@code com.kltyton.lumenfx.effect.asset.fx.FxEffectMapper}.
 */
public final class OptionalPhotonInterop {
    private static final String PHOTON_MOD_ID = "photon";

    private OptionalPhotonInterop() { }

    public static boolean isExternalPhotonInstalled() {
        return LumenPlatform.isModLoaded(PHOTON_MOD_ID);
    }
}
