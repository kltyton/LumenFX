package com.kltyton.lumenfx.effect.asset.fx;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.FxBurst;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.FxColor;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.FxColorStop;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.FxCurveKey;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.FxMaterial;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.FxNode;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.FxScalar;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.FxScene;
import com.kltyton.lumenfx.effect.asset.fx.FxNbtArchive.NodeKind;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;

/**
 * Clean-room compiler translating parsed {@code .fx} NBT archives ({@link FxScene}) into
 * standard LumenFX {@code format_version = 1} effect JSON for native execution on {@code VfxEngine}.
 */
public final class FxEffectMapper {
    public record MappedEffect(JsonObject effectJson, List<String> warnings, int mappedEmitterCount) { }

    private FxEffectMapper() { }

    public static MappedEffect mapStream(InputStream in, String effectPath) throws IOException {
        return map(FxNbtArchive.readStream(in, effectPath), effectPath);
    }

    public static MappedEffect mapCompound(CompoundTag root, String effectPath) {
        return map(FxNbtArchive.parse(root, effectPath), effectPath);
    }

    public static MappedEffect map(FxScene scene, String effectPath) {
        List<String> warnings = new ArrayList<>(scene.warnings());
        JsonObject root = new JsonObject();
        root.addProperty("format_version", 1);

        JsonObject materials = new JsonObject();
        JsonArray emitters = new JsonArray();
        int[] ordinal = { 0 };

        for (FxNode node : scene.nodes()) {
            emitNode(node, 0.0, 0.0, 0.0, 0.0, materials, emitters, warnings, ordinal);
        }

        if (emitters.isEmpty()) {
            warnings.add("Archive " + effectPath + " contained no active visual emitters; synthesized empty placeholder");
            JsonObject fallbackMat = new JsonObject();
            fallbackMat.addProperty("blend", "alpha");
            materials.add("fx_default", fallbackMat);

            JsonObject fallback = new JsonObject();
            fallback.addProperty("name", sanitize(effectPath));
            fallback.addProperty("renderer", "sprite");
            fallback.addProperty("material", "fx_default");
            fallback.addProperty("duration", 1.0);
            fallback.addProperty("loop", false);
            fallback.addProperty("rate", 0.0);
            fallback.addProperty("lifetime", 1.0);
            emitters.add(fallback);
        }

        root.add("materials", materials);
        root.add("emitters", emitters);
        return new MappedEffect(root, List.copyOf(warnings), emitters.size());
    }

    private static void emitNode(FxNode node, double parentDelay,
                                 double offX, double offY, double offZ,
                                 JsonObject materials, JsonArray emitters,
                                 List<String> warnings, int[] ordinal) {
        if (!node.enabled()) return;
        double totalDelay = parentDelay + node.delaySec();
        double wx = offX + node.offsetX();
        double wy = offY + node.offsetY();
        double wz = offZ + node.offsetZ();

        if (node.kind() != NodeKind.GROUP) {
            int idx = ordinal[0]++;
            String matKey = "fx_mat_" + idx;
            JsonObject emitter = new JsonObject();
            emitter.addProperty("name", node.name().isBlank() ? "fx_emitter_" + idx : node.name());
            emitter.addProperty("local_space", node.localSpace());
            emitter.addProperty("delay", totalDelay);
            emitter.addProperty("duration", Math.max(0.05, node.durationSec()));
            emitter.addProperty("loop", node.looping());
            emitter.addProperty("max_particles", node.maxParticles());

            if (node.kind() == NodeKind.LIGHT) {
                emitter.addProperty("renderer", "light");
                emitter.addProperty("integrator", "niagara");
                JsonObject light = new JsonObject();
                light.addProperty("radius", node.lightRadius());
                light.addProperty("intensity", node.lightIntensity());
                emitter.add("light", light);
                emitter.add("rate", encodeScalar(FxScalar.of(1.0)));
                emitter.add("lifetime", encodeScalar(node.lifetimeSec()));
                emitter.add("start_color", encodeColor(node.startColor()));
                emitter.add("color", encodeColor(node.colorOverLife()));
            } else {
                materials.add(matKey, encodeMaterial(node.material()));
                emitter.addProperty("material", matKey);
                emitter.addProperty("renderer", switch (node.kind()) {
                    case TRAIL -> "ribbon";
                    case BEAM -> "beam";
                    default -> "sprite";
                });
                emitter.add("rate", encodeScalar(node.ratePerSec()));
                if (node.distanceSpacing() > 0.0) {
                    emitter.addProperty("distance_spacing", node.distanceSpacing());
                }
                if (!node.bursts().isEmpty()) {
                    JsonArray bursts = new JsonArray();
                    for (FxBurst b : node.bursts()) {
                        JsonObject bo = new JsonObject();
                        bo.addProperty("time", b.timeSec());
                        bo.addProperty("min", b.minCount());
                        bo.addProperty("max", b.maxCount());
                        bo.addProperty("cycles", b.cycles());
                        bo.addProperty("interval", b.intervalSec());
                        bo.addProperty("probability", b.probability());
                        bursts.add(bo);
                    }
                    emitter.add("bursts", bursts);
                }
                emitter.add("lifetime", encodeScalar(node.lifetimeSec()));
                emitter.add("start_speed", encodeScalar(node.startSpeed()));
                emitter.add("width", encodeScalar(node.startSize()));
                emitter.add("height", encodeScalar(node.startSize()));
                emitter.add("rotation", encodeScalar(node.startRotationRad()));
                emitter.add("start_color", encodeColor(node.startColor()));
                emitter.add("size_over_life", encodeScalar(node.sizeOverLife()));
                emitter.add("color", encodeColor(node.colorOverLife()));

                if (Math.abs(node.gravity()) > 1e-6) {
                    emitter.add("acceleration", vec3(0.0, -node.gravity(), 0.0));
                }
                if (node.velocityOverLife() != null) {
                    emitter.add("velocity_over_life", encodeVec3Scalars(node.velocityOverLife()));
                }
                if (node.forceOverLife() != null) {
                    emitter.add("force_over_life", encodeVec3Scalars(node.forceOverLife()));
                }
                if (node.atlasCols() > 1 || node.atlasRows() > 1) {
                    emitter.addProperty("atlas_columns", node.atlasCols());
                    emitter.addProperty("atlas_rows", node.atlasRows());
                }
                if (node.noise().strengthX() != 0.0 || node.noise().strengthY() != 0.0 || node.noise().strengthZ() != 0.0) {
                    JsonObject noise = new JsonObject();
                    noise.add("strength", vec3(node.noise().strengthX(), node.noise().strengthY(), node.noise().strengthZ()));
                    noise.addProperty("frequency", node.noise().frequency());
                    emitter.add("noise", noise);
                }
                emitter.add("shape", encodeShape(node.shape(), wx, wy, wz));
            }
            emitters.add(emitter);
        }

        for (FxNode child : node.children()) {
            emitNode(child, totalDelay, wx, wy, wz, materials, emitters, warnings, ordinal);
        }
    }

    private static JsonObject encodeMaterial(FxMaterial mat) {
        JsonObject out = new JsonObject();
        out.addProperty("blend", mat.blend());
        if (mat.hdr()) out.addProperty("hdr", true);
        if (mat.softParticles()) {
            out.addProperty("soft_particles", true);
            out.addProperty("soft_fade_distance", mat.softFadeDistance());
        }
        if (mat.depthWrite()) out.addProperty("depth_write", true);
        if (mat.cull()) out.addProperty("cull", true);
        if (mat.textureId() != null) {
            String normalized = normalizeTextureId(mat.textureId());
            if (normalized != null) {
                JsonObject textures = new JsonObject();
                textures.addProperty("Sampler0", normalized);
                out.add("textures", textures);
            }
        }
        return out;
    }

    private static JsonObject encodeShape(FxNbtArchive.FxShape shape, double offX, double offY, double offZ) {
        JsonObject out = new JsonObject();
        out.addProperty("type", shape.type());
        if (shape.sx() != 0.0 || shape.sy() != 0.0 || shape.sz() != 0.0) {
            out.add("size", vec3(shape.sx(), shape.sy(), shape.sz()));
        }
        if (shape.angleRad() != 0.0) {
            out.addProperty("angle", shape.angleRad());
        }
        if (shape.surface()) {
            out.addProperty("surface", true);
        }
        if (offX != 0.0 || offY != 0.0 || offZ != 0.0) {
            JsonObject unity = new JsonObject();
            unity.add("position", vec3(offX, offY, offZ));
            JsonArray rot = new JsonArray();
            rot.add(0.0); rot.add(0.0); rot.add(0.0); rot.add(1.0);
            unity.add("rotation", rot);
            out.add("unity", unity);
        }
        return out;
    }

    private static JsonElement encodeScalar(FxScalar scalar) {
        if (scalar.curve() != null && !scalar.curve().isEmpty()) {
            JsonObject obj = new JsonObject();
            JsonArray keys = new JsonArray();
            for (FxCurveKey k : scalar.curve()) {
                JsonObject ko = new JsonObject();
                ko.addProperty("time", k.time());
                ko.addProperty("value", k.value());
                ko.addProperty("interpolation", "linear");
                keys.add(ko);
            }
            obj.add("keys", keys);
            return obj;
        }
        if (scalar.rangeMax() != null && Math.abs(scalar.rangeMax() - scalar.constant()) > 1e-9) {
            JsonObject range = new JsonObject();
            range.addProperty("min", scalar.constant());
            range.addProperty("max", scalar.rangeMax());
            return range;
        }
        return new JsonPrimitive(scalar.constant());
    }

    private static JsonArray encodeVec3Scalars(FxScalar[] scalars) {
        JsonArray arr = new JsonArray();
        for (int i = 0; i < 3; i++) {
            arr.add(encodeScalar(i < scalars.length && scalars[i] != null ? scalars[i] : FxScalar.of(0.0)));
        }
        return arr;
    }

    private static JsonElement encodeColor(FxColor color) {
        if (color.stops() != null && !color.stops().isEmpty()) {
            JsonObject obj = new JsonObject();
            JsonArray stops = new JsonArray();
            for (FxColorStop s : color.stops()) {
                JsonObject so = new JsonObject();
                so.addProperty("time", s.time());
                JsonArray rgba = new JsonArray();
                rgba.add(s.r());
                rgba.add(s.g());
                rgba.add(s.b());
                rgba.add(s.a());
                so.add("color", rgba);
                stops.add(so);
            }
            obj.add("stops", stops);
            return obj;
        }
        JsonArray rgba = new JsonArray();
        rgba.add(color.r());
        rgba.add(color.g());
        rgba.add(color.b());
        rgba.add(color.a());
        return rgba;
    }

    private static JsonArray vec3(double x, double y, double z) {
        JsonArray arr = new JsonArray();
        arr.add(x);
        arr.add(y);
        arr.add(z);
        return arr;
    }

    private static String normalizeTextureId(String raw) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        if (Identifier.tryParse(trimmed) != null) return trimmed;
        String lower = trimmed.toLowerCase(Locale.ROOT).replace('\\', '/');
        if (Identifier.tryParse(lower) != null) return lower;
        return null;
    }

    private static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) return "fx_effect";
        return raw.replaceAll("[^a-zA-Z0-9_\\-]", "_");
    }
}
