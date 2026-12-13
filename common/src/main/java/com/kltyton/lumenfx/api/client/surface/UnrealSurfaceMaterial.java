package com.kltyton.lumenfx.api.client.surface;

import java.util.Locale;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Optional Unreal Engine 5 (UE 5.4–5.9 Legacy & Substrate) material parameter descriptor mapped
 * cleanly onto LumenFX's shaderpack-agnostic entity surface PBR pipeline.
 *
 * <p>Allows resource packs to author familiar UE5 material parameters directly in JSON
 * ({@code "ue5_material"} / {@code "unreal_material"}) or import scalar/vector parameters from a
 * packaged UE5 {@code MaterialInstanceConstant} ({@code .uasset}/{@code .uexp}) via LumenFX's
 * built-in pure-Java {@code UAssetPackage} parser. Unsupported UE5 node-graph expressions degrade
 * gracefully without error.</p>
 */
public record UnrealSurfaceMaterial(
        ShadingModel shadingModel,
        float hairAngelRingScale,
        float faceSssScale,
        float stockingSheerScale,
        float satinReflectScale,
        float fuzzScale,
        float subsurfaceTintR,
        float subsurfaceTintG,
        float subsurfaceTintB,
        float baseRoughness,
        float clearCoat,
        float clearCoatRoughness,
        float anisotropy,
        float specular,
        @Nullable Identifier sourceUAsset) {

    public static final UnrealSurfaceMaterial DEFAULT = new UnrealSurfaceMaterial(
            ShadingModel.SUBSTRATE_SLAB,
            1.0f,
            1.0f,
            1.0f,
            1.0f,
            1.0f,
            1.00f,
            0.78f,
            0.70f,
            -1.0f,
            0.0f,
            -1.0f,
            0.0f,
            -1.0f,
            null);

    /** Compatibility constructor preserving the original public record signature. */
    public UnrealSurfaceMaterial(
            ShadingModel shadingModel, float hairAngelRingScale, float faceSssScale,
            float stockingSheerScale, float satinReflectScale, float fuzzScale,
            float subsurfaceTintR, float subsurfaceTintG, float subsurfaceTintB,
            @Nullable Identifier sourceUAsset) {
        this(shadingModel, hairAngelRingScale, faceSssScale, stockingSheerScale, satinReflectScale,
                fuzzScale, subsurfaceTintR, subsurfaceTintG, subsurfaceTintB,
                -1.0f, 0.0f, -1.0f, 0.0f, -1.0f, sourceUAsset);
    }

    public UnrealSurfaceMaterial {
        shadingModel = shadingModel != null ? shadingModel : ShadingModel.SUBSTRATE_SLAB;
        hairAngelRingScale = clamp(hairAngelRingScale, 0.0f, 2.5f);
        faceSssScale = clamp(faceSssScale, 0.0f, 2.5f);
        stockingSheerScale = clamp(stockingSheerScale, 0.0f, 2.5f);
        satinReflectScale = clamp(satinReflectScale, 0.0f, 2.5f);
        fuzzScale = clamp(fuzzScale, 0.0f, 2.5f);
        subsurfaceTintR = clamp(subsurfaceTintR, 0.0f, 1.5f);
        subsurfaceTintG = clamp(subsurfaceTintG, 0.0f, 1.5f);
        subsurfaceTintB = clamp(subsurfaceTintB, 0.0f, 1.5f);
        baseRoughness = clamp(baseRoughness, -1.0f, 1.0f);
        clearCoat = clamp(clearCoat, 0.0f, 1.0f);
        clearCoatRoughness = clamp(clearCoatRoughness, -1.0f, 1.0f);
        anisotropy = clamp(anisotropy, -1.0f, 1.0f);
        specular = clamp(specular, -1.0f, 1.0f);
    }

    public enum ShadingModel {
        DEFAULT_LIT,
        HAIR,
        SUBSURFACE_PROFILE,
        CLOTH,
        CLEAR_COAT,
        EYE,
        SUBSTRATE_SLAB;

        public static ShadingModel parse(@Nullable String raw, ShadingModel fallback) {
            if (raw == null || raw.isBlank()) {
                return fallback;
            }
            String norm = raw.trim().toLowerCase(Locale.ROOT)
                    .replace("msm_", "")
                    .replace("_", "")
                    .replace("-", "")
                    .replace(" ", "");
            return switch (norm) {
                case "defaultlit", "lit" -> DEFAULT_LIT;
                case "hair", "hairbsdf" -> HAIR;
                case "subsurfaceprofile", "subsurface", "skin", "sss" -> SUBSURFACE_PROFILE;
                case "cloth", "fabric", "velvet", "stockings" -> CLOTH;
                case "clearcoat", "coat", "pvc", "satin" -> CLEAR_COAT;
                case "eye", "cornea" -> EYE;
                case "substrate", "substrateslab", "slab", "toon" -> SUBSTRATE_SLAB;
                default -> fallback;
            };
        }
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }
}
