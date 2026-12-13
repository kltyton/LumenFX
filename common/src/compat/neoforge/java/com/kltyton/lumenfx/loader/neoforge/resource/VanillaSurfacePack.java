package com.kltyton.lumenfx.loader.neoforge.resource;

import com.kltyton.lumenfx.LumenFx;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.neoforged.neoforge.event.AddPackFindersEvent;

public final class VanillaSurfacePack {
    private VanillaSurfacePack() {}

    public static void register(AddPackFindersEvent event) {
        event.addPackFinders(LumenFx.id("resourcepacks/vanilla_entity_surfaces"), PackType.CLIENT_RESOURCES,
                Component.translatable("pack.lumenfx.vanilla_entity_surfaces"),
                PackSource.BUILT_IN, false, Pack.Position.BOTTOM);
        event.addPackFinders(LumenFx.id("resourcepacks/vanilla_block_surfaces"), PackType.CLIENT_RESOURCES,
                Component.translatable("pack.lumenfx.vanilla_block_surfaces"),
                PackSource.BUILT_IN, false, Pack.Position.BOTTOM);
    }
}
