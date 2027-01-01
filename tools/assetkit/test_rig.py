"""Cross-check generated companions with the pack dependency and validation path."""
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import struct
import unittest

from .compose import Project, BuildError
from .rig import check_morph
from ..gltf.test_morph import make_rig
from ..gltf.test_instances import batch


class CompanionTest(unittest.TestCase):
    def setUp(self):
        work = TemporaryDirectory()
        self.addCleanup(work.cleanup)
        self.folder = Path(work.name)
        self.project = Project().add_gltf(make_rig(self.folder), "qa:hero", clip=0, fps=4, time=.25,
                                          skin_node=[0], skin_playback="compact", morph_targets=True)
        self.rig = "assets/qa/lumenfx/skins/hero/node_0"

    def test_round_trip(self):
        out = self.folder / "demo.zip"
        before = self.project.build(out, metadata={"pack": {"pack_format": 15, "description": "QA"}})
        loaded = Project().include(out).inspect()
        self.assertEqual(loaded["rigs"], before["rigs"])
        rig = loaded["rigs"]["qa:hero/node_0"]
        self.assertEqual(rig["lfpose"]["joints"], 1)
        self.assertTrue(rig["lfmorph"]["generated_normals"])
        self.assertEqual(rig["lfmorph"]["target_bytes"], 288)
        self.assertTrue(all(part["linked"] for part in rig.values()))

    def test_instance_allocation(self):
        def budget():
            return self.project.inspect()["rigs"]["qa:hero/node_0"]["lfmorph"]["gpu"]
        result = budget()
        self.assertEqual(result["instance_bytes"], 1012)
        self.assertEqual(result["largest_buffer_bytes"], 288)
        self.assertEqual(result["shared_bytes"], 360)
        self.assertEqual(result["additional_instance_bytes"], 652)
        self.assertEqual(result["bytes_per_anchor"], 48)
        self.assertEqual(result["buffers"]["fans"], 72)
        path = self.rig + ".lfmorph"
        data = self.project.files[path]
        self.project.files[path] = data[:68] + bytes(6) + data[74:]
        self.assertEqual(budget()["instance_bytes"], 940)
        self.assertEqual(budget()["shared_bytes"], 288)
        self.assertEqual(budget()["additional_instance_bytes"], 652)
        self.project.files.pop(self.rig + ".lfskin")
        self.project.dependencies = {"qa"}
        self.assertIsNone(budget())

    def test_instance_group(self):
        project = Project().add_gltf(batch(self.folder), "qa:hero", clip=0, fps=4, time=.25,
                                     skin_node=[0], skin_playback="compact", morph_targets=True)
        out = self.folder / "batch.zip"
        project.build(out, metadata={"pack": {"pack_format": 15, "description": "QA"}})
        rig = Project().include(out).inspect()["rigs"]["qa:hero/node_0"]
        group = rig["lfinstances"]
        self.assertTrue(group["linked"])
        self.assertEqual(group["count"], 2)
        self.assertEqual(group["all_morph_bytes"], 1012 + 652)
        self.assertEqual(group["composed_pose_bytes"], 2 * 3 * 64)
        path = self.rig + ".lfinstances"
        data = project.files[path]
        for offset, value in [(0, b"1234"), (4, bytes(4)), (8, b"oops"), (40, struct.pack("<f", float("nan"))),
                              (52, struct.pack("<f", 1.0))]:
            project.files[path] = data[:offset] + value + data[offset+4:]
            self.assertIn("LFI1", str(project.inspect()["errors"]))
        project.files[path] = data
        project.files.pop(self.rig + ".lfmorph")
        self.assertIn(self.rig + ".lfmorph", project.inspect()["missing"])

    def test_lost_bindings(self):
        skin = self.rig + ".lfskin"
        self.project.files.pop(skin)
        self.assertEqual(self.project.inspect()["missing"], [skin])
        with self.assertRaises(BuildError):
            self.project.build(self.folder / "missing.zip", metadata={"pack": {}})
        self.assertFalse((self.folder / "missing.zip").exists())
        self.project.dependencies = {"qa", "minecraft", "lumenfx"}
        report = self.project.inspect()
        self.assertFalse(report["missing"])
        self.assertIn(skin, report["external"])
        self.assertFalse(report["rigs"]["qa:hero/node_0"]["lfmorph"]["linked"])

    def test_incident_corner_limit(self):
        skin = self.project.files[self.rig + ".lfskin"]
        track = self.project.files[self.rig + ".lfmorph"]

        def inspect(repeats, first=0):
            triangles = struct.pack("<III", first, first + 1, first + 2) * repeats
            block = skin[:20] + struct.pack("<I", 3 * repeats) + skin[24:-24] + triangles
            digest = sha256(block)
            return check_morph(track[:24] + digest.digest() + track[56:], digest.hexdigest(), block)

        self.assertTrue(inspect(4096)["generated_normals"])
        with self.assertRaisesRegex(ValueError, "fan exceeds"):
            inspect(4097)
        self.assertTrue(inspect(4097, 3)["generated_normals"])
        with self.assertRaisesRegex(ValueError, "triangle index"):
            inspect(1, 4)

    def test_corrupt(self):
        for ext, offset, replacement, error in (
            ("lfpose", 60, b"wrong", "bind mesh"),
            ("lfpose", 92, b"wrong", "initial pose"),
            ("lfpose", 12, struct.pack("<d", .125), "clocks differ"),
            ("lfmorph", 24, b"wrong", "bind skin"),
            ("lfmorph", 16, struct.pack("<d", .875), "clocks differ"),
            ("lfmorph", 8, struct.pack("<I", 65), "dimensions"),
            ("lfmorph", 56, struct.pack("<f", float("nan")), "weights"),
            ("lfmorph", 68, bytes([2]), "normal flag"),
            ("lfmorph", 74, struct.pack("<f", float("inf")), "vertex"),
        ):
            with self.subTest(ext=ext, offset=offset):
                key = self.rig + "." + ext
                original = self.project.files[key]
                self.project.files[key] = original[:offset] + replacement + original[offset+len(replacement):]
                self.assertIn(error, str(self.project.inspect()["errors"]))
                self.project.files[key] = original
