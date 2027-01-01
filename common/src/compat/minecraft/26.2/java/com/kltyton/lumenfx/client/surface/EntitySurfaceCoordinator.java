package com.kltyton.lumenfx.client.surface;

import com.kltyton.lumenfx.client.compat.interop.ModelTextures;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrBindings;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrCrowd;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrRuntime;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceLayer;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceState;
import com.kltyton.lumenfx.api.client.surface.SurfaceBlockMergeConfig;
import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.kltyton.lumenfx.client.surface.adapter.EntityRenderStateSurfaceAccess;
import com.kltyton.lumenfx.client.surface.policy.EntitySurfacePolicy;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceCompositor;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceSlot;
import com.kltyton.lumenfx.client.surface.flow.RuntimeFlowMapRegistry;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker;
import com.kltyton.lumenfx.client.surface.merge.NativeModelSurfaceNormals;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry.ResolvedProfile;
import com.kltyton.lumenfx.client.surface.WorldSurfaceOverlayRuntime;
import com.kltyton.lumenfx.client.surface.state.EntitySurfaceStateEvaluator;
import com.kltyton.lumenfx.client.surface.state.WetnessRaindropsLayer;
import com.mojang.blaze3d.systems.RenderSystem;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Central coordinator for LumenFX's opt-in Entity Dynamic PBR Surface Layering Framework.
 *
 * <p>Architecture guarantees:
 * <ul>
 *   <li>Dormant when neither native materials nor an Iris shader pack is active.</li>
 *   <li>All GPU MRT compositing runs cleanly in {@link #onFrameStart()} (outside active Blaze3D/Iris render passes)
 *       and primes Iris's {@code PBRTextureManager} before {@code beginLevelRendering()} invokes {@code onNewFrame()}.</li>
 *   <li>Fixed bounded LRU slot pool ({@value #MAX_POOL_SLOTS} slots) prevents {@code RenderTypes} memoization leaks
 *       while guaranteeing strict per-instance dry/wet isolation for entities sharing a base texture.</li>
 * </ul></p>
 */
public final class EntitySurfaceCoordinator {
    public static final int MAX_POOL_SLOTS = 96;
    private static long lastPolicyRevision = -1;
    private static final int DEDICATED_HERO_SLOT_LIMIT = 12;
    private static final double DEDICATED_HERO_DIST_SQ = 10.0 * 10.0;
    private static final long STALE_OBSERVED_FRAMES = 30L;

    private static final DynamicSurfaceCompositor COMPOSITOR = new DynamicSurfaceCompositor();
    private static final DynamicSurfaceSlot[] POOL = new DynamicSurfaceSlot[MAX_POOL_SLOTS];
    private static final Map<ObservationKey, DynamicSurfaceSlot> ENTITY_SLOTS = new HashMap<>();
    private static final NativePbrCrowd<ObservationKey> NATIVE_CROWD = new NativePbrCrowd<>(POOL, ENTITY_SLOTS);
    private static final Map<StateBucketKey, DynamicSurfaceSlot> BUCKET_SLOTS = new HashMap<>();
    private static final Map<ObservationKey, ObservedEntity> OBSERVED = new HashMap<>();
    private static final Map<ObservationKey, DynamicSurfaceRenderBinding> SPRITE_RENDER_BINDINGS = new HashMap<>();
    private static final List<ObservedEntity> SORTED_OBSERVED = new ArrayList<>(64);
    private static final Int2ObjectOpenHashMap<DynamicSurfaceRenderBinding> RENDER_BINDINGS = new Int2ObjectOpenHashMap<>();
    private static final IdentityHashMap<Object, DynamicSurfaceRenderBinding> GPU_RENDER_BINDINGS = new IdentityHashMap<>();
    private static final EntitySurfaceLayer.UniformSink REUSABLE_SINK = new EntitySurfaceLayer.UniformSink();
    private static long frameCounter = 0L;
    private static int lastCompositeCount = 0;

    static {
        SurfaceApiRuntime.registerLayer(WetnessRaindropsLayer.INSTANCE);
        SurfaceApiRuntime.installBackend(new SurfaceApiRuntime.Backend() {
            @Override public boolean isActive() { return EntitySurfaceCoordinator.isEnabled(); }
            @Override public void registerBakedNormal(Identifier mapId, EntityConnectedSurfaceBaker.BakedNormalMap baked) {
                RuntimeFlowMapRegistry.registerApiBakedNormal(mapId, baked);
            }
        });
    }

    public static void registerLayer(EntitySurfaceLayer layer) {
        SurfaceApiRuntime.registerLayer(Objects.requireNonNull(layer, "layer"));
    }

    public static void unregisterLayer(Identifier layerId) {
        SurfaceApiRuntime.unregisterLayer(layerId);
    }

    public static void setGlobalDropletStyleOverride(@Nullable DropletStyle style) {
        SurfaceApiRuntime.setDropletStyleOverride(style);
    }

    public static @Nullable DropletStyle globalDropletStyleOverride() {
        return SurfaceApiRuntime.dropletStyleOverride();
    }

    public static void setBlockMergeOverride(@Nullable Identifier profileId, @Nullable SurfaceBlockMergeConfig config) {
        SurfaceApiRuntime.setBlockMergeOverride(profileId, config);
    }

    public static @Nullable SurfaceBlockMergeConfig getBlockMergeOverride(@Nullable Identifier profileId) {
        return SurfaceApiRuntime.blockMergeOverride(profileId);
    }

    public static SurfaceBlockMergeConfig resolveEffectiveBlockMerge(EntitySurfaceProfile profile) {
        return SurfaceApiRuntime.resolveBlockMerge(profile);
    }

    /**
     * Fast-path gate checked by all hooks. Returns false when no surface profiles are loaded or
     * when neither native entity materials nor an Iris shader pack is active.
     */
    public static boolean isEnabled() {
        return EntitySurfaceProfileRegistry.hasAnyProfiles() && (NativePbrRuntime.entities() || IrisSurfaceCompat.isShaderPackInUse());
    }

    public static boolean hasRenderBindings() {
        return !RENDER_BINDINGS.isEmpty() || !GPU_RENDER_BINDINGS.isEmpty() || !SPRITE_RENDER_BINDINGS.isEmpty();
    }

    public static @Nullable DynamicSurfaceRenderBinding lookupRenderBinding(int albedoGlId) {
        return albedoGlId > 0 ? RENDER_BINDINGS.get(albedoGlId) : null;
    }

    public static @Nullable DynamicSurfaceRenderBinding lookupRenderBinding(@Nullable Object albedoView) {
        return albedoView != null ? GPU_RENDER_BINDINGS.get(albedoView) : null;
    }

    public static @Nullable DynamicSurfaceRenderBinding lookupSpriteRenderBinding(int entityId, Identifier baseTexture) {
        return entityId >= 0 && baseTexture != null
                ? SPRITE_RENDER_BINDINGS.get(new ObservationKey(entityId, baseTexture))
                : null;
    }

    public static boolean isPerFragmentModeActive() {
        return IrisSurfaceCompat.hasPerFragmentIrisPrograms();
    }

    public static void onClientTick(Minecraft minecraft) {
        WorldSurfaceOverlayRuntime.tick(minecraft, WorldSurfaceOverlayRuntime.hasOverlays() && isEnabled());
    }

    /**
     * Runs during {@code RenderFrameEvent.Pre} strictly before {@code LevelRenderer.renderLevel}
     * and {@code IrisRenderingPipeline.beginLevelRendering}. Composites dirty entity slots (or
     * binds zero-overhead native-resolution per-fragment Endfield uniforms when Iris fragment
     * patching is active) and primes Iris's {@code PBRTextureManager}.
     */
    public static void onFrameStart() {
        NativePbrRuntime.beginFrame();
        NATIVE_CROWD.beginFrame();
        frameCounter++;
        NativeModelSurfaceNormals.beginFrame(frameCounter);
        lastCompositeCount = 0;
        RENDER_BINDINGS.clear();
        GPU_RENDER_BINDINGS.clear();
        SPRITE_RENDER_BINDINGS.clear();
        long revision = EntitySurfacePolicy.instance().revision();
        if (revision != lastPolicyRevision) {
            lastPolicyRevision = revision;
            WorldSurfaceOverlayRuntime.clearEntityObservations();
            NativeModelSurfaceNormals.clear();
            invalidateAllSlots();
            OBSERVED.clear();
            SORTED_OBSERVED.clear();
        }
        if (!isEnabled()) {
            WorldSurfaceOverlayRuntime.clearEntityObservations();
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level == null) {
            return;
        }
        if (OBSERVED.isEmpty()) {
            return;
        }

        if (!NativePbrRuntime.entities()) {
            IrisSurfaceCompat.ensureRegistered();
            IrisSurfaceCompat.beginFrame(frameCounter);
        }
        boolean perFragmentIris = IrisSurfaceCompat.hasPerFragmentIrisPrograms();
        boolean nativeIris = perFragmentIris && !LumenGpu.getDevice().isOpenGl();
        ClientLevel level = mc.level;
        float partialTick = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        int profileGen = EntitySurfaceProfileRegistry.generation();
        boolean batchOpen = false;

        try {
            SORTED_OBSERVED.clear();
            var it = OBSERVED.entrySet().iterator();
            while (it.hasNext()) {
                var entry = it.next();
                ObservationKey observationKey = entry.getKey();
                ObservedEntity obs = entry.getValue();
                if (obs == null || (frameCounter - obs.lastSeenFrame) > STALE_OBSERVED_FRAMES) {
                    it.remove();
                    NativeModelSurfaceNormals.releaseEntityTexture(observationKey.entityId(), observationKey.baseTexture());
                    releaseEntitySlot(observationKey);
                    continue;
                }
                Entity entity = level.getEntity(obs.entityId);
                if (entity == null || entity.isRemoved()) {
                    it.remove();
                    NativeModelSurfaceNormals.releaseEntityTexture(observationKey.entityId(), observationKey.baseTexture());
                    releaseEntitySlot(observationKey);
                    continue;
                }
                obs.cachedEntity = entity;
                SORTED_OBSERVED.add(obs);
            }

            int totalObserved = SORTED_OBSERVED.size();
            if (totalObserved > 1) {
                SORTED_OBSERVED.sort(Comparator.comparingDouble(o -> o.distanceToCameraSq));
            }
            int dedicatedUsed = 0;

            for (int i = 0; i < totalObserved; i++) {
                ObservedEntity obs = SORTED_OBSERVED.get(i);
                int entityId = obs.entityId;
                ObservationKey observationKey = obs.key;
                Entity entity = obs.cachedEntity;
                if (entity == null) {
                    continue;
                }

                ResolvedProfile resolved = EntitySurfaceProfileRegistry.resolve(
                        obs.entityTypeId, obs.baseTexture, obs.playerName, entity.getUUID());
                if (resolved == null) {
                    releaseEntitySlot(observationKey);
                    continue;
                }
                EntitySurfaceProfile profile = resolved.profile();
                EntitySurfaceState state = EntitySurfaceStateEvaluator.evaluate(entity, partialTick, obs.distanceToCameraSq);
                WorldSurfaceOverlayRuntime.observeEntitySurface(level, entity, profile, state);

                REUSABLE_SINK.reset();
                boolean anyDynamicLayer = false;
                for (EntitySurfaceLayer layer : SurfaceApiRuntime.layers()) {
                    if (layer.isActive(profile, state)) {
                        layer.populateUniforms(profile, state, REUSABLE_SINK);
                        anyDynamicLayer = true;
                    }
                }

                // If dry/inactive AND no static PBR/albedo override exists, release slot so entity draws native texture directly.
                Identifier generatedNormal = perFragmentIris && obs.directSource && obs.universalWithoutNormal
                        ? NativeModelSurfaceNormals.normalFor(entityId, obs.baseTexture) : null;
                boolean universalDryOriginal = profile.id().equals(EntitySurfaceProfileRegistry.UNIVERSAL_ID)
                        && generatedNormal == null
                        && !(NativePbrRuntime.entities() && profile.nativeLabPbrMaps().containsKey(obs.baseTexture));
                if (!anyDynamicLayer && (universalDryOriginal || !profile.hasStaticPbrOverride())) {
                    releaseEntitySlot(observationKey);
                    continue;
                }

                DropletStyle effectiveStyle = SurfaceApiRuntime.dropletStyleOverride() != null
                        ? SurfaceApiRuntime.dropletStyleOverride()
                        : profile.dropletStyle();

                float soakedH = state.soakedHeight();
                boolean needsPerEntityWaterline = soakedH > 0.01f && soakedH < 0.96f;
                boolean useDedicated = !perFragmentIris
                        || needsPerEntityWaterline
                        || totalObserved <= DEDICATED_HERO_SLOT_LIMIT
                        || (obs.distanceToCameraSq < DEDICATED_HERO_DIST_SQ && dedicatedUsed < DEDICATED_HERO_SLOT_LIMIT);

                SurfaceBlockMergeConfig effectiveMerge = resolveEffectiveBlockMerge(profile);
                Identifier normalSource = profile.normalMapFor(obs.baseTexture, effectiveMerge);
                if (normalSource == null) normalSource = resolved.vibrantNormalTexture();
                DynamicSurfaceSlot slot;
                if (NativePbrRuntime.entities() && !anyDynamicLayer && totalObserved > DEDICATED_HERO_SLOT_LIMIT) {
                    DynamicSurfaceSlot previous = ENTITY_SLOTS.get(observationKey);
                    if (previous != null && !NativePbrCrowd.shared(previous)) releaseEntitySlot(observationKey);
                    slot = NATIVE_CROWD.prepare(observationKey, profile.id(), obs.baseTexture, normalSource,
                            effectiveStyle.ordinal(), profileGen, frameCounter, EntitySurfaceCoordinator::allocateNativeSlot);
                } else if (useDedicated) {
                    dedicatedUsed++;
                    slot = acquireOrReuseDedicatedSlot(observationKey, profile, profileGen);
                } else {
                    StateBucketKey bucketKey = new StateBucketKey(
                            profile.id(),
                            obs.baseTexture,
                            generatedNormal,
                            effectiveStyle.ordinal(),
                            Math.round(REUSABLE_SINK.wetness * 20.0f),
                            Math.round(REUSABLE_SINK.rainExposure * 10.0f),
                            Math.round(REUSABLE_SINK.dropletActivity * 20.0f),
                            Math.round(soakedH * 12.0f),
                            Math.round(REUSABLE_SINK.submersion * 8.0f),
                            Math.round(REUSABLE_SINK.sheenBoost * 8.0f),
                            Math.round(REUSABLE_SINK.frostLevel * 8.0f));
                    slot = acquireOrReuseBucketSlot(observationKey, bucketKey, profile, profileGen);
                }
                if (slot == null) {
                    continue;
                }

                slot.setNormalSource(normalSource);

                if (NativePbrRuntime.entities()) {
                    NativePbrBindings.register(slot, profile, obs.baseTexture);
                    continue;
                }
                if (perFragmentIris) {
                    // Infinite-resolution Per-Fragment Endfield mode:
                    // Resolve base & mask GL IDs ONCE per slot/profile generation (ZERO per-frame TextureManager lookups!)
                    if (!slot.hasCachedMaps() || (obs.directSource && (!slot.hasRenderedContent() || slot.borrowsAlbedo()))) {
                        Identifier albedoSrc = profile.albedoOverride() != null ? profile.albedoOverride() : obs.baseTexture;
                        DynamicSurfaceCompositor.TexRef baseRef = DynamicSurfaceCompositor.resolveTexture(albedoSrc);
                        int nativeW = baseRef.width() > 0 ? baseRef.width() : 64;
                        int nativeH = baseRef.height() > 0 ? baseRef.height() : 64;
                        DynamicSurfaceCompositor.TexRef zonesRef = DynamicSurfaceCompositor.resolveTexture(profile.surfaceZonesMap());
                        DynamicSurfaceCompositor.TexRef specRef = DynamicSurfaceCompositor.resolveTexture(profile.specularMapFor(obs.baseTexture));
                        DynamicSurfaceCompositor.TexRef normRef = DynamicSurfaceCompositor.resolveTexture(slot.normalSource());
                        DynamicSurfaceCompositor.TexRef flowRef = DynamicSurfaceCompositor.resolveTexture(profile.flowMap());
                        if (nativeIris && obs.directSource) {
                            if (!COMPOSITOR.populateIrisSlot(slot, baseRef, normRef, specRef, profile.crispPixelAlbedo())) continue;
                            slot.markRendered(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                                    effectiveStyle.ordinal(), frameCounter);
                            lastCompositeCount++;
                        }
                        slot.cacheResolvedMaps(nativeW, nativeH, zonesRef, specRef, normRef, flowRef);
                    }
                    boolean snapCrisp = profile.crispPixelAlbedo();
                    if (obs.directSource && !nativeIris) {
                        slot.ensureAllocated(slot.cachedNativeW(), slot.cachedNativeH(), snapCrisp);
                        slot.ensureIrisPrimedOnce();
                    }

                    if (obs.directSource && !nativeIris && !slot.hasRenderedContent()) {
                        if (!batchOpen) {
                            batchOpen = COMPOSITOR.beginBatch();
                            if (!batchOpen) {
                                break;
                            }
                        }
                        if (COMPOSITOR.compositeNativePassthrough(slot, resolved, obs.baseTexture)) {
                            slot.markRendered(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                                    effectiveStyle.ordinal(), frameCounter);
                            lastCompositeCount++;
                        }
                    }

                    int slotAlbedoGl = obs.directSource && slot.hasRenderedContent() ? slot.albedoGlId() : 0;
                    Object slotAlbedoGpu = obs.directSource && slot.hasRenderedContent() ? slot.albedoGpu() : null;
                    if (slotAlbedoGl > 0 || slotAlbedoGpu != null || obs.spriteSource) {
                        // Reuse slot-owned binding object (ZERO per-frame allocation!)
                        DynamicSurfaceRenderBinding binding = slot.reusableBinding();
                        boolean bindBounds = useDedicated;
                        var position = bindBounds ? entity.getPosition(partialTick) : Vec3.ZERO;
                        float bbH = bindBounds ? Math.max(entity.getBbHeight(), 0.25f) : 1.8f;
                        float yawDeg = bindBounds
                                ? (entity instanceof LivingEntity living
                                        ? Mth.rotLerp(partialTick, living.yBodyRotO, living.yBodyRot)
                                        : entity.getViewYRot(partialTick))
                                : 0.0f;
                        float yawRad = yawDeg * (float) (Math.PI / 180.0);
                        int autoNormalGl = slot.generatedNormalGl(generatedNormal);
                        Object autoNormalView = slot.generatedNormalView(generatedNormal);
                        boolean hasGeneratedNormal = autoNormalGl > 0 || autoNormalView != null;
                        binding.update(
                                entityId, slotAlbedoGl, profile,
                                REUSABLE_SINK.wetness, REUSABLE_SINK.rainExposure, REUSABLE_SINK.submersion,
                                REUSABLE_SINK.dropletActivity, REUSABLE_SINK.sheenBoost, REUSABLE_SINK.frostLevel,
                                state.timeSeconds(), useDedicated ? state.entitySeed() : 0.37f, soakedH, state.rainWetness(),
                                effectiveStyle, slot.cachedZonesGl(), slot.cachedSpecGl(),
                                autoNormalGl > 0 ? autoNormalGl : slot.cachedNormGl(), slot.cachedFlowGl(),
                                position.x, position.y, position.z, bbH, yawRad, bindBounds,
                                effectiveMerge.enabled(), effectiveMerge.continuousDropletsAndWeave(),
                                effectiveMerge.smoothConnectedNormals(), effectiveMerge.worldSurfaceScale(),
                                profile.supportsNativeDryPassthrough(obs.baseTexture), hasGeneratedNormal);
                        binding.setGpuViews(
                                slotAlbedoGpu,
                                slot.cachedZonesView(),
                                slot.cachedSpecView(),
                                autoNormalView != null ? autoNormalView : slot.cachedNormView(),
                                slot.cachedFlowView());
                        if (slotAlbedoGl > 0) RENDER_BINDINGS.put(slotAlbedoGl, binding);
                        if (slotAlbedoGpu != null) GPU_RENDER_BINDINGS.put(slot.albedoTexture().getTextureView(), binding);
                        if (obs.spriteSource) SPRITE_RENDER_BINDINGS.put(observationKey, binding);
                    }
                    continue;
                }

                // Fallback Texture-Space MRT mode (when Iris fragment shader was not patched)
                int res = profile.resolution();
                boolean snapCrisp = profile.crispPixelAlbedo();
                slot.ensureAllocated(res, res, snapCrisp);
                slot.ensureIrisPrimedOnce();

                boolean continuousAnim = anyDynamicLayer && state.requiresContinuousAnimation();

                if (slot.needsComposite(
                        REUSABLE_SINK.wetness,
                        REUSABLE_SINK.rainExposure,
                        REUSABLE_SINK.submersion,
                        REUSABLE_SINK.dropletActivity,
                        REUSABLE_SINK.sheenBoost,
                        REUSABLE_SINK.frostLevel,
                        effectiveStyle.ordinal(),
                        continuousAnim,
                        obs.distanceToCameraSq,
                        frameCounter)) {
                    if (!batchOpen) {
                        batchOpen = COMPOSITOR.beginBatch();
                        if (!batchOpen) {
                            break;
                        }
                    }
                    if (COMPOSITOR.compositeSlot(slot, resolved, obs.baseTexture, state, REUSABLE_SINK, effectiveStyle)) {
                        slot.markRendered(
                                REUSABLE_SINK.wetness,
                                REUSABLE_SINK.rainExposure,
                                REUSABLE_SINK.submersion,
                                REUSABLE_SINK.dropletActivity,
                                REUSABLE_SINK.sheenBoost,
                                REUSABLE_SINK.frostLevel,
                                effectiveStyle.ordinal(),
                                frameCounter);
                        lastCompositeCount++;
                    }
                }
            }
        } finally {
            if (batchOpen) {
                COMPOSITOR.endBatch();
            }
        }
    }

    /**
     * Resolves the texture {@link Identifier} for any entity draw call.
     * Executes in O(1) with zero OpenGL calls.
     */
    public static Identifier resolveEntityTexture(
            EntityRenderState state,
            int entityId,
            @Nullable String playerName,
            Identifier originalTexture) {
        if (entityId < 0 || !isEnabled() || IrisSurfaceCompat.isRenderingShadowPass() || isDynamicSlotTexture(originalTexture)
                || isSharedAtlasTexture(originalTexture)) {
            return originalTexture;
        }
        Identifier entityTypeId = state.entityType != null
                ? BuiltInRegistries.ENTITY_TYPE.getKey(state.entityType)
                : null;
        return resolveForEntity(entityId, entityTypeId, ((EntityRenderStateSurfaceAccess) state).lumenfx$getSurfaceUuid(),
                playerName, originalTexture, state.distanceToCameraSq);
    }

    /**
     * Resolves a sprite-local profile at the queued draw boundary. Unlike the entity texture path,
     * {@code baseTextureId} is the normalized source texture resource (for example
     * {@code namespace:textures/item/example.png}), while the atlas identifier and UV rectangle
     * remain draw metadata and are never used as a shared dynamic texture key.
     */
    public static @Nullable ResolvedProfile resolveSpriteProfile(
            EntityRenderState state,
            int entityId,
            @Nullable String playerName,
            Identifier baseTextureId) {
        if (state == null || entityId < 0 || baseTextureId == null || !isEnabled()
                || IrisSurfaceCompat.isRenderingShadowPass()) {
            return null;
        }
        Identifier entityTypeId = state.entityType != null
                ? BuiltInRegistries.ENTITY_TYPE.getKey(state.entityType)
                : null;
        return EntitySurfaceProfileRegistry.resolve(entityTypeId, baseTextureId, playerName,
                ((EntityRenderStateSurfaceAccess) state).lumenfx$getSurfaceUuid());
    }

    public static boolean observeSprite(
            EntityRenderState state,
            int entityId,
            @Nullable String playerName,
            Identifier baseTextureId) {
        if (!isPerFragmentModeActive()) return false;
        ResolvedProfile resolved = resolveSpriteProfile(state, entityId, playerName, baseTextureId);
        if (resolved == null) {
            return false;
        }
        Identifier entityTypeId = state.entityType != null
                ? BuiltInRegistries.ENTITY_TYPE.getKey(state.entityType)
                : null;
        ObservationKey key = new ObservationKey(entityId, baseTextureId);
        ObservedEntity obs = OBSERVED.get(key);
        if (obs == null) {
            obs = new ObservedEntity(key, entityTypeId, playerName, state.distanceToCameraSq, frameCounter);
            OBSERVED.put(key, obs);
        } else {
            obs.entityTypeId = entityTypeId;
            obs.playerName = playerName;
            obs.baseTexture = baseTextureId;
            obs.distanceToCameraSq = state.distanceToCameraSq;
            obs.lastSeenFrame = frameCounter;
        }
        obs.spriteSource = true;
        return SPRITE_RENDER_BINDINGS.containsKey(key);
    }

    /**
     * Resolves the texture {@link Identifier} for whichever entity is currently submitting inside
     * {@code EntityRenderDispatcher#submit}. Used by {@code RenderTypesSurfaceMixin} to support
     * YSM, OpenYSM, GeckoLib, and custom Bedrock renderers transparently.
     */
    public static Identifier resolveActiveContextTexture(Identifier originalTexture) {
        if (originalTexture == null || isDynamicSlotTexture(originalTexture) || isSharedAtlasTexture(originalTexture)
                || !isEnabled() || IrisSurfaceCompat.isRenderingShadowPass()) {
            return originalTexture;
        }
        EntityRenderState state = EntitySurfaceRenderContext.currentState();
        int entityId = EntitySurfaceRenderContext.currentEntityId();
        if (state == null || entityId < 0) {
            return originalTexture;
        }
        return resolveEntityTexture(state, entityId, EntitySurfaceRenderContext.currentPlayerName(), originalTexture);
    }

    /**
     * Explicit public API for third-party custom model renderers (e.g. YSM/OpenYSM/GeckoLib/KBR)
     * that wish to resolve a dynamic PBR surface slot directly from a live {@link Entity}.
     */
    public static Identifier resolveTextureForEntity(Entity entity, Identifier originalTexture) {
        if (entity == null || originalTexture == null || isDynamicSlotTexture(originalTexture) || isSharedAtlasTexture(originalTexture)
                || !isEnabled() || IrisSurfaceCompat.isRenderingShadowPass()) {
            return originalTexture;
        }
        Identifier entityTypeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        String playerName = entity instanceof Player p ? p.getGameProfile().name() : null;
        Minecraft mc = Minecraft.getInstance();
        double distSq = (mc != null && mc.player != null)
                ? entity.distanceToSqr(mc.player)
                : 0.0;
        return resolveForEntity(entity.getId(), entityTypeId, entity.getUUID(), playerName, originalTexture, distSq);
    }

    public static @Nullable Identifier universalModelBase(int entityId, Identifier drawTexture) {
        if (entityId < 0 || drawTexture == null || !EntitySurfacePolicy.instance().mayGenerateFallback()
                || isSharedAtlasTexture(drawTexture) || !isPerFragmentModeActive()) return null;
        Identifier base = drawTexture;
        if (isDynamicSlotTexture(drawTexture)) {
            String path = drawTexture.getPath();
            String prefix = "dynamic_surface/slot_";
            if (!path.startsWith(prefix) || path.length() > prefix.length() + 3 || path.length() == prefix.length()) return null;
            int slotIndex = 0;
            for (int i = prefix.length(); i < path.length(); i++) {
                int digit = path.charAt(i) - '0';
                if (digit < 0 || digit > 9) return null;
                slotIndex = slotIndex * 10 + digit;
            }
            if (slotIndex < 0 || slotIndex >= POOL.length || POOL[slotIndex] == null) return null;
            base = POOL[slotIndex].boundBaseTexture();
            if (base == null || ENTITY_SLOTS.get(new ObservationKey(entityId, base)) != POOL[slotIndex]) return null;
        }
        ObservedEntity observed = OBSERVED.get(new ObservationKey(entityId, base));
        if (observed == null || !observed.universalWithoutNormal) return null;
        return base;
    }

    /** Direct-entity form for legacy renderer hooks that do not expose render-state UUID accessors. */
    public static @Nullable Identifier universalModelBase(Entity entity, Identifier drawTexture) {
        if (entity == null || drawTexture == null || !EntitySurfacePolicy.instance().mayGenerateFallback()
                || isSharedAtlasTexture(drawTexture) || isDynamicSlotTexture(drawTexture) || !isPerFragmentModeActive()) {
            return null;
        }
        Identifier typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        String playerName = entity instanceof Player player ? player.getGameProfile().name() : null;
        ResolvedProfile resolved = EntitySurfaceProfileRegistry.resolve(typeId, drawTexture, playerName, entity.getUUID());
        if (resolved == null || !resolved.profile().id().equals(EntitySurfaceProfileRegistry.UNIVERSAL_ID)
                || resolved.profile().normalMapFor(drawTexture) != null) {
            return null;
        }
        return drawTexture;
    }

    private static boolean isDynamicSlotTexture(@Nullable Identifier id) {
        return id != null && "lumenfx".equals(id.getNamespace()) && id.getPath().startsWith("dynamic_surface/");
    }

    /**
     * A shared atlas has no per-draw sprite crop in this adapter. Returning its original ID avoids
     * allocating or binding an entity-specific full-atlas copy; sprite-aware PBR needs local UV and
     * material data from the queued model draw before it can be safely enabled.
     */
    private static boolean isSharedAtlasTexture(@Nullable Identifier id) {
        return id != null && id.getPath().startsWith("textures/atlas/");
    }

    /**
     * Resolves the skin texture {@link Identifier} for first-person player hand rendering.
     */
    public static Identifier resolvePlayerHandTexture(Entity avatar, Identifier originalSkinTexture) {
        if (avatar == null || !isEnabled() || IrisSurfaceCompat.isRenderingShadowPass()) {
            return originalSkinTexture;
        }
        Identifier entityTypeId = BuiltInRegistries.ENTITY_TYPE.getKey(avatar.getType());
        String playerName = avatar instanceof Player p ? p.getGameProfile().name() : null;
        return resolveForEntity(avatar.getId(), entityTypeId, avatar.getUUID(), playerName, originalSkinTexture, 0.0);
    }

    private static Identifier resolveForEntity(
            int entityId,
            @Nullable Identifier entityTypeId,
            @Nullable UUID uuid,
            @Nullable String playerName,
            Identifier originalTexture,
            double distanceToCameraSq) {
        Identifier materialBase = ModelTextures.base(entityId, uuid, null, originalTexture, frameCounter);
        if (materialBase == null) return originalTexture;
        ResolvedProfile resolved = EntitySurfaceProfileRegistry.resolve(entityTypeId, materialBase, playerName, uuid);
        if (resolved == null) {
            return originalTexture;
        }
        ObservationKey observationKey = new ObservationKey(entityId, materialBase);
        ObservedEntity obs = OBSERVED.get(observationKey);
        if (obs == null) {
            obs = new ObservedEntity(observationKey, entityTypeId, playerName, distanceToCameraSq, frameCounter);
            OBSERVED.put(observationKey, obs);
        } else {
            obs.entityTypeId = entityTypeId;
            obs.playerName = playerName;
            obs.baseTexture = materialBase;
            obs.distanceToCameraSq = distanceToCameraSq;
            obs.lastSeenFrame = frameCounter;
        }

        obs.directSource = true;
        obs.universalWithoutNormal = resolved.profile().id().equals(EntitySurfaceProfileRegistry.UNIVERSAL_ID)
                && resolved.profile().normalMapFor(materialBase) == null;
        DynamicSurfaceSlot slot = ENTITY_SLOTS.get(observationKey);
        if (slot != null && slot.hasRenderedContent()
                && slot.matchesBinding(resolved.profile().id(), materialBase, EntitySurfaceProfileRegistry.generation())) {
            slot.touch(frameCounter);
            return slot.slotId();
        }
        return originalTexture;
    }

    public static void onResourceReload() {
        boolean hasProfiles = EntitySurfaceProfileRegistry.hasAnyProfiles();
        if (hasProfiles) {
            IrisSurfaceCompat.ensureRegistered();
        }
        if (RenderSystem.isOnRenderThread()) {
            NativeModelSurfaceNormals.clear();
            RuntimeFlowMapRegistry.syncGpuTextures();
            WorldSurfaceOverlayRuntime.clearEntityObservations();
            COMPOSITOR.onResourceReload();
            invalidateAllSlots();
            if (hasProfiles && IrisSurfaceCompat.isIrisPresent()) {
                COMPOSITOR.ensureInitialized();
            }
        }
    }

    public static void onLevelUnload() {
        NativeModelSurfaceNormals.clear();
        OBSERVED.clear();
        SORTED_OBSERVED.clear();
        RENDER_BINDINGS.clear();
        GPU_RENDER_BINDINGS.clear();
        SPRITE_RENDER_BINDINGS.clear();
        WorldSurfaceOverlayRuntime.clearWorld();
        if (RenderSystem.isOnRenderThread()) {
            for (int i = 0; i < POOL.length; i++) {
                if (POOL[i] != null) {
                    POOL[i].unbindOwner();
                }
            }
            ENTITY_SLOTS.clear();
            BUCKET_SLOTS.clear();
        }
    }

    public static void shutdown() {
        NativePbrRuntime.close();
        NativeModelSurfaceNormals.clear();
        OBSERVED.clear();
        SORTED_OBSERVED.clear();
        RENDER_BINDINGS.clear();
        GPU_RENDER_BINDINGS.clear();
        SPRITE_RENDER_BINDINGS.clear();
        ENTITY_SLOTS.clear();
        BUCKET_SLOTS.clear();
        WorldSurfaceOverlayRuntime.clearWorld();
        for (int i = 0; i < POOL.length; i++) {
            if (POOL[i] != null) {
                POOL[i].close();
                POOL[i] = null;
            }
        }
        RuntimeFlowMapRegistry.shutdown();
        COMPOSITOR.close();
    }

    public static int activeSlotCount() {
        return ENTITY_SLOTS.size();
    }

    public static int observedEntityCount() {
        return OBSERVED.size();
    }

    public static int lastCompositeCount() {
        return lastCompositeCount;
    }

    public static boolean dumpSlot(int slotIndex, Path outDir) throws IOException {
        if (slotIndex < 0 || slotIndex >= POOL.length || POOL[slotIndex] == null) {
            return false;
        }
        return COMPOSITOR.dumpSlotToDirectory(POOL[slotIndex], outDir);
    }

    public static List<String> describeActiveSlots() {
        List<String> lines = new ArrayList<>();
        NATIVE_CROWD.describe(lines);
        for (int i = 0; i < POOL.length; i++) {
            DynamicSurfaceSlot slot = POOL[i];
            if (slot != null && slot.ownerEntityId() >= 0) {
                lines.add(String.format("slot_%d -> entity#%d (%dx%d, rendered=%s, gl=%d/%d/%d)",
                        slot.index(), slot.ownerEntityId(), slot.width(), slot.height(),
                        slot.hasRenderedContent(), slot.albedoGlId(), slot.normalGlId(), slot.specularGlId()));
            }
        }
        return lines;
    }

    private static @Nullable DynamicSurfaceSlot allocateNativeSlot() {
        DynamicSurfaceSlot slot = allocateFreeOrLruSlot();
        if (slot != null) {
            detachSlotPreviousOwner(slot);
            slot.unbindOwner();
        }
        return slot;
    }

    private static @Nullable DynamicSurfaceSlot acquireOrReuseDedicatedSlot(
            ObservationKey key, EntitySurfaceProfile profile, int profileGeneration) {
        int entityId = key.entityId();
        Identifier baseTexture = key.baseTexture();
        DynamicSurfaceSlot existing = ENTITY_SLOTS.get(key);
        if (existing != null && !(existing.ownerKey() instanceof StateBucketKey) && existing.ownerEntityId() == entityId) {
            existing.bindOwner(entityId, key, profile.id(), baseTexture, profileGeneration, frameCounter);
            return existing;
        }
        DynamicSurfaceSlot slot = allocateFreeOrLruSlot();
        if (slot == null) {
            return null;
        }
        detachSlotPreviousOwner(slot);
        slot.bindOwner(entityId, key, profile.id(), baseTexture, profileGeneration, frameCounter);
        ENTITY_SLOTS.put(key, slot);
        return slot;
    }

    private static @Nullable DynamicSurfaceSlot acquireOrReuseBucketSlot(
            ObservationKey observationKey, StateBucketKey key, EntitySurfaceProfile profile, int profileGeneration) {
        int entityId = observationKey.entityId();
        Identifier baseTexture = observationKey.baseTexture();
        DynamicSurfaceSlot existingEntitySlot = ENTITY_SLOTS.get(observationKey);
        if (existingEntitySlot != null && !(existingEntitySlot.ownerKey() instanceof StateBucketKey)
                && existingEntitySlot.ownerEntityId() == entityId) {
            // Release old dedicated slot back to pool when transitioning into a shared crowd bucket
            ENTITY_SLOTS.remove(observationKey, existingEntitySlot);
            existingEntitySlot.unbindOwner();
        }
        DynamicSurfaceSlot bucketSlot = BUCKET_SLOTS.get(key);
        if (bucketSlot != null) {
            bucketSlot.bindOwner(-2, key, profile.id(), baseTexture, profileGeneration, frameCounter);
            ENTITY_SLOTS.put(observationKey, bucketSlot);
            return bucketSlot;
        }
        DynamicSurfaceSlot slot = allocateFreeOrLruSlot();
        if (slot == null) {
            return null;
        }
        detachSlotPreviousOwner(slot);
        slot.bindOwner(-2, key, profile.id(), baseTexture, profileGeneration, frameCounter);
        BUCKET_SLOTS.put(key, slot);
        ENTITY_SLOTS.put(observationKey, slot);
        return slot;
    }

    private static @Nullable DynamicSurfaceSlot allocateFreeOrLruSlot() {
        for (int i = 0; i < POOL.length; i++) {
            if (POOL[i] == null) {
                POOL[i] = new DynamicSurfaceSlot(i);
            }
            if (POOL[i].ownerEntityId() == -1) {
                return POOL[i];
            }
        }
        // Evict least-recently-used slot, NEVER evicting a slot already touched in the current frame (prevents thrashing!)
        DynamicSurfaceSlot lru = null;
        for (DynamicSurfaceSlot candidate : POOL) {
            if (candidate != null && candidate.lastUsedFrame() < frameCounter
                    && (lru == null || candidate.lastUsedFrame() < lru.lastUsedFrame())) {
                lru = candidate;
            }
        }
        return lru;
    }

    private static void detachSlotPreviousOwner(DynamicSurfaceSlot slot) {
        if (slot.ownerKey() instanceof StateBucketKey oldKey) {
            BUCKET_SLOTS.remove(oldKey, slot);
        }
        if (slot.ownerEntityId() != -1) {
            ENTITY_SLOTS.values().removeIf(mapped -> mapped == slot);
        }
    }

    private static void releaseEntitySlot(ObservationKey key) {
        DynamicSurfaceSlot slot = ENTITY_SLOTS.remove(key);
        if (slot != null && !(slot.ownerKey() instanceof StateBucketKey) && slot.ownerEntityId() == key.entityId()) {
            slot.unbindOwner();
        }
    }

    private static void invalidateAllSlots() {
        for (DynamicSurfaceSlot slot : POOL) {
            if (slot != null && slot.ownerEntityId() != -1) {
                slot.unbindOwner();
            }
        }
        ENTITY_SLOTS.clear();
        BUCKET_SLOTS.clear();
    }

    private record StateBucketKey(
            Identifier profileId,
            Identifier baseTexture,
            @Nullable Identifier generatedNormal,
            int styleOrdinal,
            int wetQ,
            int rainQ,
            int dropQ,
            int soakQ,
            int submQ,
            int sheenQ,
            int frostQ) { }

    private record ObservationKey(int entityId, Identifier baseTexture) { }

    private static final class ObservedEntity {
        final ObservationKey key;
        final int entityId;
        boolean directSource;
        boolean universalWithoutNormal;
        boolean spriteSource;
        @Nullable Identifier entityTypeId;
        @Nullable String playerName;
        Identifier baseTexture;
        double distanceToCameraSq;
        long lastSeenFrame;
        @Nullable Entity cachedEntity;

        ObservedEntity(
                ObservationKey key,
                @Nullable Identifier entityTypeId,
                @Nullable String playerName,
                double distanceToCameraSq,
                long lastSeenFrame) {
            this.key = key;
            this.entityId = key.entityId();
            this.entityTypeId = entityTypeId;
            this.playerName = playerName;
            this.baseTexture = key.baseTexture();
            this.distanceToCameraSq = distanceToCameraSq;
            this.lastSeenFrame = lastSeenFrame;
        }
    }
}
