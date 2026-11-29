package com.kltyton.lumenfx.loader.neoforge;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.DirectGlHostRuntime;
import com.kltyton.lumenfx.common.collision.ServerCollisionWorldEvents;
import com.kltyton.lumenfx.common.force.ServerColliderForceAuthority;
import com.kltyton.lumenfx.common.force.ServerColliderForceSpecs;
import com.lowdragmc.photon.client.resource.PhotonPackSource;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddPackFindersEvent;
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
            DirectGlHostRuntime.ensureInitialized();
            modBus.addListener((AddPackFindersEvent event) -> {
                if (event.getPackType() == PackType.CLIENT_RESOURCES) {
                    event.addRepositorySource(PhotonPackSource.installedPacks());
                }
            });
            modBus.addListener((AddClientReloadListenersEvent event) -> {
                var effects = LumenFx.id("effects");
                var assets = LumenFx.id("photon_asset_library");
                var photon = LumenFx.id("photon_resources");
                event.addListener(effects, DirectGlHostRuntime.createEffectReloadListener());
                event.addListener(assets, DirectGlHostRuntime.createPhotonAssetReloadListener());
                event.addListener(photon, (ResourceManagerReloadListener) DirectGlHostRuntime::onPhotonResourcesReloaded);
                event.addDependency(effects, photon);
                event.addDependency(assets, photon);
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
            NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent.AfterTranslucentParticles event) -> {
                var cam = event.getLevelRenderState().cameraRenderState;
                if (!cam.initialized) return;
                Minecraft mc = Minecraft.getInstance();
                float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
                var target = mc.levelRenderer.getParticlesTarget();
                if (target == null) target = mc.getMainRenderTarget();
                Matrix4f mv = new Matrix4f(cam.viewRotationMatrix);
                float xRot = (float) Math.toDegrees(Math.asin(Math.max(-1f, Math.min(1f, mv.m12()))));
                float yRot = (float) Math.toDegrees(Math.atan2(mv.m02(), -mv.m22()));
                DirectGlHostRuntime.renderWorld(new Matrix4f(cam.projectionMatrix), mv,
                        cam.pos.x, cam.pos.y, cam.pos.z, xRot, yRot, partial, target);
            });
        }
    }
}
