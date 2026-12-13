package com.kltyton.lumenfx.client.surface.merge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure-Java topological parameters driving {@link EntityConnectedSurfaceBaker} when
 * connected-block surface merging is explicitly enabled by a resource pack or mod API caller.
 *
 * <p>Kept independent of Minecraft classes so {@code :common:test} can verify Bedrock and
 * arbitrary triangle-mesh connected-surface baking headlessly.</p>
 */
public final class SurfaceBlockMergeSpec {
    public enum Scope {
        /** Merge only spatially connected cubes belonging to the exact same bone. */
        SAME_BONE,
        /** Merge spatially connected cubes within the same limb/sub-bone chain (default when enabled). */
        BONE_CHAIN,
        /** Merge any spatially connected cubes across the model whose faces meet within the angle threshold. */
        ALL_CONNECTED;

        public static Scope parse(String raw, Scope fallback) {
            if (raw == null || raw.isBlank()) {
                return fallback;
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "same_bone", "bone", "single_bone" -> SAME_BONE;
                case "bone_chain", "chain", "limb", "skeleton_chain" -> BONE_CHAIN;
                case "all_connected", "all", "spatial", "mesh" -> ALL_CONNECTED;
                default -> fallback;
            };
        }
    }

    public static final SurfaceBlockMergeSpec DEFAULT = new SurfaceBlockMergeSpec(
            Scope.BONE_CHAIN,
            0.75f,
            65.0f,
            0.707f,
            true,
            Set.of(),
            Set.of(),
            List.of());

    /** Exact UV material IDs on the named bones that form one physically connected garment. */
    public record SurfaceGroup(Set<String> bones, Set<Integer> materialIds) {
        public SurfaceGroup {
            bones = normalizeSet(bones);
            materialIds = Set.copyOf(materialIds);
            if (bones.isEmpty() || materialIds.isEmpty() || materialIds.stream().anyMatch(id -> id < 0 || id > 255)) {
                throw new IllegalArgumentException("A surface group needs bone names and material IDs between 0 and 255");
            }
        }
    }

    private final Map<String, int[]> surfacesByBone = new HashMap<>();
    private final Scope scope;
    private final float mergeTolerance;
    private final float maxAngleDegrees;
    private final float surfaceCurvature;
    private final boolean respectMaterialZones;
    private final Set<String> includeBonesLower;
    private final Set<String> excludeBonesLower;
    private final List<Set<String>> explicitBoneGroupsLower;

    public SurfaceBlockMergeSpec(
            Scope scope,
            float mergeTolerance,
            float maxAngleDegrees,
            float surfaceCurvature,
            boolean respectMaterialZones,
            Set<String> includeBones,
            Set<String> excludeBones,
            List<Set<String>> explicitBoneGroups) {
        this(scope, mergeTolerance, maxAngleDegrees, surfaceCurvature, respectMaterialZones,
                includeBones, excludeBones, explicitBoneGroups, List.of());
    }

    public SurfaceBlockMergeSpec(
            Scope scope, float mergeTolerance, float maxAngleDegrees, float surfaceCurvature,
            boolean respectMaterialZones, Set<String> includeBones, Set<String> excludeBones,
            List<Set<String>> explicitBoneGroups, List<SurfaceGroup> surfaceGroups) {
        int surfaceId = 256;
        for (SurfaceGroup group : surfaceGroups) {
            for (String bone : group.bones()) {
                int[] table = surfacesByBone.computeIfAbsent(bone, key -> new int[256]);
                for (int material : group.materialIds()) {
                    if (table[material] != 0) {
                        throw new IllegalArgumentException("Overlapping surface groups on " + bone + " at material " + material);
                    }
                    table[material] = surfaceId;
                }
            }
            surfaceId++;
        }
        this.scope = Objects.requireNonNull(scope, "scope");
        this.mergeTolerance = clamp(mergeTolerance, 0.05f, 4.0f);
        this.maxAngleDegrees = clamp(maxAngleDegrees, 5.0f, 120.0f);
        this.surfaceCurvature = clamp(surfaceCurvature, 0.0f, 0.95f);
        this.respectMaterialZones = respectMaterialZones;
        this.includeBonesLower = normalizeSet(includeBones);
        this.excludeBonesLower = normalizeSet(excludeBones);
        List<Set<String>> groups = new ArrayList<>();
        if (explicitBoneGroups != null) {
            for (Set<String> group : explicitBoneGroups) {
                Set<String> norm = normalizeSet(group);
                if (norm.size() >= 2) {
                    groups.add(norm);
                }
            }
        }
        this.explicitBoneGroupsLower = Collections.unmodifiableList(groups);
    }

    public Scope scope() { return scope; }
    public float mergeTolerance() { return mergeTolerance; }
    public float maxAngleDegrees() { return maxAngleDegrees; }
    public float surfaceCurvature() { return surfaceCurvature; }
    public boolean respectMaterialZones() { return respectMaterialZones; }
    public Set<String> includeBonesLower() { return includeBonesLower; }
    public Set<String> excludeBonesLower() { return excludeBonesLower; }
    public List<Set<String>> explicitBoneGroupsLower() { return explicitBoneGroupsLower; }

    public boolean isBoneEligible(String boneName) {
        String lower = boneName == null ? "" : boneName.trim().toLowerCase(Locale.ROOT);
        for (String ex : excludeBonesLower) {
            if (lower.equals(ex) || lower.startsWith(ex)) {
                return false;
            }
        }
        if (includeBonesLower.isEmpty() || surfacesByBone.containsKey(lower)) {
            return true;
        }
        for (String inc : includeBonesLower) {
            if (lower.equals(inc) || lower.startsWith(inc)) {
                return true;
            }
        }
        for (Set<String> grp : explicitBoneGroupsLower) {
            if (grp.contains(lower)) {
                return true;
            }
        }
        return false;
    }

    int[] surfaceIdsForBone(String bone) {
        return surfacesByBone.get(bone.toLowerCase(Locale.ROOT));
    }

    public boolean areExplicitlyGrouped(String boneA, String boneB) {
        if (explicitBoneGroupsLower.isEmpty()) {
            return false;
        }
        String a = boneA.toLowerCase(Locale.ROOT);
        String b = boneB.toLowerCase(Locale.ROOT);
        for (Set<String> grp : explicitBoneGroupsLower) {
            if (grp.contains(a) && grp.contains(b)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> normalizeSet(Set<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw) {
            if (s != null && !s.isBlank()) {
                out.add(s.trim().toLowerCase(Locale.ROOT));
            }
        }
        return Collections.unmodifiableSet(out);
    }

    private static float clamp(float v, float min, float max) {
        if (!Float.isFinite(v)) {
            return min;
        }
        return Math.max(min, Math.min(max, v));
    }
}
