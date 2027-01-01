import base64
import json
from pathlib import Path
import re
import struct
from tempfile import TemporaryDirectory
from unittest import TestCase
from zipfile import ZipFile

from .compose import BuildError, Project, ROOT
from .scene import PROFILES


class TestScene(TestCase):
    @classmethod
    def setUpClass(cls):
        cls.physics = Project().include(ROOT / "examples/gpu-physics-pack")

    def measure(self, *items, quality="HIGH"):
        return self.physics.inspect(scene=dict(version=1, quality=quality, instances=list(items)))["scene"]

    def test_torn_cloth_and_vapor_budget(self):
        cloth = self.measure(dict(effect="lfx_lab:tearable", count=2))
        self.assertEqual(cloth["medium_bytes"], 2 * 332 * 236)
        self.assertEqual(cloth["medium_workgroups"], 2 * 3)
        steam = self.measure(dict(effect="lfx_lab:shared_plume", count=3))
        self.assertEqual(steam["volume_history_bytes"], 3 * 32 * 32 * 32)
        self.assertEqual(steam["medium_workgroups"], 3 * 32)
        self.assertEqual(steam["status"], "within")

    def test_transfer_budget_across_batch(self):
        plain = self.measure(dict(effect="lfx_lab:impact_spray"))
        self.assertEqual((plain["transfer_workgroups"], plain["external_event_routes"]), (0, 0))
        one_way = self.measure(dict(effect="lfx_lab:vapor", count=2))
        self.assertEqual(one_way["transfer_workgroups"], 2 * one_way["workgroups"])
        both = self.measure(dict(effect="lfx_lab:condensation", count=2), dict(effect="lfx_lab:vapor"))
        self.assertEqual((both["return_routes"], both["vapor_routes"]), (2, 3))
        self.assertEqual(both["transfer_workgroups"], 3 * both["workgroups"])

    def test_preset_parity(self):
        code = (ROOT / "common/src/main/java/com/kltyton/lumenfx/api/client/physics/GpuPhysicsBudget.java").read_text()
        values = dict(re.findall(r"public static final int (MAX_\w+) = (\d+);", code))
        presets = {}
        for key, fields in re.findall(r"preset\(Quality\.(\w+), ([A-Z_0-9, ]+)\)", code):
            presets[key] = tuple(int(values.get(a, a)) for a in fields.split(", "))
        self.assertEqual(presets, PROFILES)
        schema = json.loads(Path(__file__).with_name("scene.schema.json").read_text())
        self.assertEqual(set(schema["properties"]["quality"]["enum"]), set(PROFILES))

    def test_repeated_origins_and_unknown_positions(self):
        item = dict(effect="lfx_lab:impact_spray", count=20)
        unknown = self.measure(item)
        self.assertEqual(unknown["status"], "depends_on_positions")
        self.assertEqual(unknown["world_windows"], [1, 20])
        self.assertEqual(unknown["event_routes"], 20)
        self.assertEqual(unknown["slots"], 20 * 1536)
        self.assertEqual(unknown["scratch_bytes"], 96 * 20 * 1536)
        items = [dict(item, count=1, at=[x, 2, 0]) for x in (-.2, -.5, 0, 1.1)]
        self.assertEqual(self.measure(*items)["world_windows"], [3, 3])
        self.assertEqual(self.measure(dict(item, at=[1, 2, 3]))["status"], "within")
        self.assertIn("world_windows", self.measure(*[dict(item, count=1, at=[i, 2, 0])
                                                    for i in range(17)])["exceeded"])

    def test_hard_limits_protect_existing_output(self):
        scene = dict(version=1, instances=[dict(effect="lfx_lab:shoal", count=257)])
        report = self.physics.inspect(scene=scene)
        self.assertEqual(report["scene"]["exceeded"], ["slots"])
        self.assertTrue(report["errors"])
        self.assertEqual(self.measure(*scene["instances"], quality="ULTRA")["status"], "within")
        with TemporaryDirectory() as folder:
            dest = Path(folder) / "pack.zip"
            dest.write_bytes(b"prior")
            with self.assertRaises(BuildError):
                self.physics.build(dest, metadata={"pack": {}}, scene=scene)
            self.assertEqual(dest.read_bytes(), b"prior")

    def test_invalid_scene(self):
        for bad in [dict(effect="lfx_lab:absent"), dict(effect="lfx_lab:shoal", count=True),
                    dict(effect="lfx_lab:shoal", at=None), dict(effect="lfx_lab:shoal", at=[0, 1, float("inf")])]:
            with self.assertRaises(BuildError):
                self.measure(bad)

    def test_custom_limits(self):
        budget = dict(slots=4096, world_windows=4, event_routes=8, solver_slots={"boids": 512})
        item = dict(effect="lfx_lab:shoal", count=2)
        scene = dict(version=1, instances=[item], budget=budget)
        report = self.physics.inspect(scene=scene)
        self.assertEqual(report["scene"]["quality"], "CUSTOM")
        self.assertEqual(report["scene"]["limits"], budget)
        self.assertEqual(report["scene"]["status"], "within")
        scene["instances"].append(dict(item, count=1))
        over = self.physics.inspect(scene=scene)
        self.assertEqual(over["scene"]["exceeded"], ["solver_slots.boids"])
        self.assertTrue(over["errors"])
        for cap in (0, 1, 767):
            sub = dict(budget, solver_slots={"boids": cap})
            self.assertTrue(self.physics.inspect(scene=dict(scene, budget=sub))["errors"])
        for invalid in (None, {}, dict(budget, slots=True), dict(budget, slots=262145),
                        dict(budget, world_windows=65), dict(budget, event_routes=1025),
                        dict(budget, solver_slots={"boids":4097}), dict(budget, solver_slots={"typo": 2})):
            with self.assertRaises(BuildError):
                self.physics.inspect(scene=dict(scene, budget=invalid))
        with self.assertRaises(BuildError):
            self.physics.inspect(scene=dict(scene, quality="LOW"))
        with self.assertRaises(BuildError):
            self.physics.inspect(scene=[])

    def test_custom_schema_parity(self):
        schema = json.loads(Path(__file__).with_name("scene.schema.json").read_text())
        fields = schema["properties"]["budget"]["properties"]
        self.assertEqual(tuple(fields[k]["maximum"] for k in ("slots", "world_windows", "event_routes")),
                         PROFILES["ULTRA"])
        solver = fields["solver_slots"]["propertyNames"]["enum"]
        code = (ROOT / "common/src/main/java/com/kltyton/lumenfx/effect/GpuPhysics.java").read_text()
        names = re.findall(r"([A-Z_]+)\(\d+\)", code.split("enum Solver {")[1].split(";")[0])
        self.assertEqual(solver, [name.lower() for name in names])

    def test_direct_gltf_and_native_project(self):
        positions = struct.pack("<9f", 0,0,0, 1,0,0, 0,1,0)
        data = "data:application/octet-stream;base64," + base64.b64encode(positions).decode()
        doc = dict(asset={"version": "2.0"}, buffers=[dict(uri=data, byteLength=36)],
                   bufferViews=[dict(buffer=0, byteLength=36)],
                   accessors=[dict(bufferView=0, componentType=5126, count=3, type="VEC3", min=[0,0,0], max=[1,1,0])],
                   meshes=[dict(primitives=[dict(attributes={"POSITION": 0})])],
                   nodes=[dict(mesh=0)], scenes=[dict(nodes=[0])], scene=0)
        with TemporaryDirectory() as tmp:
            src, dest = Path(tmp) / "triangle.gltf", Path(tmp) / "bundle.zip"
            src.write_text(json.dumps(doc), encoding="utf8")
            project = Project().add_gltf(src, "lab:triangle").include(ROOT / "examples/gpu-physics-pack")
            with self.assertRaises(BuildError):
                project.add_gltf(src, "lab:triangle")
            report = project.build(dest, metadata={"pack": {"pack_format":34, "description":"composition"}},
                                   scene=dict(version=1, instances=[dict(effect="lab:triangle")]))
            self.assertIn("lab:triangle", report["conversions"])
            self.assertEqual(0, report["scene"]["slots"])
            with ZipFile(dest) as pack:
                self.assertIn("assets/lab/lumenfx/effects/triangle.json", pack.namelist())
                self.assertFalse(any(k.endswith(".gltf") or "report" in k for k in pack.namelist()))
