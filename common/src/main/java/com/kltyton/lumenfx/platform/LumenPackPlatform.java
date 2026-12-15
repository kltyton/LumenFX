package com.kltyton.lumenfx.platform;

import java.util.List;
import net.minecraft.server.packs.PackResources;

/** Cross-version mod asset pack discovery implemented per loader and Minecraft generation. */
public final class LumenPackPlatform {

    public static List<PackResources> openInstalledModAssetPacks() {
        return LumenPackPlatformImpl.openInstalledModAssetPacks();
    }
}
