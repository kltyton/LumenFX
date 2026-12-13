package com.kltyton.lumenfx.loader.neoforge;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.DirectGlHostRuntime;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.command.EntitySurfaceDebugCommand;
import com.kltyton.lumenfx.loader.neoforge.resource.VanillaSurfacePack;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import com.kltyton.lumenfx.common.collision.ServerCollisionWorldEvents;
import com.kltyton.lumenfx.common.force.ServerColliderForceAuthority;
import com.kltyton.lumenfx.common.force.ServerColliderForceSpecs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddServerReloadListenersEvent;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.joml.Matrix4f;

@Mod(LumenFx.MOD_ID)
public final class LumenFxNeoForge2612Mod {
    public LumenFxNeoForge2612Mod(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener((AddServerReloadListenersEvent event) ->
                event.addListener(LumenFx.id("server_collider_force_specs"), ServerColliderForceSpecs.createReloadListener()));
        NeoForge.EVENT_BUS.addListener((LevelTickEvent.Post event) -> {
            if (event.getLevel() instanceof ServerLevel level) {
                ServerColliderForceAuthority.tick(level);
            }
        });
        NeoForge.EVENT_BUS.addListener((LevelEvent.Unload event) -> {
            if (event.getLevel() instanceof ServerLevel level) {
                ServerColliderForceAuthority.unload(level);
                ServerCollisionWorldEvents.onLevelUnload(level);
            }
        });
        NeoForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level) {
                ServerCollisionWorldEvents.onChunkChanged(level, event.getChunk().getPos());
            }
        });
        NeoForge.EVENT_BUS.addListener((ChunkEvent.Unload event) -> {
            if (event.getLevel() instanceof ServerLevel level) {
                ServerCollisionWorldEvents.onChunkChanged(level, event.getChunk().getPos());
            }
        });
        if (FMLEnvironment.getDist() == Dist.CLIENT) {
            ClientInit.register(modBus);
        }
    }

    private static final class ClientInit {
        static void register(IEventBus modBus) {
            modBus.addListener(VanillaSurfacePack::register);
            NeoForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> EntitySurfaceCoordinator.shutdown());
            NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) ->
                    EntitySurfaceDebugCommand.register(event.getDispatcher()));
            NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Pre event) -> EntitySurfaceCoordinator.onFrameStart());
            DirectGlHostRuntime.ensureInitialized();
            modBus.addListener((AddClientReloadListenersEvent event) -> {
                var effects = LumenFx.id("effects");
                var clientResources = LumenFx.id("client_resources");
                event.addListener(effects, DirectGlHostRuntime.createEffectReloadListener());
                event.addListener(clientResources, (ResourceManagerReloadListener) DirectGlHostRuntime::onClientResourcesReloaded);
                event.addDependency(effects, clientResources);
            });
            NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> DirectGlHostRuntime.onClientTickPost());
            NeoForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
                if (event.getLevel() instanceof ClientLevel level) {
                    DirectGlHostRuntime.onChunkChanged(level, event.getChunk().getPos());
                }
            });
            NeoForge.EVENT_BUS.addListener((ChunkEvent.Unload event) -> {
                if (event.getLevel() instanceof ClientLevel level) {
                    DirectGlHostRuntime.onChunkChanged(level, event.getChunk().getPos());
                }
            });
            NeoForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> {
                if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED) {
                    DirectGlHostRuntime.onClientTagsUpdated();
                }
            });
            NeoForge.EVENT_BUS.addListener((LevelEvent.Unload event) -> {
                if (event.getLevel() instanceof ClientLevel level) {
                    DirectGlHostRuntime.onLevelUnload(level);
                }
            });
            NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent.AfterLevel event) -> {
                var cam = event.getLevelRenderState().cameraRenderState;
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
}
