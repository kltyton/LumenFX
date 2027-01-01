import json
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

from .catalog import check_catalog
from .compose import BuildError, ROOT
from .scene import PROFILES


class CatalogTest(TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.path = Path(folder.name) / "registry.json"
        props = json.loads((ROOT / "skills/lumenfx-vfx/references/gpu-physics.schema.json").read_text(
            encoding="utf8"))["properties"]
        self.row = dict(name="data", access="READ_ONLY", set=0, vk=0, gl=0)
        self.kernel = dict(workgroup=[64, 1, 1], bindings=[self.row])
        self.doc = dict(format=1, solvers={s:i for i,s in enumerate(props["solver"]["enum"])},
                        triggers=["SPAWN", "DEATH", "COLLISION"], slots_windows_routes=PROFILES,
                        scratch_bytes=96, programs={"LumenFXJson" + k: self.kernel for k in
                            ("SimStep", "Physics", "Events", "EmitSprites", "EmitRibbons")})

    def check(self, **changes):
        self.path.write_text(json.dumps(dict(self.doc, **changes)), encoding="utf8")
        return check_catalog(self.path)

    def test_mismatch(self):
        self.assertEqual(len(self.check()["sha256"]), 64)
        for k in ("format", "solvers", "triggers", "slots_windows_routes", "scratch_bytes", "programs"):
            with self.assertRaisesRegex(BuildError, "mismatch|Missing"):
                self.check(**{k: None})
        self.kernel["workgroup"] = [32, 1, 1]
        with self.assertRaisesRegex(BuildError, "workgroup"):
            self.check()

    def test_binding_spaces(self):
        self.kernel["bindings"].append(dict(self.row, vk=1, name="uniform", access="UNIFORM"))
        self.check()
        for change in (dict(vk=0), dict(access="WRITE_ONLY"), dict(name="data")):
            self.kernel["bindings"][1] = dict(dict(self.row, vk=1, name="uniform", access="UNIFORM"), **change)
            with self.assertRaisesRegex(BuildError, "Duplicate"):
                self.check()
