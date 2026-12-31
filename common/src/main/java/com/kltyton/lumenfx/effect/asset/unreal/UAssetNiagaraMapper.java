package com.kltyton.lumenfx.effect.asset.unreal;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetPackage.ExportEntry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Maps a parsed Unreal Engine {@link UAssetPackage} (containing {@code UParticleSystem}, {@code UNiagaraSystem},
 * renderer properties, curves, and material references) into a standard LumenFX {@code format_version = 1}
 * effect {@link JsonObject} directly readable by {@code EffectJson.read(...)}.
 *
 * <p>Preserves Unreal import diagnostics under {@code unreal_uasset_metadata} (source package info,
 * detected Niagara script names, custom HLSL / Blueprint DataInterfaces that benefit from the full
 * offline {@code tools/compiler/LumenFx.Compiler} pipeline).</p>
 */
public final class UAssetNiagaraMapper {
    private static final Gson PRETTY_GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public record MappedEffect(JsonObject effectJson, List<String> warnings, int mappedEmitterCount) {
        public String toPrettyJson() {
            return PRETTY_GSON.toJson(effectJson);
        }
    }

    record DecodedExport(ExportEntry entry, String className, JsonObject props) { }

    public static MappedEffect map(UAssetPackage pkg, String effectName) {
        return map(pkg, effectName, Map.of());
    }

    /** Keys are Unreal object paths. Values identify previously exported LumenFX static mesh resources. */
    public static MappedEffect map(UAssetPackage pkg, String effectName, Map<String, String> meshResources) {
        return map(pkg, effectName, meshResources, Map.of());
    }

    /** Supply baked LumenFX materials keyed by the complete Unreal object path. */
    public static MappedEffect map(UAssetPackage pkg, String effectName, Map<String, String> meshResources,
                                   Map<String, JsonObject> materialResources) {
        List<String> warnings = new ArrayList<>();
        List<DecodedExport> decoded = new ArrayList<>(pkg.exports().size());
        Map<Integer, DecodedExport> byPackageIndex = new LinkedHashMap<>();
        for (ExportEntry entry : pkg.exports()) {
            String cls = pkg.resolveClassName(entry);
            // Editor graph objects and script bytecode only need export identity here.
            // Their custom binary payloads are handled by the offline compiler.
            boolean mappedClass = cls.startsWith("Particle") || cls.startsWith("Distribution")
                    || isNiagaraRendererClass(cls) || "NiagaraSystem".equals(cls) || "NiagaraEmitter".equals(cls)
                    || "NiagaraDataInterfaceCurve".equals(cls) || "NiagaraDataInterfaceColorCurve".equals(cls)
                    || "MaterialInstanceConstant".equals(cls) || "Material".equals(cls);
            JsonObject props = mappedClass ? UAssetPropertyReader.readExportProperties(pkg, entry, warnings)
                    : new JsonObject();
            DecodedExport de = new DecodedExport(entry, cls, props);
            decoded.add(de);
            byPackageIndex.put(entry.index() + 1, de);
        }

        JsonObject root = new JsonObject();
        root.addProperty("format_version", 1);

        JsonObject materials = new JsonObject();
        JsonArray emitters = new JsonArray();

        // Collect curves & material hints by outer emitter index
        Map<Integer, List<JsonObject>> floatCurvesByOuter = new LinkedHashMap<>();
        Map<Integer, JsonObject> colorCurvesByOuter = new LinkedHashMap<>();
        Map<Integer, String> materialBlendHints = new LinkedHashMap<>();
        Map<Integer, JsonObject> emitterHandles = new LinkedHashMap<>();
        List<String> detectedVmScripts = new ArrayList<>();
        List<String> customDis = new ArrayList<>();

        for (DecodedExport de : decoded) {
            String cls = de.className();
            if ("NiagaraSystem".equals(cls) && de.props().get("EmitterHandles") instanceof JsonArray handles) {
                for (JsonElement element : handles) {
                    if (!(element instanceof JsonObject handle)) continue;
                    JsonElement instance = handle.get("VersionedInstance") instanceof JsonObject version
                            ? version.get("Emitter") : handle.get("Instance");
                    if (instance instanceof JsonObject ref && getInt(ref, "index", 0) > 0) {
                        emitterHandles.put(getInt(ref, "index", 0), handle);
                    }
                }
            } else if ("NiagaraDataInterfaceCurve".equals(cls)) {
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

        Set<String> emitterNames = new HashSet<>();
        JsonObject rendererSources = new JsonObject();
        JsonArray compiledRenderers = new JsonArray();
        int emitterOrdinal = 0;
        for (DecodedExport renderer : rendererExports) {
            int ownerIdx = rootEmitterOwner(renderer.entry(), byPackageIndex);
            DecodedExport ownerEmitter = byPackageIndex.get(ownerIdx);
            JsonObject handle = emitterHandles.get(ownerIdx);
            if (!getBool(handle, "bIsEnabled", true) || !getBool(renderer.props(), "bIsEnabled", true)) continue;
            JsonObject emitterProps = ownerEmitter != null ? emitterProperties(ownerEmitter.props(), handle) : null;
            if (emitterProps != null && emitterProps.get("RendererProperties") instanceof JsonArray refs
                    && !references(refs, renderer.entry().index() + 1)) continue;
            String path = pkg.resolveObjectPath(renderer.entry().index() + 1);
            // Lights, decals, volumes, components and plugin-specific renderers bind
            // particle attributes in the compiled Niagara program. An analytic emitter
            // cannot supply those bindings. Preserve their source data for the compiler.
            String rendererType = mapRendererType(renderer.className());
            if (rendererType == null) {
                JsonObject record = new JsonObject();
                record.addProperty("renderer", path);
                record.addProperty("class", renderer.className());
                record.add("properties", renderer.props());
                compiledRenderers.add(record);
                warnings.add(path + " (" + renderer.className() + ") requires the offline Niagara compiler. "
                        + "Its bindings are preserved in unreal_uasset_metadata.compiler_renderers.");
                continue;
            }
            if (renderer.props().size() == 0) {
                warnings.add("No tagged properties decoded for " + path + ". Skipped this renderer.");
                continue;
            }
            JsonObject mesh = null;
            if ("NiagaraMeshRendererProperties".equals(renderer.className())) {
                mesh = meshBindings(renderer.props(), path, meshResources, warnings);
                if (mesh == null) continue;
            }
            String baseName = ownerEmitter != null ? ownerEmitter.entry().objectName() : renderer.entry().objectName();
            baseName = getString(handle, "Name", baseName);
            if (baseName.isEmpty()) baseName = effectName + "_emitter_" + emitterOrdinal;

            // One Niagara emitter can drive multiple renderers. LF looks emitters up by unique name.
            String name = baseName;
            if (!emitterNames.add(name)) {
                String qualified = baseName + "_" + renderer.entry().objectName();
                name = qualified;
                for (int suffix = 2; !emitterNames.add(name); suffix++) name = qualified + "_" + suffix;
            }
            String matKey = "ue_mat_" + emitterOrdinal;
            JsonObject matObj = buildMaterial(renderer.props(), materialBlendHints, materialResources);
            materials.add(matKey, matObj);

            JsonObject source = new JsonObject();
            source.addProperty("renderer", path);
            if (mesh != null) source.add("meshes", meshSlots(renderer.props()));
            JsonElement material = renderer.props().get("Material");
            if (material != null && material.isJsonObject()) {
                JsonObject ref = material.getAsJsonObject();
                source.add("material", ref);
                if (getInt(ref, "index", 0) < 0 && !materialResources.containsKey(getString(ref, "path", ""))) {
                    warnings.add("External material " + getString(ref, "path", "") + " for " + name
                            + " is not embedded. Using lumenfx:core/color with inferred blend and no source textures.");
                }
            }
            rendererSources.add(name, source);
            JsonObject emObj = buildEmitter(
                    name,
                    rendererType,
                    renderer,
                    emitterProps,
                    matKey,
                    floatCurvesByOuter.get(ownerIdx),
                    colorCurvesByOuter.get(ownerIdx)
            );
            if (mesh != null) emObj.add("mesh", mesh);
            emitters.add(emObj);
            emitterOrdinal++;
        }

        boolean cascade = decoded.stream().anyMatch(e -> "ParticleSystem".equals(e.className()));
        if (cascade) {
            new UAssetCascadeMapper(byPackageIndex, meshResources, materialResources, warnings)
                    .append(materials, emitters, rendererSources, emitterNames, materialBlendHints);
        }

        // Keep the diagnostics, but never count synthetic sprites as imported renderers.
        if (emitters.isEmpty()) {
            boolean hasNiagara = decoded.stream().anyMatch(d ->
                    d.className().contains("Niagara") || d.entry().objectName().contains("Niagara"));
            if (cascade) {
                warnings.add("No enabled, supported Cascade renderers could be mapped from this package.");
            } else if (!hasNiagara) {
                warnings.add("No ParticleSystem, NiagaraSystem, NiagaraEmitter, or Niagara renderer exports found in package '" + pkg.summary().folderName() + "'");
            } else if (rendererExports.isEmpty()) {
                warnings.add("Niagara package has no decoded renderer properties. Export the system in Unreal or use the offline compiler.");
            } else {
                warnings.add("No enabled, supported Niagara renderers could be mapped from this package.");
            }
        }

        if (!detectedVmScripts.isEmpty()) {
            warnings.add("Niagara scripts are listed as metadata only. The direct importer uses tagged properties "
                    + "and defaults for missing values. It does not execute the Niagara graph or VectorVM bytecode.");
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
        meta.add("renderer_sources", rendererSources);
        if (!compiledRenderers.isEmpty()) meta.add("compiler_renderers", compiledRenderers);
        JsonArray scriptsArr = new JsonArray();
        detectedVmScripts.forEach(scriptsArr::add);
        meta.add("niagara_scripts", scriptsArr);
        JsonArray warnArr = new JsonArray();
        warnings.forEach(warnArr::add);
        meta.add("warnings", warnArr);
        root.add("unreal_uasset_metadata", meta);

        return new MappedEffect(root, List.copyOf(warnings), emitters.size());
    }

    private static JsonObject emitterProperties(JsonObject emitter, @Nullable JsonObject handle) {
        if (!(emitter.get("VersionData") instanceof JsonArray versions)) return emitter;
        String id = handle != null && handle.get("VersionedInstance") instanceof JsonObject ref
                ? getString(ref, "Version", "") : getString(emitter, "ExposedVersion", "");
        for (var entry : versions) {
            if (!(entry instanceof JsonObject version)) continue;
            if (versions.size() == 1 || (version.get("Version") instanceof JsonObject tag
                    && id.equals(getString(tag, "VersionGuid", "")))) return version;
        }
        return emitter;
    }

    private static boolean references(JsonArray refs, int index) {
        for (var element : refs) {
            if (element instanceof JsonObject ref && getInt(ref, "index", 0) == index) return true;
        }
        return false;
    }

    // Before FNiagaraMeshRendererMeshProperties, Niagara and Cascade stored a single Mesh.
    private static JsonArray meshSlots(JsonObject renderer) {
        if (renderer.get("Meshes") instanceof JsonArray slots) return slots;
        JsonArray slots = new JsonArray();
        if (renderer.get("Mesh") instanceof JsonObject mesh) {
            JsonObject item = new JsonObject();
            item.add("Mesh", mesh);
            slots.add(item);
        }
        return slots;
    }

    static @Nullable JsonObject meshBindings(JsonObject renderer, String path, Map<String, String> resources,
                                            List<String> warnings) {
        JsonArray entries = new JsonArray();
        for (var element : meshSlots(renderer)) {
            if (!(element instanceof JsonObject item) || !(item.get("Mesh") instanceof JsonObject ref)
                    || getString(ref, "path", "").isBlank()) {
                warnings.add(path + " has an unresolved mesh slot. Export its geometry with the offline compiler.");
                return null;
            }
            String source = getString(ref, "path", "");
            String resource = resources.get(source);
            if (resource == null || !resource.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) {
                warnings.add(path + " requires a static mesh resource for " + source
                        + ". Supply the exported mesh ID in the mesh map. Skipped this renderer.");
                return null;
            }
            JsonObject entry = new JsonObject();
            entry.addProperty("asset", resource);
            if (item.get("Scale") instanceof JsonObject scale) {
                JsonArray xyz = new JsonArray();
                for (String axis : List.of("X", "Y", "Z")) xyz.add(getDouble(scale, axis, 1));
                entry.add("scale", xyz);
            }
            entries.add(entry);
        }
        if (entries.isEmpty()) {
            warnings.add(path + " has no decoded mesh slots. Export its geometry with the offline compiler.");
            return null;
        }
        JsonObject mesh = new JsonObject();
        mesh.add("entries", entries);
        return mesh;
    }

    static JsonObject buildMaterial(JsonObject rendererProps, Map<Integer, String> blendHints,
                                    Map<String, JsonObject> resources) {
        String blend = "alpha";
        JsonElement matRef = rendererProps.get("Material");
        if (matRef != null && matRef.isJsonObject()) {
            JsonObject ref = matRef.getAsJsonObject();
            String path = getString(ref, "path", "");
            JsonObject baked = resources.get(path);
            if (baked != null) {
                if (!baked.has("fragment_shader") || !baked.get("fragment_shader").isJsonPrimitive()
                        || !baked.getAsJsonPrimitive("fragment_shader").isString()
                        || baked.get("fragment_shader").getAsString().isBlank()) {
                    throw new IllegalArgumentException("Missing fragment_shader for material " + path);
                }
                return baked.deepCopy();
            }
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

    private static JsonObject buildEmitter(String name, String rendererType, DecodedExport renderer,
                                           @Nullable JsonObject emitterProps,
                                           String materialKey, @Nullable List<JsonObject> floatCurves,
                                           @Nullable JsonObject colorCurve) {
        JsonObject em = new JsonObject();
        em.addProperty("name", name);
        em.addProperty("renderer", rendererType);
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
        return cls.startsWith("Niagara") && cls.endsWith("RendererProperties");
    }

    private static @Nullable String mapRendererType(String cls) {
        return switch (cls) {
            case "NiagaraSpriteRendererProperties" -> "sprite";
            case "NiagaraRibbonRendererProperties" -> "ribbon";
            case "NiagaraMeshRendererProperties" -> "mesh";
            default -> null;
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

    static boolean getBool(@Nullable JsonObject obj, String key, boolean def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return def;
        try { return obj.get(key).getAsBoolean(); } catch (Exception ignored) { return def; }
    }

    static int getInt(@Nullable JsonObject obj, String key, int def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return def;
        try { return obj.get(key).getAsInt(); } catch (Exception ignored) { return def; }
    }

    static double getDouble(@Nullable JsonObject obj, String key, double def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return def;
        try { return obj.get(key).getAsDouble(); } catch (Exception ignored) { return def; }
    }

    static String getString(@Nullable JsonObject obj, String key, String def) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonPrimitive()) return def;
        try { return obj.get(key).getAsString(); } catch (Exception ignored) { return def; }
    }
}
