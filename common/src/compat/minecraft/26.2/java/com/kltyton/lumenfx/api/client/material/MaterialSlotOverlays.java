package com.kltyton.lumenfx.api.client.material;

import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayRegistry;
import java.util.Objects;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.jspecify.annotations.Nullable;

/**
 * Public MC 26.2 client entry point for rendering runtime {@link MaterialSlotParameters}-driven
 * mesh overlays on any Minecraft {@link net.minecraft.client.renderer.SubmitNodeCollector} mesh
 * renderer (including vanilla item/entity renderers, GeckoLib {@code GeoRenderLayer}s, and KBR Lite
 * {@code poly_mesh} models).
 *
 * <p>Because the returned {@link RenderType} renders through the host renderer's own {@code PoseStack},
 * camera projection, lightmap ({@code UV2}), and active depth buffer, it automatically preserves
 * first-person and third-person transforms, grip poses, lighting, and depth occlusion on both
 * OpenGL and Vulkan backends.</p>
 */
public final class MaterialSlotOverlays {
    private MaterialSlotOverlays() { }

    /**
     * Resolves an active overlay {@link RenderType} for {@code targetKey} using {@code profile}.
     * Returns {@code null} when the live strength parameter is unset, zero, negative, or at/below
     * {@link MaterialSlotOverlayProfile#minActiveStrength()}, allowing callers to skip submitting
     * overlay geometry with zero GPU cost.
     */
    public static @Nullable RenderType resolveRenderType(
            @Nullable Object targetKey, MaterialSlotOverlayProfile profile) {
        Objects.requireNonNull(profile, "Material slot overlay profile");
        if (targetKey == null) {
            return null;
        }
        return MaterialSlotOverlayRegistry.resolveForTarget(targetKey, profile);
    }

    /**
     * Resolves an active overlay {@link RenderType} for an explicit scalar strength value.
     * Returns {@code null} when {@code strength} is non-finite or at/below
     * {@link MaterialSlotOverlayProfile#minActiveStrength()}.
     */
    public static @Nullable RenderType resolveRenderType(
            float strength, MaterialSlotOverlayProfile profile) {
        Objects.requireNonNull(profile, "Material slot overlay profile");
        return MaterialSlotOverlayRegistry.resolveForStrength(strength, profile);
    }

    /**
     * Returns the current active strength for {@code targetKey}, or {@code 0.0f} when inactive.
     */
    public static float resolveStrength(@Nullable Object targetKey, MaterialSlotOverlayProfile profile) {
        Objects.requireNonNull(profile, "Material slot overlay profile");
        return profile.resolveStrength(targetKey);
    }

    /** Returns {@code true} when {@code targetKey} currently has an active overlay strength. */
    public static boolean isActive(@Nullable Object targetKey, MaterialSlotOverlayProfile profile) {
        return resolveStrength(targetKey, profile) > 0.0f;
    }

    /** Releases cached per-target overlay {@link RenderType} bindings for {@code targetKey}. */
    public static void clear(@Nullable Object targetKey) {
        if (targetKey != null) {
            MaterialSlotOverlayRegistry.clearTarget(targetKey);
        }
    }

    /** Releases all cached overlay {@link RenderType} bindings. */
    public static void clearAll() {
        MaterialSlotOverlayRegistry.clearAll();
    }
}
