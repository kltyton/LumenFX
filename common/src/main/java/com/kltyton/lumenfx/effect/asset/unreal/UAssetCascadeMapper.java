package com.kltyton.lumenfx.effect.asset.unreal;

import static com.kltyton.lumenfx.effect.asset.unreal.CascadeDistribution.*;
import static com.kltyton.lumenfx.effect.asset.unreal.UAssetNiagaraMapper.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/** Direct import of the authored top LOD of a Cascade UParticleSystem. */
final class UAssetCascadeMapper {
    private final Map<Integer, DecodedExport> exports;
    private final Map<String, String> meshes;
    private final Map<String, JsonObject> materialResources;
    private final List<String> warnings;
    private final CascadeDistribution dist;
    private final Set<String> unsupported = new LinkedHashSet<>();

    UAssetCascadeMapper(Map<Integer, DecodedExport> exports, Map<String, String> meshes,
                        Map<String, JsonObject> materialResources, List<String> warnings) {
        this.materialResources = materialResources;
        this.exports = exports;
        this.meshes = meshes;
        this.warnings = warnings;
        this.dist = new CascadeDistribution(exports);
    }

    void append(JsonObject materials, JsonArray emitters, JsonObject sources,
                Set<String> names, Map<Integer, String> blendHints) {
        for (var system : exports.values()) {
            if (!"ParticleSystem".equals(system.className())) continue;
            for (var ref : array(system.props().get("Emitters"))) {
                DecodedExport emitter = exports.get(index(ref));
                if (emitter == null || !emitter.className().equals("ParticleSpriteEmitter")) {
                    warnings.add("Unresolved or unsupported Cascade emitter: " + ref);
                    continue;
                }
                JsonObject props = emitter.props();
                JsonArray levels = array(props.get("LODLevels"));
                if (levels.isEmpty()) continue;
                DecodedExport lod = exports.get(index(levels.get(0)));
                if (lod == null || !lod.className().equals("ParticleLODLevel")
                        || !getBool(lod.props(), "bEnabled", true)) continue;
                DecodedExport required = exports.get(index(lod.props().get("RequiredModule")));
                if (required == null || !required.className().equals("ParticleModuleRequired")) {
                    warnings.add("Missing Cascade RequiredModule for " + emitter.entry().objectName());
                    continue;
                }
                String base = getString(props, "EmitterName", emitter.entry().objectName());
                if (base.isBlank() || base.equals("None")) base = emitter.entry().objectName();
                String name = base;
                for (int suffix = 2; !names.add(name); suffix++) name = base + "_" + suffix;
                String key = "cascade_mat_" + emitters.size();
                JsonObject mapped = build(name, key, lod.props(), required.props());
                if (mapped == null) continue;
                materials.add(key, buildMaterial(required.props(), blendHints, materialResources));
                emitters.add(mapped);
                JsonObject source = new JsonObject();
                source.addProperty("renderer", getString(object(ref), "path", name));
                source.addProperty("lod", 0);
                source.add("modules", lod.props().get("Modules"));
                JsonElement material = required.props().get("Material");
                if (material != null) {
                    source.add("material", material);
                    String path = getString(object(material), "path", "");
                    if (index(material) < 0 && !materialResources.containsKey(path)) {
                        warnings.add("External Cascade material " + path + " for " + name
                                + " is not embedded. Using lumenfx:core/color with inferred blend and no source textures.");
                    }
                }
                sources.add(name, source);
            }
        }
        if (!unsupported.isEmpty()) warnings.add("Cascade modules or features without a direct equivalent: "
                + String.join(", ", unsupported));
    }

    private @Nullable JsonObject build(String name, String material, JsonObject lod, JsonObject required) {
        JsonObject out = new JsonObject();
        out.addProperty("name", name);
        out.addProperty("material", material);
        out.addProperty("local_space", getBool(required, "bUseLocalSpace", false));
        out.addProperty("renderer", "sprite");
        int typeId = index(lod.get("TypeDataModule"));
        if (typeId != 0) {
            DecodedExport type = exports.get(typeId);
            String cls = type == null ? "external TypeDataModule" : type.className();
            switch (cls) {
                case "ParticleModuleTypeDataGpu" -> { /* GPU sprites use ordinary Cascade sprite modules. */ }
                case "ParticleModuleTypeDataRibbon" -> out.addProperty("renderer", "ribbon");
                case "ParticleModuleTypeDataBeam2" -> {
                    out.addProperty("renderer", "beam");
                    unsupported.add("beam endpoints and noise");
                }
                case "ParticleModuleTypeDataMesh" -> {
                    JsonObject binding = meshBindings(type.props(), name, meshes, warnings);
                    if (binding == null) return null;
                    out.addProperty("renderer", "mesh");
                    out.add("mesh", binding);
                }
                default -> {
                    warnings.add("Skipped Cascade emitter " + name + " with unsupported renderer " + cls);
                    return null;
                }
            }
        }
        double duration = getDouble(required, "EmitterDuration", 1);
        int loops = getInt(required, "EmitterLoops", 0);
        if (duration <= 0) {
            warnings.add("Skipped Cascade emitter " + name + " with zero or negative duration. "
                    + "Unbounded Cascade particle lifetimes require explicit runtime control.");
            return null;
        }
        out.addProperty("delay", getDouble(required, "EmitterDelay", 0));
        out.addProperty("duration", duration * Math.max(1, loops));
        out.addProperty("loop", loops == 0);
        out.addProperty("atlas_columns", Math.max(1, getInt(required, "SubImages_Horizontal", 1)));
        out.addProperty("atlas_rows", Math.max(1, getInt(required, "SubImages_Vertical", 1)));
        DecodedExport spawn = exports.get(index(lod.get("SpawnModule")));
        if (spawn == null && !required.has("SpawnRate") && !required.has("BurstList")) {
            warnings.add("Missing Cascade SpawnModule for " + name);
            return null;
        }
        JsonObject settings = spawn == null ? required : spawn.props();
        if (getBool(settings, "bEnabled", true)) {
            var rate = dist.scalar(settings.get(spawn == null ? "SpawnRate" : "Rate"), 20, 1);
            out.add("rate", product(rate, dist.scalar(settings.get("RateScale"), 1, 1)));
            JsonArray bursts = new JsonArray();
            var scale = dist.scalar(settings.get("BurstScale"), 1, 1);
            for (JsonElement e : array(settings.get("BurstList"))) {
                var entry = object(e);
                int high = getInt(entry, "Count", 0);
                if (high <= 0) continue;
                int low = getInt(entry, "CountLow", -1);
                if (low < 0) low = high;
                JsonObject burst = new JsonObject();
                burst.addProperty("time", duration * getDouble(entry, "Time", 0));
                burst.addProperty("cycles", Math.max(1, loops));
                burst.addProperty("interval", duration);
                JsonObject count = new JsonObject();
                count.addProperty("min", Math.min(low, high));
                count.addProperty("max", high);
                burst.add("count", product(count, scale));
                bursts.add(burst);
            }
            if (!bursts.isEmpty()) out.add("bursts", bursts);
        }
        boolean square = "PSA_Square".equals(getString(required, "ScreenAlignment", "PSA_Square"));
        for (var ref : array(lod.get("Modules"))) {
            DecodedExport module = exports.get(index(ref));
            if (module == null) {
                if (index(ref) != 0) unsupported.add("unresolved module " + getString(object(ref), "path", ""));
                continue;
            }
            if (!getBool(module.props(), "bEnabled", true)) continue;
            apply(out, module.className(), module.props(), square);
        }
        return out;
    }

    private void apply(JsonObject out, String cls, JsonObject props, boolean square) {
        switch (cls) {
            case "ParticleModuleLifetime" -> out.add("lifetime", dist.scalar(props.get("Lifetime"), 1, 1));
            case "ParticleModuleSize" -> {
                var size = props.get("StartSize");
                out.add("width", dist.channel(size, "X", 25, .01));
                out.add("height", dist.channel(size, square ? "X" : "Y", 25, .01));
            }
            case "ParticleModuleSizeMultiplyLife" -> out.add("size_over_life", dist.channel(props.get("LifeMultiplier"), "X", 1, 1));
            case "ParticleModuleRotation" -> out.add("rotation", dist.scalar(props.get("StartRotation"), 0, Math.PI * 2));
            case "ParticleModuleRotationRate" -> out.add("angular_velocity", dist.scalar(props.get("StartRotationRate"), 0, Math.PI * 2));
            case "ParticleModuleVelocity" -> {
                out.add("velocity_min", vector(props.get("StartVelocity"), "min"));
                out.add("velocity_max", vector(props.get("StartVelocity"), "max"));
                out.add("start_speed", dist.scalar(props.get("StartVelocityRadial"), 0, .01));
            }
            case "ParticleModuleLocationPrimitiveSphere" -> {
                JsonObject shape = new JsonObject();
                shape.addProperty("type", getBool(props, "Negative_Z", true) ? "sphere" : "hemisphere");
                var radius = dist.scalar(props.get("StartRadius"), 0, .01);
                shape.addProperty("radius", bound(radius, "max"));
                shape.addProperty("surface", getBool(props, "SurfaceOnly", false));
                out.add("shape", shape);
                if (getBool(props, "Velocity", false)) {
                    out.add("start_speed", product(radius, dist.scalar(props.get("VelocityScale"), 1, 1)));
                }
            }
            case "ParticleModuleAcceleration", "ParticleModuleAccelerationConstant" ->
                    out.add("acceleration", vector(props.get("Acceleration"), "max"));
            case "ParticleModuleAccelerationDrag" -> out.add("drag", dist.scalar(props.get("DragCoefficient"), 0, 1));
            case "ParticleModuleColor" -> out.add("start_color", color(props.get("StartColor"), props.get("StartAlpha")));
            case "ParticleModuleColorOverLife" -> out.add("color", color(props.get("ColorOverLife"), props.get("AlphaOverLife")));
            case "ParticleModuleColorScaleOverLife" -> {
                JsonArray scale = color(props.get("ColorScaleOverLife"), props.get("AlphaScaleOverLife"));
                if (out.get("color") instanceof JsonArray base) {
                    for (int i = 0; i < 4; i++) scale.set(i, product(base.get(i), scale.get(i)));
                }
                out.add("color", scale);
            }
            case "ParticleModuleSubUV" -> out.add("atlas_frame", dist.scalar(props.get("SubImageIndex"), 0, 1));
            case "ParticleModuleSpawnPerUnit" -> {
                double unit = getDouble(props, "UnitScalar", 50);
                if (unit > 0) out.add("rate_over_distance", dist.scalar(props.get("SpawnPerUnit"), 0, 100 / unit));
            }
            default -> unsupported.add(cls);
        }
    }

    private JsonArray color(JsonElement rgb, JsonElement alpha) {
        JsonArray values = new JsonArray();
        for (String axis : List.of("X", "Y", "Z")) values.add(dist.channel(rgb, axis, 1, 1));
        values.add(dist.scalar(alpha, 1, 1));
        return values;
    }

    // Cascade's +Z is up and distances are expressed in centimetres.
    private JsonArray vector(JsonElement raw, String side) {
        JsonArray values = new JsonArray();
        for (String axis : List.of("X", "Z", "Y")) values.add(bound(dist.channel(raw, axis, 0, .01), side));
        return values;
    }

    private double bound(JsonElement value, String side) {
        JsonObject obj = object(value);
        JsonElement v = obj.has(side) ? obj.get(side) : value;
        JsonArray keys = array(object(v).get("keys"));
        if (!keys.isEmpty()) {
            unsupported.add("time-varying vector bounds (first key used)");
            v = object(keys.get(0)).get("value");
        }
        return number(v, 0);
    }

    private static JsonElement product(JsonElement a, JsonElement b) {
        if (number(b, Double.NaN) == 1) return a;
        if (number(a, Double.NaN) == 1) return b;
        if (a.isJsonPrimitive() && b.isJsonPrimitive()) return new JsonPrimitive(a.getAsDouble() * b.getAsDouble());
        JsonArray factors = new JsonArray();
        factors.add(a);
        factors.add(b);
        JsonObject product = new JsonObject();
        product.add("multiply", factors);
        return product;
    }
}
