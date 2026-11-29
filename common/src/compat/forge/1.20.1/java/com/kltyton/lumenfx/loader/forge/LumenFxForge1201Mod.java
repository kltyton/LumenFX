package com.kltyton.lumenfx.loader.forge;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.DirectGlHostRuntime;
import com.kltyton.lumenfx.common.collision.ServerCollisionWorldEvents;
import com.kltyton.lumenfx.common.force.ServerColliderForceAuthority;
import com.kltyton.lumenfx.common.force.ServerColliderForceSpecs;
import com.lowdragmc.photon.client.resource.PhotonPackSource;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.AddPackFindersEvent;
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
            DirectGlHostRuntime.ensureInitialized();
            modBus.addListener((AddPackFindersEvent event) -> {
                if (event.getPackType() == PackType.CLIENT_RESOURCES) {
                    event.addRepositorySource(PhotonPackSource.installedPacks());
                }
            });
            modBus.addListener((RegisterClientReloadListenersEvent event) -> {
                event.registerReloadListener(DirectGlHostRuntime.createEffectReloadListener());
                event.registerReloadListener(DirectGlHostRuntime.createPhotonAssetReloadListener());
                event.registerReloadListener((ResourceManagerReloadListener) DirectGlHostRuntime::onPhotonResourcesReloaded);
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
