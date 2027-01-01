package com.kltyton.lumenfx.effect.asset.effekseer;

import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.ColorRgba;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerBinaryReader.Vec3;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.AlphaBlend;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.ColorCurveParam;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.CommonValues;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.EffectNode;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.ForceFieldParam;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.NodeType;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.RendererCommon;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.ScalingParam;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.SpawnShape;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.SpriteData;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.TranslationParam;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage.UvAnimation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Pure-JDK, zero-dependency JSON emitter converting a parsed {@link EffekseerPackage} directly into
 * a LumenFX {@code format_version = 1} JSON document for standalone single-JAR CLI execution without
 * Gson or Minecraft runtime libraries on the classpath.
 */
final class EffekseerStandaloneJsonWriter {
    private static final double EFFEKSEER_FPS = 60.0;

    record StandaloneOutput(String prettyJson, int emitterCount, List<String> warnings) { }

    static StandaloneOutput convert(EffekseerPackage pkg, String effectName, @Nullable Path baseDir) {
        List<String> warnings = new ArrayList<>(pkg.parseWarnings());
        Map<String, Object> materials = new LinkedHashMap<>();
        List<Object> emitters = new ArrayList<>();
        String safeBase = sanitizeIdSegment(effectName == null || effectName.isBlank() ? "effekseer" : effectName);
        int[] ordinal = {0};

        traverse(pkg, pkg.root(), safeBase, baseDir, Vec3.ZERO, 0.0, materials, emitters, warnings, ordinal);

        if (emitters.isEmpty()) {
            warnings.add("Effekseer package contained no rendered visual nodes; synthesized fallback sprite emitter");
            Map<String, Object> mat = new LinkedHashMap<>();
            mat.put("fragment_shader", "lumenfx:core/color");
            mat.put("blend", "additive");
            mat.put("depth_test", true);
            mat.put("depth_write", false);
            materials.put("efk_fallback", mat);

            Map<String, Object> em = new LinkedHashMap<>();
            em.put("name", safeBase + "_fallback");
            em.put("renderer", "sprite");
            em.put("material", "efk_fallback");
            em.put("duration", 2.0);
            em.put("loop", true);
            em.put("max_particles", 32);
            em.put("rate", 10.0);
            em.put("lifetime", 1.0);
            em.put("width", 0.5);
            em.put("height", 0.5);
            em.put("color", List.of(1.0, 1.0, 1.0, 1.0));
            emitters.add(em);
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format_version", 1);
        root.put("materials", materials);
        root.put("emitters", emitters);

        float[] lods = pkg.lodDistances();
        if (lods.length >= 3 && (lods[0] > 0f || lods[1] > 0f || lods[2] > 0f)) {
            Map<String, Object> lodObj = new LinkedHashMap<>();
            lodObj.put("distances", List.of((double) lods[0], (double) lods[1], (double) lods[2]));
            root.put("lod", lodObj);
        }

        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("from_efkefc", pkg.fromEfkEfcContainer());
        meta.put("container_version", pkg.containerVersion());
        meta.put("binary_version", pkg.binaryVersion());
        meta.put("magnification", (double) pkg.magnification());
        meta.put("default_random_seed", pkg.defaultRandomSeed());
        List<Object> dyn = new ArrayList<>();
        for (float f : pkg.dynamicInputs()) dyn.add((double) f);
        meta.put("dynamic_inputs", dyn);
        if (pkg.culling().enabled()) {
            Map<String, Object> cull = new LinkedHashMap<>();
            cull.put("radius", (double) pkg.culling().radius());
            cull.put("center", vec3(pkg.culling().center()));
            meta.put("culling_sphere", cull);
        }
        meta.put("warnings", List.copyOf(warnings));
        root.put("effekseer_metadata", meta);

        StringBuilder sb = new StringBuilder(4096);
        writeJson(root, sb, 0);
        sb.append('\n');
        return new StandaloneOutput(sb.toString(), emitters.size(), List.copyOf(warnings));
    }

    private static void traverse(
            EffekseerPackage pkg, EffectNode node, String safeBase, @Nullable Path baseDir,
            Vec3 inheritedOffset, double inheritedDelaySec,
            Map<String, Object> materials, List<Object> emitters, List<String> warnings, int[] ordinal
    ) {
        float mag = pkg.magnification();
        Vec3 localOffset = midVec3(node.translation().positionMin(), node.translation().positionMax()).scale(mag);
        Vec3 totalOffset = inheritedOffset.add(localOffset);
        double delaySec = inheritedDelaySec;
        if (node.commonValues() != null) {
            delaySec += Math.max(0.0, node.commonValues().generationTimeOffsetFrames().mid() / EFFEKSEER_FPS);
        }
        boolean isVisual = node.rendered() && node.type() != NodeType.ROOT && node.type() != NodeType.NONE;
        if (isVisual) {
            int idx = ordinal[0]++;
            String matKey = "efk_mat_" + idx;
            String emitterName = "efk_" + node.type().name().toLowerCase(Locale.ROOT) + "_" + idx;
            materials.put(matKey, buildMaterial(pkg, node, baseDir, warnings));
            emitters.add(buildEmitter(pkg, node, emitterName, matKey, totalOffset, delaySec, warnings));
        }
        for (EffectNode child : node.children()) {
            traverse(pkg, child, safeBase, baseDir, totalOffset, delaySec, materials, emitters, warnings, ordinal);
        }
    }

    private static Map<String, Object> buildMaterial(
            EffekseerPackage pkg, EffectNode node, @Nullable Path baseDir, List<String> warnings
    ) {
        RendererCommon rc = node.rendererCommon();
        Map<String, Object> mat = new LinkedHashMap<>();

        String resolvedTexId = null;
        if (rc.colorTextureIndex() >= 0 && rc.colorTextureIndex() < pkg.colorTextures().size()) {
            String rel = pkg.colorTextures().get(rc.colorTextureIndex());
            if (rel != null && !rel.isBlank()) {
                String norm = EffekseerBinaryReader.normalizeRelativePath("", rel);
                String safePath = EffekseerBinaryReader.toMinecraftSafePath(norm);
                resolvedTexId = "lumenfx:" + safePath;
                if (baseDir != null) {
                    Path candidate = baseDir.resolve(norm).normalize();
                    if (!Files.isRegularFile(candidate)) {
                        warnings.add("Effekseer texture path referenced (not present next to input): " + rel);
                    }
                }
            }
        }
        if (rc.materialType() == 128 && rc.materialIndex() >= 0 && rc.materialIndex() < pkg.materials().size()) {
            String matPath = pkg.materials().get(rc.materialIndex());
            if (baseDir != null) {
                Path candidate = baseDir.resolve(EffekseerBinaryReader.normalizeRelativePath("", matPath)).normalize();
                if (Files.isRegularFile(candidate)) {
                    try {
                        var info = EffekseerMaterialInspector.inspect(Files.readAllBytes(candidate));
                        if (info.hasRefraction()) mat.put("scene_color", true);
                        if (info.lit()) mat.put("lit", true);
                    } catch (IOException | RuntimeException failure) {
                        warnings.add("Cannot read material " + matPath + " (" + failure.getClass().getSimpleName() + ")");
                    }
                } else {
                    warnings.add("Effekseer material not found: " + matPath);
                }
            }
        }

        if (resolvedTexId != null) {
            mat.put("fragment_shader", "lumenfx:core/effect");
            Map<String, Object> tex = new LinkedHashMap<>();
            tex.put("Sampler0", resolvedTexId);
            mat.put("textures", tex);
        } else {
            mat.put("fragment_shader", "lumenfx:core/color");
        }

        AlphaBlend blend = rc.alphaBlend();
        switch (blend) {
            case OPACITY -> { mat.put("blend", "opaque"); mat.put("depth_write", rc.zWrite()); }
            case BLEND -> { mat.put("blend", "alpha"); mat.put("depth_write", rc.zWrite()); }
            case ADD -> { mat.put("blend", "additive"); mat.put("depth_write", false); }
            case SUB -> { mat.put("blend", "additive"); mat.put("blend_op", "reverse_subtract"); mat.put("depth_write", false); }
            case MUL -> { mat.put("blend", "modulate"); mat.put("depth_write", false); }
        }
        mat.put("depth_test", rc.zTest());
        mat.put("cull", node.model() != null && node.model().culling() != 2);
        if (node.softParticleDistance() > 0.001f) {
            mat.put("soft_particles", true);
            mat.put("soft_fade_distance", (double) (node.softParticleDistance() * pkg.magnification()));
        }
        if (rc.emissiveScaling() > 1.01f) {
            mat.put("hdr", true);
            mat.put("emissive_scale", (double) rc.emissiveScaling());
        }
        return mat;
    }

    private static Map<String, Object> buildEmitter(
            EffekseerPackage pkg, EffectNode node, String emitterName, String matKey,
            Vec3 worldOffset, double delaySec, List<String> warnings
    ) {
        float mag = pkg.magnification();
        CommonValues cv = node.commonValues();
        Map<String, Object> em = new LinkedHashMap<>();
        em.put("name", emitterName);

        String renderer = switch (node.type()) {
            case RIBBON, TRACK -> "ribbon";
            case MODEL, RING -> "mesh";
            default -> "sprite";
        };
        em.put("renderer", renderer);
        em.put("material", matKey);
        em.put("local_space", cv == null || cv.translationBindType() != 0);

        double lifeMin = cv != null ? Math.max(0.05, cv.lifeFrames().min() / EFFEKSEER_FPS) : 1.0;
        double lifeMax = cv != null ? Math.max(lifeMin, cv.lifeFrames().max() / EFFEKSEER_FPS) : 1.0;
        double genTimeSec = cv != null ? Math.max(1.0 / EFFEKSEER_FPS, cv.generationTimeFrames().mid() / EFFEKSEER_FPS) : 0.1;
        int maxGen = cv != null ? Math.max(1, cv.maxGeneration()) : 1;
        boolean loop = cv != null && cv.infiniteGeneration();
        double rate = loop ? Math.min(200.0, 1.0 / genTimeSec) : (maxGen > 1 ? Math.min(200.0, 1.0 / genTimeSec) : 0.0);
        double duration = Math.max(0.2, loop ? Math.max(2.0, lifeMax) : (delaySec + Math.max(lifeMax, maxGen * genTimeSec)));

        em.put("duration", duration);
        em.put("loop", loop);
        em.put("max_particles", Math.max(4, Math.min(2048, maxGen * 2)));
        em.put("rate", rate);
        if (Math.abs(lifeMin - lifeMax) < 1e-4) {
            em.put("lifetime", lifeMin);
        } else {
            Map<String, Object> range = new LinkedHashMap<>();
            range.put("min", lifeMin);
            range.put("max", lifeMax);
            em.put("lifetime", range);
        }
        if (!loop && maxGen == 1) {
            Map<String, Object> burst = new LinkedHashMap<>();
            burst.put("time", delaySec);
            burst.put("min", 1);
            burst.put("max", 1);
            burst.put("cycles", 1);
            burst.put("interval", duration);
            burst.put("probability", 1.0);
            em.put("bursts", List.of(burst));
        }

        ScalingParam sc = node.scaling();
        Vec3 baseScale = midVec3(sc.scaleMin(), sc.scaleMax());
        double width = Math.max(0.05, Math.abs(baseScale.x()) * mag);
        double height = Math.max(0.05, Math.abs(baseScale.y()) * mag);
        if (node.sprite() != null) {
            SpriteData sp = node.sprite();
            width = Math.max(0.05, sp.width() * Math.abs(baseScale.x()) * mag);
            height = Math.max(0.05, sp.height() * Math.abs(baseScale.y()) * mag);
        } else if (node.ribbon() != null) {
            width = Math.max(0.05, Math.abs(node.ribbon().rightPos() - node.ribbon().leftPos()) * Math.abs(baseScale.x()) * mag);
            height = width;
        }
        em.put("width", width);
        em.put("height", height);

        TranslationParam tr = node.translation();
        Vec3 vel = midVec3(tr.velocityMin(), tr.velocityMax()).scale(mag * (float) EFFEKSEER_FPS);
        double speed = Math.sqrt(vel.x() * vel.x() + vel.y() * vel.y() + vel.z() * vel.z());
        em.put("start_speed", speed);
        if (speed > 1e-4) {
            em.put("start_direction", List.of(vel.x() / speed, vel.y() / speed, vel.z() / speed));
        }

        Vec3 acc = midVec3(tr.accelerationMin(), tr.accelerationMax()).scale(mag * (float) (EFFEKSEER_FPS * EFFEKSEER_FPS));
        for (ForceFieldParam ff : node.forceFields()) {
            if (ff.type() == 6) {
                acc = acc.add(ff.gravity().scale(mag * (float) (EFFEKSEER_FPS * EFFEKSEER_FPS)));
            }
        }
        if (Math.abs(acc.x()) + Math.abs(acc.y()) + Math.abs(acc.z()) > 1e-4) {
            em.put("acceleration", vec3(acc));
        }

        ColorCurveParam color = node.sprite() != null ? node.sprite().allColor()
                : (node.ribbon() != null ? node.ribbon().allColor()
                : (node.ring() != null ? node.ring().centerColor()
                : (node.model() != null ? node.model().allColor()
                : (node.track() != null ? node.track().centerColor() : ColorCurveParam.WHITE))));
        em.put("color", buildColor(color, node.rendererCommon()));

        UvAnimation uv = node.rendererCommon().uv();
        if (uv.type() == 2 && (uv.countX() > 1 || uv.countY() > 1)) {
            em.put("atlas_columns", uv.countX());
            em.put("atlas_rows", uv.countY());
        }

        SpawnShape shape = node.spawnShape();
        Map<String, Object> shapeObj = new LinkedHashMap<>();
        if (shape.type() == 1) {
            shapeObj.put("type", "sphere");
            double rad = Math.max(0.01, 0.5 * (shape.radiusMin() + shape.radiusMax()) * mag);
            shapeObj.put("size", List.of(rad, rad, rad));
        } else if (shape.type() == 3) {
            shapeObj.put("type", "circle");
            double rad = Math.max(0.01, 0.5 * (shape.radiusMin() + shape.radiusMax()) * mag);
            shapeObj.put("size", List.of(rad, rad, rad));
        } else {
            shapeObj.put("type", "point");
            shapeObj.put("size", List.of(0.0, 0.0, 0.0));
        }
        Map<String, Object> unity = new LinkedHashMap<>();
        unity.put("position", vec3(worldOffset));
        unity.put("rotation", List.of(0.0, 0.0, 0.0, 1.0));
        shapeObj.put("unity", unity);
        em.put("shape", shapeObj);

        if (node.renderingPriority() != 0) {
            em.put("sort_order", node.renderingPriority());
        }
        return em;
    }

    private static Object buildColor(ColorCurveParam color, RendererCommon rc) {
        if (!color.stops().isEmpty()) {
            List<Object> stops = new ArrayList<>();
            for (var s : color.stops()) {
                Map<String, Object> stop = new LinkedHashMap<>();
                stop.put("time", (double) s.time());
                stop.put("color", List.of((double) s.r(), (double) s.g(), (double) s.b(), (double) s.a()));
                stops.add(stop);
            }
            Map<String, Object> grad = new LinkedHashMap<>();
            grad.put("stops", stops);
            return grad;
        }
        ColorRgba s = color.startColor();
        ColorRgba e = color.hasEndColor() ? color.endColor() : s;
        if (color.hasEndColor() || rc.fadeInEnabled() || rc.fadeOutEnabled()) {
            List<Object> stops = new ArrayList<>();
            stops.add(colorStop(0.0, s.rf(), s.gf(), s.bf(), rc.fadeInEnabled() ? 0.0 : s.af()));
            if (rc.fadeInEnabled()) stops.add(colorStop(0.15, s.rf(), s.gf(), s.bf(), s.af()));
            if (rc.fadeOutEnabled()) stops.add(colorStop(0.85, e.rf(), e.gf(), e.bf(), e.af()));
            stops.add(colorStop(1.0, e.rf(), e.gf(), e.bf(), rc.fadeOutEnabled() ? 0.0 : e.af()));
            Map<String, Object> grad = new LinkedHashMap<>();
            grad.put("stops", stops);
            return grad;
        }
        return List.of((double) s.rf(), (double) s.gf(), (double) s.bf(), (double) s.af());
    }

    private static Map<String, Object> colorStop(double t, double r, double g, double b, double a) {
        Map<String, Object> stop = new LinkedHashMap<>();
        stop.put("time", t);
        stop.put("color", List.of(r, g, b, a));
        return stop;
    }

    private static Vec3 midVec3(Vec3 a, Vec3 b) {
        return new Vec3(0.5f * (a.x() + b.x()), 0.5f * (a.y() + b.y()), 0.5f * (a.z() + b.z()));
    }

    private static List<Object> vec3(Vec3 v) {
        return List.of((double) v.x(), (double) v.y(), (double) v.z());
    }

    private static String sanitizeIdSegment(String s) {
        StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = Character.toLowerCase(s.charAt(i));
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '/') {
                out.append(c);
            } else {
                out.append('_');
            }
        }
        return out.isEmpty() ? "effekseer" : out.toString();
    }

    @SuppressWarnings("unchecked")
    private static void writeJson(@Nullable Object value, StringBuilder sb, int indent) {
        if (value == null) {
            sb.append("null");
        } else if (value instanceof Boolean b) {
            sb.append(b ? "true" : "false");
        } else if (value instanceof Integer i) {
            sb.append(i);
        } else if (value instanceof Number n) {
            double d = n.doubleValue();
            if (!Double.isFinite(d)) {
                sb.append("0.0");
            } else if (d == Math.rint(d) && Math.abs(d) < 1e12) {
                sb.append(String.format(Locale.ROOT, "%.1f", d));
            } else {
                sb.append(Double.toString(d));
            }
        } else if (value instanceof String s) {
            writeEscapedString(s, sb);
        } else if (value instanceof List<?> list) {
            if (list.isEmpty()) {
                sb.append("[]");
                return;
            }
            boolean inlineNumbers = list.size() <= 4 && list.stream().allMatch(x -> x instanceof Number);
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(inlineNumbers ? ", " : ",");
                if (!inlineNumbers) {
                    sb.append('\n');
                    indent(sb, indent + 2);
                }
                writeJson(list.get(i), sb, indent + 2);
            }
            if (!inlineNumbers) {
                sb.append('\n');
                indent(sb, indent);
            }
            sb.append(']');
        } else if (value instanceof Map<?, ?> map) {
            if (map.isEmpty()) {
                sb.append("{}");
                return;
            }
            sb.append('{');
            int i = 0;
            for (var entry : ((Map<String, Object>) map).entrySet()) {
                if (i++ > 0) sb.append(',');
                sb.append('\n');
                indent(sb, indent + 2);
                writeEscapedString(entry.getKey(), sb);
                sb.append(": ");
                writeJson(entry.getValue(), sb, indent + 2);
            }
            sb.append('\n');
            indent(sb, indent);
            sb.append('}');
        } else {
            writeEscapedString(value.toString(), sb);
        }
    }

    private static void indent(StringBuilder sb, int spaces) {
        for (int i = 0; i < spaces; i++) sb.append(' ');
    }

    private static void writeEscapedString(String s, StringBuilder sb) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
