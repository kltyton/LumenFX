package com.kltyton.lumenfx.client.surface.compositor;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.surface.IrisSurfaceCompat;
import com.kltyton.lumenfx.client.surface.DynamicSurfaceRenderBinding;
import com.kltyton.lumenfx.client.surface.texture.SurfaceTextureApi;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/** Bounded, reusable LabPBR output triple with backend-owned texture allocation. */
public final class DynamicSurfaceSlot implements AutoCloseable {
    private final int index;
    private final Identifier slotId;
    private final DynamicSurfaceAlbedoTexture albedoTexture = new DynamicSurfaceAlbedoTexture();
    private boolean registered;
    private SurfaceOutputTexture albedo;
    private SurfaceOutputTexture normal;
    private SurfaceOutputTexture specular;
    private int width;
    private int height;
    private int mipLevels;
    private boolean crisp;
    private int ownerEntityId = -1;
    private @Nullable Object ownerKey;
    private @Nullable Identifier boundProfileId;
    private @Nullable Identifier boundBaseTexture;
    private int boundGeneration = -1;
    private long lastUsedFrame = -1L;
    private long lastRenderedFrame = -1L;
    private float lastWetness = -1.0f;
    private float lastRainExposure = -1.0f;
    private float lastSubmersion = -1.0f;
    private float lastDropletActivity = -1.0f;
    private float lastSheenBoost = -1.0f;
    private float lastFrostLevel = -1.0f;
    private int lastStyleOrdinal = -1;
    private boolean rendered;
    private boolean cachedMapsValid;
    private int cachedNativeW = 64;
    private int cachedNativeH = 64;
    private int cachedZonesGl;
    private int cachedSpecGl;
    private int cachedNormGl;
    private @Nullable Identifier normalSource;
    private @Nullable Identifier generatedNormal;
    private int generatedNormalGl;
    private int cachedFlowGl;
    private boolean irisPrimed;
    private final DynamicSurfaceRenderBinding reusableBinding = new DynamicSurfaceRenderBinding();

    public DynamicSurfaceSlot(int index) {
        this.index = index;
        this.slotId = LumenFx.id("dynamic_surface/slot_" + index);
    }

    public int index() { return index; }
    public Identifier slotId() { return slotId; }
    public DynamicSurfaceAlbedoTexture albedoTexture() { return albedoTexture; }
    public int width() { return width; }
    public int height() { return height; }
    public int mipLevels() { return mipLevels; }
    public @Nullable Identifier boundBaseTexture() { return boundBaseTexture; }
    public int ownerEntityId() { return ownerEntityId; }
    public @Nullable Object ownerKey() { return ownerKey; }
    public long lastUsedFrame() { return lastUsedFrame; }
    public long lastRenderedFrame() { return lastRenderedFrame; }
    public boolean hasRenderedContent() { return rendered && albedo != null && !albedo.isClosed(); }
    public DynamicSurfaceRenderBinding reusableBinding() { return reusableBinding; }
    public boolean hasCachedMaps() { return cachedMapsValid; }
    public int cachedNativeW() { return cachedNativeW; }
    public int cachedNativeH() { return cachedNativeH; }
    public int cachedZonesGl() { return cachedZonesGl; }
    public int cachedSpecGl() { return cachedSpecGl; }
    public int cachedNormGl() { return cachedNormGl; }

    public @Nullable Identifier normalSource() { return normalSource; }

    public void setNormalSource(@Nullable Identifier source) {
        if (!Objects.equals(normalSource, source)) {
            normalSource = source;
            cachedMapsValid = false;
            rendered = false;
        }
    }
    public int cachedFlowGl() { return cachedFlowGl; }

    public int generatedNormalGl(@Nullable Identifier id) {
        if (!Objects.equals(generatedNormal, id)) {
            generatedNormalGl = id == null ? 0 : DynamicSurfaceCompositor.resolveTexture(id).glId();
            generatedNormal = id;
        }
        return generatedNormalGl;
    }

    public void cacheResolvedMaps(int nativeW, int nativeH, int zonesGl, int specGl, int normGl, int flowGl) {
        cachedNativeW = nativeW;
        cachedNativeH = nativeH;
        cachedZonesGl = zonesGl;
        cachedSpecGl = specGl;
        cachedNormGl = normGl;
        cachedFlowGl = flowGl;
        cachedMapsValid = true;
    }

    public void ensureIrisPrimedOnce() {
        if (!irisPrimed && albedoGlId() > 0) {
            IrisSurfaceCompat.primeSlot(albedoTexture, albedoGlId());
            irisPrimed = true;
        }
    }

    public int albedoGlId() { return albedo == null || albedo.isClosed() ? 0 : albedo.glId(); }
    public int normalGlId() { return normal == null || normal.isClosed() ? 0 : normal.glId(); }
    public int specularGlId() { return specular == null || specular.isClosed() ? 0 : specular.glId(); }

    public void bindOwner(int entityId, @Nullable Object key, Identifier profileId, Identifier baseTexture,
            int profileGeneration, long frame) {
        boolean changed = !matchesBinding(profileId, baseTexture, profileGeneration);
        ownerEntityId = entityId;
        ownerKey = key;
        boundProfileId = profileId;
        boundBaseTexture = baseTexture;
        boundGeneration = profileGeneration;
        lastUsedFrame = frame;
        if (changed) {
            rendered = false;
            cachedMapsValid = false;
            generatedNormal = null;
            generatedNormalGl = 0;
            lastWetness = -1.0f;
        }
    }

    public void bindOwner(int entityId, Identifier profileId, Identifier baseTexture, int profileGeneration, long frame) {
        bindOwner(entityId, null, profileId, baseTexture, profileGeneration, frame);
    }

    public boolean matchesBinding(Identifier profileId, Identifier baseTexture, int generation) {
        return profileId.equals(boundProfileId) && baseTexture.equals(boundBaseTexture) && boundGeneration == generation;
    }

    public void touch(long frame) { lastUsedFrame = frame; }

    public void unbindOwner() {
        ownerEntityId = -1;
        ownerKey = null;
        boundProfileId = null;
        boundBaseTexture = null;
        rendered = false;
        cachedMapsValid = false;
        lastWetness = -1.0f;
    }

    public boolean ensureAllocated(int targetWidth, int targetHeight, boolean crispPixelAlbedo) {
        if (albedo != null && !albedo.isClosed() && width == targetWidth && height == targetHeight && crisp == crispPixelAlbedo) {
            albedoTexture.setFiltering(crispPixelAlbedo);
            ensureRegistered();
            return false;
        }
        releaseOutputs();
        int levels = computeMipLevels(targetWidth, targetHeight);
        int albedoLevels = crispPixelAlbedo ? 1 : levels;
        String prefix = "lumenfx_surface_slot_" + index;
        albedo = SurfaceTextureApi.createSurfaceOutput(prefix + "_albedo", targetWidth, targetHeight,
                albedoLevels, crispPixelAlbedo);
        normal = SurfaceTextureApi.createSurfaceOutput(prefix + "_normal", targetWidth, targetHeight, levels, false);
        specular = SurfaceTextureApi.createSurfaceOutput(prefix + "_specular", targetWidth, targetHeight, levels, true);
        width = targetWidth;
        height = targetHeight;
        mipLevels = levels;
        crisp = crispPixelAlbedo;
        rendered = false;
        SurfaceTextureApi.attachSurfaceTextures(albedoTexture, albedo, normal, specular, crispPixelAlbedo);
        ensureRegistered();
        irisPrimed = false;
        ensureIrisPrimedOnce();
        return true;
    }

    public boolean needsComposite(float wetness, float rainExposure, float submersion, float dropletActivity,
            float sheenBoost, float frostLevel, int styleOrdinal, boolean continuousAnimation,
            double distanceSq, long currentFrame) {
        if (!hasRenderedContent() || lastStyleOrdinal != styleOrdinal) return true;
        if (Math.abs(lastWetness - wetness) > 0.004f || Math.abs(lastRainExposure - rainExposure) > 0.006f
                || Math.abs(lastSubmersion - submersion) > 0.02f || Math.abs(lastDropletActivity - dropletActivity) > 0.006f
                || Math.abs(lastSheenBoost - sheenBoost) > 0.006f || Math.abs(lastFrostLevel - frostLevel) > 0.006f) return true;
        if (!continuousAnimation) return false;
        long age = currentFrame - lastRenderedFrame;
        if (distanceSq < 144.0) return age >= 1;
        if (distanceSq < 784.0) return age >= 2;
        if (distanceSq < 2304.0) return age >= 5;
        return false;
    }

    public void markRendered(float wetness, float rainExposure, float submersion, float dropletActivity,
            float sheenBoost, float frostLevel, int styleOrdinal, long currentFrame) {
        lastWetness = wetness;
        lastRainExposure = rainExposure;
        lastSubmersion = submersion;
        lastDropletActivity = dropletActivity;
        lastSheenBoost = sheenBoost;
        lastFrostLevel = frostLevel;
        lastStyleOrdinal = styleOrdinal;
        lastRenderedFrame = currentFrame;
        rendered = true;
    }

    private void ensureRegistered() {
        if (registered) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getTextureManager() != null) {
            mc.getTextureManager().register(slotId, albedoTexture);
            registered = true;
        }
    }

    private void releaseOutputs() {
        int oldAlbedo = albedoGlId();
        albedoTexture.attach(0, 0, 0);
        if (oldAlbedo > 0) IrisSurfaceCompat.onDeleteTexture(oldAlbedo);
        closeOutput(albedo);
        closeOutput(normal);
        closeOutput(specular);
        albedo = normal = specular = null;
        width = height = mipLevels = 0;
        rendered = false;
        irisPrimed = false;
    }

    @Override public void close() {
        releaseOutputs();
        if (registered) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getTextureManager() != null) mc.getTextureManager().release(slotId);
            registered = false;
        }
        unbindOwner();
    }

    private static void closeOutput(@Nullable SurfaceOutputTexture output) {
        if (output != null && !output.isClosed()) output.close();
    }

    private static int computeMipLevels(int w, int h) {
        int maxDimension = Math.max(w, h);
        int levels = 1;
        while ((maxDimension >> levels) >= 16 && levels < 6) levels++;
        return levels;
    }
}
