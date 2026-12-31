package com.kltyton.lumenfx.client.surface.profile;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrRuntime;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantTextureSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReferenceArray;
import com.kltyton.lumenfx.client.surface.policy.EntitySurfacePolicy;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Runtime registry of opt-in {@link EntitySurfaceProfile} instances sourced from resource packs
 * and programmatic mod registrations.
 */
public final class EntitySurfaceProfileRegistry {
    /** Resolved profile together with any optional parsed Vibrant texture set. */
    public record ResolvedProfile(
            EntitySurfaceProfile profile,
            @Nullable VibrantTextureSet vibrantTextureSet,
            @Nullable Identifier vibrantMerTexture,
            @Nullable Identifier vibrantNormalTexture,
            @Nullable Identifier vibrantHeightTexture
    ) { }

    private static final Comparator<ResolvedProfile> BY_PRIORITY_DESC =
            Comparator.comparingInt((ResolvedProfile rp) -> rp.profile().priority()).reversed()
                    .thenComparing(rp -> rp.profile().id().toString());

    private static final Map<Identifier, ResolvedProfile> RESOURCE_PROFILES = new LinkedHashMap<>();
    private static final Map<Identifier, ResolvedProfile> PROGRAMMATIC_PROFILES = new LinkedHashMap<>();
    public static final Identifier UNIVERSAL_ID = Identifier.parse("lumenfx:universal_entity_surface");
    private static volatile RegistrySnapshot snapshot = new RegistrySnapshot(List.of(), List.of(), Map.of(),
            universalProfile(Map.of()), 0, new AuthoredMatches());

    private record RegistrySnapshot(
            List<ResolvedProfile> all,
            List<ResolvedProfile> unscopedCandidates,
            Map<Identifier, List<ResolvedProfile>> candidatesByEntityType,
            ResolvedProfile universal,
            int generation,
            AuthoredMatches authoredMatches) { }

    /** A bounded cache owned by one immutable set of profiles. UUID and policy remain per draw. */
    private static final class AuthoredMatches {
        private static final int CAPACITY = 256;
        private final AtomicReferenceArray<Match> entries = new AtomicReferenceArray<>(CAPACITY);

        @Nullable ResolvedProfile find(RegistrySnapshot registry, @Nullable Identifier type,
                @Nullable Identifier texture, @Nullable String playerName) {
            int hash = 31 * (31 * Objects.hashCode(type) + Objects.hashCode(texture)) + Objects.hashCode(playerName);
            int index = (hash ^ (hash >>> 16)) & (CAPACITY - 1);
            Match cached = entries.get(index);
            if (cached != null && Objects.equals(cached.type, type) && Objects.equals(cached.texture, texture)
                    && Objects.equals(cached.playerName, playerName)) {
                return cached.result;
            }
            List<ResolvedProfile> candidates = type == null ? registry.unscopedCandidates()
                    : registry.candidatesByEntityType().getOrDefault(type, registry.unscopedCandidates());
            ResolvedProfile result = null;
            for (int i = 0; i < candidates.size(); i++) {
                ResolvedProfile candidate = candidates.get(i);
                if (candidate.profile().matches(type, texture, playerName)) {
                    result = candidate;
                    break;
                }
            }
            entries.set(index, new Match(type, texture, playerName, result));
            return result;
        }

        private record Match(@Nullable Identifier type, @Nullable Identifier texture,
                @Nullable String playerName, @Nullable ResolvedProfile result) { }
    }

    private static ResolvedProfile universalProfile(Map<Identifier, EntitySurfaceProfile.NativeLabPbrMaps> nativeMaps) {
        EntitySurfaceProfile profile = EntitySurfaceProfile.builder(UNIVERSAL_ID)
                .preferNativeLabPbr(true).nativeTextureIndex(nativeMaps)
                .entitySpacePattern(true).wetSmoothnessTarget(0.89f).maxDarkening(0.25f)
                .saturationBoost(0.06f).staticSheenScale(0.0f).build();
        return new ResolvedProfile(profile, null, null, null, null);
    }

    public static synchronized void replaceResourceProfiles(Map<Identifier, ResolvedProfile> loaded) {
        replaceResourceProfiles(loaded, snapshot.universal());
    }

    public static synchronized void replaceResourceProfiles(Map<Identifier, ResolvedProfile> loaded,
            Map<Identifier, EntitySurfaceProfile.NativeLabPbrMaps> nativeMaps) {
        replaceResourceProfiles(loaded, universalProfile(nativeMaps));
    }

    private static void replaceResourceProfiles(Map<Identifier, ResolvedProfile> loaded, ResolvedProfile universal) {
        RESOURCE_PROFILES.clear();
        RESOURCE_PROFILES.putAll(loaded);
        rebuildCacheLocked(universal);
    }

    public static synchronized void registerProgrammatic(EntitySurfaceProfile profile) {
        Objects.requireNonNull(profile, "profile");
        PROGRAMMATIC_PROFILES.put(profile.id(), new ResolvedProfile(profile, null, null, null, null));
        rebuildCacheLocked();
    }

    public static synchronized void unregisterProgrammatic(Identifier profileId) {
        if (PROGRAMMATIC_PROFILES.remove(profileId) != null) {
            rebuildCacheLocked();
        }
    }

    public static boolean hasAnyProfiles() {
        return !EntitySurfacePolicy.instance().isForcedOff()
                && (!snapshot.all().isEmpty() || EntitySurfacePolicy.instance().mayGenerateFallback()
                || (NativePbrRuntime.entities() && !snapshot.universal().profile().nativeLabPbrMaps().isEmpty()));
    }

    public static int profileCount() {
        return snapshot.all().size();
    }

    public static int generation() {
        return snapshot.generation();
    }

    public static List<ResolvedProfile> allProfiles() {
        return snapshot.all();
    }

    /**
     * Quick check used by client tick tracking to avoid computing wetness for entity types that no
     * loaded profile targets.
     */
    public static boolean mayMatchEntityType(@Nullable Identifier entityTypeId, boolean isPlayer) {
        return mayMatchEntityType(entityTypeId, isPlayer, null);
    }

    public static boolean mayMatchEntityType(@Nullable Identifier entityTypeId, boolean isPlayer, @Nullable UUID uuid) {
        if (EntitySurfacePolicy.instance().allows(entityTypeId, uuid, false)) return true;
        if (!EntitySurfacePolicy.instance().allows(entityTypeId, uuid, true)) return false;
        RegistrySnapshot current = snapshot;
        List<ResolvedProfile> list = entityTypeId == null
                ? current.unscopedCandidates()
                : current.candidatesByEntityType().getOrDefault(entityTypeId, current.unscopedCandidates());
        if (list.isEmpty()) {
            return false;
        }
        for (int i = 0; i < list.size(); i++) {
            EntitySurfaceProfile p = list.get(i).profile();
            if (isPlayer && (p.matchPlayerSkins() || p.matchCustomPlayerModels())) {
                return true;
            }
            if (entityTypeId != null && p.entityTypes().contains(entityTypeId)) {
                return true;
            }
            if ((!p.textures().isEmpty() || !p.texturePrefixes().isEmpty()) && p.entityTypes().isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Finds the highest-priority matching profile for an entity draw, or {@code null} if opt-in
     * dynamic PBR rendering is not configured for this target.
     */
    public static @Nullable ResolvedProfile resolve(
            @Nullable Identifier entityTypeId, @Nullable Identifier textureId, @Nullable String playerName) {
        return resolve(entityTypeId, textureId, playerName, null);
    }

    public static @Nullable ResolvedProfile resolve(
            @Nullable Identifier entityTypeId,
            @Nullable Identifier textureId,
            @Nullable String playerName, @Nullable UUID uuid) {
        if (!EntitySurfacePolicy.instance().allows(entityTypeId, uuid, true)) return null;
        RegistrySnapshot current = snapshot;
        if (!current.all().isEmpty()) {
            ResolvedProfile authored = current.authoredMatches().find(current, entityTypeId, textureId, playerName);
            if (authored != null) return authored;
        }
        if (textureId == null) return null;
        if (NativePbrRuntime.entities() && current.universal().profile().nativeLabPbrMaps().containsKey(textureId)) {
            return current.universal();
        }
        return EntitySurfacePolicy.instance().allows(entityTypeId, uuid, false) ? current.universal() : null;
    }

    private static void rebuildCacheLocked() {
        rebuildCacheLocked(snapshot.universal());
    }

    private static void rebuildCacheLocked(ResolvedProfile universal) {
        Map<Identifier, ResolvedProfile> merged = new HashMap<>(RESOURCE_PROFILES);
        merged.putAll(PROGRAMMATIC_PROFILES);
        List<ResolvedProfile> sorted = new ArrayList<>(merged.values());
        sorted.sort(BY_PRIORITY_DESC);
        List<ResolvedProfile> immutableSorted = List.copyOf(sorted);

        List<ResolvedProfile> global = new ArrayList<>();
        Map<Identifier, List<ResolvedProfile>> byType = new HashMap<>();
        for (ResolvedProfile candidate : sorted) {
            EntitySurfaceProfile profile = candidate.profile();
            if (profile.entityTypes().isEmpty()) {
                if (!profile.textures().isEmpty() || !profile.texturePrefixes().isEmpty()
                        || profile.matchPlayerSkins() || profile.matchCustomPlayerModels()) {
                    global.add(candidate);
                }
            } else {
                for (Identifier entityType : profile.entityTypes()) {
                    byType.computeIfAbsent(entityType, ignored -> new ArrayList<>()).add(candidate);
                }
            }
        }
        List<ResolvedProfile> immutableGlobal = List.copyOf(global);
        Map<Identifier, List<ResolvedProfile>> immutableByType = new HashMap<>(byType.size());
        for (Map.Entry<Identifier, List<ResolvedProfile>> entry : byType.entrySet()) {
            List<ResolvedProfile> combined = new ArrayList<>(immutableGlobal.size() + entry.getValue().size());
            combined.addAll(immutableGlobal);
            combined.addAll(entry.getValue());
            combined.sort(BY_PRIORITY_DESC);
            immutableByType.put(entry.getKey(), List.copyOf(combined));
        }
        RegistrySnapshot previous = snapshot;
        snapshot = new RegistrySnapshot(
                immutableSorted, immutableGlobal, Map.copyOf(immutableByType), universal, previous.generation() + 1, new AuthoredMatches());
    }
}
