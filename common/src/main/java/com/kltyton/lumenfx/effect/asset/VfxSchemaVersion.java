package com.kltyton.lumenfx.effect.asset;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Schema version normalizer and backward-compatible migrator for LumenFX effect JSON definitions (L22).
 *
 * <p>Accepts both legacy versionless / {@code format_version: 1} payloads and {@code format_version: 2}
 * definitions, normalizing common aliases (e.g. {@code schema_version}, {@code blend_mode}) without
 * mutating caller-owned {@link JsonObject} instances unless migration is required.</p>
 */
public final class VfxSchemaVersion {
    public static final int LEGACY_V1 = 1;
    public static final int CURRENT_VERSION = 2;
    private static final Logger LOGGER = LoggerFactory.getLogger(VfxSchemaVersion.class);

    private VfxSchemaVersion() { }

    /** Detects the declared integer schema version (defaults to {@link #LEGACY_V1} when omitted). */
    public static int detect(JsonObject root) {
        if (root == null) return LEGACY_V1;
        JsonElement el = root.has("format_version") ? root.get("format_version") : root.get("schema_version");
        if (el == null || el.isJsonNull()) return LEGACY_V1;
        if (el.isJsonPrimitive()) {
            var prim = el.getAsJsonPrimitive();
            if (prim.isNumber()) return prim.getAsInt();
            if (prim.isString()) {
                String raw = prim.getAsString().trim();
                if (raw.startsWith("v") || raw.startsWith("V")) raw = raw.substring(1);
                int dot = raw.indexOf('.');
                String major = dot > 0 ? raw.substring(0, dot) : raw;
                try {
                    return Integer.parseInt(major);
                } catch (NumberFormatException ignored) {
                    throw new JsonParseException("Invalid LumenFX format_version: " + raw);
                }
            }
        }
        throw new JsonParseException("Invalid LumenFX format_version field");
    }

    /**
     * Validates and migrates a raw effect JSON object into the canonical runtime layout expected by
     * {@code EffectJson}. Returns the input object directly when no migration rewrite is needed.
     */
    public static JsonObject migrateToCurrent(JsonObject root) {
        int version = detect(root);
        if (version < LEGACY_V1 || version > CURRENT_VERSION) {
            throw new JsonParseException("Unsupported LumenFX format version: " + version);
        }
        boolean needsCopy = false;
        if (root.has("materials") && root.get("materials").isJsonObject()) {
            JsonObject materials = root.getAsJsonObject("materials");
            for (var entry : materials.entrySet()) {
                if (entry.getValue().isJsonObject()) {
                    JsonObject mat = entry.getValue().getAsJsonObject();
                    if ((mat.has("blend_mode") && !mat.has("blend"))
                            || (mat.has("shader") && !mat.has("fragment_shader") && !mat.has("custom_glsl"))) {
                        needsCopy = true;
                        break;
                    }
                }
            }
        }
        if (!needsCopy) return root;

        JsonObject migrated = root.deepCopy();
        JsonObject materials = migrated.getAsJsonObject("materials");
        for (var entry : materials.entrySet()) {
            if (!entry.getValue().isJsonObject()) continue;
            JsonObject mat = entry.getValue().getAsJsonObject();
            if (mat.has("blend_mode") && !mat.has("blend")) {
                mat.add("blend", mat.get("blend_mode"));
            }
            if (mat.has("shader") && !mat.has("fragment_shader") && !mat.has("custom_glsl")) {
                mat.add("fragment_shader", mat.get("shader"));
            }
        }
        return migrated;
    }
}
