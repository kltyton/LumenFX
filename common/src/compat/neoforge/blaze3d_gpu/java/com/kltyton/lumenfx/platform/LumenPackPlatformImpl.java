package com.kltyton.lumenfx.platform;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.resource.ResourcePackLoader;

final class LumenPackPlatformImpl {

    static List<PackResources> openInstalledModAssetPacks() {
        List<PackResources> packs = new ArrayList<>();
        try {
            ModList list = ModList.get();
            if (list == null) return packs;
            for (var info : list.getModFiles()) {
                String name = ResourcePackLoader.getPackName(info.getFile());
                var location = new PackLocationInfo(name, Component.literal(name), PackSource.DEFAULT, Optional.empty());
                packs.add(ResourcePackLoader.createPackForMod(info).openPrimary(location));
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
