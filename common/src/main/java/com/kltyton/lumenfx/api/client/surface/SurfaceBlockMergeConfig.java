package com.kltyton.lumenfx.api.client.surface;

import com.kltyton.lumenfx.client.surface.merge.SurfaceBlockMergeSpec;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Opt-in configuration controlling <b>Connected-Block Visual Surface Merging</b> for multi-cube
 * entity models (such as YSM/OpenYSM/GeckoLib/KBR sleeves, stockings, pleated skirts, and stacked
 * limbs built from several adjacent cubes under the same skeleton/bone chain).
 *
 * <p><b>Disabled by default ({@link #DISABLED}).</b> When explicitly enabled by a resource pack
 * ({@code "merge_connected_blocks": true} or {@code "block_merge": { "enabled": true, ... }}) or
 * programmatically by a mod developer via {@link EntitySurfaceProfile.Builder#blockMerge} or
 * {@link EntitySurfaceOverlays#setBlockMergeOverride}, LumenFX treats visually connected cubes
 * belonging to the same bone/chain as a single continuous surface:</p>
 * <ul>
 *   <li><b>Continuous weave</b> uses entity-local coordinates across disconnected UV islands.
 *       Attached water follows the animated UVs by default. On a rigid shell use
 *       {@link EntitySurfaceProfile.Builder#bodyProjectedWater} to project it across islands.</li>
 *   <li><b>Cross-cube smooth normal welding</b>: when Bedrock {@code .geo.json} or a programmatic
 *       mesh is supplied, topologically merges touching cubes within the configured scope, welds
 *       corner/T-junction normals across adjacent angled blocks, fits a unified limb curvature
 *       axis, and encodes tangent-space deltas that mathematically cancel inter-cube shading seams
 *       while respecting material-zone boundaries (e.g. skin vs sleeve, stocking vs shoe).</li>
 * </ul>
 */
public final class SurfaceBlockMergeConfig {
    /** Strictly opt-in default: connected-block merging is OFF until explicitly enabled. */
    public static final SurfaceBlockMergeConfig DISABLED = builder().enabled(false).build();

    /** Recommended preset when enabling connected-block surface merging via API or debug command. */
    public static final SurfaceBlockMergeConfig DEFAULT_ENABLED = builder().enabled(true).build();

    public enum MergeScope {
        /** Merge connected cubes only within the exact same bone. */
        SAME_BONE(SurfaceBlockMergeSpec.Scope.SAME_BONE),
        /** Merge connected cubes along the same limb/sub-bone hierarchy (default when enabled). */
        BONE_CHAIN(SurfaceBlockMergeSpec.Scope.BONE_CHAIN),
        /** Merge any spatially touching cubes whose adjacent faces meet within {@code maxAngleDegrees}. */
        ALL_CONNECTED(SurfaceBlockMergeSpec.Scope.ALL_CONNECTED);

        private final SurfaceBlockMergeSpec.Scope specScope;

        MergeScope(SurfaceBlockMergeSpec.Scope specScope) {
            this.specScope = specScope;
        }

        public SurfaceBlockMergeSpec.Scope toSpecScope() {
            return specScope;
        }

        public static MergeScope parse(String raw, MergeScope fallback) {
            SurfaceBlockMergeSpec.Scope parsed = SurfaceBlockMergeSpec.Scope.parse(raw, fallback.specScope);
            return switch (parsed) {
                case SAME_BONE -> SAME_BONE;
                case BONE_CHAIN -> BONE_CHAIN;
                case ALL_CONNECTED -> ALL_CONNECTED;
            };
        }
    }

    private final boolean enabled;
    private volatile SurfaceBlockMergeConfig toggled;
    private final MergeScope scope;
    private final boolean continuousDropletsAndWeave;
    private final boolean smoothConnectedNormals;
    private final boolean bakeMergedNormal;
    private final boolean respectMaterialZones;
    private final float mergeTolerance;
    private final float maxAngleDegrees;
    private final float surfaceCurvature;
    private final float worldSurfaceScale;
    private final Set<String> includeBones;
    private final Set<String> excludeBones;
    private final List<Set<String>> explicitBoneGroups;
    private final List<SurfaceBlockMergeSpec.SurfaceGroup> surfaceGroups;

    private SurfaceBlockMergeConfig(Builder b) {
        this.enabled = b.enabled;
        this.scope = Objects.requireNonNull(b.scope, "scope");
        this.continuousDropletsAndWeave = b.continuousDropletsAndWeave;
        this.smoothConnectedNormals = b.smoothConnectedNormals;
        this.bakeMergedNormal = b.bakeMergedNormal;
        this.respectMaterialZones = b.respectMaterialZones;
        this.mergeTolerance = clamp(b.mergeTolerance, 0.05f, 4.0f);
        this.maxAngleDegrees = clamp(b.maxAngleDegrees, 5.0f, 120.0f);
        this.surfaceCurvature = clamp(b.surfaceCurvature, 0.0f, 0.95f);
        this.worldSurfaceScale = clamp(b.worldSurfaceScale, 0.25f, 4.0f);
        this.includeBones = Collections.unmodifiableSet(new LinkedHashSet<>(b.includeBones));
        this.excludeBones = Collections.unmodifiableSet(new LinkedHashSet<>(b.excludeBones));
        List<Set<String>> groups = new ArrayList<>();
        for (Set<String> g : b.explicitBoneGroups) {
            if (g != null && g.size() >= 2) {
                groups.add(Collections.unmodifiableSet(new LinkedHashSet<>(g)));
            }
        }
        this.explicitBoneGroups = Collections.unmodifiableList(groups);
        this.surfaceGroups = List.copyOf(b.surfaceGroups);
    }

    public static Builder builder() {
        return new Builder();
    }

    public boolean enabled() { return enabled; }
    public MergeScope scope() { return scope; }
    public boolean continuousDropletsAndWeave() { return continuousDropletsAndWeave; }
    public boolean smoothConnectedNormals() { return smoothConnectedNormals; }
    public boolean bakeMergedNormal() { return bakeMergedNormal; }
    public boolean respectMaterialZones() { return respectMaterialZones; }
    public float mergeTolerance() { return mergeTolerance; }
    public float maxAngleDegrees() { return maxAngleDegrees; }
    public float surfaceCurvature() { return surfaceCurvature; }
    public float worldSurfaceScale() { return worldSurfaceScale; }
    public Set<String> includeBones() { return includeBones; }
    public Set<String> excludeBones() { return excludeBones; }
    public List<Set<String>> explicitBoneGroups() { return explicitBoneGroups; }

    public List<SurfaceBlockMergeSpec.SurfaceGroup> surfaceGroups() { return surfaceGroups; }

    /** Enables or disables this exact profile while retaining its artist-authored surface groups. */
    public SurfaceBlockMergeConfig withEnabled(boolean enabled) {
        if (enabled == this.enabled) return this;
        SurfaceBlockMergeConfig copy = toggled;
        if (copy != null) return copy;
        Builder b = builder().enabled(enabled).scope(scope).continuousDropletsAndWeave(continuousDropletsAndWeave)
                .smoothConnectedNormals(smoothConnectedNormals).bakeMergedNormal(bakeMergedNormal)
                .respectMaterialZones(respectMaterialZones).mergeTolerance(mergeTolerance)
                .maxAngleDegrees(maxAngleDegrees).surfaceCurvature(surfaceCurvature).worldSurfaceScale(worldSurfaceScale);
        b.includeBones.addAll(includeBones);
        b.excludeBones.addAll(excludeBones);
        b.explicitBoneGroups.addAll(explicitBoneGroups);
        b.surfaceGroups.addAll(surfaceGroups);
        copy = b.build();
        copy.toggled = this;
        toggled = copy;
        return copy;
    }

    public SurfaceBlockMergeSpec toSpec() {
        return new SurfaceBlockMergeSpec(
                scope.toSpecScope(),
                mergeTolerance,
                maxAngleDegrees,
                surfaceCurvature,
                respectMaterialZones,
                includeBones,
                excludeBones,
                explicitBoneGroups, surfaceGroups);
    }

    private static float clamp(float v, float min, float max) {
        if (!Float.isFinite(v)) {
            return min;
        }
        return Math.max(min, Math.min(max, v));
    }

    public static final class Builder {
        private boolean enabled = false;
        private MergeScope scope = MergeScope.BONE_CHAIN;
        private boolean continuousDropletsAndWeave = true;
        private boolean smoothConnectedNormals = true;
        private boolean bakeMergedNormal = false;
        private boolean respectMaterialZones = true;
        private float mergeTolerance = 0.75f;
        private float maxAngleDegrees = 65.0f;
        private float surfaceCurvature = 0.707f;
        private float worldSurfaceScale = 1.0f;
        private final Set<String> includeBones = new LinkedHashSet<>();
        private final Set<String> excludeBones = new LinkedHashSet<>();
        private final List<Set<String>> explicitBoneGroups = new ArrayList<>();
        private final List<SurfaceBlockMergeSpec.SurfaceGroup> surfaceGroups = new ArrayList<>();

        private Builder() { }

        /** Enables or disables connected-block surface merging (default {@code false}). */
        public Builder enabled(boolean enabled) { this.enabled = enabled; return this; }

        /** Sets the skeletal/spatial scope used when grouping connected cubes (default {@link MergeScope#BONE_CHAIN}). */
        public Builder scope(MergeScope scope) { this.scope = Objects.requireNonNull(scope); return this; }

        /** Evaluates the micro-weave in continuous body space independently of water attachment. */
        public Builder continuousDropletsAndWeave(boolean continuous) { this.continuousDropletsAndWeave = continuous; return this; }

        /** Enables continuous cross-cube welded normal baking &amp; seamless fragment tangent alignment. */
        public Builder smoothConnectedNormals(boolean smooth) { this.smoothConnectedNormals = smooth; return this; }

        /** Forces runtime auto-baked merged normal map to override an explicit {@code textures.normal} if {@code bedrock_geo} is present. */
        public Builder bakeMergedNormal(boolean bake) { this.bakeMergedNormal = bake; return this; }

        /** Prevents normal welding across different material-zone IDs (e.g. skin vs PVC sleeve, stocking vs shoe). */
        public Builder respectMaterialZones(boolean respect) { this.respectMaterialZones = respect; return this; }

        /** Spatial proximity tolerance in Bedrock model units (default {@code 0.75}, range {@code 0.05..4.0}). */
        public Builder mergeTolerance(float tolerance) { this.mergeTolerance = tolerance; return this; }

        /** Maximum dihedral angle in degrees between adjacent faces to weld smoothly (default {@code 65°}). */
        public Builder maxAngleDegrees(float degrees) { this.maxAngleDegrees = degrees; return this; }

        /** Unified cylindrical/radial curvature strength for merged multi-cube limbs (default {@code 0.707}). */
        public Builder surfaceCurvature(float curvature) { this.surfaceCurvature = curvature; return this; }

        /** Density scale for body-projected water and fabric weave (default {@code 1.0}). */
        public Builder worldSurfaceScale(float scale) { this.worldSurfaceScale = scale; return this; }

        public Builder addIncludeBone(String boneOrPrefix) {
            if (boneOrPrefix != null && !boneOrPrefix.isBlank()) this.includeBones.add(boneOrPrefix);
            return this;
        }

        public Builder addExcludeBone(String boneOrPrefix) {
            if (boneOrPrefix != null && !boneOrPrefix.isBlank()) this.excludeBones.add(boneOrPrefix);
            return this;
        }

        public Builder addExplicitBoneGroup(Collection<String> bones) {
            if (bones != null && bones.size() >= 2) {
                this.explicitBoneGroups.add(new LinkedHashSet<>(bones));
            }
            return this;
        }

        /** Treats the specified materials on these bones as one connected surface during baking. */
        public Builder addSurfaceGroup(Collection<String> bones, Collection<Integer> materialIds) {
            surfaceGroups.add(new SurfaceBlockMergeSpec.SurfaceGroup(Set.copyOf(bones), Set.copyOf(materialIds)));
            return this;
        }

        public SurfaceBlockMergeConfig build() {
            return new SurfaceBlockMergeConfig(this);
        }
    }
}
