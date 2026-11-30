package com.kltyton.lumenfx.client.resource;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.asset.EffectEmitterJson;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.effect.render.MaterialFog;
import com.kltyton.lumenfx.effect.render.TranslucencyPass;
import com.kltyton.lumenfx.effect.render.light.LightRendererSettings;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshAsset;
import com.kltyton.lumenfx.effect.noise.VectorFieldVolume;
import com.kltyton.lumenfx.effect.unity.UnityShapeTexture;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/**
 * Translates legacy top-level LumenFX scene fields ({@code gaussian_splats}/{@code splats},
 * {@code grooms}/{@code hair}, {@code volumes}, {@code decals}, and {@code lights}) into
 * unified {@link MaterialDefinition} and {@link EmitterDefinition} entries so legacy standalone
 * and composite JSON assets load and render across all OpenGL and Vulkan targets.
 */
final class LegacySceneEffectJson {
    private static final String GAUSSIAN_SPLAT_GLSL = """
            vec2 p = vUv * 2.0 - 1.0;
            float r2 = dot(p, p);
            if (r2 > 1.0) discard;
            float g = exp(-r2 * 4.2);
            fragColor = vec4(vColor.rgb, clamp(vColor.a * g, 0.0, 1.0));
            """;

    private static final String VOLUME_CLOUD_GLSL = """
            vec2 p = vUv * 2.0 - 1.0;
            float r2 = dot(p, p);
            if (r2 > 1.0) discard;
            float soft = exp(-r2 * 2.4) * (1.0 - r2) * lfx_soft_particle_alpha();
            fragColor = vec4(vColor.rgb, clamp(vColor.a * soft, 0.0, 1.0));
            """;

    private static final String DECAL_DISC_GLSL = """
            vec2 p = vUv * 2.0 - 1.0;
            float r = length(p);
            if (r > 1.0) discard;
            float ring = smoothstep(1.0, 0.55, r);
            fragColor = vec4(vColor.rgb, clamp(vColor.a * ring, 0.0, 1.0));
            """;

    private LegacySceneEffectJson() { }

    static boolean hasLegacySceneFields(JsonObject root) {
        return root.has("gaussian_splats") || root.has("splats")
                || root.has("grooms") || root.has("hair")
                || root.has("volumes") || root.has("decals") || root.has("lights");
    }

    static void appendLegacySceneEmitters(
            JsonObject root,
            Map<String, MaterialDefinition> materials,
            List<EmitterDefinition> emitters,
            Function<Identifier, VectorFieldVolume> vectorFields,
            Function<Identifier, StaticMeshAsset> meshes,
            Function<Identifier, UnityShapeTexture.Pixels> shapeTextures
    ) {
        if (!hasLegacySceneFields(root)) {
            return;
        }
        int existingCount = emitters.size();
        appendSplats(root, materials, emitters, vectorFields, meshes, shapeTextures);
        appendGrooms(root, materials, emitters, vectorFields, meshes, shapeTextures);
        appendVolumes(root, materials, emitters, vectorFields, meshes, shapeTextures);
        appendDecals(root, materials, emitters, vectorFields, meshes, shapeTextures);
        appendLights(root, emitters, vectorFields, meshes, shapeTextures);
        // If any legacy block existed but had 0 items, keep validation intact (do not synthesize fake items).
        if (emitters.size() == existingCount) {
            return;
        }
    }

    private static void appendSplats(
            JsonObject root,
            Map<String, MaterialDefinition> materials,
            List<EmitterDefinition> emitters,
            Function<Identifier, VectorFieldVolume> vectorFields,
            Function<Identifier, StaticMeshAsset> meshes,
            Function<Identifier, UnityShapeTexture.Pixels> shapeTextures
    ) {
        JsonElement el = root.has("gaussian_splats") ? root.get("gaussian_splats") : root.get("splats");
        if (el == null || el.isJsonNull()) return;
        List<JsonObject> splatItems = collectSplatObjects(el);
        if (splatItems.isEmpty()) return;

        String matKey = ensureMaterial(materials, "_legacy_gaussian_splat", GAUSSIAN_SPLAT_GLSL,
                MaterialDefinition.Blend.ALPHA, false, 0.5f, 1.0f);
        int limit = Math.min(splatItems.size(), 64);
        for (int i = 0; i < limit; i++) {
            JsonObject s = splatItems.get(i);
            double[] pos = readVec3(s.get("position"), 0.0, 0.0, 0.0);
            double[] scale = readVec3(s.get("scale"), 0.35, 0.35, 0.35);
            double[] rot = readVec4(s.get("rotation"), 0.0, 0.0, 0.0, 1.0);
            double[] col = readVec4(s.get("color"), 1.0, 1.0, 1.0, 0.85);
            double width = Math.max(0.05, Math.max(Math.abs(scale[0]), Math.abs(scale[2])) * 2.0);
            double height = Math.max(0.05, Math.abs(scale[1]) * 2.0);

            JsonObject em = createAnchoredStaticEmitter(
                    "_legacy_splat_" + i, "sprite", matKey,
                    pos, rot, width, height, col, 4.0, 1);
            emitters.add(EffectEmitterJson.read(em, vectorFields, meshes, shapeTextures, EffectEmitterJson.RendererMetadata.EMPTY));
        }
    }

    private static List<JsonObject> collectSplatObjects(JsonElement el) {
        List<JsonObject> out = new ArrayList<>();
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            if (obj.has("splats") && obj.get("splats").isJsonArray()) {
                for (JsonElement item : obj.getAsJsonArray("splats")) {
                    if (item.isJsonObject()) out.add(item.getAsJsonObject());
                }
            } else if (obj.has("position")) {
                out.add(obj);
            }
        } else if (el.isJsonArray()) {
            for (JsonElement item : el.getAsJsonArray()) {
                if (!item.isJsonObject()) continue;
                JsonObject obj = item.getAsJsonObject();
                if (obj.has("splats") && obj.get("splats").isJsonArray()) {
                    for (JsonElement inner : obj.getAsJsonArray("splats")) {
                        if (inner.isJsonObject()) out.add(inner.getAsJsonObject());
                    }
                } else {
                    out.add(obj);
                }
            }
        }
        return out;
    }

    private static void appendGrooms(
            JsonObject root,
            Map<String, MaterialDefinition> materials,
            List<EmitterDefinition> emitters,
            Function<Identifier, VectorFieldVolume> vectorFields,
            Function<Identifier, StaticMeshAsset> meshes,
            Function<Identifier, UnityShapeTexture.Pixels> shapeTextures
    ) {
        JsonElement el = root.has("grooms") ? root.get("grooms") : root.get("hair");
        if (el == null || el.isJsonNull()) return;
        List<JsonObject> groomList = new ArrayList<>();
        if (el.isJsonObject()) groomList.add(el.getAsJsonObject());
        else if (el.isJsonArray()) {
            for (JsonElement item : el.getAsJsonArray()) {
                if (item.isJsonObject()) groomList.add(item.getAsJsonObject());
            }
        }
        if (groomList.isEmpty()) return;

        String matKey = ensureSolidColorMaterial(materials, "_legacy_groom", MaterialDefinition.Blend.ALPHA);
        int groomIndex = 0;
        for (JsonObject groom : groomList) {
            if (!groom.has("strands") || !groom.get("strands").isJsonArray()) continue;
            JsonArray strands = groom.getAsJsonArray("strands");
            if (strands.isEmpty()) continue;

            double gravity = groom.has("gravity") ? groom.get("gravity").getAsDouble() : 9.81;
            double wind = groom.has("wind_strength") ? groom.get("wind_strength").getAsDouble() : 0.25;
            double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
            double avgWidth = 0.03;
            double[] color = new double[] {0.25, 0.14, 0.06, 1.0};
            int validStrands = 0;
            for (JsonElement se : strands) {
                if (!se.isJsonObject()) continue;
                JsonObject strand = se.getAsJsonObject();
                if (validStrands == 0) {
                    double rw = strand.has("root_width") ? strand.get("root_width").getAsDouble() : 0.035;
                    double tw = strand.has("tip_width") ? strand.get("tip_width").getAsDouble() : 0.015;
                    avgWidth = Math.max(0.015, 0.5 * (rw + tw));
                    color = readVec4(strand.get("color"), 0.25, 0.14, 0.06, 1.0);
                }
                if (strand.has("points") && strand.get("points").isJsonArray()) {
                    for (JsonElement pe : strand.getAsJsonArray("points")) {
                        double[] pt = readVec3(pe, 0, 0, 0);
                        minX = Math.min(minX, pt[0]); minY = Math.min(minY, pt[1]); minZ = Math.min(minZ, pt[2]);
                        maxX = Math.max(maxX, pt[0]); maxY = Math.max(maxY, pt[1]); maxZ = Math.max(maxZ, pt[2]);
                    }
                }
                validStrands++;
            }
            if (validStrands == 0 || !Double.isFinite(minX)) continue;
            double[] center = new double[] {0.5 * (minX + maxX), maxY, 0.5 * (minZ + maxZ)};
            double[] boxSize = new double[] {
                    Math.max(0.05, (maxX - minX) * 0.5),
                    0.02,
                    Math.max(0.05, (maxZ - minZ) * 0.5)
            };
            JsonObject em = new JsonObject();
            em.addProperty("name", "_legacy_groom_" + (groomIndex++));
            em.addProperty("renderer", "ribbon");
            em.addProperty("material", matKey);
            em.addProperty("local_space", true);
            em.addProperty("duration", 4.0);
            em.addProperty("loop", true);
            em.addProperty("max_particles", Math.max(64, validStrands * 8));
            em.addProperty("rate", Math.min(60.0, Math.max(12.0, validStrands * 2.0)));
            em.addProperty("lifetime", 0.55);
            em.addProperty("width", avgWidth * 2.0);
            em.addProperty("height", avgWidth * 2.0);
            em.addProperty("start_speed", 0.35);
            em.add("start_direction", vec3Array(wind * 0.25, -1.0, wind * 0.15));
            em.add("acceleration", vec3Array(wind * 0.5, -Math.min(Math.abs(gravity) * 0.35, 4.0), wind * 0.35));
            em.add("color", vec4Array(color));
            JsonObject shape = new JsonObject();
            shape.addProperty("type", "box");
            shape.add("size", vec3Array(boxSize[0], boxSize[1], boxSize[2]));
            JsonObject unity = new JsonObject();
            unity.add("position", vec3Array(center[0], center[1], center[2]));
            unity.add("rotation", vec4Array(new double[] {0, 0, 0, 1}));
            shape.add("unity", unity);
            em.add("shape", shape);
            emitters.add(EffectEmitterJson.read(em, vectorFields, meshes, shapeTextures, EffectEmitterJson.RendererMetadata.EMPTY));
        }
    }

    private static void appendVolumes(
            JsonObject root,
            Map<String, MaterialDefinition> materials,
            List<EmitterDefinition> emitters,
            Function<Identifier, VectorFieldVolume> vectorFields,
            Function<Identifier, StaticMeshAsset> meshes,
            Function<Identifier, UnityShapeTexture.Pixels> shapeTextures
    ) {
        if (!root.has("volumes") || !root.get("volumes").isJsonArray()) return;
        JsonArray volumes = root.getAsJsonArray("volumes");
        if (volumes.isEmpty()) return;

        String matKey = ensureMaterial(materials, "_legacy_volume", VOLUME_CLOUD_GLSL,
                MaterialDefinition.Blend.ALPHA, true, 0.5f, 1.0f);
        int idx = 0;
        for (JsonElement ve : volumes) {
            if (!ve.isJsonObject()) continue;
            JsonObject vol = ve.getAsJsonObject();
            double[] pos = readVec3(vol.get("position"), 0, 0, 0);
            double[] size = readVec3(vol.get("size"), 1.0, 1.0, 1.0);
            double density = vol.has("density") ? vol.get("density").getAsDouble() : 0.6;
            double[] rgb = readVec3(vol.get("color"), 0.5, 0.7, 1.0);
            double[] rgba = new double[] {rgb[0], rgb[1], rgb[2], Math.min(0.85, Math.max(0.15, density * 0.65))};
            double puff = Math.max(0.25, (Math.abs(size[0]) + Math.abs(size[1]) + Math.abs(size[2])) / 3.0 * 0.65);

            JsonObject em = new JsonObject();
            em.addProperty("name", "_legacy_volume_" + (idx++));
            em.addProperty("renderer", "sprite");
            em.addProperty("material", matKey);
            em.addProperty("local_space", true);
            em.addProperty("duration", 4.0);
            em.addProperty("loop", true);
            em.addProperty("max_particles", 48);
            em.addProperty("rate", 18.0);
            em.addProperty("lifetime", 1.6);
            em.addProperty("width", puff);
            em.addProperty("height", puff);
            em.addProperty("start_speed", 0.05);
            em.add("color", vec4Array(rgba));
            JsonObject shape = new JsonObject();
            shape.addProperty("type", "box");
            shape.add("size", vec3Array(Math.abs(size[0]) * 0.5, Math.abs(size[1]) * 0.5, Math.abs(size[2]) * 0.5));
            JsonObject unity = new JsonObject();
            unity.add("position", vec3Array(pos[0], pos[1], pos[2]));
            unity.add("rotation", vec4Array(new double[] {0, 0, 0, 1}));
            shape.add("unity", unity);
            em.add("shape", shape);
            emitters.add(EffectEmitterJson.read(em, vectorFields, meshes, shapeTextures, EffectEmitterJson.RendererMetadata.EMPTY));
        }
    }

    private static void appendDecals(
            JsonObject root,
            Map<String, MaterialDefinition> materials,
            List<EmitterDefinition> emitters,
            Function<Identifier, VectorFieldVolume> vectorFields,
            Function<Identifier, StaticMeshAsset> meshes,
            Function<Identifier, UnityShapeTexture.Pixels> shapeTextures
    ) {
        if (!root.has("decals") || !root.get("decals").isJsonArray()) return;
        JsonArray decals = root.getAsJsonArray("decals");
        if (decals.isEmpty()) return;

        String matKey = ensureMaterial(materials, "_legacy_decal", DECAL_DISC_GLSL,
                MaterialDefinition.Blend.ALPHA, false, 0.5f, 1.0f);
        int idx = 0;
        for (JsonElement de : decals) {
            if (!de.isJsonObject()) continue;
            JsonObject dec = de.getAsJsonObject();
            double[] pos = readVec3(dec.get("position"), 0, 0, 0);
            double[] size = readVec3(dec.get("size"), 1.0, 1.0, 1.0);
            double[] col = readVec4(dec.get("color"), 1.0, 1.0, 1.0, 0.8);
            double width = Math.max(0.2, Math.abs(size[0]));
            double height = Math.max(0.2, Math.abs(size[2]));

            JsonObject em = createAnchoredStaticEmitter(
                    "_legacy_decal_" + (idx++), "sprite", matKey,
                    pos, new double[] {0, 0, 0, 1}, width, height, col, 4.0, 1);
            emitters.add(EffectEmitterJson.read(em, vectorFields, meshes, shapeTextures, EffectEmitterJson.RendererMetadata.EMPTY));
        }
    }

    private static void appendLights(
            JsonObject root,
            List<EmitterDefinition> emitters,
            Function<Identifier, VectorFieldVolume> vectorFields,
            Function<Identifier, StaticMeshAsset> meshes,
            Function<Identifier, UnityShapeTexture.Pixels> shapeTextures
    ) {
        if (!root.has("lights") || !root.get("lights").isJsonArray()) return;
        JsonArray lights = root.getAsJsonArray("lights");
        if (lights.isEmpty()) return;

        int idx = 0;
        for (JsonElement le : lights) {
            if (!le.isJsonObject()) continue;
            JsonObject light = le.getAsJsonObject();
            double[] pos = readVec3(light.get("position"), 0, 0, 0);
            double radius = light.has("radius") ? Math.max(0.25, light.get("radius").getAsDouble()) : 3.0;
            double intensity = light.has("intensity") ? Math.max(0.05, light.get("intensity").getAsDouble()) : 1.0;
            double[] rgb = readVec3(light.get("color"), 1.0, 1.0, 1.0);
            double[] rgba = new double[] {rgb[0] * intensity, rgb[1] * intensity, rgb[2] * intensity, 1.0};

            JsonObject em = createAnchoredStaticEmitter(
                    "_legacy_light_" + (idx++), "light", "",
                    pos, new double[] {0, 0, 0, 1}, radius, radius, rgba, 4.0, 1);
            em.addProperty("integrator", "niagara");
            LightRendererSettings lightSettings = new LightRendererSettings(
                    true, true, false, false, false,
                    (float) radius, 1.0f, 1.0f, (float) intensity, Vec3.ZERO,
                    false, 0.0f, 0.0f);
            emitters.add(EffectEmitterJson.read(em, vectorFields, meshes, shapeTextures,
                    new EffectEmitterJson.RendererMetadata(null, lightSettings, null, null, null)));
        }
    }

    private static JsonObject createAnchoredStaticEmitter(
            String name, String renderer, String materialKey,
            double[] pos, double[] rot, double width, double height, double[] rgba,
            double duration, int count
    ) {
        JsonObject em = new JsonObject();
        em.addProperty("name", name);
        em.addProperty("renderer", renderer);
        em.addProperty("material", materialKey);
        em.addProperty("local_space", true);
        em.addProperty("duration", duration);
        em.addProperty("loop", true);
        em.addProperty("max_particles", Math.max(4, count * 2));
        em.addProperty("rate", 0.0);
        em.addProperty("lifetime", duration + 0.1);
        em.addProperty("width", width);
        em.addProperty("height", height);
        em.addProperty("start_speed", 0.0);
        em.add("color", vec4Array(rgba));

        JsonArray bursts = new JsonArray();
        JsonObject burst = new JsonObject();
        burst.addProperty("time", 0.0);
        burst.addProperty("min", count);
        burst.addProperty("max", count);
        burst.addProperty("cycles", 1);
        burst.addProperty("interval", duration);
        burst.addProperty("probability", 1.0);
        bursts.add(burst);
        em.add("bursts", bursts);

        JsonObject shape = new JsonObject();
        shape.addProperty("type", "point");
        shape.add("size", vec3Array(0, 0, 0));
        JsonObject unity = new JsonObject();
        unity.add("position", vec3Array(pos[0], pos[1], pos[2]));
        unity.add("rotation", vec4Array(rot));
        shape.add("unity", unity);
        em.add("shape", shape);
        return em;
    }

    private static String ensureMaterial(
            Map<String, MaterialDefinition> materials, String key, String customGlsl,
            MaterialDefinition.Blend blend, boolean softParticles, float softFadeDistance, float emissiveScale
    ) {
        materials.computeIfAbsent(key, k -> new MaterialDefinition(
                LumenLegacyFragmentShaders.registerCustomGlsl(customGlsl),
                Map.of(),
                blend,
                new MaterialDepth(MaterialDepth.Compare.LESS_EQUAL, false),
                false,
                new float[] {softFadeDistance, emissiveScale, 0f, 0f},
                RenderSettings.STANDARD,
                MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF,
                0, false,
                softParticles, softParticles,
                false, ""
        ));
        return key;
    }

    private static String ensureSolidColorMaterial(
            Map<String, MaterialDefinition> materials, String key, MaterialDefinition.Blend blend
    ) {
        materials.computeIfAbsent(key, k -> new MaterialDefinition(
                Identifier.parse("lumenfx:core/color"),
                Map.of(),
                blend,
                new MaterialDepth(MaterialDepth.Compare.LESS_EQUAL, false),
                false,
                new float[4],
                RenderSettings.STANDARD,
                MaterialFog.NONE,
                TranslucencyPass.AFTER_DOF
        ));
        return key;
    }

    private static double[] readVec3(JsonElement el, double dx, double dy, double dz) {
        if (el != null && el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() >= 3) {
                return new double[] {arr.get(0).getAsDouble(), arr.get(1).getAsDouble(), arr.get(2).getAsDouble()};
            }
        }
        return new double[] {dx, dy, dz};
    }

    private static double[] readVec4(JsonElement el, double dx, double dy, double dz, double dw) {
        if (el != null && el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.size() >= 4) {
                return new double[] {
                        arr.get(0).getAsDouble(), arr.get(1).getAsDouble(),
                        arr.get(2).getAsDouble(), arr.get(3).getAsDouble()
                };
            }
            if (arr.size() == 3) {
                return new double[] {arr.get(0).getAsDouble(), arr.get(1).getAsDouble(), arr.get(2).getAsDouble(), dw};
            }
        }
        return new double[] {dx, dy, dz, dw};
    }

    private static JsonArray vec3Array(double x, double y, double z) {
        JsonArray arr = new JsonArray();
        arr.add(x); arr.add(y); arr.add(z);
        return arr;
    }

    private static JsonArray vec4Array(double[] v) {
        JsonArray arr = new JsonArray();
        arr.add(v[0]); arr.add(v[1]); arr.add(v[2]); arr.add(v[3]);
        return arr;
    }
}
