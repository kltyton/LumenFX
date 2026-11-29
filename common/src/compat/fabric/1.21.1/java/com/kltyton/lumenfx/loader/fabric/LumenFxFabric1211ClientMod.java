package com.kltyton.lumenfx.loader.fabric;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.DirectGlHostRuntime;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.fabric.api.resource.IdentifiableResourceReloadListener;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

public final class LumenFxFabric1211ClientMod implements ClientModInitializer {
    private static ClientLevel lastLevel;

    @Override
    public void onInitializeClient() {
        DirectGlHostRuntime.ensureInitialized();
        PreparableReloadListener effectReload = DirectGlHostRuntime.createEffectReloadListener();
        PreparableReloadListener photonAssetReload = DirectGlHostRuntime.createPhotonAssetReloadListener();
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                new IdentifiableResourceReloadListener() {
                    @Override public ResourceLocation getFabricId() { return LumenFx.id("effects"); }
                    @Override
                    public CompletableFuture<Void> reload(PreparationBarrier barrier, ResourceManager manager,
                                                          ProfilerFiller prepareProfiler, ProfilerFiller applyProfiler,
                                                          Executor bgExecutor, Executor gameExecutor) {
                        return effectReload.reload(barrier, manager, prepareProfiler, applyProfiler, bgExecutor, gameExecutor);
                    }
                });
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                new IdentifiableResourceReloadListener() {
                    @Override public ResourceLocation getFabricId() { return LumenFx.id("photon_asset_library"); }
                    @Override
                    public CompletableFuture<Void> reload(PreparationBarrier barrier, ResourceManager manager,
                                                          ProfilerFiller prepareProfiler, ProfilerFiller applyProfiler,
                                                          Executor bgExecutor, Executor gameExecutor) {
                        return photonAssetReload.reload(barrier, manager, prepareProfiler, applyProfiler, bgExecutor, gameExecutor);
                    }
                });
        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(
                new SimpleSynchronousResourceReloadListener() {
                    @Override public ResourceLocation getFabricId() { return LumenFx.id("photon_resources"); }
                    @Override public void onResourceManagerReload(ResourceManager manager) {
                        DirectGlHostRuntime.onPhotonResourcesReloaded(manager);
                    }
                });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.level != lastLevel) {
                if (lastLevel != null) DirectGlHostRuntime.onLevelUnload(lastLevel);
                lastLevel = client.level;
            }
            DirectGlHostRuntime.onClientTickPost();
        });
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) ->
                DirectGlHostRuntime.onChunkChanged(level, chunk.getPos()));
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) ->
                DirectGlHostRuntime.onChunkChanged(level, chunk.getPos()));
        CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
            if (client) DirectGlHostRuntime.onClientTagsUpdated();
        });
        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            Vec3 cam = context.camera().getPosition();
            Matrix4f mv = new Matrix4f(context.positionMatrix());
            Matrix4f proj = new Matrix4f(context.projectionMatrix());
            float partial = context.tickCounter().getGameTimeDeltaPartialTick(false);
            DirectGlHostRuntime.renderWorld(proj, mv, cam.x, cam.y, cam.z,
                    context.camera().getXRot(), context.camera().getYRot(), partial, null);
        });
    }
}
