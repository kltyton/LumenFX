"""Estimate simultaneous native JSON physics admission. No simulation or game process."""
from collections import Counter
from struct import pack, unpack

from .compose import BuildError, RESOURCE, ROOT, decode

# Kept in sync by the Java preset parity test in test_scene.py.
PROFILES = {"OFF": (0, 0, 0), "LOW": (8192, 4, 64), "MEDIUM": (32768, 8, 256),
            "HIGH": (65536, 16, 1024), "ULTRA": (262144, 64, 1024)}
GEOMETRY_LIMIT = 128 << 20
QUAD_BYTES = 59 * 4


def _integrated(p):
    return bool(p.get("orient_grid") or p.get("lights") or p.get("shadow_steps", 5) != 5 or p.get("scatter_steps") or p.get("history")
                or p.get("edge_sensitivity") or p.get("interaction_group"))


def geometry(emitter, name):
    """Return aligned ribbon bytes, reconstruction bytes, shared density bytes and dispatch groups."""
    physics = emitter.get("gpu_physics")
    if physics is not None and not isinstance(physics, dict):
        raise BuildError(f"Invalid physics declaration in {name}")
    medium = physics or {}
    resolution = medium.get("resolution", 0)
    if type(resolution) is not int or resolution != 0 and not 8 <= resolution <= 128:
        raise BuildError(f"Invalid reconstruction resolution in {name}")
    renderer = emitter.get("renderer", "sprite")
    if isinstance(renderer, str):
        renderer = renderer.lower()
    if medium.get("cloth_surface"):
        n, cols = emitter.get("max_particles", 4096), medium.get("columns", 8)
        if (type(n) is not int or type(cols) is not int or cols < 2 or n < 2 * cols or n % cols
                or str(medium.get("solver")).lower() != "cloth" or renderer != "sprite" or emitter.get("local_space")):
            raise BuildError(f"Invalid cloth surface in {name}")
        faces = (cols - 1) * (n // cols - 1)
        return 0, ((2 * faces + 3) & ~3) * QUAD_BYTES, 16, (faces + 63) // 64
    if not resolution and renderer != "ribbon":
        return 0, 0, 0, 0
    n = emitter.get("max_particles", 4096)
    if type(n) is not int or n < 1:
        raise BuildError(f"Invalid particle capacity in {name}")
    if resolution:
        solver = medium.get("solver")
        if not isinstance(solver, str) or solver.lower() not in ("liquid", "smoke", "fire"):
            raise BuildError(f"Reconstruction requires liquid, smoke or fire in {name}")
        if renderer != "sprite" or emitter.get("local_space", False):
            raise BuildError(f"Reconstruction requires a world-space sprite in {name}")
        liquid = solver.lower() == "liquid"
        if liquid and resolution > 48:
            raise BuildError(f"Liquid resolution exceeds 48 in {name}")
        cells = resolution ** (3 if liquid else 2)
        quads = cells * (3 if liquid else 1)
        groups = (cells + 63) // 64
        if liquid:
            iso = medium.get("iso", .35)
            if type(iso) not in (int, float) or not .001 <= iso <= 64:
                raise BuildError(f"Invalid liquid isovalue in {name}")
            # Match the runtime float and Q12 threshold. The grid still uses every cell.
            threshold = int(unpack("f", pack("f", iso))[0] * 4096)
            phases = medium.get("phases", [])
            if not isinstance(phases, list) or any(not isinstance(p, dict) for p in phases):
                raise BuildError(f"Invalid phase table in {name}")
            if not any("heat_to" in p or "cool_to" in p for p in phases):
                quads = min(quads, 6 * (n * 8 * 4096 // threshold))
            groups = 2 * groups + (n + 63) // 64
        fraction = medium.get("phase_fraction", 0)
        if type(fraction) not in (int, float) or not 0 <= fraction <= 1 or (not liquid and fraction):
            raise BuildError(f"Invalid phase fraction in {name}")
        density = cells * (16 if medium.get("phases") else 8 if fraction else 4) if liquid else 0
        if not liquid and _integrated(medium):
            groups *= 2
        return 0, ((quads + 3) & ~3) * QUAD_BYTES, density, groups
    subdivisions = emitter.get("subdivisions", 1)
    if type(subdivisions) is not int or subdivisions < 1:
        raise BuildError(f"Invalid ribbon subdivisions in {name}")
    return ((n * subdivisions + 3) & ~3) * QUAD_BYTES, 0, 0, 0


def limits(scene):
    if "budget" not in scene:
        quality = scene.get("quality", "HIGH")
        if not isinstance(quality, str) or quality not in PROFILES:
            raise BuildError("Unknown physics profile")
        return quality, PROFILES[quality], {}
    budget = scene["budget"]
    keys = ("slots", "world_windows", "event_routes")
    if ("quality" in scene or not isinstance(budget, dict) or set(budget) - {*keys, "solver_slots"}
            or not all(k in budget for k in keys)):
        raise BuildError("Use a preset quality or one complete custom budget")
    caps = tuple(budget[k] for k in keys)
    for k, v, maximum in zip(keys, caps, PROFILES["ULTRA"]):
        if type(v) is not int or not 0 <= v <= maximum:
            raise BuildError(f"budget.{k} must be an integer in 0..{maximum}")
    overrides = budget.get("solver_slots", {})
    if not isinstance(overrides, dict):
        raise BuildError("budget.solver_slots must be an object")
    schema = ROOT / "skills/lumenfx-vfx/references/gpu-physics.schema.json"
    solvers = decode(schema.read_bytes(), "gpu_physics")["properties"]["solver"]["enum"]
    for name, n in overrides.items():
        if name not in solvers or type(n) is not int or not 0 <= n <= caps[0]:
            raise BuildError(f"Invalid solver or capacity in budget.solver_slots.{name}")
    return "CUSTOM", caps, overrides


def measure(project, scene):
    """Resolved positions are emitter anchors in blocks. Counts without anchors give a range."""
    import math

    if (not isinstance(scene, dict) or type(scene.get("version")) is not int or scene["version"] != 1
            or set(scene) - {"version", "quality", "budget", "instances"}):
        raise BuildError("Expected scene version 1 with instances and optional quality or budget")
    quality, caps, overrides = limits(scene)
    instances = scene.get("instances")
    if not isinstance(instances, list) or not instances:
        raise BuildError("Expected non-empty instance list")
    solver_counts = Counter()
    windows, types, unresolved = set(), set(), set()
    routes = slots = groups = unknown = 0
    external_routes = vapor_routes = return_routes = 0
    ribbon_bytes = medium_bytes = medium_scratch = medium_groups = 0
    history_bytes = 0
    documents = {}
    for i, item in enumerate(instances):
        if not isinstance(item, dict) or set(item) - {"effect", "count", "at"}:
            raise BuildError(f"instances[{i}]: unknown instance fields")
        name, count, at = item.get("effect"), item.get("count", 1), item.get("at")
        match = RESOURCE.fullmatch(name) if isinstance(name, str) else None
        if not match or type(count) is not int or not 1 <= count <= 65535:
            raise BuildError(f"instances[{i}]: invalid effect or count")
        if "at" in item:
            if (not isinstance(at, list) or len(at) != 3
                    or not all(type(v) in (int, float) and -30_000_000 <= v <= 30_000_000 for v in at)):
                raise BuildError(f"instances[{i}]: expected three finite coordinates")
            at = tuple(map(math.floor, at))
        path = "assets/%s/lumenfx/effects/%s.json" % match.groups()
        if path not in project.files:
            raise BuildError(f"instances[{i}]: missing effect {name}")
        if name not in documents:
            documents[name] = decode(project.files[path], name)
        kinds = set()
        medium_groups_seen = set()
        cooling_targets = Counter()
        for em in documents[name].get("emitters", []):
            ribbon, reconstructed, density, dispatch = geometry(em, name)
            ribbon_bytes += ribbon * count
            medium_bytes += reconstructed * count
            medium_scratch = max(medium_scratch, density)
            medium_groups += dispatch * count
            physics = em.get("gpu_physics")
            if physics is None:
                continue
            res = physics.get("resolution", 0)
            if res and str(physics.get("solver")).lower() == "liquid" and physics.get("interaction_group"):
                group = physics["interaction_group"]
                if type(group) is not int:
                    raise BuildError(f"Invalid liquid group in {name}")
                if group in medium_groups_seen:
                    # Shared clear and contour passes. Every inlet retains its own splat.
                    medium_groups -= 2 * ((res ** 3 + 63) // 64) * count
                else:
                    medium_groups_seen.add(group)
            if res and str(physics.get("solver")).lower() in ("smoke", "fire") and _integrated(physics):
                group = physics.get("interaction_group", 0)
                if type(group) is not int:
                    raise BuildError(f"Invalid medium group in {name}")
                if group and group in medium_groups_seen:
                    medium_groups -= dispatch * count
                else:
                    history_bytes += 32 * res * res * count
                    medium_groups_seen.add(group)
            n = em.get("max_particles", 4096)
            if type(n) is not int or n < 1 or not isinstance(physics, dict) or not isinstance(physics.get("solver"), str):
                raise BuildError(f"Invalid physics declaration in {name}")
            solver_counts[physics["solver"].lower()] += n * count
            slots += n * count
            groups += ((n + 63) // 64) * count
            if "on_event" in physics:
                routes += count
                event = physics["on_event"]
                if not isinstance(event, dict):
                    raise BuildError(f"Invalid event route in {name}")
                if event.get("external"):
                    external_routes += count
            if "vapor" in physics:
                vapor = physics["vapor"]
                if not isinstance(vapor, dict):
                    raise BuildError(f"Invalid vapor route in {name}")
                vapor_routes += count
                if vapor.get("condense") is not None:
                    target = vapor.get("target")
                    if not isinstance(target, str):
                        raise BuildError(f"Invalid return target in {name}")
                    cooling_targets[target] += 1
                    if cooling_targets[target] > 4:
                        raise BuildError(f"Too many return routes to {target} in {name}")
                    return_routes += count
            radius = physics.get("world_radius", 0)
            if radius:
                kinds.add((radius, physics.get("entity_collisions", False)))
        if at is None:
            unknown += len(kinds) * count
            unresolved.update(kinds)
        else:
            types.update(kinds)
            windows.update((at, kind) for kind in kinds)
    minimum = len(windows) + len(unresolved - types)
    maximum = len(windows) + unknown
    # The scheduler dispatches transfer passes over all active tiles, once per batch.
    # Report a full-admission estimate independently from the single-pass dispatch cap.
    transfer_passes = 3 if return_routes else 2 if vapor_routes else 0
    slot_cap, window_cap, route_cap = caps
    exceeded = [label for label, use, cap in (
        ("slots", slots, slot_cap), ("world_windows", minimum, window_cap),
        ("event_routes", routes, route_cap), ("workgroups", groups, 65535),
        ("geometry_bytes", ribbon_bytes + medium_bytes, GEOMETRY_LIMIT)) if use > cap]
    exceeded.extend(f"solver_slots.{name}" for name, cap in sorted(overrides.items())
                    if solver_counts[name] > cap)
    return dict(quality=quality, limits=dict(slots=slot_cap, world_windows=window_cap,
                event_routes=route_cap, solver_slots=dict(sorted(overrides.items()))), slots=slots, solver_slots=dict(sorted(solver_counts.items())),
                particle_bytes=slots * 64, scratch_bytes=slots * 96, workgroups=groups,
                geometry_bytes=ribbon_bytes + medium_bytes, geometry_limit=GEOMETRY_LIMIT,
                ribbon_bytes=ribbon_bytes, medium_bytes=medium_bytes, medium_scratch_bytes=medium_scratch,
                density_binding_bytes=max(16, medium_scratch) if medium_bytes else 0,
                medium_workgroups=medium_groups, volume_history_bytes=history_bytes,
                external_event_routes=external_routes, vapor_routes=vapor_routes, return_routes=return_routes,
                transfer_workgroups=transfer_passes * groups,
                world_windows=[minimum, maximum], event_routes=routes, exceeded=exceeded,
                status="over" if exceeded else "depends_on_positions" if maximum > window_cap else "within")
