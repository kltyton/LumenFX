package com.kltyton.lumenfx.api.client.surface;

import com.kltyton.lumenfx.client.surface.SurfaceApiRuntime;
import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry;
import com.kltyton.lumenfx.client.surface.policy.EntitySurfacePolicy;
import com.kltyton.lumenfx.client.surface.state.EntitySurfaceStateEvaluator;
import java.io.IOException;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Public client API for opt-in entity PBR surfaces, backed by the active version adapter. */
public final class EntitySurfaceOverlays {
    public static final String PARAM_WETNESS = "SurfaceWetness";
    public static final String PARAM_RAIN_EXPOSURE = "SurfaceRainExposure";
    public static final String PARAM_DROPLET_ACTIVITY = "SurfaceDropletActivity";
    public static final String PARAM_SHEEN_BOOST = "SurfaceSheenBoost";
    public static final String PARAM_FROST = "SurfaceFrost";

    private EntitySurfaceOverlays() { }

    public static void registerProfile(EntitySurfaceProfile profile) {
        EntitySurfaceProfileRegistry.registerProgrammatic(Objects.requireNonNull(profile, "profile"));
    }
    public static void unregisterProfile(Identifier profileId) {
        EntitySurfaceProfileRegistry.unregisterProgrammatic(Objects.requireNonNull(profileId, "profileId"));
    }
    public static void registerStateProvider(EntitySurfaceStateProvider provider) {
        SurfaceApiRuntime.registerProvider(Objects.requireNonNull(provider, "provider"));
    }
    public static void unregisterStateProvider(EntitySurfaceStateProvider provider) {
        SurfaceApiRuntime.unregisterProvider(Objects.requireNonNull(provider, "provider"));
    }
    public static void registerLayer(EntitySurfaceLayer layer) {
        SurfaceApiRuntime.registerLayer(Objects.requireNonNull(layer, "layer"));
    }
    public static void unregisterLayer(Identifier layerId) {
        SurfaceApiRuntime.unregisterLayer(Objects.requireNonNull(layerId, "layerId"));
    }
    public static void registerWorldOverlay(WorldSurfaceOverlay overlay) {
        WorldSurfaceOverlayRuntime.register(Objects.requireNonNull(overlay, "overlay"));
    }
    public static void unregisterWorldOverlay(WorldSurfaceOverlay overlay) {
        WorldSurfaceOverlayRuntime.unregister(Objects.requireNonNull(overlay, "overlay"));
    }
    public static void refreshWorldOverlayFallback() {
        WorldSurfaceOverlayRuntime.refreshFallback();
    }
    public static boolean hasAnyProfiles() {
        return EntitySurfaceProfileRegistry.hasAnyProfiles();
    }
    public static boolean mayMatchEntityType(Identifier typeId, boolean isPlayer, UUID uuid) {
        return EntitySurfaceProfileRegistry.mayMatchEntityType(typeId, isPlayer, uuid);
    }
    public static boolean hasStateProviders() {
        return SurfaceApiRuntime.hasProviders();
    }
    public static boolean isPolicyForcedOff() {
        return EntitySurfacePolicy.instance().isForcedOff();
    }
    public static float currentTimeSeconds() {
        return EntitySurfaceStateEvaluator.currentTimeSeconds();
    }
    public static void setDebugWetnessOverride(@Nullable Float wetness, @Nullable Float rainExposure) {
        SurfaceApiRuntime.setDebugOverride(wetness, rainExposure);
    }
    public static void setGlobalDropletStyleOverride(@Nullable DropletStyle style) {
        SurfaceApiRuntime.setDropletStyleOverride(style);
    }
    public static void setBlockMergeOverride(@Nullable Identifier profileId, @Nullable SurfaceBlockMergeConfig config) {
        SurfaceApiRuntime.setBlockMergeOverride(profileId, config);
    }
    public static @Nullable SurfaceBlockMergeConfig getBlockMergeOverride(@Nullable Identifier profileId) {
        return SurfaceApiRuntime.blockMergeOverride(profileId);
    }
    public static SurfaceBlockMergeConfig resolveEffectiveBlockMerge(EntitySurfaceProfile profile) {
        return SurfaceApiRuntime.resolveBlockMerge(Objects.requireNonNull(profile, "profile"));
    }
    public static @Nullable Identifier bakeMergedBedrockNormalMap(Identifier mapId, String bedrockGeoJson,
            SurfaceBlockMergeConfig config, int maxDimension) {
        return bakeMergedBedrockNormalMap(mapId, bedrockGeoJson, config, null, maxDimension);
    }
    public static @Nullable Identifier bakeMergedBedrockNormalMap(Identifier mapId, String bedrockGeoJson,
            SurfaceBlockMergeConfig config, @Nullable Identifier surfaceZones, int maxDimension) {
        Objects.requireNonNull(mapId, "mapId");
        Objects.requireNonNull(bedrockGeoJson, "bedrockGeoJson");
        Objects.requireNonNull(config, "config");
        try {
            return SurfaceApiRuntime.bakeBedrockNormal(mapId, bedrockGeoJson, config, surfaceZones, maxDimension);
        } catch (IOException ex) {
            com.mojang.logging.LogUtils.getLogger().warn("Could not read surface zones {} for {}", surfaceZones, mapId, ex);
            return null;
        }
    }
    public static Identifier bakeMergedMeshNormalMap(Identifier mapId, float[] positions, float[] uvs, int[] indices,
            @Nullable int[] boneIds, SurfaceBlockMergeConfig config, int width, int height) {
        Objects.requireNonNull(mapId, "mapId");
        Objects.requireNonNull(config, "config");
        BakedNormalMap baked = EntityConnectedSurfaceBaker.bakeTriangleMeshMergedNormals(
                positions, uvs, indices, boneIds, config.toSpec(), width, height);
        SurfaceApiRuntime.registerBakedNormal(mapId, baked);
        return mapId;
    }
    public static boolean isActive() { return SurfaceApiRuntime.isActive(); }
    public static void setEnabled(@Nullable Boolean enabled) { EntitySurfacePolicy.instance().setApiGlobal(enabled); }
    public static void setTypeEnabled(String typePattern, @Nullable Boolean enabled) {
        EntitySurfacePolicy.instance().setApiTypeRule(typePattern, enabled);
    }
    public static void setTypeEnabled(Identifier typeId, @Nullable Boolean enabled) {
        EntitySurfacePolicy.instance().setApiTypeRule(Objects.requireNonNull(typeId, "typeId").toString(), enabled);
    }
    public static void setEntityEnabled(UUID uuid, @Nullable Boolean enabled) {
        EntitySurfacePolicy.instance().setApiEntityRule(uuid, enabled);
    }
    public static void setTypeRules(Map<String, @Nullable Boolean> rules) {
        EntitySurfacePolicy.instance().setApiTypeRules(Objects.requireNonNull(rules, "rules"));
    }
    public static void setEntityRules(Map<UUID, @Nullable Boolean> rules) {
        EntitySurfacePolicy.instance().setApiEntityRules(Objects.requireNonNull(rules, "rules"));
    }
}
