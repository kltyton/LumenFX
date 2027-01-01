package com.kltyton.lumenfx.client.surface;

import com.kltyton.lumenfx.client.compat.interop.ModelTextures;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrBindings;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrCrowd;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrRuntime;
import com.kltyton.lumenfx.api.client.surface.DropletStyle;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceLayer;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceState;
import com.kltyton.lumenfx.api.client.surface.SurfaceBlockMergeConfig;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceCompositor;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceSlot;
import com.kltyton.lumenfx.client.surface.flow.RuntimeFlowMapRegistry;
import com.kltyton.lumenfx.client.surface.merge.EntityConnectedSurfaceBaker.BakedNormalMap;
import com.kltyton.lumenfx.client.surface.policy.EntitySurfacePolicy;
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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Entity-only coordinator for legacy direct-render and OpenGL targets. */
public class LegacyEntitySurfaceCoordinator {
    public static final int MAX_POOL_SLOTS = 96;
    private static final int DEDICATED_HERO_SLOT_LIMIT = 12;
    private static final double DEDICATED_HERO_DIST_SQ = 10.0 * 10.0;
    private static final long STALE_OBSERVED_FRAMES = 30L;
    private static final DynamicSurfaceCompositor COMPOSITOR = new DynamicSurfaceCompositor();
    private static final DynamicSurfaceSlot[] POOL = new DynamicSurfaceSlot[MAX_POOL_SLOTS];
    private static final Map<ObservationKey, DynamicSurfaceSlot> ENTITY_SLOTS = new HashMap<>();
    private static final NativePbrCrowd<ObservationKey> NATIVE_CROWD = new NativePbrCrowd<>(POOL, ENTITY_SLOTS);
    private static final Map<ObservationKey, ObservedEntity> OBSERVED = new HashMap<>();
    private static final Map<ObservationKey, DynamicSurfaceRenderBinding> SPRITE_RENDER_BINDINGS = new HashMap<>();
    private static final Int2ObjectOpenHashMap<DynamicSurfaceRenderBinding> RENDER_BINDINGS = new Int2ObjectOpenHashMap<>();
    private static final EntitySurfaceLayer.UniformSink REUSABLE_SINK = new EntitySurfaceLayer.UniformSink();
    private static final List<ObservedEntity> SORTED_OBSERVED = new ArrayList<>(64);
    private static long frameCounter;
    private static long lastPolicyRevision = -1;
    private static int lastCompositeCount;

    static {
        SurfaceApiRuntime.registerLayer(WetnessRaindropsLayer.INSTANCE);
        SurfaceApiRuntime.installBackend(new SurfaceApiRuntime.Backend() {
            @Override public boolean isActive() { return LegacyEntitySurfaceCoordinator.isEnabled(); }
            @Override public void registerBakedNormal(Identifier mapId, BakedNormalMap baked) {
                RuntimeFlowMapRegistry.registerApiBakedNormal(mapId, baked);
            }
        });
    }

    protected LegacyEntitySurfaceCoordinator() { }

    public static void registerLayer(EntitySurfaceLayer layer) { SurfaceApiRuntime.registerLayer(Objects.requireNonNull(layer)); }
    public static void unregisterLayer(Identifier id) { SurfaceApiRuntime.unregisterLayer(id); }
    public static void setGlobalDropletStyleOverride(@Nullable DropletStyle style) { SurfaceApiRuntime.setDropletStyleOverride(style); }
    public static @Nullable DropletStyle globalDropletStyleOverride() { return SurfaceApiRuntime.dropletStyleOverride(); }
    public static void setBlockMergeOverride(@Nullable Identifier id, @Nullable SurfaceBlockMergeConfig config) {
        SurfaceApiRuntime.setBlockMergeOverride(id, config);
    }
    public static @Nullable SurfaceBlockMergeConfig getBlockMergeOverride(@Nullable Identifier id) {
        return SurfaceApiRuntime.blockMergeOverride(id);
    }
    public static SurfaceBlockMergeConfig resolveEffectiveBlockMerge(EntitySurfaceProfile profile) {
        return SurfaceApiRuntime.resolveBlockMerge(profile);
    }
    public static boolean isEnabled() {
        return EntitySurfaceProfileRegistry.hasAnyProfiles() && (NativePbrRuntime.entities() || IrisSurfaceCompat.isShaderPackInUse());
    }
    public static boolean isPerFragmentModeActive() { return IrisSurfaceCompat.hasPerFragmentIrisPrograms(); }
    public static boolean hasRenderBindings() { return !RENDER_BINDINGS.isEmpty() || !SPRITE_RENDER_BINDINGS.isEmpty(); }
    public static @Nullable DynamicSurfaceRenderBinding lookupRenderBinding(int albedoGlId) {
        return albedoGlId > 0 ? RENDER_BINDINGS.get(albedoGlId) : null;
    }
    public static @Nullable DynamicSurfaceRenderBinding lookupSpriteRenderBinding(int entityId, Identifier baseTexture) {
        return entityId >= 0 && baseTexture != null ? SPRITE_RENDER_BINDINGS.get(new ObservationKey(entityId, baseTexture)) : null;
    }

    public static void onClientTick(Minecraft minecraft) {
        WorldSurfaceOverlayRuntime.tick(minecraft, WorldSurfaceOverlayRuntime.hasOverlays() && isEnabled());
    }

    public static void onFrameStart() {
        NativePbrRuntime.beginFrame();
        NATIVE_CROWD.beginFrame();
        frameCounter++;
        lastCompositeCount = 0;
        RENDER_BINDINGS.clear();
        SPRITE_RENDER_BINDINGS.clear();
        long policyRevision = EntitySurfacePolicy.instance().revision();
        if (policyRevision != lastPolicyRevision) {
            lastPolicyRevision = policyRevision;
            WorldSurfaceOverlayRuntime.clearEntityObservations();
            OBSERVED.clear();
            invalidateSlots();
        }
        if (!isEnabled()) {
            WorldSurfaceOverlayRuntime.clearEntityObservations();
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft == null || minecraft.level == null || OBSERVED.isEmpty()) return;
        if (!NativePbrRuntime.entities()) {
            IrisSurfaceCompat.ensureRegistered();
            IrisSurfaceCompat.beginFrame(frameCounter);
        }
        ClientLevel level = minecraft.level;
        float partialTick = SurfaceClientTiming.partialTick(minecraft);
        int generation = EntitySurfaceProfileRegistry.generation();
        boolean batchOpen = false;
        SORTED_OBSERVED.clear();
        var iterator = OBSERVED.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            ObservedEntity observed = entry.getValue();
            if (observed == null || frameCounter - observed.lastSeenFrame > STALE_OBSERVED_FRAMES) {
                iterator.remove();
                releaseSlot(entry.getKey());
                continue;
            }
            Entity entity = level.getEntity(observed.key.entityId());
            if (entity == null || entity.isRemoved()) {
                iterator.remove();
                releaseSlot(entry.getKey());
                continue;
            }
            observed.entity = entity;
            SORTED_OBSERVED.add(observed);
        }
        SORTED_OBSERVED.sort(Comparator.comparingDouble(value -> value.distanceToCameraSq));
        int dedicatedCount = 0;
        try {
            for (ObservedEntity observed : SORTED_OBSERVED) {
                Entity entity = observed.entity;
                if (entity == null) continue;
                ResolvedProfile resolved = EntitySurfaceProfileRegistry.resolve(observed.entityTypeId,
                        observed.key.baseTexture(), observed.playerName, entity.getUUID());
                if (resolved == null) {
                    releaseSlot(observed.key);
                    continue;
                }
                EntitySurfaceProfile profile = resolved.profile();
                EntitySurfaceState state = EntitySurfaceStateEvaluator.evaluate(entity, partialTick, observed.distanceToCameraSq);
                WorldSurfaceOverlayRuntime.observeEntitySurface(level, entity, profile, state);
                REUSABLE_SINK.reset();
                boolean dynamicLayer = false;
                for (EntitySurfaceLayer layer : SurfaceApiRuntime.layers()) {
                    if (layer.isActive(profile, state)) {
                        layer.populateUniforms(profile, state, REUSABLE_SINK);
                        dynamicLayer = true;
                    }
                }
                boolean universalDryOriginal = profile.id().equals(EntitySurfaceProfileRegistry.UNIVERSAL_ID)
                        && !(NativePbrRuntime.entities() && profile.nativeLabPbrMaps().containsKey(observed.key.baseTexture()));
                if (!dynamicLayer && (universalDryOriginal || !profile.hasStaticPbrOverride())) {
                    releaseSlot(observed.key);
                    continue;
                }
                DropletStyle style = SurfaceApiRuntime.dropletStyleOverride() != null
                        ? SurfaceApiRuntime.dropletStyleOverride() : profile.dropletStyle();
                boolean dedicated = !isPerFragmentModeActive() || state.soakedHeight() > 0.01f
                        && state.soakedHeight() < 0.96f || SORTED_OBSERVED.size() <= DEDICATED_HERO_SLOT_LIMIT
                        || observed.distanceToCameraSq < DEDICATED_HERO_DIST_SQ
                        && dedicatedCount < DEDICATED_HERO_SLOT_LIMIT;
                if (dedicated) dedicatedCount++;
                SurfaceBlockMergeConfig merge = resolveEffectiveBlockMerge(profile);
                Identifier normalSource = profile.normalMapFor(observed.key.baseTexture(), merge);
                if (normalSource == null) normalSource = resolved.vibrantNormalTexture();
                DynamicSurfaceSlot slot;
                if (NativePbrRuntime.entities() && !dynamicLayer && SORTED_OBSERVED.size() > DEDICATED_HERO_SLOT_LIMIT) {
                    DynamicSurfaceSlot previous = ENTITY_SLOTS.get(observed.key);
                    if (previous != null && !NativePbrCrowd.shared(previous)) releaseSlot(observed.key);
                    slot = NATIVE_CROWD.prepare(observed.key, profile.id(), observed.key.baseTexture(), normalSource,
                            style.ordinal(), generation, frameCounter, LegacyEntitySurfaceCoordinator::allocateSlot);
                } else {
                    slot = acquireSlot(observed, profile, generation);
                }
                if (slot == null) continue;
                slot.setNormalSource(normalSource);
                if (isPerFragmentModeActive()) {
                    if (!slot.hasCachedMaps()) {
                        Identifier albedoId = profile.albedoOverride() != null ? profile.albedoOverride() : observed.key.baseTexture();
                        DynamicSurfaceCompositor.TexRef albedo = DynamicSurfaceCompositor.resolveTexture(albedoId);
                        int width = albedo.width() > 0 ? albedo.width() : 64;
                        int height = albedo.height() > 0 ? albedo.height() : 64;
                        int zones = DynamicSurfaceCompositor.resolveTexture(profile.surfaceZonesMap()).glId();
                        int spec = DynamicSurfaceCompositor.resolveTexture(profile.specularMapFor(observed.key.baseTexture())).glId();
                        int normal = DynamicSurfaceCompositor.resolveTexture(slot.normalSource()).glId();
                        int flow = DynamicSurfaceCompositor.resolveTexture(profile.flowMap()).glId();
                        slot.cacheResolvedMaps(width, height, zones, spec, normal, flow);
                    }
                    slot.ensureAllocated(slot.cachedNativeW(), slot.cachedNativeH(), profile.crispPixelAlbedo());
                    if (!slot.hasRenderedContent()) {
                        if (!batchOpen) {
                            batchOpen = COMPOSITOR.beginBatch();
                            if (!batchOpen) break;
                        }
                        if (COMPOSITOR.compositeNativePassthrough(slot, resolved, observed.key.baseTexture())) {
                            slot.markRendered(0, 0, 0, 0, 0, 0, style.ordinal(), frameCounter);
                            lastCompositeCount++;
                        }
                    }
                    int albedoGl = slot.hasRenderedContent() ? slot.albedoGlId() : 0;
                    if (albedoGl > 0) updateBinding(slot, observed, entity, profile, state, style,
                            merge, dedicated, partialTick, albedoGl);
                    if (!NativePbrRuntime.entities()) slot.ensureIrisPrimedOnce();
                    continue;
                }
                int resolution = profile.resolution();
                slot.ensureAllocated(resolution, resolution, profile.crispPixelAlbedo());
                if (NativePbrRuntime.entities()) NativePbrBindings.register(slot);
                if (!NativePbrRuntime.entities()) slot.ensureIrisPrimedOnce();
                boolean continuous = dynamicLayer && state.requiresContinuousAnimation();
                if (!slot.needsComposite(REUSABLE_SINK.wetness, REUSABLE_SINK.rainExposure, REUSABLE_SINK.submersion,
                        REUSABLE_SINK.dropletActivity, REUSABLE_SINK.sheenBoost, REUSABLE_SINK.frostLevel,
                        style.ordinal(), continuous, observed.distanceToCameraSq, frameCounter)) continue;
                if (!batchOpen) {
                    batchOpen = COMPOSITOR.beginBatch();
                    if (!batchOpen) break;
                }
                if (COMPOSITOR.compositeSlot(slot, resolved, observed.key.baseTexture(), state, REUSABLE_SINK, style)) {
                    slot.markRendered(REUSABLE_SINK.wetness, REUSABLE_SINK.rainExposure, REUSABLE_SINK.submersion,
                            REUSABLE_SINK.dropletActivity, REUSABLE_SINK.sheenBoost, REUSABLE_SINK.frostLevel,
                            style.ordinal(), frameCounter);
                    if (!NativePbrRuntime.entities()) slot.ensureIrisPrimedOnce();
                    lastCompositeCount++;
                }
            }
        } finally {
            if (batchOpen) COMPOSITOR.endBatch();
        }
    }

    private static void updateBinding(DynamicSurfaceSlot slot, ObservedEntity observed, Entity entity,
            EntitySurfaceProfile profile, EntitySurfaceState state, DropletStyle style, SurfaceBlockMergeConfig merge,
            boolean dedicated, float partialTick, int albedoGl) {
        DynamicSurfaceRenderBinding binding = slot.reusableBinding();
        var position = dedicated ? entity.getPosition(partialTick) : Vec3.ZERO;
        float height = dedicated ? Math.max(entity.getBbHeight(), 0.25f) : 1.8f;
        float yaw = dedicated ? (entity instanceof LivingEntity living
                ? Mth.rotLerp(partialTick, living.yBodyRotO, living.yBodyRot)
                : entity.getViewYRot(partialTick)) : 0;
        binding.update(entity.getId(), albedoGl, profile, REUSABLE_SINK.wetness, REUSABLE_SINK.rainExposure,
                REUSABLE_SINK.submersion, REUSABLE_SINK.dropletActivity, REUSABLE_SINK.sheenBoost,
                REUSABLE_SINK.frostLevel, state.timeSeconds(), dedicated ? state.entitySeed() : 0.37f,
                state.soakedHeight(), state.rainWetness(), style, slot.cachedZonesGl(), slot.cachedSpecGl(),
                slot.cachedNormGl(), slot.cachedFlowGl(), position.x, position.y, position.z, height, yaw * (float) (Math.PI / 180.0), dedicated,
                merge.enabled(), merge.continuousDropletsAndWeave(), merge.smoothConnectedNormals(),
                merge.worldSurfaceScale(), profile.supportsNativeDryPassthrough(observed.key.baseTexture()), false);
        if (observed.spriteSource) SPRITE_RENDER_BINDINGS.put(observed.key, binding);
        else RENDER_BINDINGS.put(albedoGl, binding);
    }

    public static Identifier resolveTextureForEntity(Entity entity, Identifier originalTexture) {
        if (entity == null || originalTexture == null || !isEnabled() || IrisSurfaceCompat.isRenderingShadowPass()
                || isDynamicSlotTexture(originalTexture) || isSharedAtlasTexture(originalTexture)) return originalTexture;
        Identifier typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        String playerName = entity instanceof Player player ? player.getGameProfile().name() : null;
        Minecraft minecraft = Minecraft.getInstance();
        double distance = minecraft != null && minecraft.player != null ? entity.distanceToSqr(minecraft.player) : 0;
        return resolveForEntity(entity.getId(), typeId, entity.getUUID(), playerName, originalTexture, distance, entity);
    }

    public static Identifier resolveForEntity(int entityId, @Nullable Identifier typeId, @Nullable UUID uuid, @Nullable String playerName,
            Identifier originalTexture, double distance, @Nullable Entity entity) {
        if (entityId < 0 || originalTexture == null || !isEnabled() || IrisSurfaceCompat.isRenderingShadowPass()
                || isDynamicSlotTexture(originalTexture) || isSharedAtlasTexture(originalTexture)) return originalTexture;
        Identifier materialBase = ModelTextures.base(entityId, uuid, entity, originalTexture, frameCounter);
        if (materialBase == null) return originalTexture;
        ObservationKey key = new ObservationKey(entityId, materialBase);
        ObservedEntity observed = OBSERVED.get(key);
        if (observed == null) {
            observed = new ObservedEntity(key, typeId, uuid, playerName, distance, frameCounter);
            OBSERVED.put(key, observed);
        } else {
            observed.entityTypeId = typeId;
            observed.uuid = uuid;
            observed.playerName = playerName;
            observed.distanceToCameraSq = distance;
            observed.lastSeenFrame = frameCounter;
            observed.entity = entity;
        }
        ResolvedProfile resolved = EntitySurfaceProfileRegistry.resolve(typeId, materialBase, playerName, uuid);
        if (resolved == null) return originalTexture;
        DynamicSurfaceSlot slot = ENTITY_SLOTS.get(key);
        if (slot != null && slot.hasRenderedContent()
                && slot.matchesBinding(resolved.profile().id(), materialBase, EntitySurfaceProfileRegistry.generation())) {
            slot.touch(frameCounter);
            return slot.slotId();
        }
        return originalTexture;
    }

    public static @Nullable ResolvedProfile resolveSpriteProfile(int entityId, @Nullable Identifier typeId, @Nullable UUID uuid,
            @Nullable String playerName, Identifier baseTexture) {
        if (entityId < 0 || typeId == null || uuid == null || baseTexture == null || !isEnabled()
                || IrisSurfaceCompat.isRenderingShadowPass()) return null;
        return EntitySurfaceProfileRegistry.resolve(typeId, baseTexture, playerName, uuid);
    }

    public static boolean observeSprite(int entityId, @Nullable Identifier typeId, @Nullable UUID uuid, @Nullable String playerName,
            double distance, Identifier baseTexture) {
        if (!isPerFragmentModeActive() || resolveSpriteProfile(entityId, typeId, uuid, playerName, baseTexture) == null) return false;
        ObservationKey key = new ObservationKey(entityId, baseTexture);
        ObservedEntity observed = OBSERVED.get(key);
        if (observed == null) {
            observed = new ObservedEntity(key, typeId, uuid, playerName, distance, frameCounter);
            OBSERVED.put(key, observed);
        } else {
            observed.entityTypeId = typeId;
            observed.uuid = uuid;
            observed.playerName = playerName;
            observed.distanceToCameraSq = distance;
            observed.lastSeenFrame = frameCounter;
        }
        observed.spriteSource = true;
        return SPRITE_RENDER_BINDINGS.containsKey(key);
    }

    public static @Nullable Identifier universalModelBase(Entity entity, Identifier drawTexture) {
        if (entity == null || drawTexture == null || !EntitySurfacePolicy.instance().mayGenerateFallback()
                || isSharedAtlasTexture(drawTexture) || !isPerFragmentModeActive()) return null;
        Identifier baseTexture = drawTexture;
        if (isDynamicSlotTexture(drawTexture)) {
            DynamicSurfaceSlot boundSlot = null;
            for (DynamicSurfaceSlot slot : POOL) {
                if (slot != null && slot.slotId().equals(drawTexture)
                        && slot.ownerEntityId() == entity.getId() && slot.hasRenderedContent()) {
                    boundSlot = slot;
                    break;
                }
            }
            if (boundSlot == null || boundSlot.boundBaseTexture() == null
                    || ENTITY_SLOTS.get(new ObservationKey(entity.getId(), boundSlot.boundBaseTexture())) != boundSlot) {
                return null;
            }
            baseTexture = boundSlot.boundBaseTexture();
        }
        Identifier typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
        String playerName = entity instanceof Player player ? player.getGameProfile().name() : null;
        ResolvedProfile resolved = EntitySurfaceProfileRegistry.resolve(typeId, baseTexture, playerName, entity.getUUID());
        return resolved != null && resolved.profile().id().equals(EntitySurfaceProfileRegistry.UNIVERSAL_ID)
                && resolved.profile().normalMapFor(baseTexture) == null ? baseTexture : null;
    }
    public static @Nullable Identifier universalModelBase(int entityId, Identifier drawTexture) {
        if (entityId < 0 || drawTexture == null || !EntitySurfacePolicy.instance().mayGenerateFallback()
                || isSharedAtlasTexture(drawTexture) || !isPerFragmentModeActive()) return null;
        ObservedEntity observed = OBSERVED.get(new ObservationKey(entityId, drawTexture));
        if (observed == null) return null;
        ResolvedProfile resolved = EntitySurfaceProfileRegistry.resolve(observed.entityTypeId, drawTexture,
                observed.playerName, observed.uuid);
        return resolved != null && resolved.profile().id().equals(EntitySurfaceProfileRegistry.UNIVERSAL_ID)
                && resolved.profile().normalMapFor(drawTexture) == null ? drawTexture : null;
    }

    public static void onResourceReload() {
        if (!RenderSystem.isOnRenderThread()) {
            Minecraft.getInstance().execute(LegacyEntitySurfaceCoordinator::onResourceReload);
            return;
        }
        RuntimeFlowMapRegistry.syncGpuTextures();
        invalidateSlots();
        OBSERVED.clear();
        WorldSurfaceOverlayRuntime.clearEntityObservations();
        COMPOSITOR.onResourceReload();
    }
    public static void onLevelUnload() {
        OBSERVED.clear();
        invalidateSlots();
        WorldSurfaceOverlayRuntime.clearWorld();
    }
    public static void shutdown() {
        NativePbrRuntime.close();
        onLevelUnload();
        COMPOSITOR.close();
    }
    public static int activeSlotCount() { int count = 0; for (DynamicSurfaceSlot slot : POOL) if (slot != null && slot.hasRenderedContent()) count++; return count; }
    public static int observedEntityCount() { return OBSERVED.size(); }
    public static int lastCompositeCount() { return lastCompositeCount; }
    public static List<String> describeActiveSlots() {
        List<String> lines = new ArrayList<>();
        NATIVE_CROWD.describe(lines);
        for (DynamicSurfaceSlot slot : POOL) {
            if (slot != null && slot.ownerEntityId() >= 0) {
                lines.add(String.format("slot_%d -> entity#%d (%dx%d, rendered=%s, gl=%d/%d/%d, texture=%s)",
                        slot.index(), slot.ownerEntityId(), slot.width(), slot.height(), slot.hasRenderedContent(),
                        slot.albedoGlId(), slot.normalGlId(), slot.specularGlId(), slot.boundBaseTexture()));
            }
        }
        return lines;
    }
    public static boolean dumpSlot(int index, Path outDir) throws IOException {
        if (index < 0 || index >= POOL.length || POOL[index] == null || !POOL[index].hasRenderedContent()) return false;
        return COMPOSITOR.dumpSlotToDirectory(POOL[index], outDir);
    }

    private static DynamicSurfaceSlot acquireSlot(ObservedEntity observed, EntitySurfaceProfile profile, int generation) {
        ObservationKey key = observed.key;
        DynamicSurfaceSlot slot = ENTITY_SLOTS.get(key);
        if (slot != null && slot.ownerEntityId() == key.entityId() && slot.matchesBinding(profile.id(), key.baseTexture(), generation)) {
            slot.touch(frameCounter);
            return slot;
        }
        if (slot != null) releaseSlot(key);
        slot = allocateSlot();
        if (slot == null) return null;
        slot.bindOwner(key.entityId(), key, profile.id(), key.baseTexture(), generation, frameCounter);
        ENTITY_SLOTS.put(key, slot);
        return slot;
    }

    private static @Nullable DynamicSurfaceSlot allocateSlot() {
        DynamicSurfaceSlot oldest = null;
        for (int i = 0; i < POOL.length; i++) {
            if (POOL[i] == null) POOL[i] = new DynamicSurfaceSlot(i);
            DynamicSurfaceSlot candidate = POOL[i];
            if (candidate.ownerEntityId() == -1) return candidate;
            if (candidate.lastUsedFrame() < frameCounter
                    && (oldest == null || candidate.lastUsedFrame() < oldest.lastUsedFrame())) oldest = candidate;
        }
        if (oldest == null) return null;
        DynamicSurfaceSlot evicted = oldest;
        if (evicted.ownerKey() instanceof ObservationKey oldKey) ENTITY_SLOTS.remove(oldKey, evicted);
        else ENTITY_SLOTS.values().removeIf(value -> value == evicted);
        evicted.unbindOwner();
        return evicted;
    }

    private static void releaseSlot(ObservationKey key) {
        DynamicSurfaceSlot slot = ENTITY_SLOTS.remove(key);
        if (slot != null && !NativePbrCrowd.shared(slot)) slot.unbindOwner();
    }
    private static void invalidateSlots() {
        for (DynamicSurfaceSlot slot : POOL) if (slot != null) slot.unbindOwner();
        ENTITY_SLOTS.clear();
    }
    private static boolean isDynamicSlotTexture(Identifier id) {
        return "lumenfx".equals(id.getNamespace()) && id.getPath().startsWith("dynamic_surface/");
    }
    private static boolean isSharedAtlasTexture(Identifier id) { return id.getPath().startsWith("textures/atlas/"); }

    private record ObservationKey(int entityId, Identifier baseTexture) { }
    private static final class ObservedEntity {
        final ObservationKey key;
        @Nullable Identifier entityTypeId;
        @Nullable UUID uuid;
        @Nullable String playerName;
        double distanceToCameraSq;
        long lastSeenFrame;
        @Nullable Entity entity;
        boolean spriteSource;
        ObservedEntity(ObservationKey key, @Nullable Identifier entityTypeId, @Nullable UUID uuid, @Nullable String playerName,
                double distance, long frame) {
            this.key = key; this.entityTypeId = entityTypeId; this.uuid = uuid; this.playerName = playerName;
            this.distanceToCameraSq = distance; this.lastSeenFrame = frame;
        }
    }
}
