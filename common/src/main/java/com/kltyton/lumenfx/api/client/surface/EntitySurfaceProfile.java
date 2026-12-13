package com.kltyton.lumenfx.api.client.surface;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Immutable data-driven definition of an entity's PBR base surface and dynamic overlay parameters.
 *
 * <p>Profiles are strictly opt-in: entities without a matching resource-pack JSON profile or
 * programmatic API registration bypass the dynamic surface compositor completely with zero GPU
 * cost. Profiles are shaderpack-agnostic and output standard LabPBR 1.3 channels.</p>
 */
public final class EntitySurfaceProfile {
    public static final int MIN_RESOLUTION = 64;
    public static final int MAX_RESOLUTION = 2048;
    public static final int DEFAULT_RESOLUTION = 512;
    public static final int MAX_RUNOFF_OUTLETS = 4;

    /**
     * A hanging drop's origin, in hitbox widths from the body center and heights above the feet.
     * A named VFX socket, when available, supplies the animated world position.
     */
    public record RainOutlet(float x, float y, float z, @Nullable String socket) {
        public RainOutlet {
            if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)
                    || Math.abs(x) > 2.0f || Math.abs(z) > 2.0f || y < 0.0f || y > 2.0f) {
                throw new IllegalArgumentException("Runoff outlet requires x/z in [-2, 2] and y in [0, 2]");
            }
            if (socket != null && socket.isBlank()) socket = null;
        }
    }

    private final Identifier id;
    private final int priority;
    private final Set<Identifier> entityTypes;
    private final Set<Identifier> textures;
    private final Set<String> texturePrefixes;
    private final boolean matchPlayerSkins;
    private final boolean matchCustomPlayerModels;
    private final Set<String> playerNamesLower;

    private final int resolution;
    private final boolean crispPixelAlbedo;
    private final DropletStyle dropletStyle;
    private final int pixelGridSize;

    private final @Nullable Identifier albedoOverride;
    private final @Nullable Identifier normalMap;
    private final @Nullable Identifier connectedNormalMap;
    private final @Nullable Identifier specularMap;
    private final @Nullable Identifier vibrantTextureSet;
    private final @Nullable Identifier surfaceZonesMap;
    private final @Nullable Identifier flowMap;
    private final SurfaceMaterialPreset materialPreset;
    private final boolean preferNativeLabPbr;
    private final Map<Identifier, NativeLabPbrMaps> nativeLabPbrMaps;

    private final boolean wetnessEnabled;
    private final List<RainOutlet> runoffOutlets;
    private final boolean entitySpacePattern;
    private final boolean bodyProjectedWater;
    private final boolean combinedParallaxHeight;
    private final float maxDarkening;
    private final float saturationBoost;
    private final float wetSmoothnessTarget;
    private final float wetF0;
    private final float staticSheenScale;
    private final float normalCompensation;
    private final boolean shapeNormalLighting;
    private final NormalMapFilter normalFilter;
    private final float heightScale;
    private final float dropletScale;
    private final float uvPatternScale;
    private final float dropletStrength;
    private final float dropletSpeed;
    private final float microDropletScale;
    private final float streakStrength;
    private final float dropletRefractionDarken;
    private final float stainContrast;
    private final UnrealSurfaceMaterial ue5Material;
    private final SurfaceBlockMergeConfig blockMerge;

    private EntitySurfaceProfile(Builder b) {
        this.id = Objects.requireNonNull(b.id, "Profile id");
        this.priority = b.priority;
        this.entityTypes = Collections.unmodifiableSet(new LinkedHashSet<>(b.entityTypes));
        this.textures = Collections.unmodifiableSet(new LinkedHashSet<>(b.textures));
        Set<String> prefixes = new LinkedHashSet<>();
        for (String p : b.texturePrefixes) {
            if (p != null && !p.isBlank()) {
                prefixes.add(p.trim().toLowerCase(Locale.ROOT));
            }
        }
        this.texturePrefixes = Collections.unmodifiableSet(prefixes);
        this.matchPlayerSkins = b.matchPlayerSkins;
        this.matchCustomPlayerModels = b.matchCustomPlayerModels;
        Set<String> lowerNames = new LinkedHashSet<>();
        for (String name : b.playerNames) {
            if (name != null && !name.isBlank()) {
                lowerNames.add(name.trim().toLowerCase(Locale.ROOT));
            }
        }
        this.playerNamesLower = Collections.unmodifiableSet(lowerNames);

        this.resolution = clampResolution(b.resolution);
        this.crispPixelAlbedo = b.crispPixelAlbedo;
        this.dropletStyle = Objects.requireNonNull(b.dropletStyle, "dropletStyle");
        this.pixelGridSize = Math.max(16, Math.min(512, b.pixelGridSize));

        this.albedoOverride = b.albedoOverride;
        this.normalMap = b.normalMap;
        this.connectedNormalMap = b.connectedNormalMap;
        this.specularMap = b.specularMap;
        this.vibrantTextureSet = b.vibrantTextureSet;
        this.surfaceZonesMap = b.surfaceZonesMap;
        this.flowMap = b.flowMap;
        this.materialPreset = Objects.requireNonNull(b.materialPreset, "materialPreset");
        this.preferNativeLabPbr = b.preferNativeLabPbr;
        if (b.nativeLabPbrMaps.isEmpty()) {
            this.nativeLabPbrMaps = b.nativeTextureIndex;
        } else {
            var maps = new LinkedHashMap<>(b.nativeTextureIndex);
            maps.putAll(b.nativeLabPbrMaps);
            this.nativeLabPbrMaps = Map.copyOf(maps);
        }

        this.wetnessEnabled = b.wetnessEnabled;
        this.runoffOutlets = List.copyOf(b.runoffOutlets);
        this.entitySpacePattern = b.entitySpacePattern;
        this.bodyProjectedWater = b.bodyProjectedWater;
        this.combinedParallaxHeight = b.combinedParallaxHeight;
        this.maxDarkening = clamp(b.maxDarkening, 0.0f, 0.85f);
        this.saturationBoost = clamp(b.saturationBoost, 0.0f, 0.6f);
        this.wetSmoothnessTarget = clamp(b.wetSmoothnessTarget, 0.0f, 0.99f);
        this.wetF0 = clamp(b.wetF0, 0.0f, 0.2f);
        this.staticSheenScale = clamp(b.staticSheenScale, 0.0f, 2.0f);
        this.normalCompensation = clamp(b.normalCompensation, 0.1f, 3.0f);
        this.shapeNormalLighting = b.shapeNormalLighting;
        this.normalFilter = b.normalFilter;
        this.heightScale = Float.isFinite(b.heightScale) ? clamp(b.heightScale, 0.0f, 1.0f) : 1.0f;
        this.uvPatternScale = clamp(b.uvPatternScale, 0.0625f, 32.0f);
        this.dropletScale = clamp(b.dropletScale, 1.0f, 256.0f);
        this.dropletStrength = clamp(b.dropletStrength, 0.0f, 2.5f);
        this.dropletSpeed = clamp(b.dropletSpeed, 0.0f, 4.0f);
        this.microDropletScale = clamp(b.microDropletScale, 2.0f, 512.0f);
        this.streakStrength = clamp(b.streakStrength, 0.0f, 2.0f);
        this.dropletRefractionDarken = clamp(b.dropletRefractionDarken, 0.0f, 0.45f);
        this.stainContrast = clamp(b.stainContrast, 0.0f, 1.0f);
        this.ue5Material = Objects.requireNonNull(b.ue5Material, "ue5Material");
        this.blockMerge = Objects.requireNonNull(b.blockMerge, "blockMerge");
    }

    public static Builder builder(Identifier id) {
        return new Builder(id);
    }

    public Identifier id() { return id; }
    public int priority() { return priority; }
    public Set<Identifier> entityTypes() { return entityTypes; }
    public Set<Identifier> textures() { return textures; }
    public Set<String> texturePrefixes() { return texturePrefixes; }
    public boolean matchPlayerSkins() { return matchPlayerSkins; }
    public boolean matchCustomPlayerModels() { return matchCustomPlayerModels; }
    public Set<String> playerNamesLower() { return playerNamesLower; }

    public int resolution() { return resolution; }
    public boolean crispPixelAlbedo() { return crispPixelAlbedo; }
    public DropletStyle dropletStyle() { return dropletStyle; }
    public int pixelGridSize() { return pixelGridSize; }

    public @Nullable Identifier albedoOverride() { return albedoOverride; }
    public @Nullable Identifier normalMap() { return normalMap; }
    public @Nullable Identifier connectedNormalMap() { return connectedNormalMap; }
    public @Nullable Identifier specularMap() { return specularMap; }
    public @Nullable Identifier vibrantTextureSet() { return vibrantTextureSet; }
    public @Nullable Identifier surfaceZonesMap() { return surfaceZonesMap; }
    public @Nullable Identifier flowMap() { return flowMap; }
    public SurfaceMaterialPreset materialPreset() { return materialPreset; }
    public boolean preferNativeLabPbr() { return preferNativeLabPbr; }
    public Map<Identifier, NativeLabPbrMaps> nativeLabPbrMaps() { return nativeLabPbrMaps; }
    public @Nullable Identifier normalMapFor(@Nullable Identifier baseTexture) {
        return normalMapFor(baseTexture, blockMerge);
    }

    /** Resolves the normal atlas for the effective merge setting and this exact albedo. */
    public @Nullable Identifier normalMapFor(@Nullable Identifier baseTexture, SurfaceBlockMergeConfig merge) {
        NativeLabPbrMaps maps = baseTexture == null ? null : nativeLabPbrMaps.get(baseTexture);
        Identifier nativeMap = maps == null ? null : maps.normal();
        if (nativeMap != null && preferNativeLabPbr) return nativeMap;
        if (connectedNormalMap != null && merge.enabled() && merge.smoothConnectedNormals()) return connectedNormalMap;
        return normalMap != null ? normalMap : nativeMap;
    }
    public @Nullable Identifier specularMapFor(@Nullable Identifier baseTexture) {
        NativeLabPbrMaps maps = baseTexture == null ? null : nativeLabPbrMaps.get(baseTexture);
        Identifier nativeMap = maps == null ? null : maps.specular();
        return nativeMap != null && (preferNativeLabPbr || specularMap == null) ? nativeMap : specularMap;
    }

    /**
     * True when this exact base texture has native LabPBR maps that can remain untouched while dry.
     * Native maps outrank authored fallback maps whenever {@code native_labpbr} is enabled.
     */
    public boolean supportsNativeDryPassthrough(@Nullable Identifier baseTexture) {
        if (!preferNativeLabPbr || albedoOverride != null || baseTexture == null) return false;
        NativeLabPbrMaps maps = nativeLabPbrMaps.get(baseTexture);
        return maps != null && maps.normal() != null && maps.specular() != null;
    }

    /** Native LabPBR maps discovered beside one concrete source albedo texture. */
    public record NativeLabPbrMaps(@Nullable Identifier normal, @Nullable Identifier specular) {}

    public boolean wetnessEnabled() { return wetnessEnabled; }
    public List<RainOutlet> runoffOutlets() { return runoffOutlets; }
    /** Anchor the weave to the body across UV islands. Water projection is configured separately. */
    public boolean entitySpacePattern() { return entitySpacePattern; }
    /** Rigid projection across islands. The default follows the deformed texture coordinates. */
    public boolean bodyProjectedWater() { return bodyProjectedWater; }
    /** Include the liquid in intermediate parallax ray probes as well as the shaded surface. */
    public boolean combinedParallaxHeight() { return combinedParallaxHeight; }
    public float maxDarkening() { return maxDarkening; }
    public float saturationBoost() { return saturationBoost; }
    public float wetSmoothnessTarget() { return wetSmoothnessTarget; }
    public float wetF0() { return wetF0; }
    public float staticSheenScale() { return staticSheenScale; }
    public float normalCompensation() { return normalCompensation; }
    public NormalMapFilter normalFilter() { return normalFilter; }
    /** Depth below the top of the authored LabPBR surface. A scale of one preserves the map. */
    public float heightScale() { return heightScale; }
    public boolean shapeNormalLighting() { return shapeNormalLighting; }
    public float uvPatternScale() { return uvPatternScale; }
    public float dropletScale() { return dropletScale; }
    public float dropletStrength() { return dropletStrength; }
    public float dropletSpeed() { return dropletSpeed; }
    public float microDropletScale() { return microDropletScale; }
    public float streakStrength() { return streakStrength; }
    public float dropletRefractionDarken() { return dropletRefractionDarken; }
    public float stainContrast() { return stainContrast; }
    public UnrealSurfaceMaterial ue5Material() { return ue5Material; }
    public SurfaceBlockMergeConfig blockMerge() { return blockMerge; }

    /**
     * Returns true if this profile supplies static PBR or albedo overrides that require compositor
     * delivery even when the entity is completely dry (for example player skin PBR maps that Iris's
     * built-in SimplePBRLoader cannot bind on DynamicTexture).
     */
    public boolean hasStaticPbrOverride() {
        return albedoOverride != null
                || normalMap != null
                || connectedNormalMap != null
                || specularMap != null
                || vibrantTextureSet != null
                || preferNativeLabPbr
                || materialPreset != SurfaceMaterialPreset.NATIVE_LABPBR;
    }

    public boolean matches(@Nullable Identifier entityTypeId, @Nullable Identifier textureId, @Nullable String playerName) {
        boolean entityMatch = entityTypeId != null && entityTypes.contains(entityTypeId);
        boolean textureMatch = textureId != null && textures.contains(textureId);
        boolean prefixMatch = false;
        if (textureId != null && !texturePrefixes.isEmpty()) {
            String texStr = textureId.toString().toLowerCase(Locale.ROOT);
            for (String prefix : texturePrefixes) {
                if (texStr.startsWith(prefix) || texStr.contains(prefix)) {
                    prefixMatch = true;
                    break;
                }
            }
        }
        boolean isVanillaSkinTex = isVanillaPlayerSkinTexture(textureId);
        boolean playerSkinMatch = matchPlayerSkins && playerName != null && (textureId == null || isVanillaSkinTex);
        boolean customPlayerModelMatch = matchCustomPlayerModels && playerName != null && textureId != null && !isVanillaSkinTex;

        if (!entityTypes.isEmpty() || !textures.isEmpty() || !texturePrefixes.isEmpty() || matchPlayerSkins || matchCustomPlayerModels) {
            boolean targetHit = false;
            if ((!textures.isEmpty() && textureMatch) || (!texturePrefixes.isEmpty() && prefixMatch)) {
                targetHit = entityTypes.isEmpty() || entityMatch;
            } else if ((playerSkinMatch || customPlayerModelMatch) && (entityTypes.isEmpty() || entityMatch)) {
                targetHit = true;
            } else if (!entityTypes.isEmpty() && entityMatch && textures.isEmpty() && texturePrefixes.isEmpty()
                    && !matchPlayerSkins && !matchCustomPlayerModels) {
                targetHit = true;
            }
            if (!targetHit) {
                return false;
            }
        } else {
            return false;
        }

        if (!playerNamesLower.isEmpty()) {
            if (playerName == null) {
                return false;
            }
            return playerNamesLower.contains(playerName.trim().toLowerCase(Locale.ROOT));
        }
        return true;
    }

    private static boolean isVanillaPlayerSkinTexture(@Nullable Identifier textureId) {
        if (textureId == null) {
            return false;
        }
        if (!"minecraft".equals(textureId.getNamespace())) {
            return false;
        }
        String path = textureId.getPath();
        return path.startsWith("skins/") || path.startsWith("textures/entity/player/");
    }

    /** Resolves a requested atlas size to the supported power-of-two range. */
    public static int clampResolution(int raw) {
        if (raw <= 0) {
            return DEFAULT_RESOLUTION;
        }
        int clamped = Math.max(MIN_RESOLUTION, Math.min(MAX_RESOLUTION, raw));
        int pow2 = Integer.highestOneBit(clamped);
        return pow2 < clamped && (pow2 << 1) <= MAX_RESOLUTION ? (pow2 << 1) : pow2;
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    public static final class Builder {
        private final Identifier id;
        private int priority = 0;
        private final Set<Identifier> entityTypes = new LinkedHashSet<>();
        private final Set<Identifier> textures = new LinkedHashSet<>();
        private final Set<String> texturePrefixes = new LinkedHashSet<>();
        private boolean matchPlayerSkins = false;
        private boolean matchCustomPlayerModels = false;
        private final Set<String> playerNames = new LinkedHashSet<>();

        private int resolution = DEFAULT_RESOLUTION;
        private boolean crispPixelAlbedo = true;
        private DropletStyle dropletStyle = DropletStyle.HIGH_RES_SMOOTH;
        private int pixelGridSize = 64;

        private @Nullable Identifier albedoOverride;
        private @Nullable Identifier normalMap;
        private @Nullable Identifier connectedNormalMap;
        private @Nullable Identifier specularMap;
        private @Nullable Identifier vibrantTextureSet;
        private @Nullable Identifier surfaceZonesMap;
        private @Nullable Identifier flowMap;
        private SurfaceMaterialPreset materialPreset = SurfaceMaterialPreset.NATIVE_LABPBR;
        private boolean preferNativeLabPbr;
        private Map<Identifier, NativeLabPbrMaps> nativeTextureIndex = Map.of();
        private final Map<Identifier, NativeLabPbrMaps> nativeLabPbrMaps = new LinkedHashMap<>();

        private boolean wetnessEnabled = true;
        private final List<RainOutlet> runoffOutlets = new ArrayList<>();
        private boolean entitySpacePattern;
        private boolean bodyProjectedWater;
        private boolean combinedParallaxHeight;
        private float maxDarkening = 0.42f;
        private float saturationBoost = 0.18f;
        private float wetSmoothnessTarget = 0.94f;
        private float wetF0 = 0.024f;
        private float staticSheenScale = 1.0f;
        private float normalCompensation = 1.15f;
        private boolean shapeNormalLighting;
        private NormalMapFilter normalFilter = NormalMapFilter.LINEAR;
        private float heightScale = 1.0f;
        private float uvPatternScale = 1.0f;
        private float dropletScale = 14.0f;
        private float dropletStrength = 0.95f;
        private float dropletSpeed = 0.55f;
        private float microDropletScale = 34.0f;
        private float streakStrength = 0.78f;
        private float dropletRefractionDarken = 0.14f;
        private float stainContrast = 0.55f;
        private UnrealSurfaceMaterial ue5Material = UnrealSurfaceMaterial.DEFAULT;
        private SurfaceBlockMergeConfig blockMerge = SurfaceBlockMergeConfig.DISABLED;

        private Builder(Identifier id) {
            this.id = Objects.requireNonNull(id, "Profile id");
        }

        public Builder priority(int priority) { this.priority = priority; return this; }
        public Builder addEntityType(Identifier entityType) { this.entityTypes.add(Objects.requireNonNull(entityType)); return this; }
        public Builder addTexture(Identifier texture) { this.textures.add(Objects.requireNonNull(texture)); return this; }
        public Builder addTexturePrefix(String prefix) { this.texturePrefixes.add(Objects.requireNonNull(prefix)); return this; }
        public Builder matchPlayerSkins(boolean match) { this.matchPlayerSkins = match; return this; }
        public Builder matchCustomPlayerModels(boolean match) { this.matchCustomPlayerModels = match; return this; }
        public Builder addPlayerName(String name) { this.playerNames.add(Objects.requireNonNull(name)); return this; }

        public Builder resolution(int resolution) { this.resolution = resolution; return this; }
        public Builder crispPixelAlbedo(boolean crisp) { this.crispPixelAlbedo = crisp; return this; }
        public Builder dropletStyle(DropletStyle style) { this.dropletStyle = Objects.requireNonNull(style); return this; }
        public Builder pixelGridSize(int size) { this.pixelGridSize = size; return this; }

        public Builder albedoOverride(@Nullable Identifier id) { this.albedoOverride = id; return this; }
        public Builder normalMap(@Nullable Identifier id) { this.normalMap = id; return this; }
        /** Assigns the baked connected atlas used while merged normals are enabled. */
        public Builder connectedNormalMap(@Nullable Identifier id) { this.connectedNormalMap = id; return this; }
        public Builder specularMap(@Nullable Identifier id) { this.specularMap = id; return this; }
        public Builder vibrantTextureSet(@Nullable Identifier id) { this.vibrantTextureSet = id; return this; }
        public Builder surfaceZonesMap(@Nullable Identifier id) { this.surfaceZonesMap = id; return this; }
        public Builder flowMap(@Nullable Identifier id) { this.flowMap = id; return this; }
        public Builder materialPreset(SurfaceMaterialPreset preset) { this.materialPreset = Objects.requireNonNull(preset); return this; }
        public Builder preferNativeLabPbr(boolean prefer) { this.preferNativeLabPbr = prefer; return this; }
        /** Share the resource manager's immutable sidecar index across profiles from one reload. */
        public Builder nativeTextureIndex(Map<Identifier, NativeLabPbrMaps> index) {
            this.nativeTextureIndex = Map.copyOf(index);
            return this;
        }
        public Builder addNativeLabPbrMaps(Identifier baseTexture, @Nullable Identifier normal, @Nullable Identifier specular) {
            this.nativeLabPbrMaps.put(Objects.requireNonNull(baseTexture), new NativeLabPbrMaps(normal, specular));
            return this;
        }

        public Builder wetnessEnabled(boolean enabled) { this.wetnessEnabled = enabled; return this; }
        public Builder addRunoffOutlet(RainOutlet outlet) {
            if (this.runoffOutlets.size() >= MAX_RUNOFF_OUTLETS) {
                throw new IllegalArgumentException("A surface profile supports at most " + MAX_RUNOFF_OUTLETS + " runoff outlets");
            }
            this.runoffOutlets.add(Objects.requireNonNull(outlet, "outlet"));
            return this;
        }
        public Builder entitySpacePattern(boolean enabled) { this.entitySpacePattern = enabled; return this; }
        /** Opt in for a rigid shell with disconnected UV islands. */
        public Builder bodyProjectedWater(boolean enabled) { this.bodyProjectedWater = enabled; return this; }
        /** Opt in for relief maps in which liquid must participate in every ray step. */
        public Builder combinedParallaxHeight(boolean enabled) { this.combinedParallaxHeight = enabled; return this; }
        public Builder maxDarkening(float value) { this.maxDarkening = value; return this; }
        public Builder saturationBoost(float value) { this.saturationBoost = value; return this; }
        public Builder wetSmoothnessTarget(float value) { this.wetSmoothnessTarget = value; return this; }
        public Builder wetF0(float value) { this.wetF0 = value; return this; }
        public Builder staticSheenScale(float value) { this.staticSheenScale = value; return this; }
        public Builder normalCompensation(float value) { this.normalCompensation = value; return this; }
        /** Controls normal filtering only. Albedo, material IDs, flow and droplet style are independent. */
        public Builder normalFilter(NormalMapFilter value) { this.normalFilter = Objects.requireNonNull(value); return this; }
        /** Use the authored macro normal for shaderpacks that shade with a separate support normal. */
        public Builder shapeNormalLighting(boolean enabled) { this.shapeNormalLighting = enabled; return this; }
        /** UV-only water density multiplier for differently packed model atlases. */
        public Builder uvPatternScale(float value) { this.uvPatternScale = value; return this; }
        /** Scale parallax depth independently of normal direction and wetness. */
        public Builder heightScale(float value) { this.heightScale = value; return this; }
        public Builder dropletScale(float value) { this.dropletScale = value; return this; }
        public Builder dropletStrength(float value) { this.dropletStrength = value; return this; }
        public Builder dropletSpeed(float value) { this.dropletSpeed = value; return this; }
        public Builder microDropletScale(float value) { this.microDropletScale = value; return this; }
        public Builder streakStrength(float value) { this.streakStrength = value; return this; }
        public Builder dropletRefractionDarken(float value) { this.dropletRefractionDarken = value; return this; }
        public Builder stainContrast(float value) { this.stainContrast = value; return this; }
        public Builder ue5Material(UnrealSurfaceMaterial material) {
            this.ue5Material = Objects.requireNonNull(material, "ue5Material");
            return this;
        }

        /** Configures opt-in connected-block visual surface merging (default {@link SurfaceBlockMergeConfig#DISABLED}). */
        public Builder blockMerge(SurfaceBlockMergeConfig config) {
            this.blockMerge = Objects.requireNonNull(config, "blockMerge");
            return this;
        }

        /** Convenience toggle for connected-block visual surface merging (default {@code false}). */
        public Builder mergeConnectedBlocks(boolean enabled) {
            this.blockMerge = this.blockMerge.withEnabled(enabled);
            return this;
        }

        public EntitySurfaceProfile build() {
            return new EntitySurfaceProfile(this);
        }
    }
}
