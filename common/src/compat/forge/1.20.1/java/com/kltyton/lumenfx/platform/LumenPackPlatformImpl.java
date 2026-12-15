package com.kltyton.lumenfx.platform;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PathPackResources;
import net.minecraftforge.fml.ModList;

final class LumenPackPlatformImpl {

    static List<PackResources> openInstalledModAssetPacks() {
        List<PackResources> packs = new ArrayList<>();
        try {
            ModList list = ModList.get();
            if (list == null) return packs;
            int index = 0;
            for (var modFile : list.getModFiles()) {
                Path root = modFile.getFile().findResource("");
                if (root == null || !Files.isDirectory(root)) continue;
                String name = "mod/" + modFile.getFile().getFileName() + "/" + (index++);
                packs.add(new PathPackResources(name, root, true));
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
