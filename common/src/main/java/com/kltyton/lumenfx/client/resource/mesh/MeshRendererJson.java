package com.kltyton.lumenfx.client.resource.mesh;

import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import com.kltyton.lumenfx.effect.niagara.parameter.store.NiagaraParameterLayout.Key;

import com.google.gson.JsonElement;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.kltyton.lumenfx.client.resource.niagara.ScriptParameterStoreJson;
import com.kltyton.lumenfx.effect.render.mesh.MeshRendererSettings;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.effect.render.mesh.nanite.NaniteRendererSettings;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import java.util.ArrayList;
import java.util.Locale;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.function.Function;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

public final class MeshRendererJson {
    private static final Vec3 DEFAULT_LOCKED_AXIS = new Vec3(0, 0, 1);
    private static final Vec3 DEFAULT_ONE_VEC = new Vec3(1, 1, 1);
    private static final MeshRendererSettings.Rotation IDENTITY_ROTATION = new MeshRendererSettings.Rotation(0, 0, 0, 1);
    private static final MeshRendererSettings.IntegerBinding ZERO_INT_BINDING = new MeshRendererSettings.IntegerBinding(null, 0);

    private MeshRendererJson() { }

    public static MeshRendererSettings read(JsonObject root, Function<Identifier, StaticMeshAsset> assets) {
        return read(root, assets, Map.of());
    }

    public static MeshRendererSettings read(JsonObject root, Function<Identifier, StaticMeshAsset> assets,
                                            Map<String, MaterialDefinition> definitions) {
        var entries = root.has("entries") && root.get("entries").isJsonArray()
                ? entries(root.getAsJsonArray("entries"), assets, definitions)
                : List.<MeshRendererSettings.Entry>of();
        MeshRendererSettings.ArrayBinding array = null;
        if (root.get("mesh_array") instanceof JsonObject source) {
            var values = new LinkedHashMap<String, List<MeshRendererSettings.Entry>>();
            for (var entry : source.getAsJsonObject("values").entrySet())
                values.put(SourceNames.canonical(entry.getKey()), entries(entry.getValue().getAsJsonArray(), assets, definitions));
            array = new MeshRendererSettings.ArrayBinding(ScriptParameterStoreJson.key(source.getAsJsonObject("slot")), values);
        }
        var overrides = new ArrayList<MeshRendererSettings.MaterialBinding>();
        if (root.has("override_materials") && root.get("override_materials").isJsonArray())
            for (JsonElement value : root.getAsJsonArray("override_materials")) overrides.add(binding(value.getAsJsonObject()));
        Map<String, String> remap = new LinkedHashMap<>();
        if (root.has("material_remap") && root.get("material_remap").isJsonObject())
            for (var value : root.getAsJsonObject("material_remap").entrySet()) remap.put(value.getKey(), value.getValue().getAsString());
        Map<String, String> dynamicMaterials = new LinkedHashMap<>();
        if (root.has("dynamic_materials") && root.get("dynamic_materials").isJsonObject())
            for (var value : root.getAsJsonObject("dynamic_materials").entrySet())
                dynamicMaterials.put(SourceNames.canonical(value.getKey()), value.getValue().getAsString());
        var facing = hasNonNull(root, "facing_mode")
                ? MeshRendererSettings.Facing.valueOf(enumName(root, "facing_mode"))
                : MeshRendererSettings.Facing.DEFAULT;
        boolean lockedAxisEnabled = bool(root, "locked_axis_enabled", false);
        Vec3 lockedAxis = vectorOrDefault(root.get("locked_axis"), DEFAULT_LOCKED_AXIS);
        var lockedAxisSpace = hasNonNull(root, "locked_axis_space")
                ? MeshRendererSettings.AxisSpace.valueOf(enumName(root, "locked_axis_space"))
                : MeshRendererSettings.AxisSpace.SIMULATION;
        Vec3 boundsScale = vectorOrDefault(root.get("bounds_scale"), DEFAULT_ONE_VEC);
        boolean frustumCulling = bool(root, "frustum_culling", true);
        boolean castShadows = bool(root, "cast_shadows", true);
        return new MeshRendererSettings(entries, facing,
                lockedAxisEnabled, lockedAxis,
                lockedAxisSpace, boundsScale,
                frustumCulling, castShadows, nullable(root, "meshes_binding"), overrides, remap,
                hasNonNull(root, "scene_transforms") ? MeshRendererSettings.SceneTransforms.valueOf(enumName(root, "scene_transforms"))
                        : MeshRendererSettings.SceneTransforms.LEGACY, dynamicMaterials,
                hasNonNull(root, "material_variant") ? root.get("material_variant").getAsString() : "mesh", array,
                root.get("native_nanite") instanceof JsonObject nanite ? nanite(nanite) : null);
    }

    private static NaniteRendererSettings nanite(JsonObject source) {
        var bindings = new ArrayList<NaniteRendererSettings.InstanceFloat>();
        for (var value : source.getAsJsonArray("instance_floats")) {
            var binding = value.getAsJsonObject();
            var parameter = binding.get("parameter") instanceof JsonObject key ? ScriptParameterStoreJson.key(key) : null;
            bindings.add(new NaniteRendererSettings.InstanceFloat(parameter, binding.get("component").getAsInt(),
                    binding.get("default").getAsFloat()));
        }
        var meshParameters = new LinkedHashMap<Integer, Key>();
        if (source.get("mesh_parameters") instanceof JsonObject parameters)
            for (var entry : parameters.entrySet())
                meshParameters.put(Integer.parseInt(entry.getKey()), ScriptParameterStoreJson.key(entry.getValue().getAsJsonObject()));
        return new NaniteRendererSettings(bindings, meshParameters);
    }

    private static List<MeshRendererSettings.Entry> entries(JsonArray source, Function<Identifier, StaticMeshAsset> assets,
                                                             Map<String, MaterialDefinition> definitions) {
        var entries = new ArrayList<MeshRendererSettings.Entry>(source.size());
        for (JsonElement element : source) {
            JsonObject value = element.getAsJsonObject();
            var materials = materialBindings(value);
            MeshRendererSettings.Rotation rot;
            if (hasNonNull(value, "rotation")) {
                var rotation = value.getAsJsonArray("rotation");
                if (rotation.size() != 4) throw new JsonParseException("Mesh rotation must have four components");
                rot = new MeshRendererSettings.Rotation(rotation.get(0).getAsFloat(), rotation.get(1).getAsFloat(),
                        rotation.get(2).getAsFloat(), rotation.get(3).getAsFloat());
            } else {
                rot = IDENTITY_ROTATION;
            }
            StaticMeshAsset resolved = asset(value, assets, definitions, materials);
            var pivotSpace = hasNonNull(value, "pivot_space")
                    ? MeshRendererSettings.PivotSpace.valueOf(enumName(value, "pivot_space"))
                    : MeshRendererSettings.PivotSpace.MESH;
            var lodMode = hasNonNull(value, "lod_mode")
                    ? MeshRendererSettings.LodMode.valueOf(enumName(value, "lod_mode"))
                    : MeshRendererSettings.LodMode.LOD_LEVEL;
            var lodLevel = value.get("lod_level") instanceof JsonObject obj ? integerBinding(obj) : ZERO_INT_BINDING;
            var lodBias = value.get("lod_bias") instanceof JsonObject obj ? integerBinding(obj) : ZERO_INT_BINDING;
            float lodDistanceFactor = hasNonNull(value, "lod_distance_factor") ? value.get("lod_distance_factor").getAsFloat() : 1.0f;
            boolean useLodRange = bool(value, "use_lod_range", false);
            int lodMin = hasNonNull(value, "lod_range_min") ? value.get("lod_range_min").getAsInt() : 0;
            int lodMax = hasNonNull(value, "lod_range_max") ? value.get("lod_range_max").getAsInt() : lodMin;
            entries.add(new MeshRendererSettings.Entry(resolved,
                    nullable(value, "asset_binding"), materials, vectorOrDefault(value.get("scale"), DEFAULT_ONE_VEC),
                    rot, vectorOrDefault(value.get("pivot"), Vec3.ZERO),
                    pivotSpace, lodMode, lodLevel, lodBias,
                    lodDistanceFactor, useLodRange, lodMin, lodMax));
        }
        return List.copyOf(entries);
    }

    private static MeshRendererSettings.MaterialBinding binding(JsonObject value) {
        return new MeshRendererSettings.MaterialBinding(nullable(value, "material"), nullable(value, "user_parameter"), nullable(value, "default_material"),
                hasNonNull(value, "material_variant") ? value.get("material_variant").getAsString() : "mesh");
    }

    public static @Nullable StaticMeshAsset asset(JsonObject value, Function<Identifier, StaticMeshAsset> assets,
                                                   Map<String, MaterialDefinition> definitions) {
        return asset(value, assets, definitions, materialBindings(value));
    }

    private static ArrayList<MeshRendererSettings.MaterialBinding> materialBindings(JsonObject value) {
        var result = new ArrayList<MeshRendererSettings.MaterialBinding>();
        JsonElement raw = value.get("materials");
        if (raw != null && raw.isJsonArray()) {
            for (JsonElement material : raw.getAsJsonArray()) {
                result.add(binding(material.getAsJsonObject()));
            }
        }
        return result;
    }

    private static @Nullable StaticMeshAsset asset(JsonObject value, Function<Identifier, StaticMeshAsset> assets,
            Map<String, MaterialDefinition> definitions, java.util.List<MeshRendererSettings.MaterialBinding> materials) {
        String name = nullable(value, "asset");
        StaticMeshAsset resolved = name == null ? null : assets.apply(Identifier.parse(name));
        if (resolved == null || definitions.isEmpty()) return resolved;
        var slots = new ArrayList<StaticMeshAsset.MaterialSlot>();
        for (int index = 0; index < resolved.materials().size(); index++) {
            var slot = resolved.materials().get(index);
            String materialName = index < materials.size() ? materials.get(index).defaultMaterial() : null;
            MaterialDefinition material = materialName == null ? slot.material() : definitions.get(materialName);
            if (materialName != null && material == null) throw new JsonParseException("Unknown mesh default material " + materialName);
            slots.add(new StaticMeshAsset.MaterialSlot(slot.name(), slot.importedName(), material));
        }
        String fallbackName = nullable(value, "fallback_material");
        MaterialDefinition fallback = fallbackName == null ? resolved.fallbackMaterial() : definitions.get(fallbackName);
        if (fallbackName != null && fallback == null) throw new JsonParseException("Unknown mesh fallback material " + fallbackName);
        return new StaticMeshAsset(slots, resolved.lods(), resolved.minimumLod(), resolved.overrideMinimumLod(),
                resolved.lodGroup(), resolved.automaticLodScreenSizes(), resolved.renderBounds(), resolved.extendedBounds(),
                fallback, resolved.qualityMinimumLod(), resolved.sampling(), resolved.streaming(), resolved.nanite());
    }

    private static MeshRendererSettings.IntegerBinding integerBinding(JsonObject value) {
        return new MeshRendererSettings.IntegerBinding(nullable(value, "name"), hasNonNull(value, "value") ? value.get("value").getAsInt() : 0);
    }

    private static boolean hasNonNull(JsonObject value, String key) {
        return value.has(key) && !value.get(key).isJsonNull();
    }

    private static boolean bool(JsonObject value, String key, boolean fallback) {
        return hasNonNull(value, key) ? value.get(key).getAsBoolean() : fallback;
    }

    private static @Nullable String nullable(JsonObject value, String key) {
        return !hasNonNull(value, key) ? null : value.get(key).getAsString();
    }

    private static String enumName(JsonObject value, String key) { return value.get(key).getAsString().toUpperCase(Locale.ROOT); }

    private static Vec3 vectorOrDefault(@Nullable JsonElement element, Vec3 fallback) {
        if (element == null || element.isJsonNull()) return fallback;
        var value = element.getAsJsonArray();
        if (value.size() != 3) throw new JsonParseException("Mesh transform vector must have three components");
        return new Vec3(value.get(0).getAsDouble(), value.get(1).getAsDouble(), value.get(2).getAsDouble());
    }
}
