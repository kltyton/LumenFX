package com.kltyton.lumenfx.loader.fabric;

import com.kltyton.lumenfx.loader.fabric.command.SurfaceClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.event.ClientVfxEvents;
import com.kltyton.lumenfx.client.event.WorldFxClientEvents;
import com.kltyton.lumenfx.client.resource.EffectResources;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileLoader;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.fabricmc.fabric.api.resource.v1.reloader.ResourceReloaderKeys;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.packs.PackType;

import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dLumenGpuBackend;
import net.minecraft.SharedConstants;
public final class LumenFxFabricClientMod implements ClientModInitializer {
    private static ClientLevel lastClientLevel;

    @Override
    public void onInitializeClient() {
        SurfaceClientCommands.register();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> EntitySurfaceCoordinator.shutdown());
        Blaze3dLumenGpuBackend.ensureInstalled();
        WorldFxClientEvents.ensureInitialized();
        ClientVfxEvents.initializeShaderpackBridge();

        var loader = ResourceLoader.get(PackType.CLIENT_RESOURCES);
        var effects = LumenFx.id("effects");
        loader.registerReloadListener(effects, new EffectResources());
        loader.addListenerOrdering(ResourceReloaderKeys.Client.TEXTURES, effects);
        loader.addListenerOrdering(ResourceReloaderKeys.Client.SHADERS, effects);

        var entitySurfaces = LumenFx.id("entity_surface_profiles");
        loader.registerReloadListener(entitySurfaces, new EntitySurfaceProfileLoader(EntitySurfaceCoordinator::onResourceReload));
        loader.addListenerOrdering(ResourceReloaderKeys.Client.TEXTURES, entitySurfaces);
        loader.addListenerOrdering(ResourceReloaderKeys.Client.SHADERS, entitySurfaces);

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ClientVfxEvents.onClientTickPost();
            EntitySurfaceCoordinator.onClientTick(client);
            if (client.level == null && lastClientLevel != null) {
                WorldFxClientEvents.onLevelUnload(lastClientLevel);
                EntitySurfaceCoordinator.onLevelUnload();
                lastClientLevel = null;
            }
        });
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
            if (lastClientLevel != null && lastClientLevel != level) {
                WorldFxClientEvents.onLevelUnload(lastClientLevel);
                EntitySurfaceCoordinator.onLevelUnload();
            }
            lastClientLevel = level;
        });
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) -> {
            ClientVfxEvents.onChunkChanged(chunk);
            WorldFxClientEvents.onChunkChanged(level, chunk.getPos());
        });
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) -> {
            ClientVfxEvents.onChunkChanged(chunk);
            WorldFxClientEvents.onChunkChanged(level, chunk.getPos());
        });
        CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
            if (client) WorldFxClientEvents.onClientTagsUpdated();
        });

        LevelExtractionEvents.END_EXTRACTION.register(context ->
                ClientVfxEvents.onExtractLevelRenderState(context.level(), context.levelState(), context.deltaTracker()));
        if (!SharedConstants.getCurrentVersion().id().startsWith("26.3")) {
            LevelRenderEvents.AFTER_SOLID_FEATURES.register(context ->
                    ClientVfxEvents.onAfterOpaqueFeatures(context.levelState()));
            LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(context ->
                    ClientVfxEvents.onAfterTranslucentFeatures(context.levelState()));
            LevelRenderEvents.AFTER_TRANSLUCENT_TERRAIN.register(context ->
                    ClientVfxEvents.onAfterTranslucentParticles(context.levelState()));
        }
        LevelRenderEvents.END_MAIN.register(context ->
                ClientVfxEvents.onAfterLevelFromCurrent(context.levelState()));
    }
}
