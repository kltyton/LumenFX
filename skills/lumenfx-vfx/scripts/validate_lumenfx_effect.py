#!/usr/bin/env python3
"""
Deterministic LumenFX Effect JSON, GLSL Shader & Performance Budget Validator (Zero Dependencies).

Checks native LumenFX JSON v1/v2 and selected cross-backend constraints.
EffectJson and EffectEmitterJson are the authoritative shared runtime parsers.

Also checks referenced custom .fsh shaders & textures (when --assets-root is supplied)
and enforces VFX visual-contrast & multi-instance performance budgets.
"""

from __future__ import annotations

import argparse
import json
import math
import re
import sys
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import Any

VALID_BLENDS = {
    "add",
    "additive",
    "soft_additive",
    "alpha",
    "premultiplied",
    "opaque",
    "holdout",
    "modulate",
    "colored_transmittance",
}
VALID_BLEND_OPS = {"add", "subtract", "reverse_subtract", "min", "max"}
VALID_DEPTH_COMPARES = {
    "disabled",
    "never",
    "less",
    "equal",
    "less_equal",
    "greater",
    "not_equal",
    "greater_equal",
    "always",
}
VALID_TRANSLUCENCY_PASSES = {"before_dof", "after_dof", "after_motion_blur"}
VALID_RENDERERS = {
    "sprite",
    "ribbon",
    "beam",
    "mesh",
    "light",
    "decal",
    "volume",
    "splat",
    "component",
    "simulation",
}
RENDERERS_USING_MATERIAL = {"sprite", "ribbon", "beam", "mesh", "decal", "volume"}
VALID_SHAPES = {
    "point",
    "box",
    "sphere",
    "cylinder",
    "cone",
    "circle",
    "hemisphere",
    "edge",
    "box_edge",
    "donut",
    "mesh",
}
VALID_NOISE_MODES = {"displacement", "vector_field"}
VALID_INTEGRATORS = {"analytic", "niagara"}
VALID_UV_MODES = {"stretch", "distance"}
VALID_SORT_MODES = {"none", "distance", "view_depth", "custom_ascending", "custom_descending"}
VALID_INTERPOLATIONS = {"constant", "linear", "cubic"}
VALID_WRAPS = {"clamp", "loop", "ping_pong"}
VALID_RIBBON_SHAPES = {"Plane", "MultiPlane", "Tube", "Custom"}
VALID_RIBBON_FACINGS = {"Screen", "Custom", "CustomSideVector"}
VALID_RIBBON_DIRECTIONS = {"FrontToBack", "BackToFront"}
VALID_RIBBON_EDGES = {"Locked", "SmoothTransition"}

BUILTIN_SHADERS = {
    "lumenfx:core/effect",
    "lumenfx:core/color",
    "lumenfx:core/effect_premultiplied",
    "lumenfx:core/color_premultiplied",
    "lumenfx:core/unity_particle",
    "lumenfx:scene/surface/opaque_particle_unlit",
}

TIERS = {
    "ambient": {"max_particles": 120, "max_emitters": 4, "max_lights": 0, "max_overdraw": 80.0},
    "combat": {"max_particles": 600, "max_emitters": 8, "max_lights": 1, "max_overdraw": 350.0},
    "boss": {"max_particles": 1200, "max_emitters": 16, "max_lights": 3, "max_overdraw": 700.0},
    "showcase": {"max_particles": 4000, "max_emitters": 32, "max_lights": 8, "max_overdraw": 2500.0},
}

ID_RE = re.compile(r"^[a-z0-9_.-]+:[a-z0-9_./-]+$")
SNIPPET_SYMBOLS_RE = re.compile(r"\b(vUv|vColor|vWorldPos|uTime|uTex|uTex1|uParams|lfx_soft_particle_alpha)\b")


@dataclass
class Finding:
    severity: str  # ERROR | WARN
    code: str
    location: str
    message: str


def _is_finite_number(value: Any) -> bool:
    return isinstance(value, (int, float)) and not isinstance(value, bool) and math.isfinite(float(value))


def _estimate_scalar_max(value: Any, default: float = 0.0) -> float:
    if _is_finite_number(value):
        return float(value)
    if isinstance(value, dict):
        if "min" in value or "max" in value:
            return max(_estimate_scalar_max(value.get("min"), default), _estimate_scalar_max(value.get("max"), default))
        if isinstance(value.get("keys"), list) and value["keys"]:
            vals = [float(k["value"]) for k in value["keys"] if isinstance(k, dict) and _is_finite_number(k.get("value"))]
            return max(vals) if vals else default
        if isinstance(value.get("lookup"), dict) and isinstance(value["lookup"].get("values"), list):
            vals = [float(v) for v in value["lookup"]["values"] if _is_finite_number(v)]
            return max(vals) if vals else default
        if isinstance(value.get("multiply"), list) and value["multiply"]:
            prod = 1.0
            for f in value["multiply"]:
                prod *= _estimate_scalar_max(f, 1.0)
            return prod
        if isinstance(value.get("add"), list) and value["add"]:
            return sum(_estimate_scalar_max(f, 0.0) for f in value["add"])
    return default


def _validate_curve(value: Any, loc: str, findings: list[Finding]) -> None:
    if _is_finite_number(value):
        return
    if not isinstance(value, dict):
        findings.append(Finding("ERROR", "INVALID_CURVE", loc, "Expected finite number or curve object."))
        return
    if "lookup" in value:
        lookup = value["lookup"]
        if not isinstance(lookup, dict):
            findings.append(Finding("ERROR", "INVALID_LOOKUP", loc, "'lookup' must be an object."))
            return
        for req in ("minimum_time", "inverse_time_range"):
            if not _is_finite_number(lookup.get(req)):
                findings.append(Finding("ERROR", "INVALID_LOOKUP", f"{loc}.lookup.{req}", f"Missing finite number '{req}'."))
        vals = lookup.get("values")
        if not isinstance(vals, list) or not vals or not all(_is_finite_number(v) for v in vals):
            findings.append(Finding("ERROR", "INVALID_LOOKUP", f"{loc}.lookup.values", "'values' must be a non-empty array of numbers."))
        return
    keys = value.get("keys")
    if not isinstance(keys, list) or not keys:
        findings.append(Finding("ERROR", "INVALID_CURVE_KEYS", loc, "Curve object must contain a non-empty 'keys' array (or 'lookup')."))
        return
    for wrap_key in ("pre_wrap", "post_wrap"):
        if wrap_key in value and str(value[wrap_key]).lower() not in VALID_WRAPS:
            findings.append(Finding("ERROR", "INVALID_WRAP_MODE", f"{loc}.{wrap_key}", f"Invalid wrap mode '{value[wrap_key]}'; expected one of {sorted(VALID_WRAPS)}."))
    for idx, k in enumerate(keys):
        kloc = f"{loc}.keys[{idx}]"
        if not isinstance(k, dict):
            findings.append(Finding("ERROR", "INVALID_CURVE_KEY", kloc, "Curve key must be an object."))
            continue
        if not _is_finite_number(k.get("time")) or not _is_finite_number(k.get("value")):
            findings.append(Finding("ERROR", "INVALID_CURVE_KEY", kloc, "Curve key requires finite numeric 'time' and 'value'."))
        if "interpolation" in k and str(k["interpolation"]).lower() not in VALID_INTERPOLATIONS:
            findings.append(Finding("ERROR", "INVALID_INTERPOLATION", f"{kloc}.interpolation", f"Invalid interpolation '{k['interpolation']}'; expected one of {sorted(VALID_INTERPOLATIONS)}."))


def _validate_scalar(value: Any, loc: str, findings: list[Finding]) -> None:
    if _is_finite_number(value):
        return
    if not isinstance(value, dict):
        findings.append(Finding("ERROR", "INVALID_SCALAR", loc, "Expected finite number or ScalarFunction object."))
        return
    if "multiply" in value or "add" in value:
        op = "add" if "add" in value else "multiply"
        factors = value.get(op)
        if not isinstance(factors, list) or not factors:
            findings.append(Finding("ERROR", "INVALID_SCALAR_EXPR", f"{loc}.{op}", f"'{op}' must be a non-empty array of ScalarFunctions."))
            return
        for idx, item in enumerate(factors):
            _validate_scalar(item, f"{loc}.{op}[{idx}]", findings)
        return
    if "min" in value:
        if "max" not in value:
            findings.append(Finding("ERROR", "INCOMPLETE_RANGE", loc, "Random range object has 'min' without 'max'."))
            return
        _validate_curve(value["min"], f"{loc}.min", findings)
        _validate_curve(value["max"], f"{loc}.max", findings)
        return
    _validate_curve(value, loc, findings)


def _validate_vec3(value: Any, loc: str, findings: list[Finding]) -> None:
    if not isinstance(value, list) or len(value) != 3 or not all(_is_finite_number(v) for v in value):
        findings.append(Finding("ERROR", "INVALID_VEC3", loc, "Expected 3-element numeric vector [x, y, z]."))


def _validate_color(value: Any, loc: str, target: str, findings: list[Finding]) -> None:
    if isinstance(value, dict):
        if "stops" in value:
            stops = value["stops"]
            if not isinstance(stops, list):
                findings.append(Finding("ERROR", "INVALID_COLOR_STOPS", loc, "'stops' must be an array."))
                return
            if not stops:
                findings.append(Finding("WARN", "EMPTY_COLOR_STOPS", loc, "Empty gradient resolves to white."))
            for i, stop in enumerate(stops):
                rgb = stop.get("color") if isinstance(stop, dict) else None
                if not (isinstance(rgb, list) and len(rgb) in (3, 4) and all(map(_is_finite_number, rgb))
                        and _is_finite_number(stop.get("time", 0))):
                    findings.append(Finding("ERROR", "INVALID_COLOR_STOP", f"{loc}.stops[{i}]",
                                            "Expected a numeric time and finite RGB or RGBA stop."))
            return
        if "components" in value:
            value = value["components"]
        elif "random_time" in value:
            value = value["random_time"]
        else:
            findings.append(Finding("ERROR", "INVALID_COLOR", loc, "Expected 4-element [R, G, B, A] array (or object with 'components')."))
            return
    if not isinstance(value, list) or len(value) != 4:
        findings.append(Finding("ERROR", "INVALID_COLOR", loc, "Expected exactly 4 color components [R, G, B, A]."))
        return
    for idx, ch in enumerate(value):
        _validate_scalar(ch, f"{loc}[{idx}]", findings)


def _validate_shader_file(shader_id: str, ext: str, assets_root: Path, target: str, loc: str, findings: list[Finding]) -> None:
    if shader_id in BUILTIN_SHADERS:
        return
    ns, path = shader_id.split(":", 1)
    if ns == "lumenfx":
        return  # Built-in mod shader
    shader_path = assets_root / ns / "shaders" / f"{path}{ext}"
    if not shader_path.is_file():
        findings.append(Finding("ERROR", "MISSING_SHADER_FILE", loc, f"Shader '{shader_id}' not found at {shader_path}."))
        return
    if ext == ".fsh" and target in ("all", "26.2"):
        text = shader_path.read_text(encoding="utf-8", errors="replace").lstrip("\ufeff \t\r\n")
        if not text.startswith("#version"):
            findings.append(
                Finding(
                    "ERROR",
                    "SHADER_MISSING_VERSION",
                    loc,
                    f"Shader {shader_path.name} lacks a leading '#version 330' directive; headerless snippet shaders fail on Minecraft 26.2/26.3.",
                )
            )
        if SNIPPET_SYMBOLS_RE.search(text):
            findings.append(
                Finding(
                    "ERROR",
                    "SHADER_LEGACY_SNIPPET_SYMBOLS",
                    loc,
                    f"Shader {shader_path.name} uses opengl_direct snippet symbols (vUv/vColor/uTime/uTex/lfx_soft_particle_alpha) that do not exist on 26.2/26.3. Use effectUV, effectColor, EffectFrame, Sampler0 instead.",
                )
            )
        if "#moj_import <lumenfx:material_fog.glsl>" in text and re.search(r"^\s*in\s+vec3\s+effectPosition\s*;", text, flags=re.MULTILINE):
            findings.append(
                Finding(
                    "ERROR",
                    "DUPLICATE_EFFECT_POSITION",
                    loc,
                    f"Shader {shader_path.name} imports material_fog.glsl AND redeclares 'in vec3 effectPosition;' (already declared by material_fog.glsl).",
                )
            )


def _mesh_enum(obj: dict, key: str, allowed: tuple[str, ...], loc: str, findings: list[Finding]) -> None:
    # MeshRendererJson uppercases the field before MeshRendererSettings.*.valueOf.
    value = obj.get(key)
    if value is not None and (not isinstance(value, str) or value.lower() not in allowed):
        findings.append(Finding("ERROR", "INVALID_MESH_ENUM", f"{loc}.{key}",
                                f"Unknown {key} {value!r}. Expected one of {', '.join(allowed)}."))


def _validate_mesh_block(mesh: Any, loc: str, full_export: bool, findings: list[Finding]) -> None:
    if not isinstance(mesh, dict):
        findings.append(Finding("ERROR", "INVALID_MESH", loc, "'mesh' must be an object."))
        return
    entries = mesh.get("entries")
    if not isinstance(entries, list) or not entries:
        findings.append(Finding("ERROR", "INVALID_MESH_ENTRIES", f"{loc}.entries", "'mesh.entries' must be a non-empty array."))
        return
    _mesh_enum(mesh, "facing_mode", ("default", "velocity", "camera_position", "camera_plane"), loc, findings)
    _mesh_enum(mesh, "locked_axis_space", ("simulation", "world", "local"), loc, findings)
    _mesh_enum(mesh, "scene_transforms", ("legacy", "gpu_scene", "gpu_scene_compressed"), loc, findings)
    for req in ("facing_mode", "locked_axis_enabled", "locked_axis", "locked_axis_space", "bounds_scale", "frustum_culling", "cast_shadows"):
        if full_export and req not in mesh:
            findings.append(
                Finding(
                    "ERROR",
                    "INCOMPLETE_MESH_RENDERER_262",
                    f"{loc}.{req}",
                    f"Include '{req}' for a complete cross-version mesh export.",
                )
            )
    for idx, entry in enumerate(entries):
        eloc = f"{loc}.entries[{idx}]"
        if not isinstance(entry, dict):
            findings.append(Finding("ERROR", "INVALID_MESH_ENTRY", eloc, "Mesh entry must be an object."))
            continue
        _mesh_enum(entry, "pivot_space", ("mesh", "simulation", "world", "local"), eloc, findings)
        _mesh_enum(entry, "lod_mode", ("lod_level", "lod_bias", "by_component_bounds",
                                      "component_origin", "per_particle"), eloc, findings)
        for req in ("materials", "scale", "rotation", "pivot", "pivot_space", "lod_mode", "lod_level", "lod_bias", "lod_distance_factor", "use_lod_range", "lod_range_min", "lod_range_max"):
            if full_export and req not in entry:
                findings.append(
                    Finding(
                        "ERROR",
                        "INCOMPLETE_MESH_ENTRY_262",
                        f"{eloc}.{req}",
                        f"Include '{req}' for a complete cross-version mesh entry.",
                    )
                )
        for vector in ("scale", "pivot"):
            if vector in entry:
                _validate_vec3(entry[vector], f"{eloc}.{vector}", findings)
        if "rotation" in entry and (not isinstance(entry["rotation"], list) or len(entry["rotation"]) != 4
                                    or not all(map(_is_finite_number, entry["rotation"]))):
            findings.append(Finding("ERROR", "INVALID_MESH_ROTATION", f"{eloc}.rotation", "Mesh rotation must be a 4-element quaternion [x, y, z, w]."))


NIAGARA_OVERFLOW_CEILING = 1_000_000


def _lookup_niagara_effect_peaks(niagara_peaks: dict[str, Any] | None, source: str) -> dict[str, int]:
    if not niagara_peaks:
        return {}
    p = Path(source)
    for key in (source, p.name, p.stem):
        entry = niagara_peaks.get(key)
        if isinstance(entry, dict):
            return {str(k).lower(): int(v) for k, v in entry.items() if isinstance(v, (int, float)) and not isinstance(v, bool)}
    return {}


def _niagara_particle_budget(
    em: dict[str, Any], ne_meta: dict[str, Any], mp: int, measured: int | None,
) -> int | None:
    """Estimate one simulation, whether or not it has a renderer."""
    gpu_settings = (ne_meta.get("gpu_program") or {}).get("emitter_settings") if isinstance(ne_meta.get("gpu_program"), dict) else None
    alloc_mode = str(
        em.get("allocation_mode")
        or ne_meta.get("allocation_mode")
        or (gpu_settings.get("AllocationMode") if isinstance(gpu_settings, dict) else "")
        or "automatic_estimate"
    ).lower()
    fixed_count = ne_meta.get("fixed_particle_count")
    est_alloc = ne_meta.get("particle_allocation_estimate")
    if isinstance(gpu_settings, dict) and not fixed_count and not est_alloc:
        pre_alloc = gpu_settings.get("PreAllocationCount")
        if isinstance(pre_alloc, int) and pre_alloc > 0:
            if "fixed" in alloc_mode:
                fixed_count = pre_alloc
            elif "manual" in alloc_mode:
                est_alloc = pre_alloc

    if measured is not None:
        return measured
    elif isinstance(em.get("estimated_max_particles"), int) and not isinstance(em.get("estimated_max_particles"), bool) and em["estimated_max_particles"] >= 0:
        return em["estimated_max_particles"]
    elif isinstance(fixed_count, int) and fixed_count > 0:
        return fixed_count
    elif isinstance(est_alloc, int) and est_alloc > 0:
        return est_alloc
    elif mp < NIAGARA_OVERFLOW_CEILING:
        return mp
    else:
        # 1,000,000 is the Niagara runtime safety overflow ceiling for AutomaticEstimate emitters,
        # not an authored live particle budget; avoid counting it as 1,000,000 concurrent particles.
        return None


_PHYSICS = json.loads((Path(__file__).resolve().parents[1] / "references" /
                       "gpu-physics.schema.json").read_text(encoding="utf-8"))["properties"]


def _medium_rows(rows, rule):
    if not isinstance(rows, list) or not rule["minItems"] <= len(rows) <= rule["maxItems"]:
        return False
    item = rule["items"]
    props = item["properties"]
    for i, row in enumerate(rows):
        if not isinstance(row, dict) or row.keys() - props.keys() or set(item["required"]) - row.keys():
            return False
        for key, v in row.items():
            spec = props[key]
            if spec["type"] == "array":
                bounds = spec["items"]
                if not isinstance(v, list) or len(v) != 3 or not all(
                        _is_finite_number(x) and bounds["minimum"] <= x <= bounds["maximum"] for x in v):
                    return False
            elif (not _is_finite_number(v) or not spec["minimum"] <= v <= spec["maximum"]
                  or spec["type"] == "integer" and int(v) != v):
                return False
        if "position" in row:
            if not row.get("radius") and sum(v*v for v in row["position"]) < 1e-10:
                return False
        else:
            for k, deps in item["dependentRequired"].items():
                if k in row and set(deps) - row.keys():
                    return False
            for k in ("heat_to", "cool_to"):
                if k in row and (row[k] == i or row[k] >= len(rows)):
                    return False
            if "heat_to" in row and "cool_to" in row and row["cool_below"] >= row["heat_above"]:
                return False
    return "fraction" not in props or abs(sum(r["fraction"] for r in rows) - 1) <= 1e-5


def _validate_physics(em, mp, renderer, loc, findings):
    def error(key, message):
        findings.append(Finding("ERROR", "GPU_PHYSICS", f"{loc}.{key}", message))

    policy = str(em.get("simulation_policy", "auto")).lower()
    if policy not in ("auto", "gpu_required", "gpu_preferred", "cpu_compatible"):
        error("simulation_policy", "Unknown simulation policy")
    if "gpu_physics" not in em:
        return
    p = em["gpu_physics"]
    if not isinstance(p, dict):
        error("gpu_physics", "Expected a physics object")
        return
    solver = str(p.get("solver", "")).lower()
    if solver not in _PHYSICS["solver"]["enum"]:
        error("gpu_physics.solver", "Missing or unknown solver")
    for key, value in p.items():
        rule = _PHYSICS.get(key)
        if not rule:
            error("gpu_physics." + key, "Unknown physics field")
            continue
        if key == "solver":
            continue
        if key == "on_event":
            fields = rule["properties"]
            valid = (isinstance(value, dict) and not value.keys() - fields.keys()
                     and isinstance(value.get("source"), str) and bool(value["source"].strip())
                     and isinstance(value.get("external", False), bool)
                     and str(value.get("type", "")).lower() in fields["type"]["enum"])
            if valid:
                for field in ("limit", "inherit_velocity", "min_speed"):
                    spec = fields[field]
                    v = value.get(field, spec["default"])
                    valid = valid and (_is_finite_number(v) and spec["minimum"] <= v <= spec["maximum"]
                                       and (field != "limit" or int(v) == v))
            if solver != "ballistic" or renderer != "sprite" or em.get("local_space") or mp > 4096 or (
                    em.get("rate") or em.get("bursts") or em.get("distance_spacing") or em.get("rate_over_distance") is not None):
                error("gpu_physics.on_event", "Use a world-space ballistic sprite pool, <=4096 slots, no scheduled births")
        elif key == "vapor":
            valid = (isinstance(value, dict) and not value.keys() - rule["properties"].keys()
                     and solver == "liquid" and not em.get("local_space")
                     and isinstance(value.get("target"), str) and bool(value["target"].strip())
                     and type(value.get("phase")) is int and isinstance(p.get("phases"), list)
                     and 0 <= value["phase"] < len(p["phases"]) and _is_finite_number(value.get("density", .1))
                     and .001 <= value.get("density", .1) <= 4)
            if valid and "condense" in value:
                c = value["condense"]
                valid = (isinstance(c, dict) and not c.keys() - {"phase", "below", "reserve"}
                         and type(c.get("phase")) is int and 0 <= c["phase"] < len(p["phases"])
                         and c["phase"] != value["phase"] and _is_finite_number(c.get("below"))
                         and 0 <= c["below"] <= 800 and _is_finite_number(c.get("reserve", 0))
                         and 0 <= c.get("reserve", 0) < 4 and all(isinstance(row, dict) for row in p["phases"]))
                if valid:
                    dest = p["phases"][c["phase"]]
                    incoming = [row.get("density", 1) for k, row in enumerate(p["phases"])
                                if k == p.get("inlet_phase", -1) or
                                (p.get("inlet_phase", -1) == -1 and row.get("fraction"))]
                    valid = (bool(incoming) and all(_is_finite_number(m) and .1 <= m <= 10 for m in incoming)
                             and round(min(incoming) * value.get("density", .1) * 65536)
                             <= (4 - c.get("reserve", 0)) * 65536
                             and (dest.get("heat_to") != value["phase"] or
                                  _is_finite_number(dest.get("heat_above")) and c["below"] < dest["heat_above"]))
        elif key in ("phases", "lights"):
            valid = _medium_rows(value, rule)
        elif key == "wind":
            valid = (isinstance(value, list) and len(value) == 3 and
                     all(_is_finite_number(v) and -256 <= v <= 256 for v in value))
        elif key in ("entity_collisions", "self_collision", "pin_end", "orient_grid", "cloth_surface", "external_feed"):
            valid = isinstance(value, bool)
        else:
            valid = (_is_finite_number(value) and rule["minimum"] <= value <= rule["maximum"]
                     and (rule["type"] != "integer" or value == int(value)))
        if not valid:
            error("gpu_physics." + key, "Invalid type or out of bounds under gpu-physics.schema.json")
            return
    if policy == "cpu_compatible" or str(em.get("integrator", "analytic")).lower() != "analytic":
        error("simulation_policy", "Physics requires the analytic GPU path")
    if renderer not in ("sprite", "ribbon") or (renderer == "ribbon" and mp > 256):
        error("renderer", "Use sprites or a ribbon with at most 256 slots")
    if (p.get("pin_end") or p.get("bend")) and solver not in ("rope", "cloth"):
        error("gpu_physics.bend", "Bending and end pins require rope or cloth")
    if p.get("volume") and solver != "soft_body":
        error("gpu_physics.volume", "Volume requires soft_body")
    if p.get("self_collision") and solver not in ("rope", "cloth", "soft_body"):
        error("gpu_physics.self_collision", "Self contact requires a lattice solver")
    res = p.get("resolution", 0)
    group = p.get("interaction_group")
    if group and (em.get("local_space") or not (solver in ("boids", "contact", "granular", "liquid")
                  or solver in ("smoke", "fire") and res)):
        error("gpu_physics.interaction_group", "Expected world-space neighbours or a reconstructed gas grid")
    phases = p.get("phases", [])
    if phases and (renderer != "sprite" or solver != "liquid" or p.get("phase_fraction") or p.get("tension")
                   or p.get("density_ratio", 1) != 1):
        error("gpu_physics.phases", "Use liquid sprites without legacy phase settings")
    if not phases and (p.get("heat_exchange") or p.get("ambient_temperature", 20) != 20):
        error("gpu_physics.phases", "Thermal exchange requires phases")
    if p.get("inlet_phase", -1) >= len(phases):
        error("gpu_physics.inlet_phase", "No such phase")
    if p.get("vorticity") and solver != "liquid":
        error("gpu_physics.vorticity", "Vorticity confinement requires liquid")
    cols = p.get("columns", 8)
    if p.get("cloth_surface") and (solver != "cloth" or renderer != "sprite" or em.get("local_space")
                                    or cols < 2 or mp < 2*cols or mp % cols):
        error("gpu_physics.cloth_surface", "Expected complete world-space cloth rows")
    if p.get("external_feed") and solver not in ("smoke", "fire"):
        error("gpu_physics.external_feed", "Expected a smoke or fire grid")
    mask = p.get("open_faces", 0)
    if type(mask) is int and mask and (solver not in ("smoke", "fire", "shallow_water")
                                       or solver == "shallow_water" and mask & 12):
        error("gpu_physics.open_faces", "Outflow needs a grid and valid faces")
    if p.get("scatter_orders", 1) != 1 and not p.get("scatter_steps"):
        error("gpu_physics.scatter_orders", "Higher orders require scatter_steps")
    if p.get("surface_steps") and (solver != "liquid" or not res):
        error("gpu_physics.surface_steps", "Thickness tracing requires a reconstructed liquid surface")
    tear = p.get("tear_ratio", 0)
    if tear and (tear < 1.01 or solver not in ("rope", "cloth") or renderer == "ribbon" and solver != "rope"):
        error("gpu_physics.tear_ratio", "Use a strain ratio >=1.01 on rope or cloth nodes")
    if (p.get("orient_grid") or p.get("lights") or p.get("shadow_steps", 5) != 5 or p.get("scatter_steps") or p.get("history") or p.get("edge_sensitivity")) and (
            not res or solver not in ("fire", "smoke")):
        error("gpu_physics.lights", "Integrated optics need a reconstructed smoke or fire grid")
    if res and (solver not in ("liquid", "smoke", "fire") or res < 8 or (solver == "liquid" and res > 48)
                or renderer != "sprite" or em.get("local_space")):
        error("gpu_physics.resolution", "World-space sprite pool required, liquid 8..48 or smoke/fire 8..128")
    if solver != "liquid" and (p.get("phase_fraction") or p.get("density_ratio", 1) != 1
                               or p.get("tension") or p.get("buoyancy")):
        error("gpu_physics.phase_fraction", "Phase properties require liquid")
    if p.get("wave_drive") and solver != "shallow_water":
        error("gpu_physics.wave_drive", "Wave drive requires shallow_water")
    if (p.get("world_radius") or p.get("environment")) and em.get("local_space"):
        error("local_space", "World collision and environment require world space")
    if p.get("entity_collisions") and not p.get("world_radius"):
        error("gpu_physics.entity_collisions", "Entity collision needs a positive world_radius")
    if "range" in p and p["range"] < 2 * p.get("radius", 0.08):
        error("gpu_physics.range", "Interaction range must cover the particle diameter")
    w = int(p.get("columns", 8))
    if solver == "cloth" and w > mp:
        error("gpu_physics.columns", "Cloth width exceeds capacity")
    if solver in ("soft_body", "shallow_water", "smoke", "fire"):
        layer = w if solver == "shallow_water" else w * w
        if renderer != "sprite" or w < 2 or mp % layer or mp < 2 * layer:
            error("gpu_physics.columns", "Grid needs sprites with at least two complete rows or layers")


def _particle_light_budget(em, renderer, particles, windows):
    # Native light renderers retain their per-renderer cost. Unity particle
    # lights also run on invisible simulation emitters and on mesh/sprite draws.
    count = int(renderer == "light")
    binding = em.get("unity_renderer")
    lights = binding.get("lights") if isinstance(binding, dict) else None
    if isinstance(lights, dict):
        maximum = lights.get("maximum", 0)
        if (type(maximum) is int and maximum > 0
                and lights.get("ratio", 1) != 0 and lights.get("intensity", 1) != 0):
            count += min(maximum, particles)

    # A baked light track partitions time into one-particle, one-burst
    # windows. Separate unrelated loop periods and bound all other emitters
    # conservatively rather than assuming their birth times or random samples.
    bursts = em.get("bursts")
    if (not count or particles != 1 or em.get("rate") != 0 or em.get("delay", 0) != 0
            or em.get("rate_over_distance") or em.get("prewarm")
            or not isinstance(bursts, list) or len(bursts) != 1 or not isinstance(bursts[0], dict)):
        return count
    burst = bursts[0]
    start, life, period = burst.get("time", 0), em.get("lifetime"), em.get("duration", 1)
    if (burst.get("cycles", 1) != 1 or not all(map(_is_finite_number, (start, life, period)))
            or start < 0 or life <= 0 or start + life > period + 1e-12
            or round(start, 12) >= round(start + life, 12)):
        return count
    timeline = windows.setdefault(period if em.get("loop", True) else None, [])
    timeline.extend(((round(start, 12), count), (round(start + life, 12), -count)))
    return 0


def _concurrent_lights(windows):
    total = 0
    for timeline in windows.values():
        current = peak = 0
        # End events precede starts at the same boundary.
        for _, delta in sorted(timeline):
            current += delta
            peak = max(peak, current)
        total += peak
    return total


def validate_effect(
    data: Any,
    source: str,
    target: str = "all",
    tier: str = "combat",
    assets_root: Path | None = None,
    niagara_peaks: dict[str, Any] | None = None,
    require_niagara_peaks: bool = False,
    full_mesh_export: bool = False,
) -> tuple[list[Finding], dict[str, Any]]:
    findings: list[Finding] = []
    strict_262 = target in ("all", "26.2")
    limits = TIERS[tier]

    if not isinstance(data, dict):
        findings.append(Finding("ERROR", "INVALID_ROOT", source, "Effect JSON root must be an object."))
        return findings, {"source": source, "error_count": 1, "warn_count": 0}

    fv = data.get("format_version", data.get("schema_version", 1))
    if isinstance(fv, str):
        fv = re.sub(r"^[vV]", "", fv.strip()).split(".", 1)[0]
        fv = int(fv) if fv in ("1", "2") else fv
    if fv is not None and (type(fv) is not int or fv not in (1, 2)):
        findings.append(Finding("ERROR", "INVALID_FORMAT_VERSION", "format_version", f"Expected format version 1 or 2 (got {fv!r})."))

    root_render = data.get("render") if isinstance(data.get("render"), dict) else {}
    root_hdr = bool(root_render.get("hdr", False))

    scene = False
    for section in ("lights", "volumes", "decals", "grooms", "hair", "splats", "gaussian_splats"):
        if section not in data:
            continue
        allowed = (list,) if section in ("lights", "volumes", "decals") else (list, dict)
        if not isinstance(data[section], allowed):
            findings.append(Finding("ERROR", "INVALID_SCENE_SECTION", section, "Unexpected scene section type"))
        else:
            scene |= bool(data[section])
    materials = data.get("materials", {})
    if not isinstance(materials, dict):
        findings.append(Finding("ERROR", "MISSING_MATERIALS", "materials", "Expected a materials object"))
        materials = {}
    emitters = data.get("emitters", [] if scene else None)
    if not isinstance(emitters, list):
        findings.append(Finding("ERROR", "MISSING_EMITTERS", "emitters", "Expected an emitters array"))
        emitters = []
    solver_slots = regions = 0
    cooling_targets = {}
    domain_members = {}

    material_blends: dict[str, str] = {}
    for mat_name, mat in materials.items():
        mloc = f"materials.{mat_name}"
        if not isinstance(mat, dict):
            findings.append(Finding("ERROR", "INVALID_MATERIAL", mloc, "Material definition must be an object."))
            continue
        blend_raw = str(mat.get("blend", mat.get("blend_mode", "alpha"))).lower()
        material_blends[mat_name] = blend_raw
        if blend_raw == "multiply":
            findings.append(Finding("ERROR", "INVALID_BLEND_MULTIPLY", f"{mloc}.blend", 'Blend "multiply" is NOT in MaterialDefinition.Blend on 26.2/26.3; use "modulate" instead.'))
        elif blend_raw not in VALID_BLENDS:
            findings.append(Finding("ERROR", "INVALID_BLEND", f"{mloc}.blend", f"Unknown blend '{blend_raw}'; valid values: {sorted(VALID_BLENDS)}."))

        if "blend_op" in mat and str(mat["blend_op"]).lower() not in VALID_BLEND_OPS:
            findings.append(Finding("ERROR", "INVALID_BLEND_OP", f"{mloc}.blend_op", f"Unknown blend_op '{mat['blend_op']}'; valid: {sorted(VALID_BLEND_OPS)}."))
        if "depth_compare" in mat and str(mat["depth_compare"]).lower() not in VALID_DEPTH_COMPARES:
            findings.append(Finding("ERROR", "INVALID_DEPTH_COMPARE", f"{mloc}.depth_compare", f"Unknown depth_compare '{mat['depth_compare']}'."))
        if "translucency_pass" in mat and str(mat["translucency_pass"]).lower() not in VALID_TRANSLUCENCY_PASSES:
            findings.append(Finding("ERROR", "INVALID_TRANSLUCENCY_PASS", f"{mloc}.translucency_pass", f"Unknown translucency_pass '{mat['translucency_pass']}'."))

        if "parameters" in mat:
            params = mat["parameters"]
            if not isinstance(params, list) or len(params) != 4 or not all(_is_finite_number(p) for p in params):
                findings.append(Finding("ERROR", "INVALID_PARAMETERS", f"{mloc}.parameters", "Material 'parameters' must be an array of exactly 4 finite numbers."))

        mat_render = mat.get("render") if isinstance(mat.get("render"), dict) else {}
        mat_hdr = bool(mat_render.get("hdr", mat.get("hdr", root_hdr)))
        if strict_262 and not mat_hdr and (mat.get("hdr") is True or _estimate_scalar_max(mat.get("bloom_intensity"), 0) > 0):
            findings.append(
                Finding(
                    "WARN",
                    "HDR_LEGACY_KEY_ONLY",
                    mloc,
                    'Check HDR precedence and set render.hdr explicitly for the intended material.',
                )
            )

        textures = mat.get("textures")
        if textures is not None:
            if not isinstance(textures, dict):
                findings.append(Finding("ERROR", "INVALID_TEXTURES", f"{mloc}.textures", "'textures' must be an object mapping SamplerName -> namespace:path."))
            else:
                for sampler, tex_id in textures.items():
                    tloc = f"{mloc}.textures.{sampler}"
                    if not isinstance(tex_id, str) or not ID_RE.match(tex_id):
                        findings.append(Finding("ERROR", "INVALID_TEXTURE_ID", tloc, f"Invalid Identifier '{tex_id}'."))
                    elif assets_root is not None:
                        ns, path = tex_id.split(":", 1)
                        if ns not in ("minecraft", "lumenfx"):
                            tex_file = assets_root / ns / path
                            if not tex_file.is_file():
                                findings.append(Finding("ERROR", "MISSING_TEXTURE_FILE", tloc, f"Texture '{tex_id}' not found at {tex_file}."))

        frag = mat.get("fragment_shader")
        if frag is not None:
            if not isinstance(frag, str) or not ID_RE.match(frag):
                findings.append(Finding("ERROR", "INVALID_SHADER_ID", f"{mloc}.fragment_shader", f"Invalid fragment_shader Identifier '{frag}'."))
            elif assets_root is not None:
                _validate_shader_file(frag, ".fsh", assets_root, target, f"{mloc}.fragment_shader", findings)

        vert = mat.get("vertex_material")
        if vert is not None:
            if not isinstance(vert, str) or not ID_RE.match(vert):
                findings.append(Finding("ERROR", "INVALID_VERTEX_SHADER_ID", f"{mloc}.vertex_material", f"Invalid vertex_material Identifier '{vert}'."))
            elif assets_root is not None:
                _validate_shader_file(vert, ".vsh", assets_root, target, f"{mloc}.vertex_material", findings)

    niagara_block = data.get("niagara") if isinstance(data.get("niagara"), dict) else None
    is_niagara_effect = niagara_block is not None
    niagara_renderer_to_emitter: dict[str, str] = {}
    niagara_emitter_meta: dict[str, dict[str, Any]] = {}
    if niagara_block is not None:
        for ne in niagara_block.get("emitters") or []:
            if not isinstance(ne, dict) or "disabled" in ne:
                continue
            ne_name = str(ne.get("name", "")).lower()
            if not ne_name:
                continue
            niagara_emitter_meta[ne_name] = ne
            niagara_renderer_to_emitter[ne_name] = ne_name
            for r in ne.get("renderers") or []:
                if isinstance(r, dict) and isinstance(r.get("name"), str):
                    niagara_renderer_to_emitter[r["name"].lower()] = ne_name
    effect_peaks = _lookup_niagara_effect_peaks(niagara_peaks, source)

    total_particles = 0
    niagara_overflow_ceiling_emitters = 0
    niagara_measured_emitters = 0
    simulation_budgets: dict[str, tuple[int | None, int, str]] = {}
    unique_sim_emitters: set[str] = set()
    additive_emitters = 0
    contrast_backing_emitters = 0
    visible_emitters = 0
    light_count = len(data.get("lights") or []) if isinstance(data.get("lights"), list) else 0
    light_windows = {}
    overdraw_score = 0.0
    seen_names: set[str] = set()

    for idx, em in enumerate(emitters):
        eloc = f"emitters[{idx}]"
        if not isinstance(em, dict):
            findings.append(Finding("ERROR", "INVALID_EMITTER", eloc, "Emitter entry must be an object."))
            continue
        ename = em.get("name")
        if not isinstance(ename, str) or not ename.strip():
            findings.append(Finding("ERROR", "MISSING_EMITTER_NAME", f"{eloc}.name", "Emitter requires a non-empty string 'name'."))
            ename = f"emitter_{idx}"
        else:
            eloc = f"emitters[{idx}:{ename}]"
            if ename in seen_names:
                findings.append(Finding("WARN", "DUPLICATE_EMITTER_NAME", eloc, f"Duplicate emitter name '{ename}'."))
            seen_names.add(ename)

        renderer_raw = em.get("renderer")
        if not isinstance(renderer_raw, str) or renderer_raw.lower() not in VALID_RENDERERS:
            findings.append(Finding("ERROR", "INVALID_RENDERER", f"{eloc}.renderer", f"Invalid or missing renderer '{renderer_raw}'; valid: {sorted(VALID_RENDERERS)}."))
            renderer = "sprite"
        else:
            renderer = renderer_raw.lower()

        mat_ref = em.get("material", "")
        if renderer in RENDERERS_USING_MATERIAL:
            if not isinstance(mat_ref, str) or mat_ref not in materials:
                findings.append(Finding("ERROR", "UNKNOWN_MATERIAL_REF", f"{eloc}.material", f"Emitter references unknown material '{mat_ref}'."))

        if "max_particles" not in em:
            findings.append(Finding("WARN", "OMITTED_MAX_PARTICLES", f"{eloc}.max_particles", "Omitted 'max_particles' defaults to 4096; set an explicit tight cap."))
            mp = 4096
        else:
            mp_val = em["max_particles"]
            if not isinstance(mp_val, int) or isinstance(mp_val, bool) or not 1 <= mp_val <= 1000000:
                findings.append(Finding("ERROR", "INVALID_MAX_PARTICLES", f"{eloc}.max_particles", "'max_particles' must be an integer from 1 through 1000000."))
                mp = 64
            else:
                mp = mp_val

        light_count += _particle_light_budget(em, renderer, mp, light_windows)
        _validate_physics(em, mp, renderer, eloc, findings)
        if isinstance(em.get("gpu_physics"), dict):
            params = em["gpu_physics"]
            domain = params.get("interaction_group")
            if _is_finite_number(domain) and domain > 0:
                gas = str(params.get("solver")).lower() in ("fire", "smoke")
                keys = ["radius", "range", "iterations", "resolution", "spacing", "iso", "extinction", "anisotropy",
                        "phase_fraction", "density_ratio", "tension", "buoyancy", "phases", "surface_steps"]
                if gas:
                    keys.extend(("columns", "lights", "history", "shadow_steps", "scatter_steps", "edge_sensitivity",
                                 "open_faces", "scatter_orders", "orient_grid", "external_feed"))
                solver = str(params.get("solver")).lower()
                signature = ["gas" if gas else "particle", mp if gas else None]
                for k in keys:
                    default = _PHYSICS[k].get("default")
                    if k == "range" and _is_finite_number(params.get("radius", .08)):
                        default = max(.4, 2 * params.get("radius", .08))
                    val = params.get(k, default)
                    if isinstance(val, list) and k in ("phases", "lights"):
                        nested = _PHYSICS[k]["items"]["properties"]
                        val = [{field: row.get(field, spec.get("default", [1, 1, 1] if field in ("color", "tint") else None))
                                for field, spec in nested.items()} for row in val if isinstance(row, dict)]
                    if k == "iterations" and solver in ("liquid", "boids"):
                        val = 1
                    signature.append(val)
                if params.get("resolution"):
                    signature.extend((mat_ref, em.get("sort_order", 0)))
                members = domain_members.setdefault(domain, [])
                if solver == "liquid":
                    liquids = domain_members.setdefault(("liquid", domain), [])
                    if liquids and liquids[0] != signature:
                        findings.append(Finding("ERROR", "GPU_GROUP", eloc, "Incompatible liquid fields or material"))
                    liquids.append(signature)
                if not gas:
                    signature = signature[:5]  # domain type, capacity marker, radius, range and step count
                if members and (signature != members[0] or gas and len(members) >= 4):
                    findings.append(Finding("ERROR", "GPU_GROUP", eloc, "Mismatched solver domain or more than four gas grids"))
                members.append(signature)
            vapor = em["gpu_physics"].get("vapor")
            if isinstance(vapor, dict):
                if "condense" in vapor and isinstance(vapor.get("target"), str):
                    gas_name = vapor["target"]
                    cooling_targets[gas_name] = cooling_targets.get(gas_name, 0) + 1
                    if cooling_targets[gas_name] > 4:
                        findings.append(Finding("ERROR", "GPU_CONDENSE_TARGET", eloc, "At most four return routes per gas grid"))
                sink = next((item for item in emitters if isinstance(item, dict)
                             and item.get("name") == vapor.get("target")), {})
                cfg = sink.get("gpu_physics")
                if (not isinstance(cfg, dict) or sink.get("local_space")
                        or str(cfg.get("solver")).lower() not in ("smoke", "fire")):
                    findings.append(Finding("ERROR", "GPU_VAPOR_TARGET", eloc, "Use a world-space smoke or fire grid"))
            link = em["gpu_physics"].get("on_event")
            if isinstance(link, dict):
                parent = next((item for item in emitters if isinstance(item, dict)
                               and item.get("name") == link.get("source")), None)
                cfg = parent.get("gpu_physics") if parent else None
                if not link.get("external") and (not isinstance(cfg, dict) or parent.get("local_space")
                        or str(cfg.get("solver")).lower() in ("fire", "smoke", "shallow_water")
                        or str(link.get("type")).lower() == "collision" and not cfg.get("world_radius")):
                    findings.append(Finding("ERROR", "GPU_EVENT_SOURCE", eloc,
                                            "Use a world-space GPU particle source with world_radius for collisions."))
                seen = {str(em.get("name"))}
                while isinstance(link, dict):
                    key = str(link.get("source"))
                    if (not link.get("external") and key in seen) or len(seen) > 8:
                        findings.append(Finding("ERROR", "GPU_EVENT_CHAIN", eloc,
                                                f"Cycle or more than eight event links at {key}."))
                        break
                    if link.get("external"):
                        break
                    seen.add(key)
                    entry = next((item for item in emitters if isinstance(item, dict) and item.get("name") == key), {})
                    settings = entry.get("gpu_physics")
                    link = settings.get("on_event") if isinstance(settings, dict) else None
            solver_slots += mp
            regions += bool(em["gpu_physics"].get("world_radius"))
            if solver_slots > 65536 or regions > 16:
                findings.append(Finding("ERROR", "GPU_BUDGET", eloc, "One frame supports 65536 solver slots and 16 world windows."))
        is_niagara_emitter = is_niagara_effect and str(em.get("integrator", "")).lower() == "niagara"
        sim_emitter_name = (
            str(em.get("source_emitter")).lower()
            if isinstance(em.get("source_emitter"), str) and em.get("source_emitter")
            else niagara_renderer_to_emitter.get(ename.lower(), ename.lower())
        )
        unique_sim_emitters.add(sim_emitter_name)

        effective_budget_particles: int | None = mp
        if is_niagara_emitter:
            ne_meta = niagara_emitter_meta.get(sim_emitter_name, {})
            effective_budget_particles = _niagara_particle_budget(em, ne_meta, mp, effect_peaks.get(sim_emitter_name))
            # Every renderer contributes to overdraw. Its underlying simulation only runs once.
            simulation_budgets.setdefault(sim_emitter_name, (effective_budget_particles, mp, eloc))
        else:
            total_particles += mp

        for sf in ("rate", "lifetime", "mass", "width", "height", "rotation", "angular_velocity", "start_speed", "drag", "size_over_life", "atlas_frame", "rate_over_distance"):
            if sf in em and em[sf] is not None:
                _validate_scalar(em[sf], f"{eloc}.{sf}", findings)

        for v3 in ("start_direction", "velocity_min", "velocity_max", "acceleration"):
            if v3 in em:
                _validate_vec3(em[v3], f"{eloc}.{v3}", findings)

        for v3s in ("velocity_over_life", "force_over_life"):
            if v3s in em:
                arr = em[v3s]
                if not isinstance(arr, list) or len(arr) != 3:
                    findings.append(Finding("ERROR", "INVALID_COMPONENT_COUNT", f"{eloc}.{v3s}", f"'{v3s}' must have exactly 3 scalar components."))
                else:
                    for ci, item in enumerate(arr):
                        _validate_scalar(item, f"{eloc}.{v3s}[{ci}]", findings)

        if "custom_data" in em:
            cd = em["custom_data"]
            if not isinstance(cd, list) or len(cd) != 4:
                findings.append(Finding("ERROR", "INVALID_CUSTOM_DATA", f"{eloc}.custom_data", "'custom_data' should be a 4-element scalar array."))
            else:
                for ci, item in enumerate(cd):
                    _validate_scalar(item, f"{eloc}.custom_data[{ci}]", findings)

        if "start_color" in em:
            _validate_color(em["start_color"], f"{eloc}.start_color", target, findings)
        if "color" in em:
            _validate_color(em["color"], f"{eloc}.color", target, findings)

        if "bursts" in em:
            bursts = em["bursts"]
            if not isinstance(bursts, list):
                findings.append(Finding("ERROR", "INVALID_BURSTS", f"{eloc}.bursts", "'bursts' must be an array."))
            else:
                for bi, b in enumerate(bursts):
                    bloc = f"{eloc}.bursts[{bi}]"
                    if not isinstance(b, dict):
                        findings.append(Finding("ERROR", "INVALID_BURST", bloc, "Burst item must be an object."))
                        continue
                    has_count = b.get("count") is not None
                    has_minmax = "min" in b or "max" in b
                    if has_count and has_minmax:
                        findings.append(Finding("ERROR", "BURST_MIXED_COUNT", bloc, "Burst cannot mix 'count' curve with 'min'/'max'."))
                    elif has_count:
                        _validate_scalar(b["count"], f"{bloc}.count", findings)
                    else:
                        bmin = b.get("min")
                        bmax = b.get("max")
                        if not isinstance(bmin, int) or not isinstance(bmax, int) or bmin < 0 or bmax < bmin:
                            findings.append(Finding("ERROR", "INVALID_BURST_RANGE", bloc, "Burst requires integers 0 <= min <= max."))
                    t = b.get("time", 0)
                    if not _is_finite_number(t) or float(t) < 0:
                        findings.append(Finding("ERROR", "INVALID_BURST_TIME", f"{bloc}.time", "Burst 'time' must be >= 0."))
                    cycles = b.get("cycles", 1)
                    interval = b.get("interval", 0)
                    if not isinstance(cycles, int) or cycles < 0 or not _is_finite_number(interval) or float(interval) < 0 or (cycles == 0 and float(interval) == 0):
                        findings.append(Finding("ERROR", "INVALID_BURST_CYCLES", bloc, "Invalid burst cycles/interval (cycles == 0 with interval == 0 throws)."))
                    prob = b.get("probability", 1)
                    if not _is_finite_number(prob) or not (0.0 <= float(prob) <= 1.0):
                        findings.append(Finding("ERROR", "INVALID_BURST_PROB", f"{bloc}.probability", "Burst 'probability' must be in [0, 1]."))

        if "shape" in em and em["shape"] is not None:
            shape = em["shape"]
            if not isinstance(shape, dict):
                findings.append(Finding("ERROR", "INVALID_SHAPE", f"{eloc}.shape", "'shape' must be an object."))
            else:
                stype = str(shape.get("type", "point")).lower()
                if stype not in VALID_SHAPES:
                    findings.append(Finding("ERROR", "INVALID_SHAPE_TYPE", f"{eloc}.shape.type", f"Unknown shape type '{stype}'; valid: {sorted(VALID_SHAPES)}."))
                if "size" in shape:
                    _validate_vec3(shape["size"], f"{eloc}.shape.size", findings)
                unity_shape = shape.get("unity") if isinstance(shape.get("unity"), dict) else {}
                if stype == "donut" and "donut" not in unity_shape:
                    findings.append(Finding("ERROR", "SHAPE_DONUT_MISSING_UNITY", f"{eloc}.shape", "Donut shape requires shape.unity.donut."))
                if stype == "mesh" and "mesh" not in unity_shape:
                    findings.append(Finding("ERROR", "SHAPE_MESH_MISSING_UNITY", f"{eloc}.shape", "Mesh shape requires shape.unity.mesh."))

        if "noise" in em and em["noise"] is not None:
            noise = em["noise"]
            if not isinstance(noise, dict):
                findings.append(Finding("ERROR", "INVALID_NOISE", f"{eloc}.noise", "'noise' must be an object."))
            else:
                nmode = str(noise.get("mode", "displacement")).lower()
                if nmode not in VALID_NOISE_MODES:
                    findings.append(Finding("ERROR", "INVALID_NOISE_MODE", f"{eloc}.noise.mode", f"Unknown noise mode '{nmode}'."))
                has_field = bool(noise.get("field"))
                if nmode == "vector_field" and not has_field:
                    findings.append(Finding("ERROR", "NOISE_VECTOR_FIELD_MISSING", f"{eloc}.noise", "noise.mode == 'vector_field' requires 'field'."))
                if nmode != "vector_field" and has_field:
                    findings.append(Finding("ERROR", "NOISE_FIELD_MODE_MISMATCH", f"{eloc}.noise", "noise.field is forbidden unless noise.mode == 'vector_field'."))
                if "strength" in noise:
                    _validate_vec3(noise["strength"], f"{eloc}.noise.strength", findings)
                if "scroll" in noise:
                    _validate_vec3(noise["scroll"], f"{eloc}.noise.scroll", findings)

        if "integrator" in em and str(em["integrator"]).lower() not in VALID_INTEGRATORS:
            findings.append(Finding("ERROR", "INVALID_INTEGRATOR", f"{eloc}.integrator", f"Unknown integrator '{em['integrator']}'."))
        if "uv_mode" in em and str(em["uv_mode"]).lower() not in VALID_UV_MODES:
            findings.append(Finding("ERROR", "INVALID_UV_MODE", f"{eloc}.uv_mode", f"Unknown uv_mode '{em['uv_mode']}'."))
        if "sort_mode" in em and str(em["sort_mode"]).lower() not in VALID_SORT_MODES:
            findings.append(Finding("ERROR", "INVALID_SORT_MODE", f"{eloc}.sort_mode", f"Unknown sort_mode '{em['sort_mode']}'."))

        if "ribbon" in em and em["ribbon"] is not None:
            rib = em["ribbon"]
            if not isinstance(rib, dict):
                findings.append(Finding("ERROR", "INVALID_RIBBON", f"{eloc}.ribbon", "'ribbon' must be an object."))
            else:
                if "shape" in rib and rib["shape"] not in VALID_RIBBON_SHAPES:
                    findings.append(Finding("ERROR", "INVALID_RIBBON_SHAPE", f"{eloc}.ribbon.shape", f"Case-sensitive ribbon.shape '{rib['shape']}' must be one of {sorted(VALID_RIBBON_SHAPES)}."))
                if "facing" in rib and rib["facing"] not in VALID_RIBBON_FACINGS:
                    findings.append(Finding("ERROR", "INVALID_RIBBON_FACING", f"{eloc}.ribbon.facing", f"Case-sensitive ribbon.facing '{rib['facing']}' must be one of {sorted(VALID_RIBBON_FACINGS)}."))
                if "draw_direction" in rib and rib["draw_direction"] not in VALID_RIBBON_DIRECTIONS:
                    findings.append(Finding("ERROR", "INVALID_RIBBON_DIRECTION", f"{eloc}.ribbon.draw_direction", f"Case-sensitive ribbon.draw_direction must be one of {sorted(VALID_RIBBON_DIRECTIONS)}."))
                for uv_key in ("uv0", "uv1"):
                    if isinstance(rib.get(uv_key), dict):
                        for edge_key in ("leading_edge", "trailing_edge"):
                            if edge_key in rib[uv_key] and rib[uv_key][edge_key] not in VALID_RIBBON_EDGES:
                                findings.append(Finding("ERROR", "INVALID_RIBBON_EDGE", f"{eloc}.ribbon.{uv_key}.{edge_key}", f"Case-sensitive edge mode must be one of {sorted(VALID_RIBBON_EDGES)}."))

        if renderer == "ribbon" and _estimate_scalar_max(em.get("subdivisions"), 1) > 6:
            findings.append(Finding("WARN", "HEAVY_RIBBON_TESSELLATION", f"{eloc}.subdivisions", f"Ribbon subdivisions={em.get('subdivisions')} is high; prefer 1-6."))

        if "mesh" in em and em["mesh"] is not None:
            _validate_mesh_block(em["mesh"], f"{eloc}.mesh", full_mesh_export, findings)

        if renderer in ("sprite", "ribbon", "beam", "mesh"):
            visible_emitters += 1
            blend = material_blends.get(str(mat_ref), "alpha")
            is_add = blend in ("add", "additive", "soft_additive")
            if is_add:
                additive_emitters += 1
            else:
                contrast_backing_emitters += 1
            w = max(_estimate_scalar_max(em.get("width"), 0.5), 0.05)
            h = max(_estimate_scalar_max(em.get("height"), w), 0.05)
            size_mult = max(_estimate_scalar_max(em.get("size_over_life"), 1.0), 0.1)
            if effective_budget_particles is not None:
                overdraw_score += effective_budget_particles * min(w * h * size_mult * size_mult, 16.0) * (1.35 if is_add else 1.0)

    # Event producers and particle-read sources can be enabled with an empty renderer list.
    # Their simulations still run, but they never add draw calls, lights or overdraw.
    for name, meta in niagara_emitter_meta.items():
        if name in unique_sim_emitters:
            continue
        unique_sim_emitters.add(name)
        loc = f"niagara.emitters[{name}]"
        maximum = meta.get("max_particles", 0)
        if not isinstance(maximum, int) or isinstance(maximum, bool) or maximum < 0:
            findings.append(Finding("ERROR", "INVALID_MAX_PARTICLES", f"{loc}.max_particles", "'max_particles' must be a non-negative integer."))
            continue
        budget = _niagara_particle_budget(meta, meta, maximum, effect_peaks.get(name))
        simulation_budgets[name] = (budget, maximum, loc)

    for name, (budget, maximum, loc) in simulation_budgets.items():
        if budget is not None:
            total_particles += budget
            if name in effect_peaks:
                niagara_measured_emitters += 1
        else:
            niagara_overflow_ceiling_emitters += 1
            if require_niagara_peaks:
                findings.append(Finding(
                    "WARN", "NIAGARA_PEAK_UNMEASURED", f"{loc}.max_particles",
                    f"Niagara AutomaticEstimate emitter '{name}' uses runtime overflow ceiling {maximum} without --niagara-peaks or estimated_max_particles.",
                ))

    emitter_count = len(unique_sim_emitters) if is_niagara_effect else len(emitters)
    if total_particles > limits["max_particles"]:
        sev = "ERROR" if total_particles > limits["max_particles"] * 2 else "WARN"
        findings.append(Finding(sev, "PARTICLE_BUDGET_EXCEEDED", source, f"Total active/budget particles={total_particles} exceeds '{tier}' budget ({limits['max_particles']})."))
    if emitter_count > limits["max_emitters"]:
        findings.append(Finding("WARN", "EMITTER_COUNT_HIGH", source, f"Emitter count={emitter_count} exceeds '{tier}' guideline ({limits['max_emitters']})."))
    light_count += _concurrent_lights(light_windows)
    if light_count > limits["max_lights"]:
        findings.append(Finding("WARN", "DYNAMIC_LIGHTS_HIGH", source, f"Dynamic lights={light_count} exceeds '{tier}' cap ({limits['max_lights']})."))
    if overdraw_score > limits["max_overdraw"]:
        findings.append(Finding("WARN", "HIGH_OVERDRAW_RISK", source, f"Estimated overdraw score ({overdraw_score:.1f}) exceeds '{tier}' threshold ({limits['max_overdraw']})."))
    if visible_emitters >= 3 and additive_emitters == visible_emitters and contrast_backing_emitters == 0:
        findings.append(
            Finding(
                "WARN",
                "ALL_ADDITIVE_WHITEOUT_RISK",
                source,
                f"All {visible_emitters} particle emitters use Additive blend with 0 dark Alpha/Premultiplied/Modulate contrast backing layers.",
            )
        )

    summary = {
        "source": source,
        "target": target,
        "tier": tier,
        "emitters": emitter_count,
        "renderers": len(emitters),
        "additive_emitters": additive_emitters,
        "contrast_backing_emitters": contrast_backing_emitters,
        "total_max_particles": total_particles,
        "niagara_measured_emitters": niagara_measured_emitters,
        "niagara_overflow_ceiling_emitters": niagara_overflow_ceiling_emitters,
        "dynamic_lights": light_count,
        "overdraw_score": round(overdraw_score, 2),
        "error_count": sum(1 for f in findings if f.severity == "ERROR"),
        "warn_count": sum(1 for f in findings if f.severity == "WARN"),
    }
    return findings, summary


def _collect_targets(path: Path) -> list[Path]:
    if path.is_file():
        return [path]
    if path.is_dir():
        return sorted(p for p in path.rglob("*.json") if p.is_file())
    return []


def main() -> int:
    parser = argparse.ArgumentParser(description="Strict LumenFX Effect JSON, GLSL & Budget Validator.")
    parser.add_argument("path", help="Path to a LumenFX effect .json file or directory of effects.")
    parser.add_argument("--target", choices=("all", "26.2", "opengl_direct"), default="all", help="Parser compatibility profile (default: all = strict cross-version safe).")
    parser.add_argument("--tier", choices=sorted(TIERS.keys()), default="combat", help="Concurrency performance tier (default: combat).")
    parser.add_argument("--assets-root", type=Path, default=None, help="Optional path to resource pack 'assets/' directory to verify shaders & textures exist.")
    parser.add_argument("--niagara-peaks", type=Path, default=None, help="Optional JSON file mapping effect name/path -> {emitter_name: peak_live_particles} from VM evaluation.")
    parser.add_argument("--require-niagara-peaks", action="store_true", help="Warn when a Niagara AutomaticEstimate emitter lacks measured or compiler-estimated peak counts.")
    parser.add_argument("--full-mesh-export", action="store_true", help="Require explicit mesh defaults for source-engine fidelity audits.")
    parser.add_argument("--strict", action="store_true", help="Fail with exit code 1 if any WARN is reported.")
    parser.add_argument("--json", action="store_true", dest="as_json", help="Emit machine-readable JSON report.")
    args = parser.parse_args()

    niagara_peaks_data: dict[str, Any] | None = None
    if args.niagara_peaks is not None:
        niagara_peaks_data = json.loads(args.niagara_peaks.read_text(encoding="utf-8-sig"))

    target_path = Path(args.path)
    files = _collect_targets(target_path)
    if not files:
        print(f"ERROR: No JSON files found at {target_path}", file=sys.stderr)
        return 2

    all_reports = []
    total_errors = 0
    total_warns = 0

    for file_path in files:
        try:
            data = json.loads(file_path.read_text(encoding="utf-8-sig"))
        except Exception as exc:
            findings = [Finding("ERROR", "JSON_SYNTAX_ERROR", file_path.name, str(exc))]
            summary = {"source": str(file_path), "target": args.target, "tier": args.tier, "error_count": 1, "warn_count": 0}
        else:
            findings, summary = validate_effect(
                data,
                str(file_path),
                target=args.target,
                tier=args.tier,
                assets_root=args.assets_root,
                niagara_peaks=niagara_peaks_data,
                require_niagara_peaks=args.require_niagara_peaks,
                full_mesh_export=args.full_mesh_export,
            )
        total_errors += summary["error_count"]
        total_warns += summary["warn_count"]
        all_reports.append({"summary": summary, "findings": [asdict(f) for f in findings]})

    if args.as_json:
        print(json.dumps({"total_files": len(files), "total_errors": total_errors, "total_warns": total_warns, "reports": all_reports}, ensure_ascii=False, indent=2))
    else:
        for rep in all_reports:
            s = rep["summary"]
            status = "PASS" if s["error_count"] == 0 and (not args.strict or s["warn_count"] == 0) else "FAIL"
            print(f"[{status}] {s['source']} (target={s['target']} | tier={s['tier']} | emitters={s.get('emitters', 0)} | max_particles={s.get('total_max_particles', 0)} | overdraw={s.get('overdraw_score', 0)} | ERROR={s['error_count']} | WARN={s['warn_count']})")
            for f in rep["findings"]:
                print(f"  [{f['severity']:5s}] [{f['code']}] {f['location']} -> {f['message']}")
        print(f"Summary: {len(files)} file(s) checked | ERROR={total_errors} | WARN={total_warns}")

    if total_errors > 0 or (args.strict and total_warns > 0):
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
