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
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.joml.Matrix4f;

@Mod(LumenFx.MOD_ID)
public final class LumenFxNeoForge1211Mod {
    public LumenFxNeoForge1211Mod(IEventBus modBus) {
        NeoForge.EVENT_BUS.addListener((AddReloadListenerEvent event) ->
                event.addListener(ServerColliderForceSpecs.createReloadListener()));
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
        if (FMLEnvironment.dist == Dist.CLIENT) {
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
            modBus.addListener((RegisterClientReloadListenersEvent event) -> {
                event.registerReloadListener(DirectGlHostRuntime.createEffectReloadListener());
                event.registerReloadListener((ResourceManagerReloadListener) DirectGlHostRuntime::onClientResourcesReloaded);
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
            NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent event) -> {
                if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
                Vec3 cam = event.getCamera().getPosition();
                float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
                DirectGlHostRuntime.renderWorld(
                        new Matrix4f(event.getProjectionMatrix()),
                        new Matrix4f(event.getModelViewMatrix()),
                        cam.x, cam.y, cam.z,
                        event.getCamera().getXRot(), event.getCamera().getYRot(),
                        partial, null);
            });
        }
    }
}
