package com.kltyton.lumenfx.effect.asset;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.kltyton.lumenfx.effect.GpuPhysics;
import com.kltyton.lumenfx.effect.GpuDynamics;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import net.minecraft.world.phys.Vec3;

final class GpuPhysicsJson {
    private static final Set<String> FIELDS = Set.of("solver", "radius", "range", "strength", "damping",
            "cohesion", "alignment", "max_speed", "restitution", "friction", "iterations", "neighbors",
            "columns", "compliance", "world_radius", "attraction", "vortex", "wind", "rest_density", "entity_collisions",
            "environment", "wave_drive", "on_event", "vapor", "bend", "volume", "pin_end", "self_collision",
            "resolution", "spacing", "iso", "extinction", "anisotropy", "phase_fraction", "density_ratio", "tension", "buoyancy",
            "interaction_group", "inlet_phase", "tear_ratio", "phases", "ambient_temperature", "heat_exchange", "vorticity",
            "lights", "shadow_steps", "scatter_steps", "surface_steps", "open_faces", "scatter_orders", "orient_grid", "cloth_surface", "external_feed", "history", "edge_sensitivity");

    static GpuPhysics read(JsonObject emitter) {
        try {
            JsonObject p = emitter.getAsJsonObject("gpu_physics");
            if (!p.has("solver")) throw new JsonParseException("missing solver");
            for (var entry : p.entrySet()) {
                String key = entry.getKey();
                if (!FIELDS.contains(key)) throw new JsonParseException("unknown field " + key);
                if (key.equals("vapor") || key.equals("on_event") || key.equals("phases") || key.equals("lights")) continue;
                if (key.equals("wind")) {
                    var wind = entry.getValue().getAsJsonArray();
                    if (wind.size() != 3) throw new JsonParseException("wind needs 3 numbers");
                    for (var v : wind) if (!v.getAsJsonPrimitive().isNumber()) throw new JsonParseException("invalid wind");
                } else if (key.equals("cloth_surface") || key.equals("external_feed") || key.equals("orient_grid") || key.equals("entity_collisions") || key.equals("pin_end") || key.equals("self_collision")) {
                    if (!entry.getValue().getAsJsonPrimitive().isBoolean()) throw new JsonParseException("expected boolean for " + key);
                } else if (!key.equals("solver") && !entry.getValue().getAsJsonPrimitive().isNumber()) {
                    throw new JsonParseException("expected number for " + key);
                }
            }
            float r = number(p, "radius", 0.08f);
            return new GpuPhysics(GpuPhysics.Solver.valueOf(p.get("solver").getAsString().toUpperCase(Locale.ROOT)),
                    r, number(p, "range", Math.max(0.4f, r * 2)), number(p, "strength", 2),
                    number(p, "damping", 0.2f), number(p, "cohesion", 0.5f), number(p, "alignment", 0.5f),
                    number(p, "max_speed", 8), number(p, "restitution", 0.35f), number(p, "friction", 0.15f),
                    integer(p, "iterations", 2), integer(p, "neighbors", 24), integer(p, "columns", 8),
                    number(p, "compliance", 0.0001f), integer(p, "world_radius", 0), number(p, "attraction", 0),
                    number(p, "vortex", 0), EffectJsonFields.vector(p, "wind", Vec3.ZERO), number(p, "rest_density", 3),
                    p.has("entity_collisions") && p.get("entity_collisions").getAsBoolean(),
                    number(p, "environment", 0), number(p, "wave_drive", 0), p.has("on_event") ? event(p.getAsJsonObject("on_event")) : null,
                    new GpuPhysics.Lattice(number(p, "bend", 0), number(p, "volume", 0),
                            p.has("pin_end") && p.get("pin_end").getAsBoolean(),
                            p.has("self_collision") && p.get("self_collision").getAsBoolean()),
                    new GpuPhysics.Medium(integer(p, "resolution", 0), number(p, "spacing", 0.1f),
                            number(p, "iso", 0.35f), number(p, "extinction", 3), number(p, "anisotropy", 0.2f),
                            number(p, "phase_fraction", 0), number(p, "density_ratio", 1),
                            number(p, "tension", 0), number(p, "buoyancy", 0)), dynamics(p));
        } catch (RuntimeException ex) {
            throw new JsonParseException(emitter.get("name") + ".gpu_physics: " + ex.getMessage(), ex);
        }
    }

    private static final Set<String> PHASE = Set.of("fraction", "density", "viscosity", "tension", "temperature",
            "conductivity", "heat_capacity", "heat_above", "heat_to", "cool_below", "cool_to", "latent_heat", "tint");
    private static final Set<String> LIGHT = Set.of("position", "radius", "color", "intensity");

    private static void fields(JsonObject obj, Set<String> allowed) {
        for (var e : obj.entrySet()) {
            String k = e.getKey();
            if (!allowed.contains(k)) throw new JsonParseException("unknown medium property " + k);
            if (k.equals("tint") || k.equals("color") || k.equals("position")) {
                var a = e.getValue().getAsJsonArray();
                if (a.size() != 3) throw new JsonParseException(k + " needs 3 components");
                for (var v : a) if (!v.getAsJsonPrimitive().isNumber()) throw new JsonParseException("invalid " + k);
            } else if (!e.getValue().getAsJsonPrimitive().isNumber()) throw new JsonParseException("invalid " + k);
        }
    }

    private static GpuDynamics dynamics(JsonObject p) {
        var phases = new ArrayList<GpuDynamics.Phase>();
        var lights = new ArrayList<GpuDynamics.Light>();
        if (p.has("phases")) {
            var list = p.getAsJsonArray("phases");
            if (list.size() < 1 || list.size() > 16) throw new JsonParseException("expected 1..16 phases");
            for (var element : list) {
                var a = element.getAsJsonObject();
                fields(a, PHASE);
                if (!a.has("fraction") || a.has("heat_above") != a.has("heat_to")
                        || a.has("cool_below") != a.has("cool_to"))
                    throw new JsonParseException("missing fraction or incomplete phase transition");
                if (a.has("heat_to") && integer(a, "heat_to", -1) < 0
                        || a.has("cool_to") && integer(a, "cool_to", -1) < 0)
                    throw new JsonParseException("phase transition targets must be non-negative");
                phases.add(new GpuDynamics.Phase(number(a, "fraction", 0), number(a, "density", 1),
                        number(a, "viscosity", .5f), number(a, "tension", 0), number(a, "temperature", 20),
                        number(a, "conductivity", 0), number(a, "heat_capacity", 1), number(a, "heat_above", 10000),
                        integer(a, "heat_to", -1), number(a, "cool_below", -273), integer(a, "cool_to", -1),
                        number(a, "latent_heat", 0), EffectJsonFields.vector(a, "tint", new Vec3(1, 1, 1))));
            }
        }
        if (p.has("lights")) {
            var list = p.getAsJsonArray("lights");
            if (list.size() > 4) throw new JsonParseException("expected at most 4 lights");
            for (var element : list) {
                var a = element.getAsJsonObject();
                fields(a, LIGHT);
                if (!a.has("position")) throw new JsonParseException("light needs position");
                lights.add(new GpuDynamics.Light(EffectJsonFields.vector(a, "position", Vec3.ZERO),
                        number(a, "radius", 0), EffectJsonFields.vector(a, "color", new Vec3(1, 1, 1)),
                        number(a, "intensity", 1)));
            }
        }
        return new GpuDynamics(integer(p, "interaction_group", 0), integer(p, "inlet_phase", -1), number(p, "tear_ratio", 0), phases,
                number(p, "ambient_temperature", 20), number(p, "heat_exchange", 0), number(p, "vorticity", 0),
                lights, integer(p, "shadow_steps", 5), number(p, "history", 0), number(p, "edge_sensitivity", 0),
                integer(p, "scatter_steps", 0), integer(p, "surface_steps", 0),
                integer(p, "open_faces", 0), integer(p, "scatter_orders", 1),
                p.has("orient_grid") && p.get("orient_grid").getAsBoolean(),
                p.has("vapor") ? vapor(p.getAsJsonObject("vapor")) : null,
                p.has("cloth_surface") && p.get("cloth_surface").getAsBoolean(),
                p.has("external_feed") && p.get("external_feed").getAsBoolean());
    }

    private static GpuDynamics.Vapor vapor(JsonObject v) {
        if (!v.has("target") || !v.getAsJsonPrimitive("target").isString())
            throw new JsonParseException("vapor needs target");
        for (var e : v.entrySet()) {
            if (e.getKey().equals("target")) continue;
            if (e.getKey().equals("condense") && e.getValue().isJsonObject()) continue;
            if (!(e.getKey().equals("phase") || e.getKey().equals("density"))
                    || !e.getValue().getAsJsonPrimitive().isNumber())
                throw new JsonParseException("unexpected vapor field or type: " + e.getKey());
        }
        return new GpuDynamics.Vapor(v.get("target").getAsString(), integer(v, "phase", -1),
                number(v, "density", .1f), v.has("condense") ? condensation(v.getAsJsonObject("condense")) : null);
    }

    private static GpuDynamics.Condensation condensation(JsonObject c) {
        for (var e : c.entrySet()) {
            if (!(e.getKey().equals("phase") || e.getKey().equals("below") || e.getKey().equals("reserve"))
                    || !e.getValue().isJsonPrimitive() || !e.getValue().getAsJsonPrimitive().isNumber())
                throw new JsonParseException("unexpected condense field or type: " + e.getKey());
        }
        return new GpuDynamics.Condensation(integer(c, "phase", -1), number(c, "below", -1),
                number(c, "reserve", 0));
    }

    private static GpuPhysics.EventInput event(JsonObject event) {
        for (var e : event.entrySet()) {
            var v = e.getValue().getAsJsonPrimitive();
            boolean valid = switch (e.getKey()) {
                case "source", "type" -> v.isString();
                case "external" -> v.isBoolean();
                case "min_speed", "limit", "inherit_velocity" -> v.isNumber();
                default -> false;
            };
            if (!valid) throw new JsonParseException("unexpected on_event field or type: " + e.getKey());
        }
        if (!event.has("source") || !event.has("type")) throw new JsonParseException("on_event needs source and type");
        return new GpuPhysics.EventInput(event.get("source").getAsString(),
                GpuPhysics.Trigger.valueOf(event.get("type").getAsString().toUpperCase(Locale.ROOT)),
                integer(event, "limit", 64), number(event, "inherit_velocity", 0), number(event, "min_speed", 0),
                event.has("external") && event.get("external").getAsBoolean());
    }

    private static float number(JsonObject p, String key, float fallback) {
        return p.has(key) ? p.get(key).getAsFloat() : fallback;
    }

    private static int integer(JsonObject p, String key, int fallback) {
        if (!p.has(key)) return fallback;
        double v = p.get(key).getAsDouble();
        if (v != (int) v) throw new JsonParseException(key + " must be an integer");
        return (int) v;
    }
}
