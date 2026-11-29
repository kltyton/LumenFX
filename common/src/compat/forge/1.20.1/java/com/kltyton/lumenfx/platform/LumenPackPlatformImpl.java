package com.kltyton.lumenfx.platform;

import com.kltyton.lumenfx.platform.LumenPackPlatform.ModContentRoot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraftforge.fml.ModList;
import org.jspecify.annotations.Nullable;

final class LumenPackPlatformImpl {
    private LumenPackPlatformImpl() { }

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

    static List<ModContentRoot> installedModRoots() {
        ModList list = ModList.get();
        if (list == null) return List.of();
        List<ModContentRoot> roots = new ArrayList<>();
        for (var modFile : list.getModFiles()) {
            String modId = modFile.getMods().isEmpty()
                    ? modFile.getFile().getFileName()
                    : modFile.getMods().get(0).getModId();
            Path root = modFile.getFile().findResource("");
            if (root != null) {
                roots.add(new ModContentRoot(modId, root));
            }
        }
        return roots;
    }

    static @Nullable Pack createFilePack(String id, String name, Path file) {
        return Pack.readMetaAndCreate(id, Component.literal(name), true,
                packId -> new FilePackResources(packId, file.toFile(), true),
                PackType.CLIENT_RESOURCES, Pack.Position.BOTTOM, PackSource.BUILT_IN);
    }

    static @Nullable Pack createDirPack(String id, String name, Path directory) {
        return Pack.readMetaAndCreate(id, Component.literal(name), true,
                packId -> new PathPackResources(packId, directory, true),
                PackType.CLIENT_RESOURCES, Pack.Position.BOTTOM, PackSource.BUILT_IN);
    }
}
