package com.kltyton.lumenfx.loader.neoforge;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.event.ClientVfxEvents;
import com.kltyton.lumenfx.client.event.WorldFxClientEvents;
import com.kltyton.lumenfx.client.render.temporal.view.ViewFrameClockEvents;
import com.kltyton.lumenfx.client.resource.EffectResources;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.command.EntitySurfaceDebugCommand;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileLoader;
import net.minecraft.client.multiplayer.ClientLevel;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ExtractLevelRenderStateEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.sound.SoundEngineLoadEvent;
import net.neoforged.neoforge.client.resources.VanillaClientListeners;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dLumenGpuBackend;
import net.minecraft.client.Minecraft;
@EventBusSubscriber(modid = LumenFx.MOD_ID, value = Dist.CLIENT)
public final class NeoForgeClientEvents {

    @SubscribeEvent
    public static void soundEngineLoaded(SoundEngineLoadEvent event) {
        ClientVfxEvents.onSoundEngineLoaded();
    }

    @SubscribeEvent
    public static void registerPipelines(RegisterRenderPipelinesEvent event) {
        Blaze3dLumenGpuBackend.ensureInstalled();
    }

    @SubscribeEvent
    public static void registerResources(AddClientReloadListenersEvent event) {
        ClientVfxEvents.initializeShaderpackBridge();
        var effects = LumenFx.id("effects");
        event.addListener(effects, new EffectResources());
        event.addDependency(VanillaClientListeners.TEXTURES, effects);
        event.addDependency(VanillaClientListeners.SHADERS, effects);
        var entitySurfaces = LumenFx.id("entity_surface_profiles");
        event.addListener(entitySurfaces, new EntitySurfaceProfileLoader(EntitySurfaceCoordinator::onResourceReload));
        event.addDependency(VanillaClientListeners.TEXTURES, entitySurfaces);
        event.addDependency(VanillaClientListeners.SHADERS, entitySurfaces);
    }

    @SubscribeEvent
    public static void prepareFrame(RenderFrameEvent.Pre event) {
        ViewFrameClockEvents.begin();
        WorldFxClientEvents.onFrameStart();
        EntitySurfaceCoordinator.onFrameStart();
    }

    @SubscribeEvent
    public static void finishFrame(RenderFrameEvent.Post event) {
        WorldFxClientEvents.onFrameEnd();
    }

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        ClientVfxEvents.onChunkChanged(event.getChunk());
        if (event.getLevel() instanceof ClientLevel level) {
            WorldFxClientEvents.onChunkChanged(level, event.getChunk().getPos());
        }
    }

    @SubscribeEvent
    public static void onChunkUnload(ChunkEvent.Unload event) {
        ClientVfxEvents.onChunkChanged(event.getChunk());
        if (event.getLevel() instanceof ClientLevel level) {
            WorldFxClientEvents.onChunkChanged(level, event.getChunk().getPos());
        }
    }

    @SubscribeEvent
    public static void onTagsUpdated(TagsUpdatedEvent.ClientPacketReceived event) {
        WorldFxClientEvents.onClientTagsUpdated();
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level) {
            WorldFxClientEvents.onLevelUnload(level);
            EntitySurfaceCoordinator.onLevelUnload();
        }
    }

    @SubscribeEvent
    public static void extract(ExtractLevelRenderStateEvent event) {
        ClientVfxEvents.onExtractLevelRenderState(event.getLevel(), event.getRenderState(), event.getDeltaTracker());
    }

    @SubscribeEvent
    public static void afterLevel(RenderLevelStageEvent.AfterLevel event) {
        ClientVfxEvents.onAfterLevel(event.getLevelRenderState(), event.getModelViewMatrix());
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        ClientVfxEvents.onClientTickPost();
        EntitySurfaceCoordinator.onClientTick(Minecraft.getInstance());
    }

    @SubscribeEvent
    public static void registerClientCommands(RegisterClientCommandsEvent event) {
        EntitySurfaceDebugCommand.register(event.getDispatcher());
    }
}
