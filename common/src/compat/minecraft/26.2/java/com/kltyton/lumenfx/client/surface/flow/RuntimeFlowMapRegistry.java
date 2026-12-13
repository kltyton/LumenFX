package com.kltyton.lumenfx.client.surface.flow;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.surface.flow.EntityGravityFlowBaker.FlowMapImage;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Manages runtime-baked {@link FlowMapImage} textures (auto-baked from Bedrock {@code .geo.json}
 * or programmatic triangle meshes) and synchronizes them into Minecraft's {@link TextureManager}
 * on the render thread so {@code DynamicSurfaceCompositor} and {@code IrisEntitySurfaceProgram}
 * resolve them identically to pre-baked PNG flow maps.
 */
public final class RuntimeFlowMapRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/FlowMap");
    private static final Map<Identifier, FlowMapImage> RESOURCE_BAKED = new ConcurrentHashMap<>();
    private static final Map<Identifier, FlowMapImage> API_BAKED = new ConcurrentHashMap<>();
    private record Uploaded(FlowMapImage image, DynamicTexture texture) {}
    private static final Map<Identifier, Uploaded> UPLOADED = new LinkedHashMap<>();

    private RuntimeFlowMapRegistry() { }

    public static Identifier autoFlowIdForProfile(Identifier profileId) {
        String safePath = (profileId.getNamespace() + "_" + profileId.getPath())
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9/._-]", "_");
        return LumenFx.id("auto_flow/" + safePath);
    }

    public static Identifier autoMergedNormalIdForProfile(Identifier profileId) {
        String safePath = (profileId.getNamespace() + "_" + profileId.getPath())
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9/._-]", "_");
        return LumenFx.id("auto_merged_normal/" + safePath);
    }

    public static void replaceResourceBaked(Map<Identifier, FlowMapImage> baked) {
        RESOURCE_BAKED.clear();
        RESOURCE_BAKED.putAll(baked);
    }

    /**
     * Programmatic API (Phase 2/3): register an auto-baked flow map from Bedrock geometry or
     * a triangle mesh so any {@code EntitySurfaceProfile} pointing its {@code flowMap} to
     * {@code textureId} uses it automatically.
     */
    public static void registerApiBaked(Identifier textureId, FlowMapImage image) {
        API_BAKED.put(textureId, image);
        if (RenderSystem.isOnRenderThread()) {
            syncGpuTextures();
        }
    }

    /**
     * Programmatic API: registers a runtime-baked connected-block LabPBR normal map so any
     * {@code EntitySurfaceProfile} pointing its {@code normalMap} to {@code textureId} resolves it
     * identically to a pre-baked PNG normal map.
     */
    public static void registerApiBakedNormal(Identifier textureId, BakedNormalMap normalMap) {
        registerApiBaked(textureId, new FlowMapImage(normalMap.width(), normalMap.height(), normalMap.rgba()));
    }

    public static void unregisterApiBaked(Identifier textureId) {
        API_BAKED.remove(textureId);
        if (RenderSystem.isOnRenderThread()) {
            syncGpuTextures();
        }
    }

    public static void syncGpuTextures() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        TextureManager texMgr = mc.getTextureManager();
        if (texMgr == null) {
            return;
        }

        Map<Identifier, FlowMapImage> desired = new LinkedHashMap<>(RESOURCE_BAKED);
        desired.putAll(API_BAKED);

        for (Identifier id : new ArrayList<>(UPLOADED.keySet())) {
            if (desired.containsKey(id)) continue;
            Uploaded old = UPLOADED.remove(id);
            if (texMgr.getTexture(id) == old.texture()) texMgr.release(id);
        }

        for (var entry : desired.entrySet()) {
            Identifier id = entry.getKey();
            FlowMapImage img = entry.getValue();
            Uploaded old = UPLOADED.get(id);
            if (old != null && old.image() == img && texMgr.getTexture(id) == old.texture()) continue;
            try {
                NativeImage nativeImage = toNativeImage(img);
                DynamicTexture dyn = new DynamicTexture(() -> "lumenfx_surface_" + id.getPath(), nativeImage);
                texMgr.register(id, dyn);
                UPLOADED.put(id, new Uploaded(img, dyn));
            } catch (RuntimeException ex) {
                LOGGER.warn("Failed to upload runtime-baked surface map {}", id, ex);
            }
        }
    }

    public static void shutdown() {
        RESOURCE_BAKED.clear();
        API_BAKED.clear();
        Minecraft mc = Minecraft.getInstance();
        TextureManager texMgr = mc != null ? mc.getTextureManager() : null;
        for (var entry : UPLOADED.entrySet()) {
            if (texMgr == null) {
                entry.getValue().texture().close();
            } else if (texMgr.getTexture(entry.getKey()) == entry.getValue().texture()) {
                texMgr.release(entry.getKey());
            }
        }
        UPLOADED.clear();
    }

    private static NativeImage toNativeImage(FlowMapImage img) {
        NativeImage out = new NativeImage(NativeImage.Format.RGBA, img.width(), img.height(), false);
        byte[] rgba = img.rgba();
        for (int y = 0; y < img.height(); y++) {
            int row = y * img.width();
            for (int x = 0; x < img.width(); x++) {
                int o = (row + x) * 4;
                int r = rgba[o] & 0xFF;
                int g = rgba[o + 1] & 0xFF;
                int b = rgba[o + 2] & 0xFF;
                int a = rgba[o + 3] & 0xFF;
                // NativeImage#setPixel expects ARGB
                int argb = (a << 24) | (r << 16) | (g << 8) | b;
                out.setPixel(x, y, argb);
            }
        }
        return out;
    }
}
