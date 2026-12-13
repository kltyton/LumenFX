package com.kltyton.lumenfx.loader.fabric;

import com.kltyton.lumenfx.loader.fabric.command.SurfaceClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.DirectGlHostRuntime;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.fabric.api.resource.v1.ResourceLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.joml.Matrix4f;

public final class LumenFxFabric2612ClientMod implements ClientModInitializer {
    private static ClientLevel lastClientLevel;

    @Override
    public void onInitializeClient() {
        SurfaceClientCommands.register();
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> EntitySurfaceCoordinator.shutdown());
        DirectGlHostRuntime.ensureInitialized();
        var loader = ResourceLoader.get(PackType.CLIENT_RESOURCES);
        var effects = LumenFx.id("effects");
        var clientResources = LumenFx.id("client_resources");
        loader.registerReloadListener(effects, DirectGlHostRuntime.createEffectReloadListener());
        loader.registerReloadListener(clientResources, (ResourceManagerReloadListener) DirectGlHostRuntime::onClientResourcesReloaded);
        loader.addListenerOrdering(effects, clientResources);

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            DirectGlHostRuntime.onClientTickPost();
            if (client.level == null && lastClientLevel != null) {
                DirectGlHostRuntime.onLevelUnload(lastClientLevel);
                lastClientLevel = null;
            }
        });
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
            if (lastClientLevel != null && lastClientLevel != level) {
                DirectGlHostRuntime.onLevelUnload(lastClientLevel);
            }
            lastClientLevel = level;
        });
        ClientChunkEvents.CHUNK_LOAD.register((level, chunk) ->
                DirectGlHostRuntime.onChunkChanged(level, chunk.getPos()));
        ClientChunkEvents.CHUNK_UNLOAD.register((level, chunk) ->
                DirectGlHostRuntime.onChunkChanged(level, chunk.getPos()));
        CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
            if (client) DirectGlHostRuntime.onClientTagsUpdated();
        });
        LevelRenderEvents.END_MAIN.register(context -> {
            var cam = context.levelState().cameraRenderState;
            if (!cam.initialized) return;
            Minecraft mc = Minecraft.getInstance();
            float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
            var target = mc.getMainRenderTarget();
            Matrix4f mv = new Matrix4f(cam.viewRotationMatrix);
            float xRot = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, mv.m12()))));
            float yRot = (float) Math.toDegrees(Math.atan2(mv.m02(), -mv.m22()));
            DirectGlHostRuntime.renderWorld(new Matrix4f(cam.projectionMatrix), mv,
                    cam.pos.x, cam.pos.y, cam.pos.z, xRot, yRot, partial, target);
        });
    }
}
