package com.kltyton.lumenfx.platform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;

final class LumenPackPlatformImpl {

    static List<PackResources> openInstalledModAssetPacks() {
        List<PackResources> packs = new ArrayList<>();
        try {
            int index = 0;
            for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
                String modId = mod.getMetadata().getId();
                for (Path root : mod.getRootPaths()) {
                    if (!Files.isDirectory(root)) continue;
                    String name = "mod/" + modId + "/" + (index++);
                    var location = new PackLocationInfo(name, Component.literal(name), PackSource.DEFAULT, Optional.empty());
                    packs.add(new PathPackResources(location, root));
                }
            }
            return packs;
        } catch (RuntimeException | Error failure) {
            for (var pack : packs) {
                try { pack.close(); } catch (RuntimeException | Error close) { failure.addSuppressed(close); }
            }
            throw failure;
        }
    }
}
