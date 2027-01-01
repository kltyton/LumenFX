"""Read-only authoring advice for native LumenFX layers. No model or camera is simulated."""
from __future__ import annotations

import argparse
import json
from pathlib import Path


# Roles belong to individual layers. A single portal can use four of these at once.
ROLES = {
    "accent": "For pin glints, diffuse smoke and soft glow, use a sprite. 'view' is screen-parallel, "
              "'facing' looks towards the camera position. Keep asymmetric silhouettes on a separate layer.",
    "attached": "For a tilted crown or muzzle, use local_space=true and mesh_motion.alignment=local. "
                "Submit the interpolated socket pose each render frame. Check the authored normal and roll.",
    "world": "Keep a floating sigil on world axes. Use mesh_motion.alignment=world or a billboard with "
             "mode=Billboard and alignment=world. Follow a moving centre separately if needed.",
    "portal": "Use a world-oriented opening, backing and rim with the same yaw. Offset front and back rails "
              "and connect them with arcs. For a stationary gate freeze the transform at creation. "
              "A travelling centre can use local_space=true with world mesh alignment.",
    "ground": "For flat ground use a horizontal sprite or world XZ mesh. For slopes use a pose from the hit "
              "normal. Spawn only on a qualifying hit. Match the footprint to gameplay and clear it on a miss.",
    "projectile": "Align a dart along velocity or its authored flight pose. Give stationary frames a stable "
                  "orientation. Use a separate camera-facing glint and world-space trail if needed.",
    "beam": "Take direction from two same-frame world points. Clip a ray at the nearest eligible block or "
            "entity within loaded bounds. Drive beam end and mesh length from the same result. "
            "Keep ground impact separate. A tether instead ends at its second anchor.",
    "trail": "Keep past samples in world space and feed the current interpolated head. For a moving wake use "
             "distance emission. Cut the history on teleports. A screen-facing ribbon cross section can be intentional.",
}

CHECKS = [
    "Freeze time and owner. Orbit front, edge, back and above. Only intended camera-facing layers should turn.",
    "Fix the view. Translate and tilt the owner separately. Check the centre, normal, roll and history between ticks.",
    "Compare the same animation time in the main pass with shaders off/on. Check for shadow-pass pose overwrites.",
]


def _object(value):
    return value if isinstance(value, dict) else {}


def _orientation(em, niagara):
    """Report declared axes, not a prediction of final pixels or user intent."""
    renderer = str(em.get("renderer", "")).lower()
    unity = _object(em.get("unity_renderer"))
    birth = _object(_object(em.get("shape")).get("unity")).get("align_to_direction")
    if str(em.get("integrator", "")).lower() == "niagara":
        return "source_binding"
    if renderer == "sprite":
        block = _object(unity.get("billboard"))
        mode = str(block.get("mode", "billboard")).lower().replace("_", "")
        if mode != "billboard":
            return {"horizontal": "horizontal", "vertical": "camera_yaw",
                    "stretched": "stretched"}.get(mode.removesuffix("billboard"), "unknown")
        if birth and "billboard" in unity:
            return "birth_direction"
        axis = str(block.get("alignment", "view")).lower()
    elif renderer == "mesh":
        mesh = _object(em.get("mesh"))
        facing = str(mesh.get("facing_mode", "default")).lower()
        if facing != "default":
            return {"camera_position": "facing", "camera_plane": "view",
                    "velocity": "velocity"}.get(facing, "unknown")
        # EffectJson creates a default mesh_motion only for native analytic meshes
        # with no unity_renderer at all. A partial binding follows a different path.
        implicit = (not niagara and em.get("unity_renderer") is None
                    and str(em.get("integrator", "analytic")).lower() == "analytic")
        if not implicit and not isinstance(unity.get("mesh_motion"), dict):
            return "mesh_transform"
        axis = str(_object(unity.get("mesh_motion")).get("alignment", "world")).lower()
        if birth and axis in ("world", "local"):
            return "birth_direction"
    elif renderer == "beam":
        return "endpoints"
    elif renderer == "ribbon":
        return "path"
    else:
        return "other"
    return axis if axis in ("view", "facing", "world", "local", "velocity") else "unknown"


def describe(em, *, niagara=False):
    renderer = str(em.get("renderer", "")).lower()
    axis = _orientation(em, niagara)
    row = {"name": em.get("name"), "renderer": renderer, "local_space": em.get("local_space", False),
           "orientation": axis}
    if axis == "velocity":
        row["note"] = "Near zero speed the view may become the fallback. Check the stationary frame."
    if renderer == "mesh":
        mesh = _object(em.get("mesh"))
        motion = _object(_object(em.get("unity_renderer")).get("mesh_motion"))
        if mesh.get("locked_axis_enabled") or (motion and str(mesh.get("facing_mode", "default")).lower() != "default"):
            row["note"] = "Inspect both mesh facing/axis constraints and mesh_motion before judging the final transform."
    if axis in ("mesh_transform", "source_binding"):
        row["note"] = "Inspect the source renderer and runtime transform. No fixed orientation inferred."
    if axis == "unknown":
        row["note"] = "Unrecognised orientation setting. Check the loader for the selected runtime."
    return row


def _advice(row, role):
    axis = row["orientation"]
    notes = []
    if role in ("portal", "world", "ground", "attached", "projectile", "beam"):
        if axis in ("view", "facing", "camera_yaw"):
            notes.append("This layer turns with the camera. Keep that only for a deliberate accent. "
                         "Changing local_space alone will not fix facing.")
        if row["renderer"] == "sprite" and role in ("portal", "attached"):
            notes.append("Even a fixed quad is flat edge-on. Use relief or staggered geometry for the main silhouette.")
    if role in ("portal", "world") and axis == "horizontal":
        notes.append("The plane is horizontal. Check whether this layer needs a vertical opening.")
    if role == "attached" and (axis in ("world", "horizontal") or row["local_space"] is False):
        notes.append("Confirm that both centre and tilt follow the socket. World-space particles can detach after birth.")
    if role in ("world", "portal") and axis == "local":
        notes.append("Owner rotation can turn this layer. Freeze the anchor or use world alignment.")
    if role == "ground" and axis == "world" and row["renderer"] == "sprite":
        notes.append("World billboard starts in XY. Use Horizontal for flat ground or orient to the contact normal.")
    if role == "trail" and row["local_space"] is True:
        notes.append("Check whether old samples move with the owner. Review any separate particle_trail.world_space.")
    if role == "beam" or axis == "endpoints":
        notes.append("JSON cannot verify gameplay collision, dynamic length or hit lifetime. Inspect the host code.")
    return notes


def review(doc=None, *, role=None, emitter=None):
    if role is not None and role not in ROLES:
        raise ValueError("Unknown role. Choose from " + ", ".join(ROLES))
    result = {"scope": "Static layer review only. Position space and facing are independent.", "checks": CHECKS}
    if role is not None:
        result["guide"] = {role: ROLES[role]}
    if doc is None:
        if emitter is not None:
            raise ValueError("An emitter requires an effect path")
        result.setdefault("guide", ROLES)
        result["fields"] = {
            "sprite": "unity_renderer.billboard.mode and .alignment. Vertical still tracks camera yaw.",
            "mesh": "mesh.facing_mode=default plus unity_renderer.mesh_motion.alignment. Check the mesh's authored axes.",
            "position": "local_space controls simulation. A moving anchor requires fresh poses. Facing is separate.",
        }
        return result
    if not isinstance(doc, dict) or "particle_effect" in doc:
        raise ValueError("Expected a LumenFX effect object")
    if isinstance(doc.get("niagara"), dict):
        result["note"] = "Compiled Niagara renderers require their own facing bindings. Preserved and not evaluated."
    native = doc.get("emitters", [])
    if not isinstance(native, list) or not all(isinstance(em, dict) for em in native):
        raise ValueError("Expected an array of emitter objects")
    if not native and "note" not in result:
        raise ValueError("No native LumenFX emitters to inspect")
    if emitter is not None:
        native = [em for em in native if em.get("name") == emitter]
        if len(native) != 1:
            raise ValueError("Expected exactly one native emitter named " + str(emitter))
    if role is not None and len(native) > 1:
        raise ValueError("Choose one emitter for the role. Other layers may intentionally use different axes.")
    rows = [describe(em, niagara=isinstance(doc.get("niagara"), dict)) for em in native]
    if role is not None and rows:
        result["review"] = _advice(rows[0], role)
    result["layers"] = rows
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("path", type=Path, nargs="?", help="Native effect JSON. Omit to plan layers.")
    parser.add_argument("--role", choices=ROLES)
    parser.add_argument("--emitter", help="One exact native emitter name")
    args = parser.parse_args()
    try:
        doc = json.loads(args.path.read_text(encoding="utf-8-sig")) if args.path else None
        if args.path and not isinstance(doc, dict):
            raise ValueError("Expected a LumenFX effect object")
        print(json.dumps(review(doc, role=args.role, emitter=args.emitter), ensure_ascii=False, indent=2))
    except (OSError, ValueError) as exc:
        parser.error(str(exc))


if __name__ == "__main__":
    main()
