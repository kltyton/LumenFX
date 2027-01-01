"""Compose exported LumenFX assets without interpreting editor metadata."""
from dataclasses import asdict
from hashlib import sha256
import base64
import importlib.util
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED, ZIP_STORED

from .rig import inspect_rigs

ROOT = Path(__file__).resolve().parents[2]
GRAPH = ROOT / "tools/graph"
VALIDATOR = ROOT / "skills/lumenfx-vfx/scripts/validate_lumenfx_effect.py"
EFFECT = re.compile(r"assets/([a-z0-9_.-]+)/lumenfx/effects/([a-z0-9_./-]+)\.json")
SURFACE = re.compile(r"assets/([a-z0-9_.-]+)/lumenfx/entity_surfaces/([a-z0-9_./-]+)\.json")
RESOURCE = re.compile(r"([a-z0-9_.-]+):([a-z0-9_./-]+)")
LIMIT = 512 << 20


class BuildError(ValueError):
    pass


def load_checks():
    name = "_lumenfx_assetkit_validator"
    if name in sys.modules:
        return sys.modules[name]
    spec = importlib.util.spec_from_file_location(name, VALIDATOR)
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


def canonical(obj):
    # Preserve declaration order. The first material may supply render defaults.
    return (json.dumps(obj, ensure_ascii=False, separators=(",", ":"), sort_keys=False, allow_nan=False)
            + "\n").encode()


def unique(pairs):
    result = {}
    for k, v in pairs:
        if k in result:
            raise BuildError(f"Duplicate JSON property {k!r}")
        result[k] = v
    return result


def decode(data, name):
    try:
        value = json.loads(data, object_pairs_hook=unique)
        canonical(value)
        if not isinstance(value, dict):
            raise ValueError("expected object")
        return value
    except (ValueError, UnicodeError) as e:
        raise BuildError(f"{name}: {e}") from e


def safe(path):
    if not re.fullmatch("[a-z0-9_./-]+", path) or any(p in ("", ".", "..") for p in path.split("/")):
        raise BuildError(f"Invalid asset path {path!r}")
    return path


def references(doc, *, surface=False):
    def path(ref, prefix="", suffix=""):
        match = RESOURCE.fullmatch(ref) if isinstance(ref, str) else None
        if not match:
            raise BuildError(f"Invalid resource id {ref!r}")
        ns, ident = match.groups()
        return safe(f"assets/{ns}/{prefix}{ident}{suffix}")

    if surface:
        for ref in doc.get("textures", {}).values():
            if isinstance(ref, str) and ":" in ref:
                yield path(ref)
        return
    for mat in doc.get("materials", {}).values():
        if not isinstance(mat, dict):
            continue
        for key, suffix in (("fragment_shader", ".fsh"), ("vertex_material", ".vsh")):
            if key in mat:
                yield path(mat[key], "shaders/", suffix)
        textures = mat.get("textures", {})
        if isinstance(textures, dict):
            for ref in textures.values():
                if isinstance(ref, str) and ":" in ref:
                    yield path(ref)
    for emitter in doc.get("emitters", []):
        noise = emitter.get("noise")
        if isinstance(noise, dict) and "field" in noise:
            yield path(noise["field"], "lumenfx/vector_fields/", ".lfvf")
        mesh = emitter.get("mesh")
        if isinstance(mesh, dict):
            for entry in mesh.get("entries", []):
                if "asset" in entry:
                    yield path(entry["asset"], "lumenfx/meshes/", ".lfmesh")


def atomic(path, writer):
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=path.parent, delete=False) as tmp:
        temp = Path(tmp.name)
    try:
        writer(temp)
        temp.replace(path)
    finally:
        temp.unlink(missing_ok=True)


class Project:
    """Per-build state. Same-path conflicts fail even across source formats."""
    def __init__(self, cache=None, *, dependencies=("minecraft", "lumenfx"), tier="showcase", target="all"):
        self.files = {}
        self.bytes = 0
        self.cache = Path(cache) if cache else None
        self.dependencies = frozenset(dependencies)
        self.tier, self.target = tier, target
        self.hits = 0
        self.conversions = {}

    def add(self, path, data):
        safe(path)
        if not path.startswith("assets/") or len(path.split("/")) < 3:
            raise BuildError(f"Not a resource {path}")
        if path.endswith((".lfxgraph", ".blend", ".blend1", ".py", ".pyc", ".class", ".jar",
                          ".exe", ".dll", ".java", ".js", ".mjs", ".zip", ".glb", ".gltf")):
            raise BuildError(f"Source or executable inside exported assets: {path}")
        if path in self.files:
            if self.files[path] != data:
                raise BuildError(f"Conflicting definitions for {path}")
            return
        if len(self.files) >= 32768 or self.bytes + len(data) > LIMIT:
            raise BuildError("Project exceeds 32,768 entries or 512 MiB")
        self.files[path] = bytes(data)
        self.bytes += len(data)

    def add_effect(self, effect_id, document):
        match = RESOURCE.fullmatch(effect_id)
        if not match:
            raise BuildError(f"Invalid effect id {effect_id!r}")
        self.add("assets/%s/lumenfx/effects/%s.json" % match.groups(), canonical(document))

    def add_gltf(self, source, effect_id, **options):
        """Bake to a private work directory, retaining compatibility findings outside the runtime ZIP."""
        if effect_id in self.conversions:
            raise BuildError(f"Duplicate glTF conversion {effect_id}")
        try:
            from tools.gltf.pack import bake
            with tempfile.TemporaryDirectory(prefix="lfx-gltf-") as work:
                folder = Path(work) / "pack"
                report = bake(source, folder, effect_id, **options)
                self.include(folder)
                self.conversions[effect_id] = report
        except (ValueError, OSError, LookupError, TypeError, OverflowError, ImportError) as e:
            raise BuildError(f"{effect_id}: {e}") from e
        return self

    def _graph(self, source):
        src = source.read_bytes()
        graph = decode(src, source.name)
        digest = sha256(src)
        for p in sorted(GRAPH.glob("*.mjs")):
            digest.update(p.name.encode())
            digest.update(sha256(p.read_bytes()).digest())
        key = digest.hexdigest()
        cached = self.cache / (key + ".json") if self.cache else None
        output = None
        if cached and cached.is_file():
            try:
                record = decode(cached.read_bytes(), key)
                value = record.get("output")
                if (record.get("input") == key and isinstance(value, dict)
                        and record.get("hash") == sha256(canonical(value)).hexdigest()):
                    output = value
                    self.hits += 1
            except BuildError:
                pass
        if output is None:
            result = subprocess.run(["node", str(GRAPH / "cli.mjs"), "resources", str(source.resolve())],
                                    capture_output=True, timeout=60)
            if result.returncode:
                raise BuildError(result.stderr.decode(errors="replace"))
            output = decode(result.stdout, source.name)
            if cached:
                entry = dict(input=key, output=output, hash=sha256(canonical(output)).hexdigest())
                atomic(cached, lambda p: p.write_bytes(canonical(entry)))
        if "surface" in output:
            match = RESOURCE.fullmatch(graph["id"])
            if not match or "effect" in output:
                raise BuildError(f"Invalid surface graph {source.name}")
            self.add("assets/%s/lumenfx/entity_surfaces/%s.json" % match.groups(), canonical(output["surface"]))
        else:
            self.add_effect(graph["id"], output["effect"])
        for path, encoded in output["assets"].items():
            try:
                data = base64.b64decode(encoded, validate=True)
            except (TypeError, ValueError) as exc:
                raise BuildError(f"Invalid graph payload {path}") from exc
            self.add(path, data)

    def include(self, source):
        src = Path(source)
        if src.is_dir() and (src / "assets").is_dir():
            for f in sorted((src / "assets").rglob("*")):
                if f.is_symlink() or not f.resolve().is_relative_to(src.resolve()):
                    raise BuildError(f"Linked asset {f.name}")
                if f.is_file():
                    if f.stat().st_size > LIMIT:
                        raise BuildError(f"Oversized asset {f.name}")
                    self.add(f.relative_to(src).as_posix(), f.read_bytes())
        elif src.suffix == ".zip":
            with ZipFile(src) as z:
                infos = [i for i in z.infolist() if i.filename.startswith("assets/") and not i.is_dir()]
                if sum(i.file_size for i in infos) > LIMIT or len(infos) > 32768:
                    raise BuildError("Archive exceeds project limit")
                for info in infos:
                    self.add(safe(info.filename), z.read(info))
        elif src.suffix == ".lfxgraph":
            self._graph(src)
        else:
            raise BuildError(f"Expected pack folder, ZIP or .lfxgraph, got {src.name}")
        return self

    def inspect(self, *, scene=None):
        effects, errors, missing, external = {}, [], set(), set()
        surfaces = {}
        for key, data in sorted(self.files.items()):
            profile = SURFACE.fullmatch(key)
            match = profile or EFFECT.fullmatch(key)
            if not match:
                continue
            name = ":".join(match.groups())
            document = decode(data, name)
            try:
                if not profile:
                    findings, summary = load_checks().validate_effect(document, name, self.target, self.tier)
                refs = sorted(set(references(document, surface=bool(profile))))
            except (ValueError, TypeError, KeyError, AttributeError, IndexError) as e:
                raise BuildError(f"{name}: {e}") from e
            for path in refs:
                if path not in self.files:
                    (external if path.split("/")[1] in self.dependencies else missing).add(path)
            if profile:
                if not isinstance(document.get("targets"), dict) or not document["targets"]:
                    errors.append(name + " missing entity surface targets")
                surfaces[name] = dict(dependencies=refs, targets=document.get("targets"))
                continue
            effects[name] = dict(summary=summary, dependencies=refs, diagnostics=list(map(asdict, findings)))
            errors.extend(name + " " + f.code for f in findings if f.severity == "ERROR")
        digests = {k: sha256(v).hexdigest() for k, v in sorted(self.files.items())}
        rigs = inspect_rigs(self.files, digests, self.dependencies, errors, missing, external)
        if not effects and not surfaces and not rigs:
            errors.append("No native effect definitions found")
        report = dict(version=1, effects=effects, errors=errors, missing=sorted(missing), external=sorted(external),
                    bytes=self.bytes, cache_hits=self.hits,
                    resources=digests)
        if rigs:
            report["rigs"] = rigs

        if self.conversions:
            report["conversions"] = dict(self.conversions)
        if surfaces:
            report["surfaces"] = surfaces
        if scene is not None and not errors:
            from .scene import measure
            report["scene"] = measure(self, scene)
            errors.extend("Scene budget exceeded: " + item for item in report["scene"]["exceeded"])
        return report

    def build(self, output, *, metadata, compress=True, scene=None):
        report = self.inspect(scene=scene)
        if report["errors"] or report["missing"]:
            raise BuildError(json.dumps([report["errors"], report["missing"]], ensure_ascii=False))
        if not isinstance(metadata.get("pack"), dict):
            raise BuildError("Missing pack.mcmeta pack object")
        files = dict(self.files)
        files["pack.mcmeta"] = canonical(metadata)
        def archive(tmp):
            with ZipFile(tmp, "w") as z:
                for name, data in sorted(files.items()):
                    entry = ZipInfo(name, (1980,1,1,0,0,0))
                    entry.external_attr = 0o100644 << 16
                    entry.create_system = 3
                    z.writestr(entry, data, compress_type=ZIP_DEFLATED if compress else ZIP_STORED)
        dest = Path(output)
        if dest.suffix.lower() != ".zip":
            raise BuildError("Pack output must end in .zip")
        atomic(dest, archive)
        report["pack_sha256"] = sha256(dest.read_bytes()).hexdigest()
        return report
