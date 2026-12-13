package com.kltyton.lumenfx.loader.fabric.resource;

import com.kltyton.lumenfx.LumenFx;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.ResourcePackActivationType;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.chat.Component;

public final class VanillaSurfacePack implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        var container = FabricLoader.getInstance().getModContainer(LumenFx.MOD_ID).orElseThrow();
        ResourceManagerHelper.registerBuiltinResourcePack(LumenFx.id("vanilla_entity_surfaces"), container,
                Component.translatable("pack.lumenfx.vanilla_entity_surfaces"), ResourcePackActivationType.NORMAL);
        ResourceManagerHelper.registerBuiltinResourcePack(LumenFx.id("vanilla_block_surfaces"), container,
                Component.translatable("pack.lumenfx.vanilla_block_surfaces"), ResourcePackActivationType.NORMAL);
    }
}
