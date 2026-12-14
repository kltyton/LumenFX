package com.kltyton.lumenfx.client.surface;

import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import org.jspecify.annotations.Nullable;

/**
 * Reusable zero-allocation per-slot surface rendering parameters bound to Iris's patched entity/hand
 * fragment shader ({@code IrisEntitySurfaceProgram}) for infinite-resolution Endfield effects.
 */
public final class DynamicSurfaceRenderBinding {
    private int entityId;
    private int albedoGlId;
    private EntitySurfaceProfile profile;
    private float wetness;
    private float rainExposure;
    private float submersion;
    private float dropletActivity;
    private float sheenBoost;
    private float frostLevel;
    private float timeSeconds;
    private float entitySeed;
    private float soakedHeight;
    private float rainWetness;
    private DropletStyle effectiveStyle = DropletStyle.HIGH_RES_SMOOTH;
    private int zonesGlId;
    private int specGlId;
    private int normalGlId;
    private int flowGlId;
    private @Nullable Object albedoGpuTexture;
    private @Nullable Object zonesGpuView;
    private @Nullable Object specGpuView;
    private @Nullable Object normalGpuView;
    private @Nullable Object flowGpuView;
    private double entityWorldX;
    private double entityWorldY;
    private double entityWorldZ;
    private float entityHeight;
    private float entityBodyYawRad;
    private boolean hasPerEntityBounds;
    private boolean mergeEnabled;
    private boolean mergeContinuousCoords;
    private boolean mergeSmoothNormals;
    private float mergeWorldScale = 1.0f;
    private boolean nativeDryPassthrough;
    private boolean generatedShapeNormal;

    public void update(
            int entityId,
            int albedoGlId,
            EntitySurfaceProfile profile,
            float wetness,
            float rainExposure,
            float submersion,
            float dropletActivity,
            float sheenBoost,
            float frostLevel,
            float timeSeconds,
            float entitySeed,
            float soakedHeight,
            float rainWetness,
            DropletStyle effectiveStyle,
            int zonesGlId,
            int specGlId,
            int normalGlId,
            int flowGlId,
            double entityWorldX,
            double entityWorldY,
            double entityWorldZ,
            float entityHeight,
            float entityBodyYawRad,
            boolean hasPerEntityBounds,
            boolean mergeEnabled,
            boolean mergeContinuousCoords,
            boolean mergeSmoothNormals,
            float mergeWorldScale,
            boolean nativeDryPassthrough, boolean generatedShapeNormal) {
        this.entityId = entityId;
        this.albedoGlId = albedoGlId;
        this.profile = profile;
        this.wetness = wetness;
        this.rainExposure = rainExposure;
        this.submersion = submersion;
        this.dropletActivity = dropletActivity;
        this.sheenBoost = sheenBoost;
        this.frostLevel = frostLevel;
        this.timeSeconds = timeSeconds;
        this.entitySeed = entitySeed;
        this.soakedHeight = soakedHeight;
        this.rainWetness = rainWetness;
        this.effectiveStyle = effectiveStyle;
        this.zonesGlId = zonesGlId;
        this.specGlId = specGlId;
        this.normalGlId = normalGlId;
        this.flowGlId = flowGlId;
        this.entityWorldX = entityWorldX;
        this.entityWorldY = entityWorldY;
        this.entityWorldZ = entityWorldZ;
        this.entityHeight = entityHeight;
        this.entityBodyYawRad = entityBodyYawRad;
        this.hasPerEntityBounds = hasPerEntityBounds;
        this.mergeEnabled = mergeEnabled;
        this.mergeContinuousCoords = mergeContinuousCoords;
        this.mergeSmoothNormals = mergeSmoothNormals;
        this.mergeWorldScale = mergeWorldScale;
        this.nativeDryPassthrough = nativeDryPassthrough;
        this.generatedShapeNormal = generatedShapeNormal;
    }

    public int entityId() { return entityId; }
    public int albedoGlId() { return albedoGlId; }
    public EntitySurfaceProfile profile() { return profile; }
    public float wetness() { return wetness; }
    public float rainExposure() { return rainExposure; }
    public float submersion() { return submersion; }
    public float dropletActivity() { return dropletActivity; }
    public float sheenBoost() { return sheenBoost; }
    public float frostLevel() { return frostLevel; }
    public float timeSeconds() { return timeSeconds; }
    public float entitySeed() { return entitySeed; }
    public float rainWetness() { return rainWetness; }
    public float soakedHeight() { return soakedHeight; }
    public DropletStyle effectiveStyle() { return effectiveStyle; }
    /** Bit layout shared by the Iris backends and lfxSurf_ModeParams.w in the fragment shader. */
    public int irisSurfaceFlags() {
        boolean hasZones = zonesGlId > 0 || zonesGpuView != null;
        boolean hasSpec = specGlId > 0 || specGpuView != null;
        boolean hasNormal = normalGlId > 0 || normalGpuView != null;
        boolean hasFlow = flowGlId > 0 || flowGpuView != null;
        return (hasZones ? 1 : 0)
                | (hasSpec ? 2 : 0)
                | (hasNormal ? 4 : 0)
                | (hasFlow ? 8 : 0)
                | (hasNormal && (profile.shapeNormalLighting() || generatedShapeNormal) ? 16 : 0)
                | (nativeDryPassthrough ? 32 : 0)
                | (profile.entitySpacePattern() ? 64 : 0)
                | (profile.bodyProjectedWater() ? 128 : 0)
                | (profile.combinedParallaxHeight() ? 256 : 0);
    }

    public void setGpuViews(
            @Nullable Object albedoGpuTexture,
            @Nullable Object zonesGpuView,
            @Nullable Object specGpuView,
            @Nullable Object normalGpuView,
            @Nullable Object flowGpuView) {
        this.albedoGpuTexture = albedoGpuTexture;
        this.zonesGpuView = zonesGpuView;
        this.specGpuView = specGpuView;
        this.normalGpuView = normalGpuView;
        this.flowGpuView = flowGpuView;
    }

    public @Nullable Object albedoGpuTexture() { return albedoGpuTexture; }
    public @Nullable Object zonesGpuView() { return zonesGpuView; }
    public @Nullable Object specGpuView() { return specGpuView; }
    public @Nullable Object normalGpuView() { return normalGpuView; }
    public @Nullable Object flowGpuView() { return flowGpuView; }

    public int zonesGlId() { return zonesGlId; }
    public int specGlId() { return specGlId; }
    public int normalGlId() { return normalGlId; }
    public int flowGlId() { return flowGlId; }
    public double entityWorldX() { return entityWorldX; }
    public double entityWorldY() { return entityWorldY; }
    public double entityWorldZ() { return entityWorldZ; }
    public float entityHeight() { return entityHeight; }
    public float entityBodyYawRad() { return entityBodyYawRad; }
    public boolean hasPerEntityBounds() { return hasPerEntityBounds; }
    public boolean mergeEnabled() { return mergeEnabled; }
    public boolean mergeContinuousCoords() { return mergeContinuousCoords; }
    public boolean mergeSmoothNormals() { return mergeSmoothNormals; }
    public float mergeWorldScale() { return mergeWorldScale; }
    public boolean generatedShapeNormal() { return generatedShapeNormal; }
    public boolean nativeDryPassthrough() { return nativeDryPassthrough; }
}
