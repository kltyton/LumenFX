package com.kltyton.lumenfx.client.compat.iris;

import com.kltyton.lumenfx.platform.LumenPlatform;

/** Reports shaderpack providers whose 1.20.1 shader, GL, and PBR APIs match these hooks. */
public final class IrisLegacyCompatibility {
    private IrisLegacyCompatibility() { }

    public static boolean isSupportedPresent() {
        return IrisVersionSupport.isAtLeast(LumenPlatform.modVersion("iris"), 1, 7, 0)
                || IrisVersionSupport.isAtLeast(LumenPlatform.modVersion("oculus"), 1, 7, 0);
    }
}
