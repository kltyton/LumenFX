package com.kltyton.lumenfx.client.compat.vibrant;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantTextureSet.Channel;
import java.util.Locale;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

/**
 * Pure-Java parser for Minecraft Vibrant Visuals {@code .texture_set.json} files
 * ({@code 1.16.100}, {@code 1.21.30}, and newer MER/MERS PBR descriptors).
 */
public final class VibrantTextureSetLoader {
    private VibrantTextureSetLoader() { }

    public static VibrantTextureSet parse(String jsonText) {
        JsonObject root = JsonParser.parseString(jsonText).getAsJsonObject();
        return parse(root);
    }

    public static VibrantTextureSet parse(JsonObject root) {
        String formatVersion = root.has("format_version") ? root.get("format_version").getAsString() : "1.21.30";
        JsonObject layerObj = root.has("minecraft:texture_set") && root.get("minecraft:texture_set").isJsonObject()
                ? root.getAsJsonObject("minecraft:texture_set")
                : root;

        Channel color = parseChannel(layerObj.get("color"), 4);
        Channel mer = parseChannel(layerObj.get("metalness_emissive_roughness"), 3);
        Channel mers = parseChannel(layerObj.get("metalness_emissive_roughness_subsurface"), 4);
        String normal = readOptionalString(layerObj, "normal");
        String heightmap = readOptionalString(layerObj, "heightmap");

        float metalness = 0.0f;
        float emissive = 0.0f;
        float roughness = 1.0f;
        float subsurface = 0.0f;

        Channel activeMer = mers != null ? mers : mer;
        if (activeMer != null && activeMer.isUniform()) {
            float[] v = activeMer.uniformValues();
            if (v != null && v.length >= 3) {
                metalness = clamp01(v[0]);
                emissive = clamp01(v[1]);
                roughness = clamp01(v[2]);
                if (v.length >= 4) subsurface = clamp01(v[3]);
            }
        }
        return new VibrantTextureSet(formatVersion, color, mer, mers, normal, heightmap,
                metalness, emissive, roughness, subsurface);
    }

    /** Resolves a sibling texture layer name relative to a {@code .texture_set.json} identifier. */
    public static Identifier resolveLayerTexture(Identifier textureSetId, String layerName) {
        String clean = layerName.trim().replace('\\', '/');
        if (clean.contains(":")) {
            String withExt = clean.endsWith(".png") ? clean : clean + ".png";
            return Identifier.parse(withExt);
        }
        String basePath = textureSetId.getPath();
        int slash = basePath.lastIndexOf('/');
        String dir = slash >= 0 ? basePath.substring(0, slash + 1) : "";
        String file = clean.endsWith(".png") ? clean : clean + ".png";
        return Identifier.fromNamespaceAndPath(textureSetId.getNamespace(), dir + file);
    }

    private static @Nullable Channel parseChannel(@Nullable JsonElement el, int maxComponents) {
        if (el == null || el.isJsonNull()) return null;
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String raw = el.getAsString().trim();
            if (raw.startsWith("#")) {
                return new Channel(null, parseHexColor(raw, maxComponents));
            }
            return new Channel(raw, null);
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            if (arr.isEmpty() || arr.size() > 4) {
                throw new JsonParseException("Vibrant texture_set uniform channel must have 1..4 numbers");
            }
            float[] raw = new float[Math.max(arr.size(), maxComponents)];
            boolean uses255 = false;
            for (int i = 0; i < arr.size(); i++) {
                float v = arr.get(i).getAsFloat();
                if (v > 1.001f) uses255 = true;
                raw[i] = v;
            }
            if (uses255) {
                for (int i = 0; i < arr.size(); i++) raw[i] = clamp01(raw[i] / 255.0f);
            } else {
                for (int i = 0; i < arr.size(); i++) raw[i] = clamp01(raw[i]);
            }
            if (arr.size() < 4 && maxComponents == 4) raw[3] = 1.0f;
            return new Channel(null, raw);
        }
        return null;
    }

    private static float[] parseHexColor(String hex, int components) {
        String digits = hex.substring(1).toLowerCase(Locale.ROOT);
        if (digits.length() != 6 && digits.length() != 8) {
            throw new JsonParseException("Invalid Vibrant texture_set hex color: " + hex);
        }
        float[] out = new float[components];
        int pairs = Math.min(components, digits.length() / 2);
        for (int i = 0; i < pairs; i++) {
            out[i] = Integer.parseInt(digits.substring(i * 2, i * 2 + 2), 16) / 255.0f;
        }
        if (components == 4 && digits.length() == 6) out[3] = 1.0f;
        return out;
    }

    private static @Nullable String readOptionalString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) ? el.getAsString() : null;
    }

    private static float clamp01(float v) {
        return Float.isFinite(v) ? Math.max(0.0f, Math.min(1.0f, v)) : 0.0f;
    }
}
