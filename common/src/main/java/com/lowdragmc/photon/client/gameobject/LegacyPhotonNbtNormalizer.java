/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.gameobject;

import com.kltyton.lumenfx.host.LumenMcCompat;
import com.lowdragmc.photon.PhotonRegistries;
import java.util.Locale;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * Lossless normalizer for legacy Photon {@code .fx} NBT object wrappers (short type aliases such as
 * {@code particle}/{@code trail}/{@code beam}/{@code mesh}/{@code group}/{@code forcefield}, {@code _type},
 * unwrapped {@code data}/{@code config} compounds, and legacy constant/curve {@code NumberFunction} layouts).
 * Canonical Photon 26.2+ tags pass through with minimal overhead.
 */
public final class LegacyPhotonNbtNormalizer {
    private static final Set<String> FLAT_EMITTER_CONFIG_KEYS = Set.of(
            "duration", "isLooping", "looping", "startDelay", "delay", "maxParticles",
            "simulationSpace", "emission", "emissionRate", "bursts",
            "startLifetime", "startSpeed", "startSize", "startRotation", "startColor",
            "gravityModifier", "gravity", "drag", "shape", "material", "renderer",
            "sizeOverLifetime", "colorOverLifetime", "velocityOverLifetime",
            "forceOverLifetime", "rotationOverLifetime", "noise", "collision", "trails",
            "width", "time", "minVertexDistance", "length", "segments"
    );

    private static final Set<String> NUMBER_FUNCTION_KEYS = Set.of(
            "startDelay", "startLifetime", "startSpeed", "gravityModifier", "drag",
            "emissionRate", "count", "size", "multiplier", "strength", "frequency",
            "speed", "radius", "width", "length", "alpha", "intensity", "range"
    );

    private static final Set<String> NUMBER_FUNCTION3_KEYS = Set.of(
            "startSize", "startRotation", "velocity", "force", "orbital", "offset",
            "angularVelocity", "scale"
    );

    private LegacyPhotonNbtNormalizer() { }

    private static boolean hasString(CompoundTag tag, String key) {
        return tag.get(key) instanceof StringTag;
    }

    private static boolean hasCompound(CompoundTag tag, String key) {
        return tag.get(key) instanceof CompoundTag;
    }

    public static Tag normalizeFxObjectTag(Tag rawTag) {
        if (!(rawTag instanceof CompoundTag src)) {
            return rawTag;
        }
        String rawType = LumenMcCompat.getStringOr(src, "type", "");
        if (rawType.isEmpty()) {
            rawType = LumenMcCompat.getStringOr(src, "_type", "");
        }
        String canonicalType = resolveCanonicalType(rawType, src);
        boolean typeMatches = rawType.equals(canonicalType) && hasString(src, "type");
        boolean hasData = hasCompound(src, "data");

        CompoundTag out = new CompoundTag();
        out.putString("type", canonicalType);

        CompoundTag data;
        if (hasData) {
            data = LumenMcCompat.getCompoundOrEmpty(src, "data").copy();
        } else {
            data = new CompoundTag();
            for (String key : LumenMcCompat.keySet(src)) {
                if ("type".equals(key) || "_type".equals(key)) continue;
                Tag child = src.get(key);
                if (child != null) {
                    data.put(key, child.copy());
                }
            }
        }

        boolean modified = !typeMatches || !hasData;
        if (!hasCompound(data, "transform") && hasCompound(data, "_transform")) {
            data.put("transform", LumenMcCompat.getCompoundOrEmpty(data, "_transform").copy());
            modified = true;
        }

        if (isEmitterType(canonicalType)) {
            modified |= normalizeEmitterData(data);
        }

        if (!modified) {
            return rawTag;
        }
        out.put("data", data);
        return out;
    }

    private static String resolveCanonicalType(String rawType, CompoundTag src) {
        if (!rawType.isEmpty()) {
            if (PhotonRegistries.FX_OBJECTS.containKey(rawType)) {
                return rawType;
            }
            String lower = rawType.toLowerCase(Locale.ROOT).trim();
            if (PhotonRegistries.FX_OBJECTS.containKey(lower)) {
                return lower;
            }
            int colon = lower.indexOf(':');
            if (colon >= 0) {
                lower = lower.substring(colon + 1);
            }
            return switch (lower) {
                case "particle", "particles", "particle_emitter", "mesh", "mesh_emitter" -> "particle_emitter";
                case "trail", "trail_emitter" -> "trail_emitter";
                case "beam", "beam_emitter" -> "beam_emitter";
                case "ara_trail", "ara_trail_emitter", "aratrail" -> "ara_trail_emitter";
                case "empty", "group", "node" -> "empty";
                case "collider", "collider_object" -> "collider";
                case "force_field", "forcefield", "force_field_object" -> "force_field";
                case "fx_instance", "instance" -> "fx_instance";
                default -> hasFlatEmitterKeys(src) ? "particle_emitter" : "empty";
            };
        }
        CompoundTag data = hasCompound(src, "data") ? LumenMcCompat.getCompoundOrEmpty(src, "data") : src;
        if (hasCompound(data, "config") || hasFlatEmitterKeys(data)) {
            return "particle_emitter";
        }
        return "empty";
    }

    private static boolean isEmitterType(String type) {
        return "particle_emitter".equals(type)
                || "trail_emitter".equals(type)
                || "beam_emitter".equals(type)
                || "ara_trail_emitter".equals(type);
    }

    private static boolean hasFlatEmitterKeys(CompoundTag tag) {
        for (String key : FLAT_EMITTER_CONFIG_KEYS) {
            if (tag.contains(key)) return true;
        }
        return false;
    }

    private static boolean normalizeEmitterData(CompoundTag data) {
        boolean modified = false;
        CompoundTag config;
        if (hasCompound(data, "config")) {
            config = LumenMcCompat.getCompoundOrEmpty(data, "config");
        } else if (hasFlatEmitterKeys(data)) {
            config = new CompoundTag();
            for (String key : FLAT_EMITTER_CONFIG_KEYS) {
                if (data.contains(key)) {
                    Tag v = data.get(key);
                    if (v != null) config.put(key, v.copy());
                    data.remove(key);
                }
            }
            data.put("config", config);
            modified = true;
        } else {
            return false;
        }

        if (config.contains("looping") && !config.contains("isLooping")) {
            Tag v = config.get("looping");
            if (v != null) config.put("isLooping", v.copy());
            modified = true;
        }
        if (config.contains("gravity") && !config.contains("gravityModifier")) {
            Tag v = config.get("gravity");
            if (v != null) config.put("gravityModifier", v.copy());
            modified = true;
        }
        if (config.contains("emissionRate") && !hasCompound(config, "emission")) {
            CompoundTag emission = new CompoundTag();
            Tag rate = config.get("emissionRate");
            if (rate != null) {
                emission.put("emissionRate", normalizeNumberFunctionTag(rate));
            }
            config.put("emission", emission);
            modified = true;
        }
        modified |= normalizeConfigTree(config);
        return modified;
    }

    private static boolean normalizeConfigTree(CompoundTag compound) {
        boolean modified = false;
        for (String key : Set.copyOf(LumenMcCompat.keySet(compound))) {
            Tag child = compound.get(key);
            if (child == null) continue;
            if (NUMBER_FUNCTION_KEYS.contains(key)) {
                Tag normalized = normalizeNumberFunctionTag(child);
                if (normalized != child) {
                    compound.put(key, normalized);
                    modified = true;
                }
            } else if (NUMBER_FUNCTION3_KEYS.contains(key)) {
                Tag normalized = normalizeNumberFunction3Tag(child);
                if (normalized != child) {
                    compound.put(key, normalized);
                    modified = true;
                }
            } else if (child instanceof CompoundTag nested) {
                if (looksLikeLegacyNumberFunction(nested)) {
                    Tag normalized = normalizeNumberFunctionTag(nested);
                    if (normalized != nested) {
                        compound.put(key, normalized);
                        modified = true;
                    }
                } else {
                    modified |= normalizeConfigTree(nested);
                }
            } else if (child instanceof ListTag list) {
                for (int i = 0; i < list.size(); i++) {
                    Tag item = list.get(i);
                    if (item instanceof CompoundTag itemObj) {
                        modified |= normalizeConfigTree(itemObj);
                    }
                }
            }
        }
        return modified;
    }

    private static Tag normalizeNumberFunction3Tag(Tag raw) {
        if (raw instanceof NumericTag num) {
            CompoundTag out = new CompoundTag();
            out.putBoolean("isEnable", false);
            Tag nf = wrapConstant(num);
            out.put("x", nf.copy());
            out.put("y", nf.copy());
            out.put("z", nf.copy());
            return out;
        }
        if (!(raw instanceof CompoundTag src)) {
            return raw;
        }
        if (looksLikeLegacyNumberFunction(src) || (hasString(src, "type") && hasCompound(src, "data"))) {
            Tag nf = normalizeNumberFunctionTag(src);
            CompoundTag out = new CompoundTag();
            out.putBoolean("isEnable", false);
            out.put("x", nf.copy());
            out.put("y", nf.copy());
            out.put("z", nf.copy());
            return out;
        }
        boolean modified = false;
        for (String axis : new String[]{"x", "y", "z"}) {
            if (src.contains(axis)) {
                Tag a = src.get(axis);
                if (a != null) {
                    Tag norm = normalizeNumberFunctionTag(a);
                    if (norm != a) {
                        src.put(axis, norm);
                        modified = true;
                    }
                }
            }
        }
        return modified ? src : raw;
    }

    private static boolean looksLikeLegacyNumberFunction(CompoundTag tag) {
        if (hasString(tag, "type") && hasCompound(tag, "data")) {
            String t = LumenMcCompat.getStringOr(tag, "type", "");
            return "curve".equals(t) || "random_curve".equals(t) || "constant".equals(t) || "random_constant".equals(t);
        }
        return tag.contains("curves") || tag.contains("curves0") || tag.contains("number")
                || (tag.contains("number1") && tag.contains("number2"));
    }

    public static Tag normalizeNumberFunctionTag(Tag raw) {
        if (raw instanceof NumericTag num) {
            return wrapConstant(num);
        }
        if (!(raw instanceof CompoundTag src)) {
            return raw;
        }
        String type = LumenMcCompat.getStringOr(src, "type", "").toLowerCase(Locale.ROOT);
        boolean hasData = hasCompound(src, "data");
        CompoundTag data = hasData ? LumenMcCompat.getCompoundOrEmpty(src, "data").copy() : src.copy();
        if (!hasData) {
            data.remove("type");
            data.remove("_type");
        }

        if (type.isEmpty()) {
            if (data.contains("curves1")) {
                type = "random_curve";
            } else if (data.contains("curves") || data.contains("curves0")) {
                type = "curve";
            } else if ((data.contains("a") && data.contains("b")) || (data.contains("number1") && data.contains("number2"))) {
                type = "random_constant";
            } else if (data.contains("number") || data.contains("value")) {
                type = "constant";
            } else {
                return raw;
            }
        }

        boolean modified = !hasData || !type.equals(LumenMcCompat.getStringOr(src, "type", ""));
        if ("constant".equals(type)) {
            if (!data.contains("number") && data.contains("value")) {
                Tag v = data.get("value");
                if (v != null) data.put("number", v.copy());
                modified = true;
            }
        } else if ("random_constant".equals(type)) {
            if (!data.contains("a") && data.contains("number1")) {
                Tag v = data.get("number1");
                if (v != null) data.put("a", v.copy());
                modified = true;
            }
            if (!data.contains("b") && data.contains("number2")) {
                Tag v = data.get("number2");
                if (v != null) data.put("b", v.copy());
                modified = true;
            }
        } else if ("curve".equals(type) || "random_curve".equals(type)) {
            float min = LumenMcCompat.getFloatOr(data, "min", 0f);
            float max = LumenMcCompat.getFloatOr(data, "max", 1f);
            if (!data.contains("lower")) {
                data.putFloat("lower", min);
                modified = true;
            }
            if (!data.contains("upper")) {
                data.putFloat("upper", max);
                modified = true;
            }
            if ("curve".equals(type) && !data.contains("curves") && data.contains("curves0")) {
                Tag c0 = data.get("curves0");
                if (c0 != null) data.put("curves", c0.copy());
                modified = true;
            }
            for (String ck : new String[]{"curves", "curves0", "curves1"}) {
                if (data.contains(ck)) {
                    Tag rawCurve = data.get(ck);
                    ListTag normalizedCurve = normalizeCurveList(rawCurve);
                    if (normalizedCurve != null && normalizedCurve != rawCurve) {
                        data.put(ck, normalizedCurve);
                        modified = true;
                    }
                }
            }
        }

        if (!modified) {
            return raw;
        }
        CompoundTag out = new CompoundTag();
        out.putString("type", type);
        out.put("data", data);
        return out;
    }

    private static CompoundTag wrapConstant(NumericTag num) {
        CompoundTag data = new CompoundTag();
        data.putFloat("number", LumenMcCompat.numericFloatValue(num));
        CompoundTag out = new CompoundTag();
        out.putString("type", "constant");
        out.put("data", data);
        return out;
    }

    private static ListTag normalizeCurveList(Tag rawCurve) {
        ListTag srcList = null;
        if (rawCurve instanceof ListTag list) {
            srcList = list;
        } else if (rawCurve instanceof CompoundTag c) {
            if (c.get("segments") instanceof ListTag list) srcList = list;
            else if (c.get("payload") instanceof ListTag list) srcList = list;
        }
        if (srcList == null) {
            return null;
        }
        boolean alreadyCanonical = rawCurve instanceof ListTag;
        if (alreadyCanonical) {
            for (Tag item : srcList) {
                if (!(item instanceof ListTag seg) || seg.size() < 8) {
                    alreadyCanonical = false;
                    break;
                }
            }
            if (alreadyCanonical) {
                return srcList;
            }
        }
        ListTag out = new ListTag();
        for (Tag item : srcList) {
            ListTag pts = null;
            if (item instanceof ListTag list) {
                pts = list;
            } else if (item instanceof CompoundTag segObj) {
                if (segObj.get("coords") instanceof ListTag list) pts = list;
                else if (segObj.get("points") instanceof ListTag list) pts = list;
                else if (segObj.get("data") instanceof ListTag list) pts = list;
            }
            if (pts == null || pts.size() < 2) continue;
            ListTag seg8 = new ListTag();
            if (pts.size() >= 8) {
                for (int i = 0; i < 8; i++) seg8.add(FloatTag.valueOf(readListFloat(pts, i)));
            } else if (pts.size() >= 4) {
                float x0 = readListFloat(pts, 0);
                float y0 = readListFloat(pts, 1);
                float x1 = readListFloat(pts, 2);
                float y1 = readListFloat(pts, 3);
                seg8.add(FloatTag.valueOf(x0));
                seg8.add(FloatTag.valueOf(y0));
                seg8.add(FloatTag.valueOf(x0 + (x1 - x0) / 3f));
                seg8.add(FloatTag.valueOf(y0 + (y1 - y0) / 3f));
                seg8.add(FloatTag.valueOf(x0 + 2f * (x1 - x0) / 3f));
                seg8.add(FloatTag.valueOf(y0 + 2f * (y1 - y0) / 3f));
                seg8.add(FloatTag.valueOf(x1));
                seg8.add(FloatTag.valueOf(y1));
            } else {
                float y = readListFloat(pts, 1);
                seg8.add(FloatTag.valueOf(0f));
                seg8.add(FloatTag.valueOf(y));
                seg8.add(FloatTag.valueOf(1f / 3f));
                seg8.add(FloatTag.valueOf(y));
                seg8.add(FloatTag.valueOf(2f / 3f));
                seg8.add(FloatTag.valueOf(y));
                seg8.add(FloatTag.valueOf(1f));
                seg8.add(FloatTag.valueOf(y));
            }
            out.add(seg8);
        }
        return out;
    }

    private static float readListFloat(ListTag list, int idx) {
        if (idx < 0 || idx >= list.size()) return 0f;
        Tag t = list.get(idx);
        return t instanceof NumericTag n ? LumenMcCompat.numericFloatValue(n) : 0f;
    }
}
