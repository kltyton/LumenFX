package com.kltyton.lumenfx.loader.neoforge;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.VfxCameraShakes;
import com.kltyton.lumenfx.client.event.ClientVfxEvents;
import com.kltyton.lumenfx.client.event.WorldFxClientEvents;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayPipelines;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayRegistry;
import com.kltyton.lumenfx.client.render.temporal.view.ViewFrameClockEvents;
import com.kltyton.lumenfx.client.resource.EffectResources;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.command.EntitySurfaceDebugCommand;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileLoader;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ExtractLevelRenderStateEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.client.event.sound.SoundEngineLoadEvent;
import net.neoforged.neoforge.client.resources.VanillaClientListeners;
import net.neoforged.neoforge.event.TagsUpdatedEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

@EventBusSubscriber(modid = LumenFx.MOD_ID, value = Dist.CLIENT)
public final class NeoForgeClientEvents {
    private NeoForgeClientEvents() { }

    @SubscribeEvent
    public static void soundEngineLoaded(SoundEngineLoadEvent event) {
        ClientVfxEvents.onSoundEngineLoaded();
    }

    @SubscribeEvent
    public static void registerPipelines(RegisterRenderPipelinesEvent event) {
        MaterialSlotOverlayPipelines.register(event::registerPipeline);
    }

    @SubscribeEvent
    public static void registerResources(AddClientReloadListenersEvent event) {
        WorldFxClientEvents.ensureInitialized();
        ClientVfxEvents.initializeShaderpackBridge();
        var effects = LumenFx.id("effects");
        var materials = LumenFx.id("material_overlay_reload");
        event.addListener(effects, new EffectResources());
        event.addDependency(VanillaClientListeners.TEXTURES, effects);
        event.addDependency(VanillaClientListeners.SHADERS, effects);
        event.addListener(materials, (ResourceManagerReloadListener) manager ->
                MaterialSlotOverlayRegistry.onResourceReload());
        event.addDependency(VanillaClientListeners.SHADERS, materials);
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
        MaterialSlotOverlayRegistry.endFrame();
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
    public static void onTagsUpdated(TagsUpdatedEvent event) {
        if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED) {
            WorldFxClientEvents.onClientTagsUpdated();
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ClientLevel level) {
            WorldFxClientEvents.onLevelUnload(level);
            MaterialSlotOverlayRegistry.clearAll();
            EntitySurfaceCoordinator.onLevelUnload();
        }
    }

    @SubscribeEvent
    public static void extract(ExtractLevelRenderStateEvent event) {
        ClientVfxEvents.onExtractLevelRenderState(event.getLevel(), event.getRenderState(), event.getDeltaTracker());
    }

    @SubscribeEvent
    public static void afterOpaqueFeatures(RenderLevelStageEvent.AfterOpaqueFeatures event) {
        ClientVfxEvents.onAfterOpaqueFeatures(event.getLevelRenderState());
    }

    @SubscribeEvent
    public static void afterTranslucentFeatures(RenderLevelStageEvent.AfterTranslucentFeatures event) {
        ClientVfxEvents.onAfterTranslucentFeatures(event.getLevelRenderState());
    }

    @SubscribeEvent
    public static void afterTranslucentParticles(RenderLevelStageEvent.AfterTranslucentParticles event) {
        ClientVfxEvents.onAfterTranslucentParticles(event.getLevelRenderState());
    }

    @SubscribeEvent
    public static void afterLevel(RenderLevelStageEvent.AfterLevel event) {
        ClientVfxEvents.onAfterLevel(event.getLevelRenderState(), event.getModelViewMatrix());
    }

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        ClientVfxEvents.onClientTickPost();
        EntitySurfaceCoordinator.onClientTick(net.minecraft.client.Minecraft.getInstance());
    }

    @SubscribeEvent
    public static void registerClientCommands(RegisterClientCommandsEvent event) {
        EntitySurfaceDebugCommand.register(event.getDispatcher());
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void computeFov(ViewportEvent.ComputeFov event) {
        float deltaFov = VfxCameraShakes.currentSample().fovDeg();
        if (deltaFov != 0.0f) {
            event.setFOV(Math.max(1.0f, event.getFOV() + deltaFov));
        }
    }
}
