package com.kltyton.lumenfx.api.client.parameter;

import com.kltyton.lumenfx.effect.niagara.parameter.SourceNames;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import org.jspecify.annotations.Nullable;

/**
 * Thread-safe registry of runtime scalar and vector material parameters keyed by host target,
 * material slot index, layer index, parameter association, and case-insensitive parameter name.
 */
public final class MaterialSlotParameters {
    /** Mirrors Unreal's {@code EMaterialParameterAssociation} for slot/layer-scoped overrides. */
    public enum Association {
        GLOBAL,
        LAYER,
        BLEND;

        /**
         * Parses an Unreal or canonical association label (for example {@code GlobalParameter},
         * {@code LayerParameter}, {@code BlendParameter}, {@code EMaterialParameterAssociation::LayerParameter},
         * {@code GLOBAL}, {@code LAYER}, {@code BLEND}), returning {@code fallback} if unrecognized.
         */
        public static Association parse(@Nullable String raw, Association fallback) {
            Objects.requireNonNull(fallback, "Fallback association");
            if (raw == null || raw.isBlank()) {
                return fallback;
            }
            String token = raw.trim();
            int separator = token.lastIndexOf("::");
            if (separator >= 0) {
                token = token.substring(separator + 2).trim();
            }
            return switch (SourceNames.canonical(token)) {
                case "global", "globalparameter" -> GLOBAL;
                case "layer", "layerparameter" -> LAYER;
                case "blend", "blendparameter" -> BLEND;
                default -> fallback;
            };
        }
    }

    /** Canonical identity of a material parameter on a specific target, slot, layer, and association. */
    public record SlotKey(Object targetKey, int slotIndex, int layerIndex, Association association, String parameterName) {
        public SlotKey {
            Objects.requireNonNull(targetKey, "Target key");
            Objects.requireNonNull(association, "Material parameter association");
            Objects.requireNonNull(parameterName, "Material parameter name");
            String trimmed = parameterName.trim();
            if (trimmed.isEmpty()) {
                throw new IllegalArgumentException("Material parameter name must not be blank");
            }
            parameterName = SourceNames.canonical(trimmed);
        }
    }

    private static final ConcurrentHashMap<SlotKey, Float> SCALARS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<SlotKey, float[]> VECTORS = new ConcurrentHashMap<>();

    private MaterialSlotParameters() { }

    /** Whether a scalar override exists on any host. */
    public static boolean hasScalarOverrides() {
        return !SCALARS.isEmpty();
    }

    public static void setScalar(Object targetKey, int slotIndex, int layerIndex, Association association,
                                 String parameterName, float value) {
        SCALARS.put(new SlotKey(targetKey, slotIndex, layerIndex, association, parameterName), value);
    }

    public static float getScalar(Object targetKey, int slotIndex, int layerIndex, Association association,
                                  String parameterName, float fallback) {
        Float value = SCALARS.get(new SlotKey(targetKey, slotIndex, layerIndex, association, parameterName));
        return value != null ? value : fallback;
    }

    /** Reads the latest value for a reusable lookup key, or null if it has been removed. */
    public static @Nullable Float getScalar(SlotKey key) {
        return SCALARS.get(key);
    }

    public static boolean hasScalar(Object targetKey, int slotIndex, int layerIndex, Association association,
                                    String parameterName) {
        return SCALARS.containsKey(new SlotKey(targetKey, slotIndex, layerIndex, association, parameterName));
    }

    public static boolean removeScalar(Object targetKey, int slotIndex, int layerIndex, Association association,
                                       String parameterName) {
        return SCALARS.remove(new SlotKey(targetKey, slotIndex, layerIndex, association, parameterName)) != null;
    }

    public static void setVector4(Object targetKey, int slotIndex, int layerIndex, Association association,
                                  String parameterName, float x, float y, float z, float w) {
        VECTORS.put(new SlotKey(targetKey, slotIndex, layerIndex, association, parameterName),
                new float[] {x, y, z, w});
    }

    public static boolean getVector4(Object targetKey, int slotIndex, int layerIndex, Association association,
                                     String parameterName, float[] out4) {
        Objects.requireNonNull(out4, "Output vector4 array");
        if (out4.length < 4) {
            throw new IllegalArgumentException("Output vector4 array must have length >= 4");
        }
        float[] value = VECTORS.get(new SlotKey(targetKey, slotIndex, layerIndex, association, parameterName));
        if (value == null) {
            return false;
        }
        System.arraycopy(value, 0, out4, 0, 4);
        return true;
    }

    public static boolean removeVector4(Object targetKey, int slotIndex, int layerIndex, Association association,
                                        String parameterName) {
        return VECTORS.remove(new SlotKey(targetKey, slotIndex, layerIndex, association, parameterName)) != null;
    }

    public static Map<String, Float> snapshotScalars(Object targetKey, int slotIndex, int layerIndex,
                                                     Association association) {
        Objects.requireNonNull(targetKey, "Target key");
        Objects.requireNonNull(association, "Material parameter association");
        Map<String, Float> result = new LinkedHashMap<>();
        for (var entry : SCALARS.entrySet()) {
            SlotKey key = entry.getKey();
            if (key.targetKey().equals(targetKey)
                    && key.slotIndex() == slotIndex
                    && key.layerIndex() == layerIndex
                    && key.association() == association) {
                result.put(key.parameterName(), entry.getValue());
            }
        }
        return Map.copyOf(result);
    }

    public static Map<SlotKey, Float> snapshotAllScalars(Object targetKey) {
        Objects.requireNonNull(targetKey, "Target key");
        Map<SlotKey, Float> result = new LinkedHashMap<>();
        for (var entry : SCALARS.entrySet()) {
            if (entry.getKey().targetKey().equals(targetKey)) {
                result.put(entry.getKey(), entry.getValue());
            }
        }
        return Map.copyOf(result);
    }

    public static void clearSlot(Object targetKey, int slotIndex) {
        Objects.requireNonNull(targetKey, "Target key");
        SCALARS.keySet().removeIf(key -> key.targetKey().equals(targetKey) && key.slotIndex() == slotIndex);
        VECTORS.keySet().removeIf(key -> key.targetKey().equals(targetKey) && key.slotIndex() == slotIndex);
    }

    public static void clear(Object targetKey) {
        Objects.requireNonNull(targetKey, "Target key");
        SCALARS.keySet().removeIf(key -> key.targetKey().equals(targetKey));
        VECTORS.keySet().removeIf(key -> key.targetKey().equals(targetKey));
    }

    public static void clearAll() {
        SCALARS.clear();
        VECTORS.clear();
    }
}
