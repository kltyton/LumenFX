package com.kltyton.lumenfx.client.compat.iris;

import com.kltyton.lumenfx.platform.LumenPlatform;

/** Reports Iris builds whose 1.21.1 shader, GL, and PBR APIs match these hooks. */
public final class IrisLegacyCompatibility {
    private IrisLegacyCompatibility() { }

    public static boolean isSupportedPresent() {
        return IrisVersionSupport.isAtLeast(LumenPlatform.modVersion("iris"), 1, 8, 0);
    }
}
