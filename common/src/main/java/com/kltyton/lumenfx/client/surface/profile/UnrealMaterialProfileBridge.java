package com.kltyton.lumenfx.client.surface.profile;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.UnrealSurfaceMaterial;
import com.kltyton.lumenfx.api.client.surface.UnrealSurfaceMaterial.ShadingModel;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetPackage;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetPropertyReader;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Translates UE 5.4–5.9 material parameters from either JSON ({@code "ue5_material"} /
 * {@code "unreal_material"}) or packaged UE5 {@code MaterialInstanceConstant}
 * ({@code .uasset}/{@code .uexp}) binary assets into {@link UnrealSurfaceMaterial} and compatible
 * {@link EntitySurfaceProfile.Builder} parameters.
 *
 * <p>Unsupported UE5 Material Graph nodes, Virtual Textures, and Lumen-only directives are safely
 * skipped with debug logging so entity rendering remains shaderpack-agnostic and crash-free.</p>
 */
public final class UnrealMaterialProfileBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/UE5MaterialBridge");

    private UnrealMaterialProfileBridge() { }

    public static UnrealSurfaceMaterial parseAndApply(
            @Nullable ResourceManager resourceManager,
            @Nullable JsonObject ueObj,
            EntitySurfaceProfile.Builder profileBuilder) {
        if (ueObj == null) {
            return UnrealSurfaceMaterial.DEFAULT;
        }

        State state = new State();

        // 1. Optional binary UE5 MaterialInstanceConstant (.uasset + optional .uexp) import first
        Identifier uassetId = optionalId(ueObj, "uasset");
        if (uassetId == null) {
            uassetId = optionalId(ueObj, "uasset_path");
        }
        state.sourceUAsset = uassetId;
        if (uassetId != null && resourceManager != null) {
            applyFromResourceUAsset(resourceManager, uassetId, state, profileBuilder);
        }

        // 2. Explicit JSON overrides take precedence over imported .uasset defaults
        if (ueObj.has("shading_model")) {
            state.shadingModel = ShadingModel.parse(ueObj.get("shading_model").getAsString(), state.shadingModel);
        }
        applyScalarOverrides(ueObj, state, profileBuilder);
        applyTintOverride(ueObj, "subsurface_tint", state);
        applyTintOverride(ueObj, "subsurface_color", state);

        return state.toMaterial();
    }

    /**
     * Parses raw UE4.26–5.9 {@code .uasset} (and optional split {@code .uexp}) bytes directly for
     * unit verification, CLI conversion, or resource-pack loading.
     */
    public static UnrealSurfaceMaterial parseUAssetBytes(
            byte[] uassetBytes,
            byte @Nullable [] uexpBytes,
            @Nullable Identifier sourceId,
            EntitySurfaceProfile.@Nullable Builder profileBuilder) {
        State state = new State();
        state.sourceUAsset = sourceId;
        UAssetPackage pkg = UAssetPackage.parse(uassetBytes, uexpBytes);
        String sourceHint = sourceId != null ? sourceId.getPath().toLowerCase(Locale.ROOT) : "";
        if (sourceHint.contains("clearcoat")) {
            state.shadingModel = ShadingModel.CLEAR_COAT;
        } else if (sourceHint.contains("skin") || sourceHint.contains("subsurface")) {
            state.shadingModel = ShadingModel.SUBSURFACE_PROFILE;
        } else if (sourceHint.contains("hair")) {
            state.shadingModel = ShadingModel.HAIR;
        } else if (sourceHint.contains("cloth") || sourceHint.contains("fabric") || sourceHint.contains("stocking")) {
            state.shadingModel = ShadingModel.CLOTH;
        } else if (sourceHint.contains("eye")) {
            state.shadingModel = ShadingModel.EYE;
        }
        int matchedExports = 0;
        for (UAssetPackage.ExportEntry export : pkg.exports()) {
            String className = pkg.resolveClassName(export);
            JsonObject props = UAssetPropertyReader.readExportProperties(pkg, export);
            if (isMaterialExport(className)) {
                if (props.size() > 0) {
                    applyUAssetExportProps(props, state, profileBuilder);
                    matchedExports++;
                }
            } else if (isMaterialExpressionExport(className) && props.size() > 0) {
                if (applyMaterialExpressionProps(className, props, state, profileBuilder)) {
                    matchedExports++;
                }
            }
        }
        if (matchedExports == 0 && state.shadingModel == ShadingModel.CLEAR_COAT) {
            state.satinReflectScale = Math.max(state.satinReflectScale, 1.25f);
        }
        return state.toMaterial();
    }

    private static void applyFromResourceUAsset(
            ResourceManager resourceManager,
            Identifier uassetId,
            State state,
            EntitySurfaceProfile.Builder profileBuilder) {
        try {
            Optional<Resource> uassetRes = resourceManager.getResource(uassetId);
            if (uassetRes.isEmpty()) {
                LOGGER.warn("UE5 material profile referenced missing .uasset {}", uassetId);
                return;
            }
            byte[] uassetBytes;
            try (var in = uassetRes.get().open()) {
                uassetBytes = in.readAllBytes();
            }
            byte[] uexpBytes = null;
            if (uassetId.getPath().endsWith(".uasset")) {
                Identifier uexpId = Identifier.fromNamespaceAndPath(
                        uassetId.getNamespace(),
                        uassetId.getPath().substring(0, uassetId.getPath().length() - ".uasset".length()) + ".uexp");
                Optional<Resource> uexpRes = resourceManager.getResource(uexpId);
                if (uexpRes.isPresent()) {
                    try (var in = uexpRes.get().open()) {
                        uexpBytes = in.readAllBytes();
                    }
                }
            }
            UnrealSurfaceMaterial parsed = parseUAssetBytes(uassetBytes, uexpBytes, uassetId, profileBuilder);
            state.adopt(parsed);
            LOGGER.info("Imported UE5 material parameters from {} (shadingModel={})", uassetId, state.shadingModel);
        } catch (Exception ex) {
            LOGGER.warn("Gracefully skipping unsupported UE5 .uasset {} ({})", uassetId, ex.getMessage());
        }
    }

    private static boolean isMaterialExport(@Nullable String className) {
        if (className == null) {
            return false;
        }
        String lower = className.toLowerCase(Locale.ROOT);
        return !lower.contains("expression")
                && (lower.contains("materialinstance") || lower.equals("material") || lower.contains("substrate"));
    }

    private static boolean isMaterialExpressionExport(@Nullable String className) {
        if (className == null) {
            return false;
        }
        return className.toLowerCase(Locale.ROOT).contains("materialexpression");
    }

    private static boolean applyMaterialExpressionProps(
            @Nullable String className,
            JsonObject props,
            State state,
            EntitySurfaceProfile.@Nullable Builder profileBuilder) {
        if (className == null) {
            return false;
        }
        String lower = className.toLowerCase(Locale.ROOT);
        if (lower.contains("scalarparameter")) {
            if (props.has("ParameterName") && props.has("DefaultValue") && props.get("DefaultValue").isJsonPrimitive()) {
                applyNamedUe5Scalar(props.get("ParameterName").getAsString(), props.get("DefaultValue").getAsFloat(), state, profileBuilder);
                return true;
            }
        } else if (lower.contains("vectorparameter")) {
            if (props.has("ParameterName") && props.has("DefaultValue") && props.get("DefaultValue").isJsonObject()) {
                String pname = props.get("ParameterName").getAsString().toLowerCase(Locale.ROOT);
                if (pname.contains("subsurface") || pname.contains("sss") || pname.contains("skin")) {
                    applyLinearColor(props.getAsJsonObject("DefaultValue"), state);
                    return true;
                }
            }
        } else if (lower.contains("constant3vector") || lower.contains("constant4vector")) {
            if (state.shadingModel == ShadingModel.SUBSURFACE_PROFILE && props.has("Constant") && props.get("Constant").isJsonObject()) {
                JsonObject c = props.getAsJsonObject("Constant");
                float r = c.has("R") ? c.get("R").getAsFloat() : 0.0f;
                float g = c.has("G") ? c.get("G").getAsFloat() : 0.0f;
                float b = c.has("B") ? c.get("B").getAsFloat() : 0.0f;
                // Recognize warm skin/subsurface tint vectors (R > G > B, like Epic's M_SkinBall.uasset!)
                if (r > g && g > b && r > 0.25f) {
                    float norm = Math.max(r, 0.01f);
                    state.subsurfaceTintR = Math.min(1.15f, r / norm);
                    state.subsurfaceTintG = Math.max(0.55f, Math.min(1.0f, 0.55f + (g / norm) * 0.45f));
                    state.subsurfaceTintB = Math.max(0.45f, Math.min(1.0f, 0.48f + (b / norm) * 0.45f));
                    state.faceSssScale = Math.max(state.faceSssScale, 1.20f);
                    return true;
                }
            }
        } else if (lower.contains("constant") && props.has("R") && props.get("R").isJsonPrimitive()) {
            float val = props.get("R").getAsFloat();
            if (state.shadingModel == ShadingModel.CLEAR_COAT && val > 0.05f && val <= 1.0f) {
                state.satinReflectScale = Math.max(state.satinReflectScale, 1.0f + val * 0.25f);
                return true;
            }
        }
        return false;
    }

    private static void applyLinearColor(JsonObject color, State state) {
        if (color.has("R")) state.subsurfaceTintR = color.get("R").getAsFloat();
        if (color.has("G")) state.subsurfaceTintG = color.get("G").getAsFloat();
        if (color.has("B")) state.subsurfaceTintB = color.get("B").getAsFloat();
    }

    private static void applyUAssetExportProps(
            JsonObject props,
            State state,
            EntitySurfaceProfile.@Nullable Builder profileBuilder) {
        if (props.has("ShadingModel") && props.get("ShadingModel").isJsonPrimitive()) {
            state.shadingModel = ShadingModel.parse(props.get("ShadingModel").getAsString(), state.shadingModel);
        }
        JsonElement baseOverrides = props.get("BasePropertyOverrides");
        if (baseOverrides != null && baseOverrides.isJsonObject()) {
            JsonObject bo = baseOverrides.getAsJsonObject();
            if (bo.has("ShadingModel") && bo.get("ShadingModel").isJsonPrimitive()) {
                state.shadingModel = ShadingModel.parse(bo.get("ShadingModel").getAsString(), state.shadingModel);
            }
        }
        if (props.has("ScalarParameterValues") && props.get("ScalarParameterValues").isJsonArray()) {
            for (JsonElement el : props.getAsJsonArray("ScalarParameterValues")) {
                if (!el.isJsonObject()) continue;
                JsonObject entry = el.getAsJsonObject();
                String name = extractParameterName(entry);
                if (name == null || !entry.has("ParameterValue") || !entry.get("ParameterValue").isJsonPrimitive()) {
                    continue;
                }
                applyNamedUe5Scalar(name, entry.get("ParameterValue").getAsFloat(), state, profileBuilder);
            }
        }
        if (props.has("VectorParameterValues") && props.get("VectorParameterValues").isJsonArray()) {
            for (JsonElement el : props.getAsJsonArray("VectorParameterValues")) {
                if (!el.isJsonObject()) continue;
                JsonObject entry = el.getAsJsonObject();
                String name = extractParameterName(entry);
                if (name == null || !entry.has("ParameterValue") || !entry.get("ParameterValue").isJsonObject()) {
                    continue;
                }
                JsonObject color = entry.getAsJsonObject("ParameterValue");
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.contains("subsurface") || lower.contains("sss") || lower.contains("skin")) {
                    if (color.has("R")) state.subsurfaceTintR = color.get("R").getAsFloat();
                    if (color.has("G")) state.subsurfaceTintG = color.get("G").getAsFloat();
                    if (color.has("B")) state.subsurfaceTintB = color.get("B").getAsFloat();
                }
            }
        }
    }

    private static @Nullable String extractParameterName(JsonObject entry) {
        JsonElement info = entry.get("ParameterInfo");
        if (info != null && info.isJsonObject()) {
            JsonObject infoObj = info.getAsJsonObject();
            if (infoObj.has("Name") && infoObj.get("Name").isJsonPrimitive()) {
                return infoObj.get("Name").getAsString();
            }
        }
        if (entry.has("ParameterName") && entry.get("ParameterName").isJsonPrimitive()) {
            return entry.get("ParameterName").getAsString();
        }
        return null;
    }

    private static void applyScalarOverrides(
            JsonObject obj,
            State state,
            EntitySurfaceProfile.@Nullable Builder profileBuilder) {
        for (String key : obj.keySet()) {
            JsonElement el = obj.get(key);
            if (el == null || !el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) {
                continue;
            }
            applyNamedUe5Scalar(key, el.getAsFloat(), state, profileBuilder);
        }
    }

    private static void applyNamedUe5Scalar(
            String rawName,
            float value,
            State state,
            EntitySurfaceProfile.@Nullable Builder profileBuilder) {
        String key = rawName.trim().toLowerCase(Locale.ROOT).replace("_", "").replace("-", "");
        switch (key) {
            case "hairangelring", "hairangelringscale", "hairsheen", "backlit", "hairscatter" ->
                    state.hairAngelRingScale = value;
            case "facesss", "facesssscale", "subsurfaceopacity", "subsurfacescale", "sss" ->
                    state.faceSssScale = value;
            case "stockingsheer", "stockingsheerscale", "sheerness", "deniersheer", "stockingtransmission" ->
                    state.stockingSheerScale = value;
            case "satinreflect", "satinreflectscale", "satinsheen" -> state.satinReflectScale = value;
            case "roughness", "baseroughness" -> state.baseRoughness = value;
            case "clearcoat", "clearcoatamount", "clearcoatintensity" -> state.clearCoat = value;
            case "clearcoatroughness", "coatroughness" -> state.clearCoatRoughness = value;
            case "anisotropy", "anisotropyamount" -> state.anisotropy = value;
            case "specular" -> state.specular = value;
            case "fuzz", "fuzzamount", "cloth", "clothfuzz", "fuzzscale" ->
                    state.fuzzScale = value;
            case "dropletscale" -> {
                if (profileBuilder != null) profileBuilder.dropletScale(value);
            }
            case "dropletstrength" -> {
                if (profileBuilder != null) profileBuilder.dropletStrength(value);
            }
            default -> LOGGER.debug("Ignoring unmapped UE5 material scalar '{}={}'", rawName, value);
        }
    }

    private static void applyTintOverride(JsonObject obj, String key, State state) {
        JsonElement el = obj.get(key);
        if (el == null) {
            return;
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() >= 3) {
                state.subsurfaceTintR = arr.get(0).getAsFloat();
                state.subsurfaceTintG = arr.get(1).getAsFloat();
                state.subsurfaceTintB = arr.get(2).getAsFloat();
            }
        } else if (el.isJsonObject()) {
            JsonObject c = el.getAsJsonObject();
            if (c.has("r")) state.subsurfaceTintR = c.get("r").getAsFloat();
            if (c.has("g")) state.subsurfaceTintG = c.get("g").getAsFloat();
            if (c.has("b")) state.subsurfaceTintB = c.get("b").getAsFloat();
        }
    }

    private static @Nullable Identifier optionalId(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) {
            return null;
        }
        String raw = el.getAsString().trim();
        return raw.isEmpty() ? null : Identifier.parse(raw);
    }

    private static final class State {
        ShadingModel shadingModel = UnrealSurfaceMaterial.DEFAULT.shadingModel();
        float hairAngelRingScale = UnrealSurfaceMaterial.DEFAULT.hairAngelRingScale();
        float faceSssScale = UnrealSurfaceMaterial.DEFAULT.faceSssScale();
        float stockingSheerScale = UnrealSurfaceMaterial.DEFAULT.stockingSheerScale();
        float satinReflectScale = UnrealSurfaceMaterial.DEFAULT.satinReflectScale();
        float baseRoughness = UnrealSurfaceMaterial.DEFAULT.baseRoughness();
        float clearCoat = UnrealSurfaceMaterial.DEFAULT.clearCoat();
        float clearCoatRoughness = UnrealSurfaceMaterial.DEFAULT.clearCoatRoughness();
        float anisotropy = UnrealSurfaceMaterial.DEFAULT.anisotropy();
        float specular = UnrealSurfaceMaterial.DEFAULT.specular();
        float fuzzScale = UnrealSurfaceMaterial.DEFAULT.fuzzScale();
        float subsurfaceTintR = UnrealSurfaceMaterial.DEFAULT.subsurfaceTintR();
        float subsurfaceTintG = UnrealSurfaceMaterial.DEFAULT.subsurfaceTintG();
        float subsurfaceTintB = UnrealSurfaceMaterial.DEFAULT.subsurfaceTintB();
        @Nullable Identifier sourceUAsset;

        void adopt(UnrealSurfaceMaterial mat) {
            this.shadingModel = mat.shadingModel();
            this.hairAngelRingScale = mat.hairAngelRingScale();
            this.faceSssScale = mat.faceSssScale();
            this.stockingSheerScale = mat.stockingSheerScale();
            this.satinReflectScale = mat.satinReflectScale();
            this.baseRoughness = mat.baseRoughness();
            this.clearCoat = mat.clearCoat();
            this.clearCoatRoughness = mat.clearCoatRoughness();
            this.anisotropy = mat.anisotropy();
            this.specular = mat.specular();
            this.fuzzScale = mat.fuzzScale();
            this.subsurfaceTintR = mat.subsurfaceTintR();
            this.subsurfaceTintG = mat.subsurfaceTintG();
            this.subsurfaceTintB = mat.subsurfaceTintB();
        }

        UnrealSurfaceMaterial toMaterial() {
            return new UnrealSurfaceMaterial(
                    shadingModel,
                    hairAngelRingScale,
                    faceSssScale,
                    stockingSheerScale,
                    satinReflectScale,
                    fuzzScale,
                    subsurfaceTintR,
                    subsurfaceTintG,
                    subsurfaceTintB,
                    baseRoughness,
                    clearCoat,
                    clearCoatRoughness,
                    anisotropy,
                    specular,
                    sourceUAsset);
        }
    }
}
