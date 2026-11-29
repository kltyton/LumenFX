package com.kltyton.lumenfx.loader.fabric;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.common.collision.ServerCollisionWorldEvents;
import com.kltyton.lumenfx.common.force.ServerColliderForceAuthority;
import com.kltyton.lumenfx.common.force.ServerColliderForceSpecs;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerWorldEvents;
import net.fabricmc.fabric.api.resource.IdentifiableResourceReloadListener;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;

public final class LumenFxFabric1211Mod implements ModInitializer {
    @Override
    public void onInitialize() {
        PreparableReloadListener delegate = ServerColliderForceSpecs.createReloadListener();
        ResourceManagerHelper.get(PackType.SERVER_DATA).registerReloadListener(
                new IdentifiableResourceReloadListener() {
                    @Override public ResourceLocation getFabricId() { return LumenFx.id("server_collider_force_specs"); }
                    @Override
                    public CompletableFuture<Void> reload(PreparationBarrier barrier, ResourceManager manager,
                                                          ProfilerFiller prepareProfiler, ProfilerFiller applyProfiler,
                                                          Executor bgExecutor, Executor gameExecutor) {
                        return delegate.reload(barrier, manager, prepareProfiler, applyProfiler, bgExecutor, gameExecutor);
                    }
                });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (ServerLevel level : server.getAllLevels()) {
                ServerColliderForceAuthority.tick(level);
            }
        });
        ServerWorldEvents.UNLOAD.register((server, level) -> {
            ServerColliderForceAuthority.unload(level);
            ServerCollisionWorldEvents.onLevelUnload(level);
        });
        ServerChunkEvents.CHUNK_LOAD.register((level, chunk) ->
                ServerCollisionWorldEvents.onChunkChanged(level, chunk.getPos()));
        ServerChunkEvents.CHUNK_UNLOAD.register((level, chunk) ->
                ServerCollisionWorldEvents.onChunkChanged(level, chunk.getPos()));
    }
}
