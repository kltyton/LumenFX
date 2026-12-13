package com.kltyton.lumenfx.client.surface.flow;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.surface.flow.EntityGravityFlowBaker.FlowMapImage;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import com.kltyton.lumenfx.client.surface.texture.SurfaceTextureApi;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Uploads runtime baked flow and connected-normal maps through the legacy OpenGL texture manager. */
public final class RuntimeFlowMapRegistry {
    private static final Map<Identifier, FlowMapImage> RESOURCE_BAKED = new ConcurrentHashMap<>();
    private static final Map<Identifier, FlowMapImage> API_BAKED = new ConcurrentHashMap<>();
    private record Uploaded(FlowMapImage image, AbstractTexture texture) { }
    private static final Map<Identifier, Uploaded> UPLOADED = new LinkedHashMap<>();

    private RuntimeFlowMapRegistry() { }

    public static Identifier autoFlowIdForProfile(Identifier profileId) {
        return LumenFx.id("auto_flow/" + safePath(profileId));
    }

    public static Identifier autoMergedNormalIdForProfile(Identifier profileId) {
        return LumenFx.id("auto_merged_normal/" + safePath(profileId));
    }

    public static void replaceResourceBaked(Map<Identifier, FlowMapImage> baked) {
        RESOURCE_BAKED.clear();
        RESOURCE_BAKED.putAll(baked);
    }

    public static void registerApiBaked(Identifier textureId, FlowMapImage image) {
        API_BAKED.put(textureId, image);
        if (com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) syncGpuTextures();
    }

    public static void registerApiBakedNormal(Identifier textureId, BakedNormalMap normalMap) {
        registerApiBaked(textureId, new FlowMapImage(normalMap.width(), normalMap.height(), normalMap.rgba()));
    }

    public static void unregisterApiBaked(Identifier textureId) {
        API_BAKED.remove(textureId);
        if (com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) syncGpuTextures();
    }

    public static void syncGpuTextures() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) return;
        TextureManager manager = mc.getTextureManager();
        if (manager == null) return;

        Map<Identifier, FlowMapImage> desired = new LinkedHashMap<>(RESOURCE_BAKED);
        desired.putAll(API_BAKED);
        for (Identifier id : new ArrayList<>(UPLOADED.keySet())) {
            if (desired.containsKey(id)) continue;
            Uploaded old = UPLOADED.remove(id);
            if (manager.getTexture(id) == old.texture()) manager.release(id);
        }
        for (var entry : desired.entrySet()) {
            Identifier id = entry.getKey();
            FlowMapImage image = entry.getValue();
            Uploaded old = UPLOADED.get(id);
            if (old != null && old.image() == image && manager.getTexture(id) == old.texture()) continue;
            AbstractTexture texture = SurfaceTextureApi.createAndRegister(manager, id,
                    "lumenfx_surface_" + id.getPath(), image.width(), image.height(), image.rgba());
            UPLOADED.put(id, new Uploaded(image, texture));
        }
    }

    public static void shutdown() {
        RESOURCE_BAKED.clear();
        API_BAKED.clear();
        Minecraft mc = Minecraft.getInstance();
        TextureManager manager = mc == null ? null : mc.getTextureManager();
        for (var entry : UPLOADED.entrySet()) {
            if (manager != null && manager.getTexture(entry.getKey()) == entry.getValue().texture()) {
                manager.release(entry.getKey());
            } else if (manager == null) {
                SurfaceTextureApi.close(entry.getValue().texture());
            }
        }
        UPLOADED.clear();
    }

    private static String safePath(Identifier id) {
        return (id.getNamespace() + "_" + id.getPath()).toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9/._-]", "_");
    }
}
