package com.kltyton.lumenfx.effect.asset.unreal;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetPackage.ExportEntry;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Maps a parsed Unreal Engine {@link UAssetPackage} (containing {@code UNiagaraSystem}, {@code UNiagaraEmitter},
 * renderer properties, curves, and material references) into a standard LumenFX {@code format_version = 1}
 * effect {@link JsonObject} directly readable by {@code EffectJson.read(...)}.
 *
 * <p>Preserves full UE5 export diagnostics under {@code unreal_uasset_metadata} (source package info,
 * detected VectorVM bytecode blobs, custom HLSL / Blueprint DataInterfaces that benefit from the full
 * offline {@code tools/compiler/LumenFx.Compiler} pipeline).</p>
 */
public final class UAssetNiagaraMapper {
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record MappedEffect(JsonObject effectJson, List<String> warnings, int mappedEmitterCount) {
        public String toPrettyJson() {
            return PRETTY_GSON.toJson(effectJson);
        }
    }

    private record DecodedExport(ExportEntry entry, String className, JsonObject props) { }

    private UAssetNiagaraMapper() { }

    public static MappedEffect map(UAssetPackage pkg, String effectName) {
        List<DecodedExport> decoded = new ArrayList<>(pkg.exports().size());
        Map<Integer, DecodedExport> byPackageIndex = new LinkedHashMap<>();
        for (ExportEntry entry : pkg.exports()) {
            String cls = pkg.resolveClassName(entry);
            JsonObject props = UAssetPropertyReader.readExportProperties(pkg, entry);
            DecodedExport de = new DecodedExport(entry, cls, props);
            decoded.add(de);
            byPackageIndex.put(entry.index() + 1, de);
        }

        List<String> warnings = new ArrayList<>();
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 1);

        JsonObject materials = new JsonObject();
        JsonArray emitters = new JsonArray();

        // Collect curves & material hints by outer emitter index
        Map<Integer, List<JsonObject>> floatCurvesByOuter = new LinkedHashMap<>();
        Map<Integer, JsonObject> colorCurvesByOuter = new LinkedHashMap<>();
        Map<Integer, String> materialBlendHints = new LinkedHashMap<>();
        List<String> detectedVmScripts = new ArrayList<>();
        List<String> customDis = new ArrayList<>();

        for (DecodedExport de : decoded) {
            String cls = de.className();
            if ("NiagaraDataInterfaceCurve".equals(cls)) {
                JsonObject curve = extractRichCurve(de.props().getAsJsonObject("Curve"));
                if (curve != null) {
                    floatCurvesByOuter.computeIfAbsent(rootEmitterOwner(de.entry(), byPackageIndex), k -> new ArrayList<>()).add(curve);
                }
            } else if ("NiagaraDataInterfaceColorCurve".equals(cls)) {
                JsonObject colorCurve = extractColorCurve(de.props());
                if (colorCurve != null) {
                    colorCurvesByOuter.put(rootEmitterOwner(de.entry(), byPackageIndex), colorCurve);
                }
            } else if ("NiagaraScript".equals(cls)) {
                detectedVmScripts.add(de.entry().objectName());
            } else if ("MaterialInstanceConstant".equals(cls) || "Material".equals(cls)) {
                materialBlendHints.put(de.entry().index() + 1, extractBlendMode(de.props()));
            } else if (cls.startsWith("NiagaraDataInterface") && !isBuiltinStandardDi(cls)) {
                customDis.add(cls);
            }
        }

        // Collect Niagara renderers grouped by their owning emitter export (or global if standalone)
        List<DecodedExport> rendererExports = new ArrayList<>();
        for (DecodedExport de : decoded) {
            if (isNiagaraRendererClass(de.className())) {
                rendererExports.add(de);
            }
        }

        int emitterOrdinal = 0;
        for (DecodedExport renderer : rendererExports) {
            int ownerIdx = rootEmitterOwner(renderer.entry(), byPackageIndex);
            DecodedExport ownerEmitter = byPackageIndex.get(ownerIdx);
            String baseName = ownerEmitter != null ? ownerEmitter.entry().objectName() : renderer.entry().objectName();
            if (baseName.isEmpty()) baseName = effectName + "_emitter_" + emitterOrdinal;

            String matKey = "ue_mat_" + emitterOrdinal;
            JsonObject matObj = buildMaterial(renderer.props(), materialBlendHints);
            materials.add(matKey, matObj);

            JsonObject emObj = buildEmitter(
                    baseName,
                    renderer,
                    ownerEmitter != null ? ownerEmitter.props() : null,
                    matKey,
                    floatCurvesByOuter.get(ownerIdx),
                    colorCurvesByOuter.get(ownerIdx)
            );
            emitters.add(emObj);
            emitterOrdinal++;
        }

        // If the package contains a NiagaraSystem / NiagaraEmitter without explicit renderer exports, emit a fallback sprite emitter
        if (emitters.isEmpty()) {
            boolean hasNiagara = decoded.stream().anyMatch(d ->
                    d.className().contains("Niagara") || d.entry().objectName().contains("Niagara"));
            if (!hasNiagara) {
                warnings.add("No NiagaraSystem, NiagaraEmitter, or Niagara renderer exports found in package '" + pkg.summary().folderName() + "'");
            } else {
                warnings.add("Niagara package has no decoded renderer properties; synthesized default sprite emitter");
            }
            materials.add("ue_default", buildDefaultMaterial("additive"));
            emitters.add(buildFallbackEmitter(effectName, "ue_default"));
        }

        if (!customDis.isEmpty()) {
            warnings.add("Custom/Blueprint Niagara DataInterfaces detected (" + String.join(", ", customDis)
                    + "): mapped with fallback parameters; use tools/compiler/LumenFx.Compiler for full custom HLSL/graph compilation");
        }
        if (pkg.summary().propertyFormat() == UAssetPackage.PropertyFormat.UNVERSIONED) {
            warnings.add("Package uses unversioned properties (PKG_UnversionedProperties): supply a USMAP schema or run tools/unreal/Export-UnrealAssets.ps1 for exact property fidelity");
        }

        root.add("materials", materials);
        root.add("emitters", emitters);

        // Attach provenance & diagnostic metadata (ignored by EffectJson.read, preserved for tooling/inspection)
        JsonObject meta = new JsonObject();
        meta.addProperty("source_folder", pkg.summary().folderName());
        meta.addProperty("ue4_version", pkg.summary().fileVersionUE4());
        meta.addProperty("ue5_version", pkg.summary().fileVersionUE5());
        meta.addProperty("property_format", pkg.summary().propertyFormat().name());
        meta.addProperty("export_count", pkg.exports().size());
        meta.addProperty("import_count", pkg.imports().size());
        JsonArray scriptsArr = new JsonArray();
        detectedVmScripts.forEach(scriptsArr::add);
        meta.add("niagara_scripts", scriptsArr);
        JsonArray warnArr = new JsonArray();
        warnings.forEach(warnArr::add);
        meta.add("warnings", warnArr);
        root.add("unreal_uasset_metadata", meta);

        return new MappedEffect(root, List.copyOf(warnings), emitters.size());
    }

    private static JsonObject buildMaterial(JsonObject rendererProps, Map<Integer, String> blendHints) {
        String blend = "alpha";
        JsonElement matRef = rendererProps.get("Material");
        if (matRef != null && matRef.isJsonObject()) {
            JsonObject ref = matRef.getAsJsonObject();
            int idx = ref.has("index") ? ref.get("index").getAsInt() : 0;
            String hinted = blendHints.get(idx);
            if (hinted != null) {
                blend = hinted;
            } else {
                String name = ref.has("name") ? ref.get("name").getAsString().toLowerCase(Locale.ROOT) : "";
                if (name.contains("add") || name.contains("glow") || name.contains("spark") || name.contains("fire")) {
                    blend = "additive";
                } else if (name.contains("opaque")) {
                    blend = "opaque";
                }
            }
        }
        return buildDefaultMaterial(blend);
    }

    private static JsonObject buildDefaultMaterial(String blend) {
        JsonObject mat = new JsonObject();
        mat.addProperty("fragment_shader", "lumenfx:core/color");
        mat.addProperty("blend", blend);
        mat.addProperty("depth_test", true);
        mat.addProperty("depth_write", "opaque".equals(blend));
        mat.addProperty("cull", false);
        return mat;
    }

    private static JsonObject buildEmitter(String name, DecodedExport renderer, @Nullable JsonObject emitterProps,
                                           String materialKey, @Nullable List<JsonObject> floatCurves,
                                           @Nullable JsonObject colorCurve) {
        JsonObject em = new JsonObject();
        em.addProperty("name", name);
        em.addProperty("renderer", mapRendererType(renderer.className()));
        em.addProperty("material", materialKey);
        em.addProperty("local_space", getBool(emitterProps, "bLocalSpace", false));
        em.addProperty("duration", getDouble(emitterProps, "LoopDuration", 2.0));
        em.addProperty("loop", !"Once".equalsIgnoreCase(getString(emitterProps, "LoopBehavior", "Infinite")));
        em.addProperty("max_particles", Math.max(16, getInt(emitterProps, "AllocationModeMaxParticles", 2048)));
        em.addProperty("rate", getDouble(emitterProps, "SpawnRate", 24.0));
        em.addProperty("lifetime", getDouble(emitterProps, "Lifetime", 1.5));

        double spriteSize = getDouble(renderer.props(), "DefaultSpriteSize", 0.35);
        em.addProperty("width", spriteSize);
        em.addProperty("height", spriteSize);
        em.addProperty("start_speed", getDouble(emitterProps, "InitialSpeed", 2.5));
        em.addProperty("drag", getDouble(emitterProps, "Drag", 0.15));

        JsonArray accel = new JsonArray();
        accel.add(0.0);
        accel.add(getDouble(emitterProps, "GravityZ", -980.0) * 0.01); // UE cm/s^2 -> MC m/s^2
        accel.add(0.0);
        em.add("acceleration", accel);

        // SubImage atlas grid (SubImageSize Vector2D)
        if (renderer.props().has("SubImageSize") && renderer.props().get("SubImageSize").isJsonObject()) {
            JsonObject sub = renderer.props().getAsJsonObject("SubImageSize");
            int cols = Math.max(1, (int) Math.round(getDouble(sub, "X", 1.0)));
            int rows = Math.max(1, (int) Math.round(getDouble(sub, "Y", 1.0)));
            em.addProperty("atlas_columns", cols);
            em.addProperty("atlas_rows", rows);
        }

        em.addProperty("sort_order", getInt(renderer.props(), "SortOrderHint", 0));

        if ("NiagaraRibbonRendererProperties".equals(renderer.className())) {
            JsonObject ribbon = new JsonObject();
            ribbon.addProperty("tension", getDouble(renderer.props(), "CurveTension", 0.0));
            ribbon.addProperty("tessellation_mode", "Automatic");
            em.add("ribbon", ribbon);
        }

        if (floatCurves != null && !floatCurves.isEmpty()) {
            em.add("size_over_life", floatCurves.get(0));
        }

        if (colorCurve != null && colorCurve.has("components")) {
            em.add("color", colorCurve.get("components"));
        } else {
            JsonArray white = new JsonArray();
            white.add(1.0);
            white.add(1.0);
            white.add(1.0);
            white.add(1.0);
            em.add("color", white);
        }

        return em;
    }

    private static JsonObject buildFallbackEmitter(String name, String materialKey) {
        JsonObject em = new JsonObject();
        em.addProperty("name", name);
        em.addProperty("renderer", "sprite");
        em.addProperty("material", materialKey);
        em.addProperty("local_space", false);
        em.addProperty("duration", 2.0);
        em.addProperty("loop", true);
        em.addProperty("max_particles", 1024);
        em.addProperty("rate", 20.0);
        em.addProperty("lifetime", 1.5);
        em.addProperty("width", 0.35);
        em.addProperty("height", 0.35);
        em.addProperty("start_speed", 2.0);
        JsonArray white = new JsonArray();
        white.add(1.0);
        white.add(1.0);
        white.add(1.0);
        white.add(1.0);
        em.add("color", white);
        return em;
    }

    private static @Nullable JsonObject extractRichCurve(@Nullable JsonObject richCurve) {
        if (richCurve == null || !richCurve.has("Keys") || !richCurve.get("Keys").isJsonArray()) return null;
        JsonArray ueKeys = richCurve.getAsJsonArray("Keys");
        if (ueKeys.isEmpty()) return null;
        JsonArray keys = new JsonArray();
        for (JsonElement elem : ueKeys) {
            if (!elem.isJsonObject()) continue;
            JsonObject k = elem.getAsJsonObject();
            JsonObject out = new JsonObject();
            out.addProperty("time", getDouble(k, "Time", 0.0));
            out.addProperty("value", getDouble(k, "Value", 1.0));
            out.addProperty("arrive", getDouble(k, "ArriveTangent", 0.0));
            out.addProperty("leave", getDouble(k, "LeaveTangent", 0.0));
            int interp = getInt(k, "InterpMode", 0);
            out.addProperty("interpolation", interp == 1 ? "constant" : (interp == 2 ? "cubic" : "linear"));
            keys.add(out);
        }
        if (keys.isEmpty()) return null;
        JsonObject curve = new JsonObject();
        curve.add("keys", keys);
        curve.addProperty("pre_wrap", "clamp");
        curve.addProperty("post_wrap", "clamp");
        return curve;
    }

    private static @Nullable JsonObject extractColorCurve(JsonObject props) {
        JsonObject colorCurve = props.has("ColorCurve") && props.get("ColorCurve").isJsonObject()
                ? props.getAsJsonObject("ColorCurve") : props;
        JsonArray components = new JsonArray();
        boolean any = false;
        String[] channels = {"ColorCurves", "RedCurve", "GreenCurve", "BlueCurve", "AlphaCurve"};
        if (colorCurve.has("ColorCurves") && colorCurve.get("ColorCurves").isJsonArray()) {
            JsonArray arr = colorCurve.getAsJsonArray("ColorCurves");
            for (int i = 0; i < 4; i++) {
                JsonObject c = i < arr.size() && arr.get(i).isJsonObject() ? extractRichCurve(arr.get(i).getAsJsonObject()) : null;
                if (c != null) { components.add(c); any = true; }
                else components.add(1.0);
            }
        } else {
            for (int i = 1; i < channels.length; i++) {
                JsonObject c = colorCurve.has(channels[i]) && colorCurve.get(channels[i]).isJsonObject()
                        ? extractRichCurve(colorCurve.getAsJsonObject(channels[i])) : null;
                if (c != null) { components.add(c); any = true; }
                else components.add(1.0);
            }
        }
        if (!any) return null;
        JsonObject wrapper = new JsonObject();
        wrapper.add("components", components);
        return wrapper;
    }

    private static String extractBlendMode(JsonObject matProps) {
        String raw = getString(matProps, "BlendMode", "").toLowerCase(Locale.ROOT);
        if (raw.contains("additive")) return "additive";
        if (raw.contains("modulate")) return "modulate";
        if (raw.contains("opaque")) return "opaque";
        if (raw.contains("alphacomposite") || raw.contains("premultiplied")) return "premultiplied";
        return "alpha";
    }

    private static int rootEmitterOwner(ExportEntry entry, Map<Integer, DecodedExport> byIndex) {
        int cur = entry.outerIndex();
        int guard = 0;
        while (cur > 0 && guard++ < 16) {
            DecodedExport de = byIndex.get(cur);
            if (de == null) break;
            if ("NiagaraEmitter".equals(de.className())) return cur;
            cur = de.entry().outerIndex();
        }
        return entry.outerIndex();
    }

    private static boolean isNiagaraRendererClass(String cls) {
        return "NiagaraSpriteRendererProperties".equals(cls)
                || "NiagaraRibbonRendererProperties".equals(cls)
                || "NiagaraMeshRendererProperties".equals(cls)
                || "NiagaraLightRendererProperties".equals(cls);
    }

    private static String mapRendererType(String cls) {
        return switch (cls) {
            case "NiagaraRibbonRendererProperties" -> "ribbon";
            case "NiagaraMeshRendererProperties" -> "mesh";
            case "NiagaraLightRendererProperties" -> "light";
            default -> "sprite";
        };
    }

    private static boolean isBuiltinStandardDi(String cls) {
        return cls.equals("NiagaraDataInterfaceCurve")
                || cls.equals("NiagaraDataInterfaceColorCurve")
                || cls.equals("NiagaraDataInterfaceVectorCurve")
                || cls.equals("NiagaraDataInterfaceVector2DCurve")
                || cls.equals("NiagaraDataInterfaceVector4Curve")
                || cls.equals("NiagaraDataInterfaceSkeletalMesh")
                || cls.equals("NiagaraDataInterfaceStaticMesh")
                || cls.equals("NiagaraDataInterfaceCollisionQuery")
                || cls.equals("NiagaraDataInterfaceCurlNoise")
                || cls.equals("NiagaraDataInterfaceVectorField")
                || cls.equals("NiagaraDataInterfaceAudioSpectrum")
                || cls.equals("NiagaraDataInterfaceAudioOscilloscope")
                || cls.equals("NiagaraDataInterfaceCamera")
                || cls.equals("NiagaraDataInterfaceLandscape")
                || cls.equals("NiagaraDataInterfaceWater")
                || cls.equals("NiagaraDataInterfacePhysicsField")
                || cls.equals("NiagaraDataInterfaceChaosDestruction")
                || cls.equals("NiagaraDataInterfaceGrid2DCollection")
                || cls.equals("NiagaraDataInterfaceGrid3DCollection")
                || cls.equals("NiagaraDataInterfaceNeighborGrid3D")
                || cls.equals("NiagaraDataInterfaceSimpleCounter")
                || cls.equals("NiagaraDataInterfaceRenderTarget2D")
                || cls.equals("NiagaraDataInterfaceSpline");
    }

    private static boolean getBool(@Nullable JsonObject obj, String key, boolean def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return def;
        try { return obj.get(key).getAsBoolean(); } catch (Exception ignored) { return def; }
    }

    private static int getInt(@Nullable JsonObject obj, String key, int def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return def;
        try { return obj.get(key).getAsInt(); } catch (Exception ignored) { return def; }
    }

    private static double getDouble(@Nullable JsonObject obj, String key, double def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return def;
        try { return obj.get(key).getAsDouble(); } catch (Exception ignored) { return def; }
    }

    private static String getString(@Nullable JsonObject obj, String key, String def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return def;
        try { return obj.get(key).getAsString(); } catch (Exception ignored) { return def; }
    }
}
