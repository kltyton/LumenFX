package com.kltyton.lumenfx.client.surface.compositor;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.surface.DynamicSurfaceRenderBinding;
import com.kltyton.lumenfx.client.surface.IrisSurfaceCompat;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/**
 * Owns one pooled dynamic PBR texture triple ({@code albedo}, {@code normal}, {@code specular})
 * backed by a fixed reusable {@link Identifier} ({@code lumenfx:dynamic_surface/slot_N}).
 *
 * <p>Bounding the pool to a fixed set of reusable {@link Identifier}s prevents unbounded growth in
 * vanilla {@code RenderTypes}'s memoized {@code Identifier -> RenderType} caches.</p>
 */
public final class DynamicSurfaceSlot implements AutoCloseable {
    private static final int TEXTURE_USAGE = GpuTexture.USAGE_TEXTURE_BINDING
            | GpuTexture.USAGE_RENDER_ATTACHMENT
            | GpuTexture.USAGE_COPY_DST
            | GpuTexture.USAGE_COPY_SRC;

    private final int index;
    private final Identifier slotId;
    private final DynamicSurfaceAlbedoTexture albedoTexture;
    private boolean registeredInTextureManager;

    private int width;
    private int height;
    private int mipLevels;
    private boolean albedoCrispMode;

    private boolean borrowedAlbedo;
    private @Nullable GpuTexture albedoGpu;
    private @Nullable GpuTextureView albedoView;
    private @Nullable GpuTexture normalGpu;
    private @Nullable GpuTextureView normalView;
    private @Nullable GpuTexture specularGpu;
    private @Nullable GpuTextureView specularView;

    private int ownerEntityId = -1;
    private @Nullable Object ownerKey;
    private @Nullable Identifier boundProfileId;
    private @Nullable Identifier boundBaseTexture;
    private int boundProfileGeneration = -1;
    private long lastUsedFrame = -1L;
    private long lastRenderedFrame = -1L;
    private float lastWetness = -1.0f;
    private float lastRainExposure = -1.0f;
    private float lastSubmersion = -1.0f;
    private float lastDropletActivity = -1.0f;
    private float lastSheenBoost = -1.0f;
    private float lastFrostLevel = -1.0f;
    private int lastStyleOrdinal = -1;
    private boolean hasRenderedContent = false;
    private boolean cachedMapsValid = false;
    private int cachedNativeW = 64;
    private int cachedNativeH = 64;
    private int cachedZonesGl;
    private int cachedSpecGl;
    private int cachedNormGl;
    private @Nullable GpuTextureView cachedZonesView;
    private @Nullable GpuTextureView cachedSpecView;
    private @Nullable GpuTextureView cachedNormView;
    private @Nullable GpuTextureView cachedFlowView;
    private @Nullable Identifier normalSource;
    private @Nullable Identifier generatedNormal;
    private int generatedNormalGl;
    private @Nullable GpuTextureView generatedNormalView;
    private int cachedFlowGl;
    private boolean irisPrimedForCurrentTex = false;
    private final DynamicSurfaceRenderBinding reusableBinding = new DynamicSurfaceRenderBinding();

    public DynamicSurfaceSlot(int index) {
        this.index = index;
        this.slotId = LumenFx.id("dynamic_surface/slot_" + index);
        this.albedoTexture = new DynamicSurfaceAlbedoTexture();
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
    public boolean hasRenderedContent() {
        return hasRenderedContent && albedoGpu != null && !albedoGpu.isClosed()
                && albedoView != null && !albedoView.isClosed();
    }
    public boolean borrowsAlbedo() { return borrowedAlbedo; }
    public DynamicSurfaceRenderBinding reusableBinding() { return reusableBinding; }
    public boolean hasCachedMaps() { return cachedMapsValid; }
    public int cachedNativeW() { return cachedNativeW; }
    public int cachedNativeH() { return cachedNativeH; }
    public int cachedZonesGl() { return cachedZonesGl; }
    public int cachedSpecGl() { return cachedSpecGl; }
    public int cachedNormGl() { return cachedNormGl; }
    public @Nullable GpuTextureView cachedZonesView() { return cachedZonesView; }
    public @Nullable GpuTextureView cachedSpecView() { return cachedSpecView; }
    public @Nullable GpuTextureView cachedNormView() { return cachedNormView; }
    public @Nullable GpuTextureView cachedFlowView() { return cachedFlowView; }
    public @Nullable GpuTexture albedoGpu() { return albedoGpu; }
    public @Nullable GpuTexture normalGpu() { return normalGpu; }
    public @Nullable GpuTexture specularGpu() { return specularGpu; }

    public @Nullable Identifier normalSource() { return normalSource; }

    public void setNormalSource(@Nullable Identifier source) {
        if (!Objects.equals(normalSource, source)) {
            normalSource = source;
            cachedMapsValid = false;
            hasRenderedContent = false;
        }
    }

    public int generatedNormalGl(@Nullable Identifier normal) {
        resolveGeneratedNormal(normal);
        return generatedNormalGl;
    }

    public @Nullable GpuTextureView generatedNormalView(@Nullable Identifier normal) {
        resolveGeneratedNormal(normal);
        return generatedNormalView;
    }

    private void resolveGeneratedNormal(@Nullable Identifier normal) {
        if (!Objects.equals(generatedNormal, normal)) {
            DynamicSurfaceCompositor.TexRef ref = normal == null
                    ? DynamicSurfaceCompositor.TexRef.NONE
                    : DynamicSurfaceCompositor.resolveTexture(normal);
            generatedNormalGl = ref.glId();
            generatedNormalView = ref.gpuView();
            generatedNormal = normal;
        }
    }

    public int cachedFlowGl() { return cachedFlowGl; }

    public void cacheResolvedMaps(
            int nativeW, int nativeH,
            DynamicSurfaceCompositor.TexRef zones,
            DynamicSurfaceCompositor.TexRef spec,
            DynamicSurfaceCompositor.TexRef norm,
            DynamicSurfaceCompositor.TexRef flow) {
        this.cachedNativeW = nativeW;
        this.cachedNativeH = nativeH;
        this.cachedZonesGl = zones.glId();
        this.cachedSpecGl = spec.glId();
        this.cachedNormGl = norm.glId();
        this.cachedFlowGl = flow.glId();
        this.cachedZonesView = zones.gpuView();
        this.cachedSpecView = spec.gpuView();
        this.cachedNormView = norm.gpuView();
        this.cachedFlowView = flow.gpuView();
        this.cachedMapsValid = true;
    }

    public void ensureIrisPrimedOnce() {
        if (!irisPrimedForCurrentTex && albedoGpu != null && !albedoGpu.isClosed()) {
            IrisSurfaceCompat.primeSlot(this.albedoTexture, this.albedoGpu, albedoGlId());
            this.irisPrimedForCurrentTex = true;
        }
    }

    public int albedoGlId() { return albedoGpu instanceof GlTexture gl ? gl.glId() : 0; }
    public int normalGlId() { return normalGpu instanceof GlTexture gl ? gl.glId() : 0; }
    public int specularGlId() { return specularGpu instanceof GlTexture gl ? gl.glId() : 0; }

    public void bindOwner(int entityId, @Nullable Object key, Identifier profileId, Identifier baseTexture, int profileGeneration, long frame) {
        boolean textureChanged = !matchesBinding(profileId, baseTexture, profileGeneration);
        this.ownerEntityId = entityId;
        this.ownerKey = key;
        this.boundProfileId = profileId;
        this.boundBaseTexture = baseTexture;
        this.boundProfileGeneration = profileGeneration;
        this.lastUsedFrame = frame;
        if (textureChanged) {
            this.hasRenderedContent = false;
            this.cachedMapsValid = false;
            this.generatedNormal = null;
            this.generatedNormalGl = 0;
            this.generatedNormalView = null;
            this.lastWetness = -1.0f;
        }
    }

    public void bindOwner(int entityId, Identifier profileId, Identifier baseTexture, int profileGeneration, long frame) {
        bindOwner(entityId, null, profileId, baseTexture, profileGeneration, frame);
    }

    public boolean matchesBinding(Identifier profileId, Identifier baseTexture, int generation) {
        return profileId.equals(boundProfileId) && baseTexture.equals(boundBaseTexture)
                && boundProfileGeneration == generation;
    }

    public void touch(long frame) {
        this.lastUsedFrame = frame;
    }

    public void unbindOwner() {
        this.ownerEntityId = -1;
        this.ownerKey = null;
        this.boundProfileId = null;
        this.boundBaseTexture = null;
        this.hasRenderedContent = false;
        this.cachedMapsValid = false;
        this.lastWetness = -1.0f;
    }

    /** Distinct views preserve entity policy when two entities share the same albedo texture.
     * Only the view is ours. Source pixels stay in the host texture, including animation updates. */
    public void useNativeView(GpuTexture source, boolean crisp) {
        if (!borrowedAlbedo || albedoGpu != source || !hasRenderedContent()) {
            releaseGpuTextures();
            albedoView = RenderSystem.getDevice().createTextureView(source);
            borrowedAlbedo = true;
            albedoGpu = source;
            width = source.getWidth(0);
            height = source.getHeight(0);
            albedoTexture.attach(source, albedoView, null, null, null, null, crisp);
            ensureRegisteredInTextureManager();
            hasRenderedContent = true;
        }
    }

    public boolean ensureAllocated(int targetWidth, int targetHeight, boolean crispPixelAlbedo) {
        return ensureAllocated(targetWidth, targetHeight, crispPixelAlbedo, computeMipLevels(targetWidth, targetHeight));
    }

    boolean ensureAllocated(int targetWidth, int targetHeight, boolean crispPixelAlbedo, int mips) {
        if (!borrowedAlbedo && albedoGpu != null && !albedoGpu.isClosed()
                && albedoView != null && !albedoView.isClosed() && mipLevels == mips
                && width == targetWidth && height == targetHeight
                && albedoCrispMode == crispPixelAlbedo) {
            albedoTexture.setFiltering(crispPixelAlbedo);
            ensureRegisteredInTextureManager();
            return false;
        }

        releaseGpuTextures();
        GpuDevice device = RenderSystem.getDevice();
        int albedoMips = crispPixelAlbedo ? 1 : mips;
        String prefix = "lumenfx_surface_slot_" + index;

        this.albedoGpu = device.createTexture(prefix + "_albedo", TEXTURE_USAGE, GpuFormat.RGBA8_UNORM, targetWidth, targetHeight, 1, albedoMips);
        this.albedoView = device.createTextureView(this.albedoGpu);
        this.normalGpu = device.createTexture(prefix + "_normal", TEXTURE_USAGE, GpuFormat.RGBA8_UNORM, targetWidth, targetHeight, 1, mips);
        this.normalView = device.createTextureView(this.normalGpu);
        this.specularGpu = device.createTexture(prefix + "_specular", TEXTURE_USAGE, GpuFormat.RGBA8_UNORM, targetWidth, targetHeight, 1, mips);
        this.specularView = device.createTextureView(this.specularGpu);

        this.width = targetWidth;
        this.height = targetHeight;
        this.mipLevels = mips;
        this.albedoCrispMode = crispPixelAlbedo;
        this.hasRenderedContent = false;

        this.albedoTexture.attach(
                this.albedoGpu, this.albedoView,
                this.normalGpu, this.normalView,
                this.specularGpu, this.specularView,
                crispPixelAlbedo);
        ensureRegisteredInTextureManager();
        this.irisPrimedForCurrentTex = false;
        ensureIrisPrimedOnce();
        return true;
    }

    public boolean needsComposite(
            float wetness,
            float rainExposure,
            float submersion,
            float dropletActivity,
            float sheenBoost,
            float frostLevel,
            int styleOrdinal,
            boolean continuousAnimation,
            double distanceSq,
            long currentFrame) {
        if (!hasRenderedContent) {
            return true;
        }
        if (lastStyleOrdinal != styleOrdinal) {
            return true;
        }
        if (Math.abs(lastWetness - wetness) > 0.004f
                || Math.abs(lastRainExposure - rainExposure) > 0.006f
                || Math.abs(lastSubmersion - submersion) > 0.02f
                || Math.abs(lastDropletActivity - dropletActivity) > 0.006f
                || Math.abs(lastSheenBoost - sheenBoost) > 0.006f
                || Math.abs(lastFrostLevel - frostLevel) > 0.006f) {
            return true;
        }
        if (!continuousAnimation) {
            return false;
        }
        // Distance-tiered refresh LOD: near (<12m) every frame, mid (<28m) every 2nd frame,
        // far (<48m) every 5th frame, very far static freeze until state changes.
        long age = currentFrame - lastRenderedFrame;
        if (distanceSq < 12.0 * 12.0) {
            return age >= 1;
        }
        if (distanceSq < 28.0 * 28.0) {
            return age >= 2;
        }
        if (distanceSq < 48.0 * 48.0) {
            return age >= 5;
        }
        return false;
    }

    public void markRendered(
            float wetness,
            float rainExposure,
            float submersion,
            float dropletActivity,
            float sheenBoost,
            float frostLevel,
            int styleOrdinal,
            long currentFrame) {
        this.lastWetness = wetness;
        this.lastRainExposure = rainExposure;
        this.lastSubmersion = submersion;
        this.lastDropletActivity = dropletActivity;
        this.lastSheenBoost = sheenBoost;
        this.lastFrostLevel = frostLevel;
        this.lastStyleOrdinal = styleOrdinal;
        this.lastRenderedFrame = currentFrame;
        this.hasRenderedContent = true;
    }

    private void ensureRegisteredInTextureManager() {
        if (registeredInTextureManager) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getTextureManager() != null) {
            mc.getTextureManager().register(this.slotId, this.albedoTexture);
            this.registeredInTextureManager = true;
        }
    }

    private void releaseGpuTextures() {
        GpuTexture oldAlbedoGpu = this.albedoGpu;
        int oldAlbedoId = albedoGlId();
        this.albedoTexture.attach(null, null, null, null, null, null, false);
        if (!borrowedAlbedo && (oldAlbedoGpu != null || oldAlbedoId > 0)) {
            IrisSurfaceCompat.onDeleteTexture(oldAlbedoGpu, oldAlbedoId);
        }
        closeQuietly(this.albedoView);
        if (!borrowedAlbedo) closeQuietly(this.albedoGpu);
        borrowedAlbedo = false;
        closeQuietly(this.normalView);
        closeQuietly(this.normalGpu);
        closeQuietly(this.specularView);
        closeQuietly(this.specularGpu);
        this.albedoView = null;
        this.albedoGpu = null;
        this.normalView = null;
        this.normalGpu = null;
        this.specularView = null;
        this.specularGpu = null;
        this.width = 0;
        this.height = 0;
        this.mipLevels = 0;
        this.hasRenderedContent = false;
        this.irisPrimedForCurrentTex = false;
    }

    @Override
    public void close() {
        releaseGpuTextures();
        if (registeredInTextureManager) {
            Minecraft mc = Minecraft.getInstance();
            if (mc != null && mc.getTextureManager() != null) {
                mc.getTextureManager().release(this.slotId);
            }
            registeredInTextureManager = false;
        }
        unbindOwner();
    }

    private static int computeMipLevels(int w, int h) {
        int maxDim = Math.max(w, h);
        int levels = 1;
        while ((maxDim >> levels) >= 16 && levels < 6) {
            levels++;
        }
        return levels;
    }

    private static void closeQuietly(@Nullable AutoCloseable resource) {
        if (resource != null) {
            try {
                resource.close();
            } catch (Exception ignored) {
            }
        }
    }
}
