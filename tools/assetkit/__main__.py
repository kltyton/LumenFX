"""Run with python -m tools.assetkit."""
import argparse
import json
from pathlib import Path
import sys
from zipfile import BadZipFile
from .catalog import check_catalog
from .compose import Project, BuildError, atomic, decode, load_checks


def main():
    p = argparse.ArgumentParser(description="Check or combine exported LumenFX assets")
    p.add_argument("inputs", type=Path, nargs="*")
    p.add_argument("--gltf", nargs=2, action="append", default=[], metavar=("EFFECT_ID", "MODEL"))
    p.add_argument("--scene", type=Path, help="Versioned native physics concurrency scenario")
    p.add_argument("--runtime-catalog", type=Path, help="Check the compiled client registry before building")
    p.add_argument("--output", type=Path)
    p.add_argument("--metadata", type=Path)
    p.add_argument("--report", type=Path)
    p.add_argument("--cache", type=Path)
    p.add_argument("--stored", action="store_true")
    p.add_argument("--external", action="append", default=["lumenfx", "minecraft"])
    p.add_argument("--tier", choices=sorted(load_checks().TIERS), default="showcase")
    p.add_argument("--target", choices=["all", "26.2", "opengl_direct"], default="all")
    args = p.parse_args()
    if args.output and not args.metadata:
        p.error("--output requires --metadata path/to/pack.mcmeta")
    if not (args.inputs or args.gltf):
        p.error("Provide an exported pack, a graph or --gltf EFFECT_ID MODEL")
    protected = {s.resolve() for s in args.inputs}
    protected.update(Path(src).resolve() for _, src in args.gltf)
    if args.scene:
        protected.add(args.scene.resolve())
    if args.runtime_catalog:
        protected.add(args.runtime_catalog.resolve())
    if args.metadata:
        protected.add(args.metadata.resolve())
    for out in [args.output, args.report]:
        if out:
            if out.resolve() in protected or any(x.is_dir() and out.resolve().is_relative_to(x / "assets") for x in protected):
                p.error("Outputs must be separate from inputs")
            protected.add(out.resolve())
    project = Project(args.cache, dependencies=args.external, tier=args.tier, target=args.target)
    try:
        catalog = check_catalog(args.runtime_catalog) if args.runtime_catalog else None
        for src in args.inputs:
            project.include(src)
        for effect, src in args.gltf:
            project.add_gltf(Path(src), effect)
        scene = decode(args.scene.read_bytes(), "scene") if args.scene else None
        report = project.inspect(scene=scene)
        ok = not report["errors"] and not report["missing"]
        if args.output and ok:
            report = project.build(args.output, metadata=decode(args.metadata.read_bytes(), "pack.mcmeta"),
                                   compress=not args.stored, scene=scene)
        if catalog:
            report["runtime_catalog"] = catalog
        payload = json.dumps(report, indent=2, ensure_ascii=False) + "\n"
        if args.report:
            atomic(args.report, lambda p: p.write_text(payload, encoding="utf8"))
            print(f"{len(report['effects'])} effects, {len(report['resources'])} files, "
                  f"{len(report['missing'])} missing, {len(report['errors'])} errors, {project.hits} cache hits")
        else:
            print(payload)
        return 0 if ok else 1
    except (OSError, BuildError, BadZipFile) as e:
        print(e, file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())
