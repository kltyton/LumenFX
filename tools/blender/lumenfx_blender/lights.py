# SPDX-License-Identifier: GPL-3.0-or-later
"""Sample visible evaluated Blender lamps into non-looping scene-light emitters."""
import json
import math

from . import punctual


def capture(obj, record):
    lamp = obj.data
    record.update(energy=lamp.energy, color=list(lamp.color), light_type=lamp.type,
                  exposure=getattr(lamp, "exposure", 0.), shadow=lamp.use_shadow,
                  temperature_enabled=getattr(lamp, "use_temperature", False))
    if getattr(lamp, "use_custom_distance", False):
        record["cutoff"] = lamp.cutoff_distance
    if lamp.type == "SPOT":
        record.update(spot_size=lamp.spot_size, spot_blend=lamp.spot_blend)


def _sample(record, options, scale, warnings):
    name, kind = record["name"], record["light_type"]
    if kind not in {"POINT", "SPOT"}:
        warnings.add(f"{name}: {kind} light retained in the report only")
        return None
    if record["temperature_enabled"]:
        warnings.add(f"{name}: using RGB only, without color-temperature modulation")
    if record["energy"] < 0 or not -128 <= record["exposure"] <= 128:
        raise ValueError(f"{name}: unsupported negative power or out-of-range exposure")
    power = record["energy"] * 2 ** record["exposure"] * options.light_gain
    color = record["color"]
    if not 0 <= power <= 1e15 or not all(0 <= value <= 1e10 for value in color):
        raise ValueError(f"{name}: invalid lamp color or intensity")
    if not power or not any(color):
        return None
    radius = record["cutoff"] * scale if "cutoff" in record else options.light_range
    if not 0 < radius <= 1e6:
        raise ValueError(f"{name}: expected a positive finite light range in blocks")
    transform = record["transform"][:3]
    position = [row[3] for row in transform]
    if not all(math.isfinite(x) for x in position):
        raise ValueError(f"{name}: non-finite lamp position")
    profile = dict(type="point")
    if kind == "SPOT":
        outer = math.degrees(record["spot_size"])
        if not 1 <= outer <= 179:
            warnings.add(f"{name}: limited the cone width to 1–179 degrees")
        profile = punctual.cone([-row[2] for row in transform], outer * (1 - record["spot_blend"]), outer)
    profile["shadows"] = options.light_shadows.lower() if record["shadow"] else "none"
    return position, color, power, radius, profile


def emit(output, options, total_seconds):
    """Run-length encode identical adjacent samples, preserving multiple coincident lamps."""
    previous, warnings = {}, set()
    first = len(output.emitters)
    frames = output.report["frames"]
    for index, frame in enumerate(frames):
        end = frames[index + 1]["seconds"] if index + 1 < len(frames) else total_seconds
        current = {}
        for record in frame["objects"]:
            if "light_type" not in record:
                continue
            sample = _sample(record, options, output.report["scale"], warnings)
            if sample is None:
                continue
            key = record["name"], json.dumps(sample, allow_nan=False)
            active = previous.get(key)
            if active:
                entry = active.pop()
                entry["lifetime"] = end - entry["bursts"][0]["time"]
            else:
                if len(output.emitters) >= 256:
                    raise ValueError("Mesh and light samples exceed 256 emitters. Increase the frame step")
                entry = punctual.emitter(f"lamp_{len(output.emitters)}", *sample, frame["seconds"],
                                         end - frame["seconds"], total_seconds, loop=False)
                output.emitters.append(entry)
            current.setdefault(key, []).append(entry)
            record["scene_light"] = entry["name"]
        previous = current
    output.report["lights"] = dict(emitters=len(output.emitters) - first, gain=options.light_gain,
                                    fallback_range=options.light_range, shadows=options.light_shadows)
    output.report["unsupported"].extend(sorted(warnings))
