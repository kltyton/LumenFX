import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from validate_lumenfx_effect import validate_effect


def errors(config, **fields):
    emitter = dict(name="a", renderer="sprite", material="m", max_particles=128,
                   gpu_physics={"solver": "fire", **config})
    emitter.update(fields)
    data = dict(schema_version="v2", materials={"m": {"blend": "alpha"}}, emitters=[emitter])
    return {f.code for f in validate_effect(data, "fixture")[0] if f.severity == "ERROR"}


class PhysicsValidation(unittest.TestCase):
    def test_schema_alias_and_grid(self):
        self.assertFalse(errors({}))
        self.assertFalse(errors({"solver": "shallow_water", "columns": 16}))

    def test_direct_and_scene_routes(self):
        scene = {"lights": [{"color": [1, 0, 0]}]}
        self.assertFalse(validate_effect(scene, "scene")[0])
        root = Path(__file__).resolve().parents[3]
        import json
        doc = json.loads((root / "tools/graph/examples/boids.json").read_text(encoding="utf-8"))
        self.assertFalse(validate_effect(doc, "direct", target="opengl_direct")[0])

    def test_invalid_inputs(self):
        for config in [{"columns": 3}, {"range": 0.01}, {"neighbors": 1.2}, {"neighbors": True},
                       {"foo": 1}, {"wave_drive": 2}, {"environment": 5}, {"entity_collisions": True}, {"wind": [1, 2, float("nan")]}]:
            with self.subTest(config=config):
                self.assertIn("GPU_PHYSICS", errors(config))
        self.assertIn("GPU_PHYSICS", errors({}, simulation_policy="cpu_compatible"))
        self.assertIn("GPU_PHYSICS", errors({"world_radius": 1}, local_space=True))
        self.assertIn("GPU_BUDGET", errors({}, max_particles=131072))

    def test_lattice(self):
        self.assertFalse(errors({"solver": "soft_body", "volume": .8, "self_collision": True}))
        self.assertFalse(errors({"solver": "cloth", "bend": .75, "pin_end": True}))
        for config in [{"volume": .5}, {"solver": "rope", "pin_end": 1}, {"solver": "contact", "self_collision": True},
                       {"solver": "cloth", "bend": 2}, {"solver": "soft_body", "bend": .2}]:
            self.assertIn("GPU_PHYSICS", errors(config))

    def test_bound_event_source(self):
        import json
        root = Path(__file__).resolve().parents[3]
        data = json.loads((root / "examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/impact_spray.json").read_text())
        def issues():
            return {f.code for f in validate_effect(data, "links", tier="showcase")[0] if f.severity == "ERROR"}
        self.assertFalse(issues())
        event = data["emitters"][1]["gpu_physics"]["on_event"]
        event["limit"] = 257
        self.assertIn("GPU_PHYSICS", issues())
        event["source"] = "impact"
        self.assertIn("GPU_EVENT_SOURCE", issues())
        event["limit"] = 2
        event["source"] = "cascade"
        data["emitters"][0]["gpu_physics"]["world_radius"] = 0
        self.assertIn("GPU_EVENT_SOURCE", issues())
        event["type"] = "death"
        self.assertFalse(issues())
