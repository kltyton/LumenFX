package com.kltyton.lumenfx.platform;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.repository.Pack;
import org.jspecify.annotations.Nullable;

/** Cross-version pack discovery helpers implemented per loader & MC generation. */
public final class LumenPackPlatform {
    public record ModContentRoot(String modId, Path root) { }

    private LumenPackPlatform() { }

    public static List<PackResources> openInstalledModAssetPacks() {
        return LumenPackPlatformImpl.openInstalledModAssetPacks();
    }

    public static List<ModContentRoot> installedModRoots() {
        return LumenPackPlatformImpl.installedModRoots();
    }

    public static @Nullable Pack createFilePack(String id, String name, Path file) {
        return LumenPackPlatformImpl.createFilePack(id, name, file);
    }

    public static @Nullable Pack createDirPack(String id, String name, Path directory) {
        return LumenPackPlatformImpl.createDirPack(id, name, directory);
    }
}
