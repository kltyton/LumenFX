package com.kltyton.lumenfx.loader.forge.resource;

import com.kltyton.lumenfx.LumenFx;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraftforge.event.AddPackFindersEvent;
import net.minecraftforge.fml.ModList;

public final class VanillaSurfacePack {
    private VanillaSurfacePack() {}

    public static void register(AddPackFindersEvent event) {
        if (event.getPackType() != PackType.CLIENT_RESOURCES) return;
        register(event, "vanilla_entity_surfaces");
        register(event, "vanilla_block_surfaces");
    }

    private static void register(AddPackFindersEvent event, String id) {
        var root = ModList.get().getModFileById(LumenFx.MOD_ID).getFile()
                .findResource("resourcepacks", id);
        event.addRepositorySource(consumer -> {
            var pack = Pack.readMetaAndCreate(LumenFx.MOD_ID + ":" + id,
                    Component.translatable("pack.lumenfx." + id), false,
                    packId -> new PathPackResources(packId, root, true), PackType.CLIENT_RESOURCES,
                    Pack.Position.BOTTOM, PackSource.BUILT_IN);
            if (pack != null) consumer.accept(pack);
        });
    }
}
