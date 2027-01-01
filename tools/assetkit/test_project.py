import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase
from zipfile import ZipFile

from tools.assetkit.compose import ROOT, BuildError, Project, decode, load_checks


class Assembly(TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work = Path(temp.name)
        self.out = self.work / "out.zip"
        self.metadata = {"pack": {"pack_format": 34, "description": "Test"}}
        self.src = ROOT / "tools/graph/examples/boids.lfxgraph"

    def test_folder_zip_and_cache(self):
        p = Project(self.work / "cache").include(self.src).include(ROOT / "examples/gpu-physics-pack")
        info = p.build(self.out, metadata=self.metadata)
        examples = ROOT / "examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects"
        expected = {"lfx_lab:" + path.stem for path in examples.glob("*.json")}
        self.assertIn("lfx_lab:impact_spray", expected)
        self.assertEqual(expected | {"lumenfx_graph:boids"}, info["effects"].keys())
        self.assertEqual(0, p.hits)
        q = Project(self.work / "cache").include(self.src).include(self.out)
        self.assertEqual(1, q.hits)
        self.assertEqual(info["pack_sha256"], q.build(self.work / "second.zip", metadata=self.metadata)["pack_sha256"])
        with ZipFile(self.out) as z:
            self.assertFalse(any(n.endswith((".lfxgraph", ".mjs", ".blend")) for n in z.namelist()))
            self.assertEqual(z.read("pack.mcmeta").strip()[:1], b"{")
        next((self.work / "cache").glob("*.json")).write_text("{", encoding="utf8")
        self.assertEqual(0, Project(self.work / "cache").include(self.src).hits)

    def test_dependencies_across_namespaces_and_no_partial_output(self):
        p = Project().include(ROOT / "examples/gpu-lighting-pack")
        name = "assets/lfx_lighting/lumenfx/meshes/studio.lfmesh"
        mesh = p.files.pop(name)
        self.out.write_bytes(b"keep")
        self.assertIn(name, p.inspect()["missing"])
        with self.assertRaises(BuildError):
            p.build(self.out, metadata=self.metadata)
        self.assertEqual(b"keep", self.out.read_bytes())
        p.add(name, mesh)
        self.assertFalse(p.inspect()["missing"])

    def test_blocked_input(self):
        p = Project()
        for path in ["assets/x/../../oops", "assets/m/old.blend", "assets/b/b.py", "other/a", "assets//z"]:
            with self.assertRaises(BuildError):
                p.add(path, b"test")
        p.add("assets/foo/file", b"bytes")
        with self.assertRaises(BuildError):
            p.add("assets/foo/file", b"different")
        with self.assertRaises(BuildError):
            decode(b'{"x":2,"x":3}', "fixture")

    def test_order_and_cross_pack_link(self):
        doc = json.loads((ROOT / "tools/graph/examples/boids.json").read_bytes())
        mat = next(iter(doc["materials"].values()))
        mat["textures"] = {"Sampler0": "dep:textures/icon.png"}
        doc["materials"] = {"z": mat, "a": {"blend":"alpha"}}
        doc["emitters"][0]["material"] = "z"
        p = Project()
        p.add_effect("sdk:simple", doc)
        self.assertEqual(["assets/dep/textures/icon.png"], p.inspect()["missing"])
        self.assertEqual(["z","a"], list(json.loads(next(iter(p.files.values())))["materials"]))
        p.add("assets/dep/textures/icon.png", b"dependency resolution only")
        self.assertEqual([], p.inspect()["missing"])

    def test_graph_binary_resources_and_cache_integrity(self):
        src = self.src.with_name("whorl.lfxgraph")
        cache = self.work / "cache"
        first = Project(cache).include(src)
        path = "assets/lumenfx_graph/lumenfx/vector_fields/whorl/flow.lfvf"
        self.assertEqual(first.files[path][:4], b"LFVF")
        self.assertEqual(len(first.files[path]), 48 + 8 * 17 * 13 * 17)
        report = first.build(self.out, metadata=self.metadata)
        self.assertFalse(report["missing"] or report["errors"])
        again = Project(cache).include(src)
        self.assertEqual(again.hits, 1)
        self.assertEqual(again.files, first.files)
        entry = next(cache.glob("*.json"))
        doc = json.loads(entry.read_bytes())
        doc["output"]["assets"][path] = ""
        entry.write_text(json.dumps(doc), encoding="utf8")
        repaired = Project(cache).include(src)
        self.assertEqual(repaired.hits, 0)
        self.assertEqual(repaired.files, first.files)

    def test_unbound_kernel(self):
        with self.assertRaisesRegex(BuildError, "consumer"):
            Project().include(self.src.with_name("wave.lfxgraph"))


class ParserParity(TestCase):
    def test_color_stops(self):
        doc = json.loads((ROOT / "tools/graph/examples/boids.json").read_bytes())
        validate = load_checks().validate_effect
        self.assertFalse(validate(doc, "boids")[1]["error_count"])
        doc["emitters"][0]["color"]["stops"][0]["color"] = [1,2]
        self.assertIn("INVALID_COLOR_STOP", [f.code for f in validate(doc, "boids")[0]])

    def test_complete_export_is_optional_but_rotation_checked(self):
        doc = json.loads((ROOT / "examples/gpu-lighting-pack/assets/lfx_lighting/lumenfx/effects/studio.json").read_bytes())
        validate = load_checks().validate_effect
        self.assertFalse(validate(doc, "studio")[1]["error_count"])
        self.assertTrue(validate(doc, "studio", full_mesh_export=True)[1]["error_count"])
        doc["emitters"][0]["mesh"]["entries"][0]["rotation"] = [0,0,0]
        self.assertIn("INVALID_MESH_ROTATION", [f.code for f in validate(doc, "studio")[0]])

    def test_unknown_material_is_still_an_error(self):
        doc = json.loads((ROOT / "tools/graph/examples/boids.json").read_bytes())
        del doc["materials"]
        self.assertIn("UNKNOWN_MATERIAL_REF", [f.code for f in load_checks().validate_effect(doc, "boids")[0]])
