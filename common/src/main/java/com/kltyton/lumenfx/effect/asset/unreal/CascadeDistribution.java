package com.kltyton.lumenfx.effect.asset.unreal;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.kltyton.lumenfx.effect.asset.unreal.UAssetNiagaraMapper.DecodedExport;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/** Cascade raw distributions hold an object reference and, when baked, a lookup table. */
final class CascadeDistribution {
    private final Map<Integer, DecodedExport> exports;

    CascadeDistribution(Map<Integer, DecodedExport> exports) {
        this.exports = exports;
    }

    static JsonObject object(JsonElement element) {
        return element instanceof JsonObject obj ? obj : new JsonObject();
    }

    static JsonArray array(JsonElement element) {
        return element instanceof JsonArray arr ? arr : new JsonArray();
    }

    static double number(JsonElement element, double fallback) {
        if (element instanceof JsonPrimitive p && p.isNumber() && Double.isFinite(p.getAsDouble())) {
            return p.getAsDouble();
        }
        return fallback;
    }

    static int index(JsonElement ref) {
        return (int) number(object(ref).get("index"), 0);
    }

    JsonElement scalar(JsonElement raw, double fallback, double scale) {
        return channel(raw, null, fallback, scale);
    }

    JsonElement channel(JsonElement raw, @Nullable String axis, double fallback, double scale) {
        if (raw instanceof JsonPrimitive) return value(raw, axis, fallback, scale);
        JsonObject field = object(raw);
        DecodedExport dist = exports.get(index(field.has("Distribution") ? field.get("Distribution") : field));
        if (dist != null) {
            JsonObject props = dist.props();
            if (props.has("Constant")) return value(props.get("Constant"), axis, fallback, scale);
            if (props.has("Min") || props.has("Max")) {
                // A zero bound can be absent because it matches the class default.
                String lock = UAssetNiagaraMapper.getString(props, "LockedAxes", "");
                if (axis != null && lock.startsWith("EDVLF_") && lock.substring(6).contains(axis)) {
                    axis = lock.substring(6, 7);
                }
                return range(value(props.get("Min"), axis, 0, scale), value(props.get("Max"), axis, 0, scale));
            }
            JsonArray points = array(object(props.get("ConstantCurve")).get("Points"));
            if (!points.isEmpty()) return curve(points, axis, scale);
        }
        JsonObject table = object(field.get("Table"));
        JsonArray values = array(table.get("Values"));
        int channel = axis == null ? 0 : "XYZ".indexOf(axis);
        int stride = (int) number(table.get("EntryStride"), axis == null ? 1 : 3);
        int sub = (int) number(table.get("SubEntryStride"), 0);
        if (channel >= 0 && channel < values.size() && stride > channel) {
            JsonElement first = lookup(table, values, channel, stride, scale);
            if (sub > 0 && sub < stride - channel && sub < values.size() - channel) {
                return range(first, lookup(table, values, channel + sub, stride, scale));
            }
            return first;
        }
        if (axis == null && (field.has("MinValue") || field.has("MaxValue"))) {
            return range(value(field.get("MinValue"), null, 0, scale), value(field.get("MaxValue"), null, 0, scale));
        }
        if (dist != null && dist.className().endsWith("Constant")) return new JsonPrimitive(0);
        return value(raw, axis, fallback, scale);
    }

    private static JsonPrimitive value(JsonElement raw, @Nullable String axis, double fallback, double scale) {
        return new JsonPrimitive(number(axis == null ? raw : object(raw).get(axis), fallback) * scale);
    }

    private static JsonElement range(JsonElement a, JsonElement b) {
        if (a.equals(b)) return a;
        JsonObject range = new JsonObject();
        range.add("min", a);
        range.add("max", b);
        return range;
    }

    private static JsonElement lookup(JsonObject table, JsonArray values, int channel, int stride, double scale) {
        int count = (int) number(table.get("EntryCount"), 1);
        if (count <= 1 || count > (values.size() - 1 - channel) / stride + 1) {
            return value(values.get(channel), null, 0, scale);
        }
        JsonObject curve = new JsonObject();
        JsonArray keys = new JsonArray();
        double start = number(table.get("TimeBias"), 0);
        double inverseStep = number(table.get("TimeScale"), count - 1);
        for (int i = 0; i < count; i++) {
            JsonObject key = new JsonObject();
            key.addProperty("time", start + i / (inverseStep > 0 ? inverseStep : count - 1));
            key.add("value", value(values.get(i * stride + channel), null, 0, scale));
            keys.add(key);
        }
        curve.add("keys", keys);
        return curve;
    }

    private static JsonElement curve(JsonArray points, @Nullable String axis, double scale) {
        JsonObject curve = new JsonObject();
        JsonArray keys = new JsonArray();
        for (JsonElement element : points) {
            JsonObject point = object(element);
            JsonObject key = new JsonObject();
            double time = number(point.get("InVal"), 0);
            if (!keys.isEmpty() && keys.get(keys.size() - 1).getAsJsonObject().get("time").getAsDouble() == time) {
                // FInterpCurve uses co-timed keys to jump at t. Keep the left limit
                // on the last representable float before t and the right value at t.
                double before = Math.nextDown((float) time);
                if (keys.size() > 1 && keys.get(keys.size() - 2).getAsJsonObject().get("time").getAsDouble() >= before) {
                    keys.remove(keys.size() - 1);
                } else {
                    var previous = keys.get(keys.size() - 1).getAsJsonObject();
                    previous.addProperty("time", before);
                    previous.addProperty("interpolation", "constant");
                }
            }
            key.addProperty("time", time);
            key.add("value", value(point.get("OutVal"), axis, 0, scale));
            key.add("arrive", value(point.get("ArriveTangent"), axis, 0, scale));
            key.add("leave", value(point.get("LeaveTangent"), axis, 0, scale));
            String mode = UAssetNiagaraMapper.getString(point, "InterpMode", "CIM_Linear");
            key.addProperty("interpolation", mode.endsWith("Constant") ? "constant" : mode.contains("Curve") ? "cubic" : "linear");
            keys.add(key);
        }
        curve.add("keys", keys);
        return curve;
    }
}
