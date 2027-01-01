import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from zipfile import ZipFile

from .compose import BuildError, Project, ROOT
from .scene import GEOMETRY_LIMIT, measure


class MediumBudget(TestCase):
    examples = ROOT / "tools/graph/examples"

    def test_profile_graph_import_and_zip_roundtrip(self):
        with TemporaryDirectory() as work:
            source = self.examples / "bronze.lfxgraph"
            dest = Path(work) / "profile.zip"
            project = Project(Path(work) / "cache").include(source)
            report = project.build(dest, metadata={"pack": {"description": "profile", "pack_format": 34}})
            self.assertEqual(1, Project(Path(work) / "cache").include(source).hits)
            self.assertEqual(report["effects"], {})
            self.assertEqual(report["surfaces"]["lfx_lab:bronze"]["targets"]["entities"], ["minecraft:copper_golem"])
            with ZipFile(dest) as z:
                self.assertEqual(sorted(z.namelist()), ["assets/lfx_lab/lumenfx/entity_surfaces/bronze.json", "pack.mcmeta"])
            data = Project().include(dest).include(self.examples / "chime.lfxgraph").inspect()
            self.assertEqual(data["surfaces"], report["surfaces"])
            self.assertIn("lfx_lab:chime", data["effects"])
            self.assertFalse(data["errors"])

    def test_missing_profile_texture(self):
        p = Project()
        p.add("assets/m/lumenfx/entity_surfaces/a.json", json.dumps({
            "targets": {"entities": ["minecraft:slime"]},
            "textures": {"normal": "other:textures/a.png"},
        }).encode())
        self.assertEqual(p.inspect()["missing"], ["assets/other/textures/a.png"])
        p.add("assets/other/textures/a.png", b"asset")
        self.assertFalse(p.inspect()["missing"])

    def test_reconstruction_graph_and_ordinary_ribbons_share_geometry(self):
        p = Project().include(self.examples / "medium.lfxgraph")
        p.add_effect("test:beams", {"emitters": [
            {"renderer":"ribbon", "max_particles":5, "subdivisions":3},
            {"renderer":"sprite", "max_particles":256, "gpu_physics":{"solver":"liquid", "resolution":16}},
            {"renderer":"sprite", "max_particles":256, "gpu_physics":{"solver":"fire", "resolution":9}},
        ]})
        result = measure(p, {"version":1, "instances":[{"effect":"lfx_lab:medium","count":2},{"effect":"test:beams"}]})
        self.assertEqual(result["ribbon_bytes"], 16 * 236)
        self.assertEqual(result["medium_bytes"], (2 * 3 * 24**3 + 3 * 16**3 + 84) * 236)
        self.assertEqual(result["geometry_bytes"], result["ribbon_bytes"] + result["medium_bytes"])
        self.assertEqual(result["medium_workgroups"], 2 * (216 * 2 + 8) + 2 * 64 + 4 + 2)
        self.assertEqual(result["medium_scratch_bytes"], 8 * 24**3)
        self.assertEqual(result["geometry_limit"], GEOMETRY_LIMIT)
        self.assertEqual(result["status"], "within")

    def test_overlapping_liquid_tails(self):
        project = Project().include(ROOT / "examples/gpu-medium-pack")
        items = [dict(effect="lfx_lab:" + name, count=4) for name in ("liquid_shell", "two_phase")]
        result = measure(project, dict(version=1, instances=items))
        self.assertEqual(result["geometry_bytes"], 4 * (39012 + 34616) * 236)
        self.assertEqual(result["medium_scratch_bytes"], 8 * 32**3)
        self.assertEqual(result["medium_workgroups"], 8 * (512 * 2 + 8))
        self.assertNotIn("geometry_bytes", result["exceeded"])

    def test_medium_admission_and_validation(self):
        def calculate(solver, resolution, n=1, iso=.35, **extra):
            p = Project()
            p.add_effect("test:medium", {"emitters":[dict(max_particles=128, gpu_physics=dict(
                solver=solver, resolution=resolution, iso=iso), **extra)]})
            return measure(p, {"version":1, "instances":[dict(effect="test:medium", count=n)]})
        self.assertEqual(calculate("liquid", 48)["status"], "within")
        self.assertEqual(calculate("liquid", 48)["medium_scratch_bytes"], 4 * 48**3)
        self.assertEqual(calculate("liquid", 48, 2)["geometry_bytes"], 2 * 17556 * 236)
        self.assertEqual(calculate("liquid", 48, 2, .001)["exceeded"], ["geometry_bytes"])
        for invalid in (0, -1, False, 65):
            with self.assertRaises(BuildError):
                calculate("liquid", 48, iso=invalid)
        with self.assertRaises(ValueError):
            calculate("liquid", 48, iso=float("nan"))  # fails before scene validation in canonical JSON
        self.assertEqual(calculate("smoke", 128, 3)["medium_scratch_bytes"], 0)
        self.assertEqual(calculate("smoke", 128, 3)["density_binding_bytes"], 16)
        for solver, resolution in [("liquid", 7), ("liquid", 49), ("boids", 8), ("smoke",129), ("fire", True)]:
            with self.assertRaises(BuildError):
                calculate(solver, resolution)
        for forbidden in [{"local_space":True},{"renderer":"ribbon"}]:
            with self.assertRaises(BuildError):
                calculate("liquid", 8, **forbidden)
