package com.kltyton.lumenfx.loader.forge;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.DirectGlHostRuntime;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.command.EntitySurfaceDebugCommand;
import com.kltyton.lumenfx.loader.forge.resource.VanillaSurfacePack;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import com.kltyton.lumenfx.common.collision.ServerCollisionWorldEvents;
import com.kltyton.lumenfx.common.force.ServerColliderForceAuthority;
import com.kltyton.lumenfx.common.force.ServerColliderForceSpecs;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.loading.FMLEnvironment;
import org.joml.Matrix4f;

@Mod(LumenFx.MOD_ID)
public final class LumenFxForge1201Mod {
    @SuppressWarnings("removal")
    public LumenFxForge1201Mod() {
        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        MinecraftForge.EVENT_BUS.addListener((AddReloadListenerEvent event) ->
                event.addListener(ServerColliderForceSpecs.createReloadListener()));
        MinecraftForge.EVENT_BUS.addListener((TickEvent.LevelTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END && event.level instanceof ServerLevel level) {
                ServerColliderForceAuthority.tick(level);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((LevelEvent.Unload event) -> {
            if (event.getLevel() instanceof ServerLevel level) {
                ServerColliderForceAuthority.unload(level);
                ServerCollisionWorldEvents.onLevelUnload(level);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
            if (event.getLevel() instanceof ServerLevel level) {
                ServerCollisionWorldEvents.onChunkChanged(level, event.getChunk().getPos());
            }
        });
        MinecraftForge.EVENT_BUS.addListener((ChunkEvent.Unload event) -> {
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
            MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> EntitySurfaceCoordinator.shutdown());
            MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) ->
                    EntitySurfaceDebugCommand.register(event.getDispatcher()));
            MinecraftForge.EVENT_BUS.addListener((TickEvent.RenderTickEvent event) -> {
                if (event.phase == TickEvent.Phase.START) EntitySurfaceCoordinator.onFrameStart();
            });
            DirectGlHostRuntime.ensureInitialized();
            modBus.addListener((RegisterClientReloadListenersEvent event) -> {
                event.registerReloadListener(DirectGlHostRuntime.createEffectReloadListener());
                event.registerReloadListener((ResourceManagerReloadListener) DirectGlHostRuntime::onClientResourcesReloaded);
            });
            MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
                if (event.phase == TickEvent.Phase.END) {
                    DirectGlHostRuntime.onClientTickPost();
                }
            });
            MinecraftForge.EVENT_BUS.addListener((ChunkEvent.Load event) -> {
                if (event.getLevel() instanceof ClientLevel level) {
                    DirectGlHostRuntime.onChunkChanged(level, event.getChunk().getPos());
                }
            });
            MinecraftForge.EVENT_BUS.addListener((ChunkEvent.Unload event) -> {
                if (event.getLevel() instanceof ClientLevel level) {
                    DirectGlHostRuntime.onChunkChanged(level, event.getChunk().getPos());
                }
            });
            MinecraftForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> {
                if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED) {
                    DirectGlHostRuntime.onClientTagsUpdated();
                }
            });
            MinecraftForge.EVENT_BUS.addListener((LevelEvent.Unload event) -> {
                if (event.getLevel() instanceof ClientLevel level) {
                    DirectGlHostRuntime.onLevelUnload(level);
                }
            });
            MinecraftForge.EVENT_BUS.addListener((RenderLevelStageEvent event) -> {
                if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
                Vec3 cam = event.getCamera().getPosition();
                DirectGlHostRuntime.renderWorld(
                        new Matrix4f(event.getProjectionMatrix()),
                        new Matrix4f(event.getPoseStack().last().pose()),
                        cam.x, cam.y, cam.z,
                        event.getCamera().getXRot(), event.getCamera().getYRot(),
                        event.getPartialTick(), null);
            });
        }
    }
}
