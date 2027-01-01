import copy
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "scripts"))
from review_lumenfx_orientation import ROLES, describe, review


def sprite(**billboard):
    return dict(name="spark", renderer="sprite", unity_renderer={"billboard": billboard})


class OrientationReview(unittest.TestCase):
    def test_position_does_not_select_facing(self):
        for local in (True, False):
            self.assertEqual(describe(dict(renderer="sprite", local_space=local))["orientation"], "view")
            for axis in ("local", "world", "view", "facing", "velocity"):
                em = dict(sprite(alignment=axis), local_space=local)
                self.assertEqual(describe(em)["orientation"], axis)
                mesh = dict(renderer="mesh", local_space=local, unity_renderer={"mesh_motion": {"alignment": axis}})
                self.assertEqual(describe(mesh)["orientation"], axis)

    def test_billboard_mode_takes_precedence(self):
        for mode, expected in (("VerticalBillboard", "camera_yaw"), ("horizontal", "horizontal"),
                               ("Stretched_Billboard", "stretched"), ("invalid", "unknown")):
            self.assertEqual(describe(sprite(mode=mode, alignment="world"))["orientation"], expected)
        em = sprite(alignment="world")
        em["shape"] = {"unity": {"align_to_direction": True}}
        self.assertEqual(describe(em)["orientation"], "birth_direction")

    def test_native_mesh_defaults_and_view_override(self):
        mesh = dict(renderer="mesh", name="gate", local_space=True)
        self.assertEqual(describe(mesh)["orientation"], "world")
        self.assertEqual(describe(mesh, niagara=True)["orientation"], "mesh_transform")
        mesh["unity_renderer"] = {"tint": [1, 1, 1, 1]}
        self.assertEqual(describe(mesh)["orientation"], "mesh_transform")
        mesh["unity_renderer"]["mesh_motion"] = {"alignment": "world"}
        self.assertFalse(review({"emitters": [mesh]}, role="portal")["review"])
        for mode in ("camera_position", "camera_plane"):
            mesh["mesh"] = {"facing_mode": mode}
            self.assertTrue(review({"emitters": [mesh]}, role="portal")["review"])

    def test_intent_belongs_to_one_layer(self):
        door = dict(sprite(mode="Vertical"), name="door")
        doc = {"emitters": [door, sprite()]}
        original = copy.deepcopy(doc)
        self.assertTrue(review(doc, role="portal", emitter="door")["review"])
        self.assertFalse(review(doc, role="accent", emitter="spark")["review"])
        self.assertNotIn("review", review(doc))
        with self.assertRaises(ValueError):
            review(doc, role="portal")
        with self.assertRaises(ValueError):
            review(doc, emitter="missing")
        self.assertEqual(doc, original)

    def test_host_and_history_are_separate(self):
        trail = {"emitters": [dict(renderer="ribbon", name="wake", local_space=True)]}
        self.assertTrue(review(trail, role="trail")["review"])
        beam = {"emitters": [dict(renderer="beam", name="ray")]}
        self.assertIn("collision", review(beam, role="beam")["review"][0])
        self.assertTrue(review({"emitters": [sprite(alignment="world")]}, role="ground")["review"])

    def test_no_inference_for_compiled_payload_or_other_formats(self):
        doc = {"niagara": {"emitters": [{"name": "n", "gpu_program": {"code": "original"}}]}}
        original = copy.deepcopy(doc)
        self.assertEqual(review(doc)["layers"], [])
        self.assertEqual(doc, original)
        self.assertEqual(describe(dict(sprite(), integrator="niagara"))["orientation"], "source_binding")
        with self.assertRaises(ValueError):
            review({"particle_effect": {}})
        with self.assertRaises(ValueError):
            review(role="bad")
        with self.assertRaises(ValueError):
            review(emitter="unknown")
        for role in ROLES:
            self.assertIn(role, review(role=role)["guide"])


if __name__ == "__main__":
    unittest.main()
