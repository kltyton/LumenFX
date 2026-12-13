package com.kltyton.lumenfx.effect.asset.fx;

import com.kltyton.lumenfx.host.LumenMcCompat;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import org.jspecify.annotations.Nullable;

/**
 * Clean-room, standalone reader for {@code .fx} NBT archive files.
 * Decodes scene nodes, numeric curves, color gradients, emission schedules, shapes,
 * physics modifiers, and material parameters into immutable records with zero third-party code.
 */
public final class FxNbtArchive {
    public static final double TICKS_PER_SECOND = 20.0;
    private static final long MAX_UNCOMPRESSED_NBT_BYTES = 32L * 1024L * 1024L;

    private FxNbtArchive() { }

    public record FxScene(String name, List<FxNode> nodes, List<String> warnings) { }

    public enum NodeKind {
        PARTICLE, TRAIL, BEAM, LIGHT, GROUP
    }

    public record FxCurveKey(double time, double value) { }

    public record FxScalar(
            double constant,
            @Nullable Double rangeMax,
            @Nullable List<FxCurveKey> curve
    ) {
        public static FxScalar of(double value) {
            return new FxScalar(value, null, null);
        }

        public FxScalar scaled(double factor) {
            if (factor == 1.0) return this;
            Double scaledMax = rangeMax != null ? rangeMax * factor : null;
            List<FxCurveKey> scaledCurve = null;
            if (curve != null) {
                scaledCurve = new ArrayList<>(curve.size());
                for (FxCurveKey k : curve) {
                    scaledCurve.add(new FxCurveKey(k.time(), k.value() * factor));
                }
            }
            return new FxScalar(constant * factor, scaledMax, scaledCurve);
        }

        public double sample(double t) {
            if (curve != null && !curve.isEmpty()) {
                double clamped = Math.max(0.0, Math.min(1.0, t));
                if (clamped <= curve.get(0).time()) return curve.get(0).value();
                for (int i = 0; i < curve.size() - 1; i++) {
                    FxCurveKey a = curve.get(i);
                    FxCurveKey b = curve.get(i + 1);
                    if (clamped >= a.time() && clamped <= b.time()) {
                        double span = b.time() - a.time();
                        double f = span <= 1e-9 ? 0.0 : (clamped - a.time()) / span;
                        return a.value() + (b.value() - a.value()) * f;
                    }
                }
                return curve.get(curve.size() - 1).value();
            }
            if (rangeMax != null) {
                return 0.5 * (constant + rangeMax);
            }
            return constant;
        }
    }

    public record FxColorStop(double time, double r, double g, double b, double a) { }

    public record FxColor(double r, double g, double b, double a, @Nullable List<FxColorStop> stops) {
        public static final FxColor WHITE = new FxColor(1.0, 1.0, 1.0, 1.0, null);
    }

    public record FxBurst(double timeSec, int minCount, int maxCount, int cycles, double intervalSec, double probability) { }

    public record FxShape(String type, double sx, double sy, double sz, double angleRad, boolean surface) {
        public static final FxShape POINT = new FxShape("point", 0.0, 0.0, 0.0, 0.0, false);
    }

    public record FxMaterial(
            @Nullable String textureId,
            String blend,
            boolean hdr,
            boolean softParticles,
            double softFadeDistance,
            boolean depthWrite,
            boolean cull
    ) {
        public static final FxMaterial DEFAULT = new FxMaterial(null, "alpha", false, false, 1.0, false, false);
    }

    public record FxNoise(double strengthX, double strengthY, double strengthZ, double frequency) {
        public static final FxNoise NONE = new FxNoise(0.0, 0.0, 0.0, 1.0);
    }

    public record FxNode(
            String name,
            NodeKind kind,
            boolean enabled,
            boolean localSpace,
            double delaySec,
            double durationSec,
            boolean looping,
            int maxParticles,
            FxScalar ratePerSec,
            double distanceSpacing,
            List<FxBurst> bursts,
            FxScalar lifetimeSec,
            FxScalar startSpeed,
            FxScalar startSize,
            FxScalar startRotationRad,
            FxColor startColor,
            double gravity,
            FxScalar sizeOverLife,
            FxColor colorOverLife,
            @Nullable FxScalar[] velocityOverLife,
            @Nullable FxScalar[] forceOverLife,
            FxShape shape,
            FxMaterial material,
            FxNoise noise,
            int atlasCols,
            int atlasRows,
            double offsetX, double offsetY, double offsetZ,
            double beamEndX, double beamEndY, double beamEndZ,
            double lightRadius,
            double lightIntensity,
            List<FxNode> children
    ) { }

    public static FxScene readBytes(byte[] bytes, String fallbackName) throws IOException {
        CompoundTag root = readRootCompound(bytes);
        return parse(root, fallbackName);
    }

    public static FxScene readStream(InputStream stream, String fallbackName) throws IOException {
        return readBytes(stream.readAllBytes(), fallbackName);
    }

    public static CompoundTag readRootCompound(byte[] bytes) throws IOException {
        if (bytes.length >= 2 && (bytes[0] & 0xFF) == 0x1F && (bytes[1] & 0xFF) == 0x8B) {
            try (InputStream in = new ByteArrayInputStream(bytes)) {
                return LumenMcCompat.readCompressedNbt(in);
            }
        }
        try (DataInputStream din = new DataInputStream(new ByteArrayInputStream(bytes))) {
            return LumenMcCompat.readNbt(din, MAX_UNCOMPRESSED_NBT_BYTES);
        } catch (IOException rawErr) {
            try (InputStream in = new ByteArrayInputStream(bytes)) {
                return LumenMcCompat.readCompressedNbt(in);
            } catch (IOException gzipErr) {
                rawErr.addSuppressed(gzipErr);
                throw rawErr;
            }
        }
    }

    public static FxScene parse(CompoundTag root, String fallbackName) {
        List<String> warnings = new ArrayList<>();
        String sceneName = LumenMcCompat.getStringOr(root, "name", fallbackName);
        List<FxNode> nodes = new ArrayList<>();

        ListTag objects = firstNonEmptyList(root, "fxObjects", "objects", "emitters", "children");
        if (!objects.isEmpty()) {
            for (int i = 0; i < objects.size(); i++) {
                CompoundTag item = LumenMcCompat.listCompoundOrEmpty(objects, i);
                if (!LumenMcCompat.keySet(item).isEmpty()) {
                    nodes.add(parseNode(item, "emitter_" + i, warnings));
                }
            }
        } else if (looksLikeSingleNode(root)) {
            nodes.add(parseNode(root, sceneName, warnings));
        } else if (LumenMcCompat.getCompoundOptional(root, "data").isPresent()) {
            CompoundTag inner = LumenMcCompat.getCompoundOrEmpty(root, "data");
            ListTag innerList = firstNonEmptyList(inner, "fxObjects", "objects", "emitters", "children");
            if (!innerList.isEmpty()) {
                for (int i = 0; i < innerList.size(); i++) {
                    CompoundTag item = LumenMcCompat.listCompoundOrEmpty(innerList, i);
                    if (!LumenMcCompat.keySet(item).isEmpty()) {
                        nodes.add(parseNode(item, "emitter_" + i, warnings));
                    }
                }
            } else {
                nodes.add(parseNode(root, sceneName, warnings));
            }
        }

        return new FxScene(sceneName, List.copyOf(nodes), List.copyOf(warnings));
    }

    private static boolean looksLikeSingleNode(CompoundTag tag) {
        return tag.contains("type") || tag.contains("_type") || tag.contains("config")
                || tag.contains("duration") || tag.contains("emissionRate") || tag.contains("emission");
    }

    private static ListTag firstNonEmptyList(CompoundTag tag, String... keys) {
        for (String key : keys) {
            ListTag list = LumenMcCompat.getListOrEmpty(tag, key);
            if (!list.isEmpty()) return list;
        }
        return new ListTag();
    }

    private static FxNode parseNode(CompoundTag wrapper, String fallbackName, List<String> warnings) {
        String rawType = firstNonBlank(
                LumenMcCompat.getStringOr(wrapper, "type", ""),
                LumenMcCompat.getStringOr(wrapper, "_type", ""),
                "particle");
        CompoundTag data = LumenMcCompat.getCompoundOptional(wrapper, "data").orElse(wrapper);
        CompoundTag cfg = LumenMcCompat.getCompoundOptional(data, "config").orElse(data);

        String name = firstNonBlank(
                LumenMcCompat.getStringOr(data, "name", ""),
                LumenMcCompat.getStringOr(cfg, "name", ""),
                LumenMcCompat.getStringOr(wrapper, "name", ""),
                fallbackName);

        NodeKind kind = classifyKind(rawType);
        boolean enabled = LumenMcCompat.getBooleanOr(data, "enabled",
                LumenMcCompat.getBooleanOr(cfg, "enabled", true));
        boolean localSpace = LumenMcCompat.getBooleanOr(cfg, "localSpace", false)
                || "local".equalsIgnoreCase(LumenMcCompat.getStringOr(cfg, "simulationSpace", ""));

        double durationTicks = Math.max(1.0, readDouble(cfg, "duration", 100.0));
        double delayTicks = Math.max(0.0, readScalar(cfg, "startDelay", 0.0).sample(0.0));
        boolean looping = LumenMcCompat.getBooleanOr(cfg, "looping",
                LumenMcCompat.getBooleanOr(cfg, "loop", true));
        int maxParticles = Math.max(1, (int) Math.round(readDouble(cfg, "maxParticles", 2000.0)));

        // Emission settings (supports nested "emission" compound or flat fields)
        CompoundTag emission = LumenMcCompat.getCompoundOptional(cfg, "emission").orElse(cfg);
        FxScalar ratePerTick = readScalar(emission, "emissionRate",
                readScalar(emission, "rateOverTime",
                        readScalar(cfg, "emissionRate", 0.5)));
        FxScalar ratePerSec = ratePerTick.scaled(TICKS_PER_SECOND);
        double distRate = readScalar(emission, "emissionRateOverDistance", 0.0).sample(0.0);
        double distanceSpacing = distRate > 1e-6 ? 1.0 / distRate : 0.0;
        List<FxBurst> bursts = parseBursts(emission);

        FxScalar lifetimeSec = readScalar(cfg, "startLifetime", 40.0).scaled(1.0 / TICKS_PER_SECOND);
        FxScalar startSpeed = readScalar(cfg, "startSpeed", 0.05).scaled(TICKS_PER_SECOND);
        FxScalar startSize = readScalar(cfg, "startSize", 0.25);
        FxScalar startRotRad = readScalar(cfg, "startRotation", 0.0).scaled(Math.PI / 180.0);
        FxColor startColor = readColor(cfg, "startColor", FxColor.WHITE);
        double gravity = readScalar(cfg, "gravityModifier", 0.0).sample(0.0) * 9.81;

        // Lifetime modules
        CompoundTag sizeMod = LumenMcCompat.getCompoundOptional(cfg, "sizeOverLifetime").orElse(null);
        FxScalar sizeOverLife = isModuleEnabled(sizeMod)
                ? readScalar(sizeMod, "size", readScalar(sizeMod, "multiplier", 1.0))
                : FxScalar.of(1.0);

        CompoundTag colorMod = LumenMcCompat.getCompoundOptional(cfg, "colorOverLifetime").orElse(null);
        FxColor colorOverLife = isModuleEnabled(colorMod)
                ? readColor(colorMod, "color", FxColor.WHITE)
                : FxColor.WHITE;

        CompoundTag velMod = LumenMcCompat.getCompoundOptional(cfg, "velocityOverLifetime").orElse(null);
        FxScalar[] velOverLife = isModuleEnabled(velMod)
                ? readVec3Scalars(velMod, "linear", TICKS_PER_SECOND)
                : null;

        CompoundTag forceMod = LumenMcCompat.getCompoundOptional(cfg, "forceOverLifetime").orElse(null);
        FxScalar[] forceOverLife = isModuleEnabled(forceMod)
                ? readVec3Scalars(forceMod, "force", TICKS_PER_SECOND * TICKS_PER_SECOND)
                : null;

        FxShape shape = parseShape(cfg);
        FxMaterial material = parseMaterial(cfg, data);
        FxNoise noise = parseNoise(cfg);

        // UV Animation / Sprite Sheet
        int atlasCols = 1;
        int atlasRows = 1;
        CompoundTag uvAnim = LumenMcCompat.getCompoundOptional(cfg, "uvAnimation").orElse(null);
        if (isModuleEnabled(uvAnim)) {
            int[] tiles = readIntPair(uvAnim, "tiles", 1, 1);
            atlasCols = Math.max(1, tiles[0]);
            atlasRows = Math.max(1, tiles[1]);
        }

        // Local transform position offset
        double[] pos = readTransformPosition(data, cfg);
        double[] beamEnd = readVec3(cfg, "endPoint", 0.0, 0.0, 3.0);

        // Light module
        double lightRadius = 0.0;
        double lightIntensity = 0.0;
        CompoundTag lights = LumenMcCompat.getCompoundOptional(cfg, "lights").orElse(null);
        if (isModuleEnabled(lights) || kind == NodeKind.LIGHT) {
            CompoundTag lSrc = lights != null ? lights : cfg;
            lightRadius = Math.max(1.0, readDouble(lSrc, "range", readDouble(lSrc, "radius", 6.0)));
            lightIntensity = Math.max(0.1, readDouble(lSrc, "intensity", 1.5));
        }

        // Nested child objects
        List<FxNode> children = new ArrayList<>();
        ListTag childList = firstNonEmptyList(data, "children", "fxObjects", "objects");
        for (int i = 0; i < childList.size(); i++) {
            CompoundTag child = LumenMcCompat.listCompoundOrEmpty(childList, i);
            if (!LumenMcCompat.keySet(child).isEmpty()) {
                children.add(parseNode(child, name + "_child_" + i, warnings));
            }
        }

        return new FxNode(
                name, kind, enabled, localSpace,
                delayTicks / TICKS_PER_SECOND,
                durationTicks / TICKS_PER_SECOND,
                looping, maxParticles,
                ratePerSec, distanceSpacing, List.copyOf(bursts),
                lifetimeSec, startSpeed, startSize, startRotRad, startColor, gravity,
                sizeOverLife, colorOverLife, velOverLife, forceOverLife,
                shape, material, noise, atlasCols, atlasRows,
                pos[0], pos[1], pos[2],
                beamEnd[0], beamEnd[1], beamEnd[2],
                lightRadius, lightIntensity,
                List.copyOf(children));
    }

    private static NodeKind classifyKind(String rawType) {
        String norm = rawType.toLowerCase(Locale.ROOT);
        if (norm.contains("beam") || norm.contains("laser")) return NodeKind.BEAM;
        if (norm.contains("trail") || norm.contains("ribbon")) return NodeKind.TRAIL;
        if (norm.contains("light")) return NodeKind.LIGHT;
        if (norm.contains("empty") || norm.contains("group") || norm.contains("collider") || norm.contains("force")) {
            return NodeKind.GROUP;
        }
        return NodeKind.PARTICLE;
    }

    private static boolean isModuleEnabled(@Nullable CompoundTag module) {
        if (module == null || LumenMcCompat.keySet(module).isEmpty()) return false;
        return LumenMcCompat.getBooleanOr(module, "enable",
                LumenMcCompat.getBooleanOr(module, "enabled", true));
    }

    private static List<FxBurst> parseBursts(CompoundTag emission) {
        ListTag list = LumenMcCompat.getListOrEmpty(emission, "bursts");
        if (list.isEmpty()) return List.of();
        List<FxBurst> out = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            CompoundTag b = LumenMcCompat.listCompoundOrEmpty(list, i);
            double timeTicks = readDouble(b, "time", 0.0);
            FxScalar countVal = readScalar(b, "count", 1.0);
            int minC = Math.max(0, (int) Math.round(countVal.constant()));
            int maxC = Math.max(minC, (int) Math.round(countVal.rangeMax() != null ? countVal.rangeMax() : minC));
            int cycles = Math.max(0, LumenMcCompat.getIntOr(b, "cycles", 1));
            double intervalTicks = Math.max(0.0, readDouble(b, "interval", 1.0));
            double prob = Math.max(0.0, Math.min(1.0, readDouble(b, "probability", 1.0)));
            out.add(new FxBurst(timeTicks / TICKS_PER_SECOND, minC, maxC, cycles, intervalTicks / TICKS_PER_SECOND, prob));
        }
        return out;
    }

    private static FxShape parseShape(CompoundTag cfg) {
        CompoundTag shapeWrap = LumenMcCompat.getCompoundOptional(cfg, "shape").orElse(null);
        if (shapeWrap == null || LumenMcCompat.keySet(shapeWrap).isEmpty()) return FxShape.POINT;
        if (!isModuleEnabled(shapeWrap)) return FxShape.POINT;

        CompoundTag shapeData = LumenMcCompat.getCompoundOptional(shapeWrap, "shape").orElse(shapeWrap);
        String rawType = firstNonBlank(
                LumenMcCompat.getStringOr(shapeData, "type", ""),
                LumenMcCompat.getStringOr(shapeData, "_type", ""),
                LumenMcCompat.getStringOr(shapeWrap, "type", ""),
                "point").toLowerCase(Locale.ROOT);

        double radius = Math.max(0.0, readDouble(shapeData, "radius", 0.0));
        double thickness = readDouble(shapeData, "radiusThickness", 1.0);
        boolean surface = thickness <= 0.05 || LumenMcCompat.getBooleanOr(shapeData, "surface", false);
        double angleDeg = readDouble(shapeData, "angle", 25.0);
        double length = Math.max(0.0, readDouble(shapeData, "length", 1.0));

        if (rawType.contains("sphere")) {
            double r = radius > 0 ? radius : 1.0;
            return new FxShape("sphere", r, r, r, 0.0, surface);
        }
        if (rawType.contains("hemisphere")) {
            double r = radius > 0 ? radius : 1.0;
            return new FxShape("hemisphere", r, r, r, 0.0, surface);
        }
        if (rawType.contains("cone")) {
            double r = radius > 0 ? radius : 0.5;
            return new FxShape("cone", r, length, r, Math.toRadians(angleDeg), surface);
        }
        if (rawType.contains("circle") || rawType.contains("ring")) {
            double r = radius > 0 ? radius : 1.0;
            return new FxShape("circle", r, 0.0, r, 0.0, surface);
        }
        if (rawType.contains("cylinder")) {
            double r = radius > 0 ? radius : 1.0;
            return new FxShape("cylinder", r, length * 0.5, r, 0.0, surface);
        }
        if (rawType.contains("box")) {
            double[] scale = readVec3(shapeData, "scale", 1.0, 1.0, 1.0);
            return new FxShape("box", Math.abs(scale[0]) * 0.5, Math.abs(scale[1]) * 0.5, Math.abs(scale[2]) * 0.5, 0.0, surface);
        }
        return FxShape.POINT;
    }

    private static FxMaterial parseMaterial(CompoundTag cfg, CompoundTag data) {
        CompoundTag matWrap = LumenMcCompat.getCompoundOptional(cfg, "material")
                .or(() -> LumenMcCompat.getCompoundOptional(data, "material"))
                .orElse(null);
        CompoundTag renderer = LumenMcCompat.getCompoundOptional(cfg, "renderer").orElse(null);
        if (matWrap == null && renderer != null) {
            ListTag mats = LumenMcCompat.getListOrEmpty(renderer, "materials");
            if (!mats.isEmpty()) matWrap = LumenMcCompat.listCompoundOrEmpty(mats, 0);
        }
        if (matWrap == null) return FxMaterial.DEFAULT;

        CompoundTag mat = LumenMcCompat.getCompoundOptional(matWrap, "material").orElse(matWrap);
        String tex = firstNonBlank(
                LumenMcCompat.getStringOr(mat, "texture", ""),
                LumenMcCompat.getStringOr(mat, "textureLocation", ""),
                LumenMcCompat.getStringOr(mat, "mainTexture", ""),
                "");
        String blendRaw = LumenMcCompat.getStringOr(mat, "blendMode",
                LumenMcCompat.getStringOr(mat, "blend", "alpha")).toLowerCase(Locale.ROOT);
        String blend = switch (blendRaw) {
            case "additive", "add", "plus" -> "additive";
            case "premultiplied", "premul" -> "premultiplied";
            case "opaque", "solid", "cutout" -> "opaque";
            default -> "alpha";
        };
        boolean hdr = LumenMcCompat.getBooleanOr(mat, "bloom",
                LumenMcCompat.getBooleanOr(mat, "hdr", false));
        boolean soft = LumenMcCompat.getBooleanOr(mat, "soft",
                LumenMcCompat.getBooleanOr(mat, "softParticles", false));
        double softDist = Math.max(0.05, readDouble(mat, "softDistance", 1.0));
        boolean depthWrite = LumenMcCompat.getBooleanOr(mat, "depthMask", "opaque".equals(blend));
        boolean cull = LumenMcCompat.getBooleanOr(mat, "cull", false);
        return new FxMaterial(tex.isEmpty() ? null : tex, blend, hdr, soft, softDist, depthWrite, cull);
    }

    private static FxNoise parseNoise(CompoundTag cfg) {
        CompoundTag noise = LumenMcCompat.getCompoundOptional(cfg, "noise").orElse(null);
        if (!isModuleEnabled(noise)) return FxNoise.NONE;
        double str = readScalar(noise, "strength", 0.0).sample(0.0);
        double freq = Math.max(0.01, readDouble(noise, "frequency", 1.0));
        return new FxNoise(str, str, str, freq);
    }

    private static FxScalar readScalar(CompoundTag parent, String key, double fallback) {
        return readScalar(parent, key, FxScalar.of(fallback));
    }

    private static FxScalar readScalar(CompoundTag parent, String key, FxScalar fallback) {
        Tag raw = parent.get(key);
        if (raw == null) return fallback;
        if (raw instanceof NumericTag num) {
            return FxScalar.of(LumenMcCompat.numericDoubleValue(num));
        }
        if (!(raw instanceof CompoundTag obj)) {
            return fallback;
        }
        if (obj.contains("curves") || obj.contains("points") || obj.contains("keys")) {
            List<FxCurveKey> keys = parseCurveKeys(obj);
            if (!keys.isEmpty()) {
                return new FxScalar(keys.get(0).value(), null, keys);
            }
        }
        if (obj.contains("number") && obj.get("number") instanceof NumericTag num) {
            return FxScalar.of(LumenMcCompat.numericDoubleValue(num));
        }
        if (obj.contains("value") && obj.get("value") instanceof NumericTag num) {
            return FxScalar.of(LumenMcCompat.numericDoubleValue(num));
        }
        if (obj.contains("a") && obj.contains("b")) {
            double a = readDouble(obj, "a", 0.0);
            double b = readDouble(obj, "b", a);
            return new FxScalar(Math.min(a, b), Math.max(a, b), null);
        }
        if (obj.contains("min") && obj.contains("max")) {
            double a = readDouble(obj, "min", 0.0);
            double b = readDouble(obj, "max", a);
            return new FxScalar(Math.min(a, b), Math.max(a, b), null);
        }
        return fallback;
    }

    private static List<FxCurveKey> parseCurveKeys(CompoundTag obj) {
        double min = readDouble(obj, "min", 0.0);
        double max = readDouble(obj, "max", 1.0);
        double span = max - min;
        List<FxCurveKey> keys = new ArrayList<>();

        ListTag curves = LumenMcCompat.getListOrEmpty(obj, "curves");
        if (!curves.isEmpty()) {
            for (int i = 0; i < curves.size(); i++) {
                ListTag seg = LumenMcCompat.listListOrEmpty(curves, i);
                if (seg.size() >= 4) {
                    double x0 = clamp01(LumenMcCompat.listFloatOr(seg, 0, 0.0f));
                    double y0 = min + LumenMcCompat.listFloatOr(seg, 1, 0.0f) * span;
                    double x1 = clamp01(LumenMcCompat.listFloatOr(seg, seg.size() - 2, 1.0f));
                    double y1 = min + LumenMcCompat.listFloatOr(seg, seg.size() - 1, 1.0f) * span;
                    if (keys.isEmpty() || Math.abs(keys.get(keys.size() - 1).time() - x0) > 1e-5) {
                        keys.add(new FxCurveKey(x0, y0));
                    }
                    keys.add(new FxCurveKey(x1, y1));
                } else if (seg.size() == 2) {
                    keys.add(new FxCurveKey(
                            clamp01(LumenMcCompat.listFloatOr(seg, 0, 0.0f)),
                            min + LumenMcCompat.listFloatOr(seg, 1, 0.0f) * span));
                }
            }
        }

        if (keys.isEmpty()) {
            ListTag points = firstNonEmptyList(obj, "points", "keys");
            for (int i = 0; i < points.size(); i++) {
                Tag el = points.get(i);
                if (el instanceof CompoundTag pt) {
                    double t = clamp01(readDouble(pt, "time", readDouble(pt, "x", (double) i / Math.max(1, points.size() - 1))));
                    double v = readDouble(pt, "value", readDouble(pt, "y", 0.0));
                    keys.add(new FxCurveKey(t, obj.contains("min") && obj.contains("max") ? min + v * span : v));
                } else if (el instanceof ListTag pair && pair.size() >= 2) {
                    keys.add(new FxCurveKey(
                            clamp01(LumenMcCompat.listFloatOr(pair, 0, 0.0f)),
                            min + LumenMcCompat.listFloatOr(pair, 1, 0.0f) * span));
                }
            }
        }

        keys.sort(Comparator.comparingDouble(FxCurveKey::time));
        return List.copyOf(keys);
    }

    private static FxColor readColor(CompoundTag parent, String key, FxColor fallback) {
        Tag raw = parent.get(key);
        if (raw == null) return fallback;
        if (raw instanceof NumericTag num) {
            return unpackArgb(LumenMcCompat.numericIntValue(num));
        }
        if (raw instanceof ListTag list && list.size() >= 3) {
            double r = LumenMcCompat.listFloatOr(list, 0, 1.0f);
            double g = LumenMcCompat.listFloatOr(list, 1, 1.0f);
            double b = LumenMcCompat.listFloatOr(list, 2, 1.0f);
            double a = list.size() >= 4 ? LumenMcCompat.listFloatOr(list, 3, 1.0f) : 1.0;
            return new FxColor(r, g, b, a, null);
        }
        if (raw instanceof CompoundTag obj) {
            if (obj.contains("number") && obj.get("number") instanceof NumericTag num) {
                return unpackArgb(LumenMcCompat.numericIntValue(num));
            }
            CompoundTag grad = LumenMcCompat.getCompoundOptional(obj, "gradientColor").orElse(obj);
            if (grad.contains("rgb") || grad.contains("a")) {
                List<FxColorStop> stops = parseGradientStops(grad);
                if (!stops.isEmpty()) {
                    FxColorStop first = stops.get(0);
                    return new FxColor(first.r(), first.g(), first.b(), first.a(), stops);
                }
            }
        }
        return fallback;
    }

    private static List<FxColorStop> parseGradientStops(CompoundTag grad) {
        List<double[]> rgbKeys = new ArrayList<>();
        List<double[]> alphaKeys = new ArrayList<>();

        ListTag rgbList = LumenMcCompat.getListOrEmpty(grad, "rgb");
        if (!rgbList.isEmpty()) {
            if (rgbList.get(0) instanceof NumericTag) {
                for (int i = 0; i + 3 < rgbList.size(); i += 4) {
                    rgbKeys.add(new double[] {
                            clamp01(LumenMcCompat.listFloatOr(rgbList, i, 0.0f)),
                            LumenMcCompat.listFloatOr(rgbList, i + 1, 1.0f),
                            LumenMcCompat.listFloatOr(rgbList, i + 2, 1.0f),
                            LumenMcCompat.listFloatOr(rgbList, i + 3, 1.0f)
                    });
                }
            } else {
                for (int i = 0; i < rgbList.size(); i++) {
                    ListTag vec = LumenMcCompat.listListOrEmpty(rgbList, i);
                    if (vec.size() >= 4) {
                        rgbKeys.add(new double[] {
                                clamp01(LumenMcCompat.listFloatOr(vec, 0, 0.0f)),
                                LumenMcCompat.listFloatOr(vec, 1, 1.0f),
                                LumenMcCompat.listFloatOr(vec, 2, 1.0f),
                                LumenMcCompat.listFloatOr(vec, 3, 1.0f)
                        });
                    }
                }
            }
        }

        ListTag aList = LumenMcCompat.getListOrEmpty(grad, "a");
        if (!aList.isEmpty()) {
            if (aList.get(0) instanceof NumericTag) {
                for (int i = 0; i + 1 < aList.size(); i += 2) {
                    alphaKeys.add(new double[] {
                            clamp01(LumenMcCompat.listFloatOr(aList, i, 0.0f)),
                            LumenMcCompat.listFloatOr(aList, i + 1, 1.0f)
                    });
                }
            } else {
                for (int i = 0; i < aList.size(); i++) {
                    ListTag vec = LumenMcCompat.listListOrEmpty(aList, i);
                    if (vec.size() >= 2) {
                        alphaKeys.add(new double[] {
                                clamp01(LumenMcCompat.listFloatOr(vec, 0, 0.0f)),
                                LumenMcCompat.listFloatOr(vec, 1, 1.0f)
                        });
                    }
                }
            }
        }

        if (rgbKeys.isEmpty() && alphaKeys.isEmpty()) return List.of();
        rgbKeys.sort(Comparator.comparingDouble(k -> k[0]));
        alphaKeys.sort(Comparator.comparingDouble(k -> k[0]));

        List<Double> times = new ArrayList<>();
        for (double[] k : rgbKeys) times.add(k[0]);
        for (double[] k : alphaKeys) times.add(k[0]);
        times.sort(Double::compareTo);

        List<FxColorStop> stops = new ArrayList<>();
        double prevTime = -1.0;
        for (double t : times) {
            if (Math.abs(t - prevTime) < 1e-5) continue;
            prevTime = t;
            double[] rgb = sampleRgb(rgbKeys, t);
            double a = sampleAlpha(alphaKeys, t);
            stops.add(new FxColorStop(t, rgb[0], rgb[1], rgb[2], a));
        }
        return List.copyOf(stops);
    }

    private static double[] sampleRgb(List<double[]> keys, double t) {
        if (keys.isEmpty()) return new double[] { 1.0, 1.0, 1.0 };
        if (t <= keys.get(0)[0]) return new double[] { keys.get(0)[1], keys.get(0)[2], keys.get(0)[3] };
        for (int i = 0; i < keys.size() - 1; i++) {
            double[] s = keys.get(i), e = keys.get(i + 1);
            if (t >= s[0] && t <= e[0]) {
                double span = e[0] - s[0];
                double k = span <= 1e-9 ? 0.0 : (t - s[0]) / span;
                return new double[] { s[1] + (e[1] - s[1]) * k, s[2] + (e[2] - s[2]) * k, s[3] + (e[3] - s[3]) * k };
            }
        }
        double[] last = keys.get(keys.size() - 1);
        return new double[] { last[1], last[2], last[3] };
    }

    private static double sampleAlpha(List<double[]> keys, double t) {
        if (keys.isEmpty()) return 1.0;
        if (t <= keys.get(0)[0]) return keys.get(0)[1];
        for (int i = 0; i < keys.size() - 1; i++) {
            double[] s = keys.get(i), e = keys.get(i + 1);
            if (t >= s[0] && t <= e[0]) {
                double span = e[0] - s[0];
                double k = span <= 1e-9 ? 0.0 : (t - s[0]) / span;
                return s[1] + (e[1] - s[1]) * k;
            }
        }
        return keys.get(keys.size() - 1)[1];
    }

    private static FxColor unpackArgb(int argb) {
        double a = ((argb >>> 24) & 0xFF) / 255.0;
        double r = ((argb >>> 16) & 0xFF) / 255.0;
        double g = ((argb >>> 8) & 0xFF) / 255.0;
        double b = (argb & 0xFF) / 255.0;
        return new FxColor(r, g, b, a == 0.0 && (argb & 0x00FFFFFF) != 0 ? 1.0 : a, null);
    }

    private static @Nullable FxScalar[] readVec3Scalars(CompoundTag parent, String key, double scale) {
        CompoundTag vec = LumenMcCompat.getCompoundOptional(parent, key).orElse(parent);
        if (!vec.contains("x") && !vec.contains("y") && !vec.contains("z")) return null;
        return new FxScalar[] {
                readScalar(vec, "x", 0.0).scaled(scale),
                readScalar(vec, "y", 0.0).scaled(scale),
                readScalar(vec, "z", 0.0).scaled(scale)
        };
    }

    private static double[] readTransformPosition(CompoundTag data, CompoundTag cfg) {
        CompoundTag transform = LumenMcCompat.getCompoundOptional(data, "transform")
                .or(() -> LumenMcCompat.getCompoundOptional(cfg, "transform"))
                .orElse(null);
        if (transform == null) return new double[] { 0.0, 0.0, 0.0 };
        return readVec3(transform, "position", 0.0, 0.0, 0.0);
    }

    private static double[] readVec3(CompoundTag parent, String key, double fx, double fy, double fz) {
        Tag raw = parent.get(key);
        if (raw instanceof ListTag list && list.size() >= 3) {
            return new double[] {
                    LumenMcCompat.listFloatOr(list, 0, (float) fx),
                    LumenMcCompat.listFloatOr(list, 1, (float) fy),
                    LumenMcCompat.listFloatOr(list, 2, (float) fz)
            };
        }
        if (raw instanceof CompoundTag obj) {
            return new double[] {
                    readDouble(obj, "x", fx),
                    readDouble(obj, "y", fy),
                    readDouble(obj, "z", fz)
            };
        }
        return new double[] { fx, fy, fz };
    }

    private static int[] readIntPair(CompoundTag parent, String key, int fa, int fb) {
        Tag raw = parent.get(key);
        if (raw instanceof ListTag list && list.size() >= 2) {
            return new int[] {
                    LumenMcCompat.listIntOr(list, 0, fa),
                    LumenMcCompat.listIntOr(list, 1, fb)
            };
        }
        if (raw instanceof CompoundTag obj) {
            return new int[] {
                    LumenMcCompat.getIntOr(obj, "x", LumenMcCompat.getIntOr(obj, "a", fa)),
                    LumenMcCompat.getIntOr(obj, "y", LumenMcCompat.getIntOr(obj, "b", fb))
            };
        }
        return new int[] { fa, fb };
    }

    private static double readDouble(CompoundTag tag, String key, double fallback) {
        Tag raw = tag.get(key);
        if (raw instanceof NumericTag num) {
            return LumenMcCompat.numericDoubleValue(num);
        }
        return fallback;
    }

    private static double clamp01(double v) {
        return v <= 0.0 ? 0.0 : Math.min(1.0, v);
    }

    private static String firstNonBlank(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) return c;
        }
        return "";
    }
}
