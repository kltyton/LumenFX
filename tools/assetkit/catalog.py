"""Compare compiled client declarations to assumptions used by the offline budget planner."""
from hashlib import sha256
from pathlib import Path
from .compose import BuildError, ROOT, decode
from .scene import PROFILES


def check_catalog(path):
    raw = Path(path).read_bytes()
    doc = decode(raw, "runtime-catalog")
    schema = ROOT / "skills/lumenfx-vfx/references/gpu-physics.schema.json"
    props = decode(schema.read_bytes(), "gpu_physics")["properties"]
    solvers = props["solver"]["enum"]
    triggers = props["on_event"]["properties"]["type"]["enum"]
    expected = {
        "format": 1,
        "solvers": {s: i for i, s in enumerate(solvers)},
        "triggers": [t.upper() for t in triggers],
        "slots_windows_routes": {k: list(v) for k, v in PROFILES.items()},
        "scratch_bytes": 96,
    }
    for k, v in expected.items():
        if doc.get(k) != v or type(doc.get(k)) is not type(v):
            raise BuildError(f"Runtime catalog mismatch: {k}")
    programs = doc.get("programs")
    if not isinstance(programs, dict):
        raise BuildError("Missing runtime kernel metadata")
    for kind in ("SimStep", "Physics", "Events", "EmitSprites", "EmitRibbons"):
        name = "LumenFXJson" + kind
        program = programs.get(name)
        if not isinstance(program, dict) or program.get("workgroup") != [64, 1, 1]:
            raise BuildError(f"Unsupported kernel or workgroup: {name}")
        bindings = program.get("bindings")
        if not isinstance(bindings, list) or not bindings:
            raise BuildError(f"Missing bindings: {name}")
        seen = set()
        for b in bindings:
            if (not isinstance(b, dict) or not isinstance(b.get("name"), str) or not b["name"]
                    or b.get("access") not in ("UNIFORM", "READ_ONLY", "WRITE_ONLY", "READ_WRITE")
                    or not all(type(b.get(k)) is int and b[k] >= 0 for k in ("set", "vk", "gl"))):
                raise BuildError(f"Invalid binding: {name}")
            keys = {("vk", b["set"], b["vk"]), ("gl", b["access"] == "UNIFORM", b["gl"]), ("name", b["name"])}
            if seen.intersection(keys):
                raise BuildError(f"Duplicate binding: {name}.{b['name']}")
            seen.update(keys)
    return {"format": doc["format"], "sha256": sha256(raw).hexdigest()}
