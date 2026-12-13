package com.kltyton.lumenfx.client.surface;

import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceLayer;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceStateProvider;
import com.kltyton.lumenfx.api.client.surface.SurfaceBlockMergeConfig;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import com.kltyton.lumenfx.client.surface.merge.BedrockSurfaceNormalMaps;
import com.kltyton.lumenfx.client.surface.state.EntitySurfaceStateEvaluator;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Shared client API state consumed by each version's renderer and resource adapters. */
public final class SurfaceApiRuntime {
    private static final CopyOnWriteArrayList<EntitySurfaceStateProvider> PROVIDERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<EntitySurfaceLayer> LAYERS = new CopyOnWriteArrayList<>();
    private static final Map<Identifier, SurfaceBlockMergeConfig> PROFILE_MERGE_OVERRIDES = new ConcurrentHashMap<>();
    private static final Map<Identifier, BakedNormalMap> PENDING_NORMALS = new ConcurrentHashMap<>();
    private static volatile @Nullable Float wetnessOverride;
    private static volatile @Nullable Float rainExposureOverride;
    private static volatile @Nullable DropletStyle dropletStyleOverride;
    private static volatile @Nullable SurfaceBlockMergeConfig globalMergeOverride;
    private static volatile @Nullable Backend backend;
    private static volatile List<EntitySurfaceLayer> layerSnapshot = List.of();

    private SurfaceApiRuntime() { }

    public interface Backend {
        boolean isActive();
        void registerBakedNormal(Identifier mapId, BakedNormalMap baked);
    }

    /** Installs the current loader/version's texture and rendering integration. */
    public static synchronized void installBackend(Backend value) {
        backend = Objects.requireNonNull(value, "backend");
        PENDING_NORMALS.forEach(value::registerBakedNormal);
        PENDING_NORMALS.clear();
    }

    public static void registerProvider(EntitySurfaceStateProvider provider) {
        EntitySurfaceStateProvider value = Objects.requireNonNull(provider, "provider");
        if (!PROVIDERS.contains(value)) PROVIDERS.add(value);
    }
    public static void unregisterProvider(EntitySurfaceStateProvider provider) { PROVIDERS.remove(provider); }
    public static Iterable<EntitySurfaceStateProvider> providers() { return PROVIDERS; }
    public static boolean hasProviders() { return !PROVIDERS.isEmpty(); }

    public static void registerLayer(EntitySurfaceLayer layer) {
        Objects.requireNonNull(layer, "layer");
        LAYERS.removeIf(existing -> existing.id().equals(layer.id()));
        List<EntitySurfaceLayer> ordered = new ArrayList<>(LAYERS);
        ordered.add(layer);
        ordered.sort(Comparator.comparingInt(EntitySurfaceLayer::order));
        LAYERS.clear();
        LAYERS.addAll(ordered);
        layerSnapshot = List.copyOf(ordered);
    }
    public static void unregisterLayer(Identifier id) {
        LAYERS.removeIf(layer -> layer.id().equals(id));
        layerSnapshot = List.copyOf(LAYERS);
    }
    public static List<EntitySurfaceLayer> layers() { return layerSnapshot; }

    public static void setDebugOverride(@Nullable Float wetness, @Nullable Float rainExposure) {
        wetnessOverride = wetness == null ? null : EntitySurfaceStateEvaluator.clamp01(wetness);
        rainExposureOverride = rainExposure == null ? null : EntitySurfaceStateEvaluator.clamp01(rainExposure);
    }
    public static @Nullable Float debugWetnessOverride() { return wetnessOverride; }
    public static @Nullable Float debugRainExposureOverride() { return rainExposureOverride; }

    public static void setDropletStyleOverride(@Nullable DropletStyle style) { dropletStyleOverride = style; }
    public static @Nullable DropletStyle dropletStyleOverride() { return dropletStyleOverride; }

    public static void setBlockMergeOverride(@Nullable Identifier profileId, @Nullable SurfaceBlockMergeConfig config) {
        if (profileId == null) globalMergeOverride = config;
        else if (config == null) PROFILE_MERGE_OVERRIDES.remove(profileId);
        else PROFILE_MERGE_OVERRIDES.put(profileId, config);
    }
    public static @Nullable SurfaceBlockMergeConfig blockMergeOverride(@Nullable Identifier profileId) {
        return profileId == null ? globalMergeOverride : PROFILE_MERGE_OVERRIDES.get(profileId);
    }
    public static SurfaceBlockMergeConfig resolveBlockMerge(EntitySurfaceProfile profile) {
        SurfaceBlockMergeConfig override = PROFILE_MERGE_OVERRIDES.get(profile.id());
        if (override == null) override = globalMergeOverride;
        SurfaceBlockMergeConfig authored = profile.blockMerge();
        if (override == null) return authored;
        if (override == SurfaceBlockMergeConfig.DEFAULT_ENABLED || override == SurfaceBlockMergeConfig.DISABLED) {
            return authored.withEnabled(override.enabled());
        }
        return override;
    }

    public static boolean isActive() {
        Backend current = backend;
        return current != null && current.isActive();
    }
    public static @Nullable Identifier bakeBedrockNormal(Identifier mapId, String geometry,
            SurfaceBlockMergeConfig config, @Nullable Identifier zones, int maxDimension) throws IOException {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null) throw new IllegalStateException("Minecraft client is not initialized");
        BakedNormalMap baked = BedrockSurfaceNormalMaps.bake(minecraft.getResourceManager(), geometry, config, zones, maxDimension);
        if (baked == null) return null;
        registerBakedNormal(mapId, baked);
        return mapId;
    }
    public static void registerBakedNormal(Identifier mapId, BakedNormalMap baked) {
        Backend current = backend;
        if (current == null) PENDING_NORMALS.put(mapId, baked);
        else current.registerBakedNormal(mapId, baked);
    }

}
