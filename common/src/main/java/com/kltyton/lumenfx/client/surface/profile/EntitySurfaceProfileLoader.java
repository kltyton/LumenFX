package com.kltyton.lumenfx.client.surface.profile;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrRuntime;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.NormalMapFilter;
import com.kltyton.lumenfx.api.client.surface.SurfaceMaterialPreset;
import com.kltyton.lumenfx.api.client.surface.SurfaceBlockMergeConfig;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantTextureSet;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantTextureSetLoader;
import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import com.kltyton.lumenfx.client.surface.flow.EntityGravityFlowBaker;
import net.minecraft.client.Minecraft;
import com.kltyton.lumenfx.client.surface.policy.EntitySurfacePolicy;
import com.kltyton.lumenfx.client.surface.flow.EntityGravityFlowBaker.FlowMapImage;
import com.kltyton.lumenfx.client.surface.flow.RuntimeFlowMapRegistry;
import com.kltyton.lumenfx.client.surface.merge.BedrockSurfaceNormalMaps;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry.ResolvedProfile;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Resource-pack reload listener discovering opt-in entity surface profiles from
 * {@code assets/<namespace>/lumenfx/entity_surfaces/*.json}.
 */
public final class EntitySurfaceProfileLoader implements ResourceManagerReloadListener {
    public static final String DIRECTORY = "lumenfx/entity_surfaces";
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/EntitySurface");
    private final Runnable onReloaded;

    public EntitySurfaceProfileLoader(Runnable onReloaded) {
        this.onReloaded = onReloaded;
    }

    @Override
    public void onResourceManagerReload(ResourceManager resourceManager) {
        Map<Identifier, ResolvedProfile> loaded = new LinkedHashMap<>();
        Map<Identifier, FlowMapImage> bakedFlows = new LinkedHashMap<>();
        Map<Identifier, EntitySurfaceProfile.NativeLabPbrMaps> nativeLabPbrMaps = discoverNativeLabPbrMaps(resourceManager);
        Map<Identifier, Resource> resources = resourceManager.listResources(
                DIRECTORY, id -> id.getPath().endsWith(".json"));

        for (var entry : resources.entrySet()) {
            Identifier fileId = entry.getKey();
            Identifier profileId = toProfileId(fileId);
            try (Reader reader = entry.getValue().openAsReader()) {
                JsonElement rootEl = JsonParser.parseReader(reader);
                if (!rootEl.isJsonObject()) {
                    LOGGER.warn("Skipping non-object entity surface profile {}", fileId);
                    continue;
                }
                JsonObject root = rootEl.getAsJsonObject();
                if (root.has("enabled") && !root.get("enabled").getAsBoolean()) {
                    continue;
                }
                EntitySurfaceProfile profile = parseProfile(resourceManager, profileId, root, bakedFlows, nativeLabPbrMaps);
                ResolvedProfile resolved = resolveVibrantMetadata(resourceManager, profile);
                loaded.put(profileId, resolved);
            } catch (Exception ex) {
                LOGGER.warn("Failed to parse entity surface profile {}: {}", fileId, ex.getMessage());
            }
        }

        RuntimeFlowMapRegistry.replaceResourceBaked(bakedFlows);
        var gameDirectory = Minecraft.getInstance().gameDirectory.toPath();
        NativePbrRuntime.reload(gameDirectory, nativeLabPbrMaps);
        EntitySurfacePolicy.instance().reload(gameDirectory);
        WorldSurfaceOverlayRuntime.reload(gameDirectory.resolve("config"));
        EntitySurfaceProfileRegistry.replaceResourceProfiles(loaded, nativeLabPbrMaps);
        if (!loaded.isEmpty()) {
            LOGGER.info("Loaded {} opt-in entity PBR surface profile(s)", loaded.size());
        }
        onReloaded.run();
    }

    private static EntitySurfaceProfile parseProfile(
            ResourceManager resourceManager,
            Identifier profileId,
            JsonObject root,
            Map<Identifier, FlowMapImage> bakedFlows,
            Map<Identifier, EntitySurfaceProfile.NativeLabPbrMaps> nativeLabPbrMaps) {
        EntitySurfaceProfile.Builder b = EntitySurfaceProfile.builder(profileId);
        if (root.has("priority")) b.priority(root.get("priority").getAsInt());
        int resolution = root.has("resolution") ? EntitySurfaceProfile.clampResolution(root.get("resolution").getAsInt())
                : EntitySurfaceProfile.DEFAULT_RESOLUTION;
        b.resolution(resolution);
        if (root.has("crisp_pixel_albedo")) b.crispPixelAlbedo(root.get("crisp_pixel_albedo").getAsBoolean());
        if (root.has("droplet_style")) {
            b.dropletStyle(DropletStyle.parse(root.get("droplet_style").getAsString(), DropletStyle.HIGH_RES_SMOOTH));
        }
        if (root.has("pixel_grid_size")) b.pixelGridSize(root.get("pixel_grid_size").getAsInt());

        JsonObject targets = objectOrNull(root, "targets");
        if (targets != null) {
            for (String s : stringArray(targets, "entities")) {
                b.addEntityType(Identifier.parse(s));
            }
            for (String s : stringArray(targets, "textures")) {
                Identifier texture = Identifier.parse(s);
                b.addTexture(texture);
            }
            for (String s : stringArray(targets, "texture_prefixes")) {
                b.addTexturePrefix(s);
            }
            if (targets.has("match_player_skins")) {
                b.matchPlayerSkins(targets.get("match_player_skins").getAsBoolean());
            }
            if (targets.has("match_custom_player_models")) {
                b.matchCustomPlayerModels(targets.get("match_custom_player_models").getAsBoolean());
            }
            for (String s : stringArray(targets, "player_names")) {
                b.addPlayerName(s);
            }
        }

        // Optional opt-in Connected-Block Visual Surface Merging (default OFF)
        SurfaceBlockMergeConfig blockMerge = parseBlockMerge(root);
        b.blockMerge(blockMerge);

        JsonObject textures = objectOrNull(root, "textures");
        Identifier explicitNormal = null;
        Identifier explicitSpecular = null;
        if (textures != null) {
            b.albedoOverride(optionalId(textures, "albedo_override"));
            explicitNormal = optionalId(textures, "normal");
            b.normalMap(explicitNormal);
            Identifier connectedNormal = optionalId(textures, "connected_normal");
            explicitSpecular = optionalId(textures, "specular");
            b.specularMap(explicitSpecular);
            b.vibrantTextureSet(optionalId(textures, "vibrant_texture_set"));
            Identifier zonesId = optionalId(textures, "surface_zones");
            b.surfaceZonesMap(zonesId);
            Identifier bedrockGeo = optionalId(textures, "bedrock_geo");
            Identifier explicitFlow = optionalId(textures, "flow_map");
            if (explicitFlow != null) {
                b.flowMap(explicitFlow);
            } else if (bedrockGeo != null) {
                Identifier bakedId = tryBakeBedrockFlow(resourceManager, profileId, bedrockGeo, bakedFlows);
                if (bakedId != null) {
                    b.flowMap(bakedId);
                }
            }
            if (connectedNormal == null && blockMerge.enabled() && blockMerge.smoothConnectedNormals() && bedrockGeo != null
                    && (explicitNormal == null || blockMerge.bakeMergedNormal())) {
                connectedNormal = tryBakeBedrockMergedNormal(
                        resourceManager, profileId, bedrockGeo, zonesId, blockMerge, resolution, bakedFlows);
            }
            b.connectedNormalMap(connectedNormal);
        }

        JsonObject material = objectOrNull(root, "material");
        if (material != null) {
            if (material.has("preset")) b.materialPreset(SurfaceMaterialPreset.parse(material.get("preset").getAsString()));
            if (material.has("native_labpbr")) b.preferNativeLabPbr(material.get("native_labpbr").getAsBoolean());
            if (material.has("static_sheen_scale")) b.staticSheenScale(material.get("static_sheen_scale").getAsFloat());
            if (material.has("height_scale")) b.heightScale(material.get("height_scale").getAsFloat());
            if (material.has("normal_filter")) b.normalFilter(NormalMapFilter.parse(material.get("normal_filter").getAsString()));
            if (material.has("shape_normal_lighting")) b.shapeNormalLighting(material.get("shape_normal_lighting").getAsBoolean());
            if (material.has("normal_compensation")) b.normalCompensation(material.get("normal_compensation").getAsFloat());
        }
        b.nativeTextureIndex(nativeLabPbrMaps);

        JsonObject wetness = objectOrNull(root, "wetness");
        if (wetness != null) {
            if (wetness.has("enabled")) b.wetnessEnabled(wetness.get("enabled").getAsBoolean());
            if (wetness.has("runoff_outlets")) {
                for (JsonElement value : wetness.getAsJsonArray("runoff_outlets")) {
                    JsonObject outlet = value.getAsJsonObject();
                    b.addRunoffOutlet(new EntitySurfaceProfile.RainOutlet(
                            outlet.get("x").getAsFloat(), outlet.get("y").getAsFloat(), outlet.get("z").getAsFloat(),
                            outlet.has("socket") ? outlet.get("socket").getAsString() : null));
                }
            }
            if (wetness.has("max_darkening")) b.maxDarkening(wetness.get("max_darkening").getAsFloat());
            if (wetness.has("saturation_boost")) b.saturationBoost(wetness.get("saturation_boost").getAsFloat());
            if (wetness.has("wet_smoothness_target")) b.wetSmoothnessTarget(wetness.get("wet_smoothness_target").getAsFloat());
            if (wetness.has("wet_f0")) b.wetF0(wetness.get("wet_f0").getAsFloat());
            if (wetness.has("normal_compensation")) b.normalCompensation(wetness.get("normal_compensation").getAsFloat());
            if (wetness.has("uv_pattern_scale")) b.uvPatternScale(wetness.get("uv_pattern_scale").getAsFloat());
            if (wetness.has("entity_space_pattern")) b.entitySpacePattern(wetness.get("entity_space_pattern").getAsBoolean());
            if (wetness.has("body_projected_water")) b.bodyProjectedWater(wetness.get("body_projected_water").getAsBoolean());
            if (wetness.has("combined_parallax_height")) b.combinedParallaxHeight(wetness.get("combined_parallax_height").getAsBoolean());
            if (wetness.has("droplet_scale")) b.dropletScale(wetness.get("droplet_scale").getAsFloat());
            if (wetness.has("droplet_strength")) b.dropletStrength(wetness.get("droplet_strength").getAsFloat());
            if (wetness.has("droplet_speed")) b.dropletSpeed(wetness.get("droplet_speed").getAsFloat());
            if (wetness.has("micro_droplet_scale")) b.microDropletScale(wetness.get("micro_droplet_scale").getAsFloat());
            if (wetness.has("streak_strength")) b.streakStrength(wetness.get("streak_strength").getAsFloat());
            if (wetness.has("droplet_refraction_darken")) b.dropletRefractionDarken(wetness.get("droplet_refraction_darken").getAsFloat());
            if (wetness.has("stain_contrast")) b.stainContrast(wetness.get("stain_contrast").getAsFloat());
        }
        JsonObject ue5Obj = objectOrNull(root, "ue5_material");
        if (ue5Obj == null) {
            ue5Obj = objectOrNull(root, "unreal_material");
        }
        if (ue5Obj != null) {
            b.ue5Material(UnrealMaterialProfileBridge.parseAndApply(resourceManager, ue5Obj, b));
        }
        return b.build();
    }

    /** Index active-pack LabPBR sidecars by their exact source albedo identifier once per reload. */
    private static Map<Identifier, EntitySurfaceProfile.NativeLabPbrMaps> discoverNativeLabPbrMaps(ResourceManager resourceManager) {
        Map<Identifier, Identifier[]> maps = new LinkedHashMap<>();
        Map<Identifier, Resource> sidecars = resourceManager.listResources("textures",
                id -> id.getPath().endsWith("_n.png") || id.getPath().endsWith("_s.png"));
        for (Identifier mapId : sidecars.keySet()) {
            String path = mapId.getPath();
            boolean normal = path.endsWith("_n.png");
            String basePath = path.substring(0, path.length() - 6) + ".png";
            Identifier baseId = Identifier.fromNamespaceAndPath(mapId.getNamespace(), basePath);
            if (resourceManager.getResource(baseId).isEmpty()) continue;
            Identifier[] pair = maps.computeIfAbsent(baseId, ignored -> new Identifier[2]);
            pair[normal ? 0 : 1] = mapId;
        }
        Map<Identifier, EntitySurfaceProfile.NativeLabPbrMaps> result = new LinkedHashMap<>();
        maps.forEach((base, pair) -> result.put(base,
                new EntitySurfaceProfile.NativeLabPbrMaps(pair[0], pair[1])));
        return Map.copyOf(result);
    }

    private static SurfaceBlockMergeConfig parseBlockMerge(JsonObject root) {
        JsonObject bm = objectOrNull(root, "block_merge");
        if (bm == null) {
            bm = objectOrNull(root, "merge_connected_blocks");
        }
        if (bm == null) {
            if (root.has("merge_connected_blocks") && root.get("merge_connected_blocks").isJsonPrimitive()) {
                return root.get("merge_connected_blocks").getAsBoolean()
                        ? SurfaceBlockMergeConfig.DEFAULT_ENABLED
                        : SurfaceBlockMergeConfig.DISABLED;
            }
            return SurfaceBlockMergeConfig.DISABLED;
        }
        SurfaceBlockMergeConfig.Builder b = SurfaceBlockMergeConfig.builder();
        boolean enabled = bm.has("enabled") && bm.get("enabled").getAsBoolean();
        b.enabled(enabled);
        if (bm.has("scope")) {
            b.scope(SurfaceBlockMergeConfig.MergeScope.parse(
                    bm.get("scope").getAsString(), SurfaceBlockMergeConfig.MergeScope.BONE_CHAIN));
        }
        if (bm.has("continuous_droplets_and_weave")) {
            b.continuousDropletsAndWeave(bm.get("continuous_droplets_and_weave").getAsBoolean());
        }
        if (bm.has("smooth_connected_normals")) {
            b.smoothConnectedNormals(bm.get("smooth_connected_normals").getAsBoolean());
        }
        if (bm.has("bake_merged_normal")) {
            b.bakeMergedNormal(bm.get("bake_merged_normal").getAsBoolean());
        }
        if (bm.has("respect_material_zones")) {
            b.respectMaterialZones(bm.get("respect_material_zones").getAsBoolean());
        }
        if (bm.has("merge_tolerance")) {
            b.mergeTolerance(bm.get("merge_tolerance").getAsFloat());
        }
        if (bm.has("max_angle_degrees")) {
            b.maxAngleDegrees(bm.get("max_angle_degrees").getAsFloat());
        }
        if (bm.has("surface_curvature")) {
            b.surfaceCurvature(bm.get("surface_curvature").getAsFloat());
        }
        if (bm.has("world_surface_scale")) {
            b.worldSurfaceScale(bm.get("world_surface_scale").getAsFloat());
        }
        for (String inc : stringArray(bm, "include_bones")) {
            b.addIncludeBone(inc);
        }
        for (String exc : stringArray(bm, "exclude_bones")) {
            b.addExcludeBone(exc);
        }
        JsonElement surfaces = bm.get("surface_groups");
        if (surfaces != null) {
            for (JsonElement surface : surfaces.getAsJsonArray()) {
                JsonObject definition = surface.getAsJsonObject();
                List<Integer> materials = new ArrayList<>();
                for (JsonElement id : definition.getAsJsonArray("material_ids")) {
                    materials.add(id.getAsBigDecimal().intValueExact());
                }
                b.addSurfaceGroup(List.of(stringArray(definition, "bones")), materials);
            }
        }
        JsonElement groupsEl = bm.get("bone_groups");
        if (groupsEl != null && groupsEl.isJsonArray()) {
            for (JsonElement grpEl : groupsEl.getAsJsonArray()) {
                if (!grpEl.isJsonArray()) continue;
                List<String> grp = new ArrayList<>();
                for (JsonElement item : grpEl.getAsJsonArray()) {
                    if (item.isJsonPrimitive()) {
                        String s = item.getAsString().trim();
                        if (!s.isEmpty()) grp.add(s);
                    }
                }
                if (grp.size() >= 2) {
                    b.addExplicitBoneGroup(grp);
                }
            }
        }
        return b.build();
    }

    private static @Nullable Identifier tryBakeBedrockMergedNormal(
            ResourceManager resourceManager,
            Identifier profileId,
            Identifier bedrockGeoId,
            @Nullable Identifier zonesId,
            SurfaceBlockMergeConfig blockMerge,
            int resolution,
            Map<Identifier, FlowMapImage> bakedTextures) {
        try {
            Optional<Resource> res = resourceManager.getResource(bedrockGeoId);
            if (res.isEmpty()) {
                LOGGER.warn("Entity surface profile {} referenced missing bedrock_geo {} for block_merge", profileId, bedrockGeoId);
                return null;
            }
            String json;
            try (var in = res.get().open()) {
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            BakedNormalMap baked = BedrockSurfaceNormalMaps.bake(resourceManager, json, blockMerge, zonesId, resolution);
            if (baked == null) {
                LOGGER.warn("Failed to bake connected-block merged normal map from {} for {}", bedrockGeoId, profileId);
                return null;
            }
            Identifier normId = RuntimeFlowMapRegistry.autoMergedNormalIdForProfile(profileId);
            bakedTextures.put(normId, new FlowMapImage(baked.width(), baked.height(), baked.rgba()));
            LOGGER.info("Auto-baked {}x{} connected-block merged normal map from {} for {} (components={}, mergedCubes={}, weldedVerts={})",
                    baked.width(), baked.height(), bedrockGeoId, profileId,
                    baked.componentCount(), baked.mergedCubeCount(), baked.weldedVertexCount());
            return normId;
        } catch (Exception ex) {
            LOGGER.warn("Error baking connected-block merged normal map from {} for {}: {}", bedrockGeoId, profileId, ex.getMessage());
            return null;
        }
    }

    private static @Nullable Identifier tryBakeBedrockFlow(
            ResourceManager resourceManager,
            Identifier profileId,
            Identifier bedrockGeoId,
            Map<Identifier, FlowMapImage> bakedFlows) {
        try {
            Optional<Resource> res = resourceManager.getResource(bedrockGeoId);
            if (res.isEmpty()) {
                LOGGER.warn("Entity surface profile {} referenced missing bedrock_geo {}", profileId, bedrockGeoId);
                return null;
            }
            String json;
            try (var in = res.get().open()) {
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            FlowMapImage img = EntityGravityFlowBaker.bakeBedrockGeometry(json, 512);
            if (img == null) {
                LOGGER.warn("Failed to bake gravity flow map from bedrock_geo {} for {}", bedrockGeoId, profileId);
                return null;
            }
            Identifier flowId = RuntimeFlowMapRegistry.autoFlowIdForProfile(profileId);
            bakedFlows.put(flowId, img);
            LOGGER.info("Auto-baked {}x{} gravity flow map from {} for {}", img.width(), img.height(), bedrockGeoId, profileId);
            return flowId;
        } catch (Exception ex) {
            LOGGER.warn("Error baking gravity flow map from {} for {}: {}", bedrockGeoId, profileId, ex.getMessage());
            return null;
        }
    }

    private static ResolvedProfile resolveVibrantMetadata(ResourceManager resourceManager, EntitySurfaceProfile profile) {
        Identifier setId = profile.vibrantTextureSet();
        if (setId == null) {
            return new ResolvedProfile(profile, null, null, null, null);
        }
        try {
            Optional<Resource> res = resourceManager.getResource(setId);
            if (res.isEmpty()) {
                LOGGER.warn("Entity surface profile {} referenced missing Vibrant texture_set {}", profile.id(), setId);
                return new ResolvedProfile(profile, null, null, null, null);
            }
            String text;
            try (var in = res.get().open()) {
                text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            VibrantTextureSet set = VibrantTextureSetLoader.parse(text);
            Identifier merTex = null;
            VibrantTextureSet.Channel mer = set.effectiveMerChannel();
            if (mer != null && mer.isTexture() && mer.textureName() != null) {
                merTex = VibrantTextureSetLoader.resolveLayerTexture(setId, mer.textureName());
            }
            Identifier normalTex = set.normalTexture() != null && !set.normalTexture().isBlank()
                    ? VibrantTextureSetLoader.resolveLayerTexture(setId, set.normalTexture())
                    : null;
            Identifier heightTex = set.heightmapTexture() != null && !set.heightmapTexture().isBlank()
                    ? VibrantTextureSetLoader.resolveLayerTexture(setId, set.heightmapTexture())
                    : null;
            return new ResolvedProfile(profile, set, merTex, normalTex, heightTex);
        } catch (Exception ex) {
            LOGGER.warn("Failed to parse Vibrant texture_set {} for {}: {}", setId, profile.id(), ex.getMessage());
            return new ResolvedProfile(profile, null, null, null, null);
        }
    }

    private static Identifier toProfileId(Identifier fileId) {
        String path = fileId.getPath();
        if (path.startsWith(DIRECTORY + "/")) {
            path = path.substring(DIRECTORY.length() + 1);
        }
        if (path.endsWith(".json")) {
            path = path.substring(0, path.length() - 5);
        }
        return Identifier.fromNamespaceAndPath(fileId.getNamespace(), path);
    }

    private static @Nullable JsonObject objectOrNull(JsonObject root, String key) {
        JsonElement el = root.get(key);
        return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
    }

    private static @Nullable Identifier optionalId(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        String raw = el.getAsString().trim();
        return raw.isEmpty() ? null : Identifier.parse(raw);
    }

    private static String[] stringArray(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonArray()) {
            return new String[0];
        }
        JsonArray arr = el.getAsJsonArray();
        String[] out = new String[arr.size()];
        for (int i = 0; i < arr.size(); i++) {
            out[i] = arr.get(i).getAsString().trim();
        }
        return out;
    }
}
