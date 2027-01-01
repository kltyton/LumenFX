"""Scene light mapping and a small GLB fixture for SpotProbe."""
import json
import math
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from ..assetkit.compose import Project
from .pack import bake
from .test_gltf import glb, scene_fixture
from .test_pointers import animated, LIGHT


def fixture():
    root, data = scene_fixture()
    root['extensions']['KHR_lights_punctual']['lights'][0].update(type='spot', spot={})
    return root, data


def moving(intensity=(2, 4)):
    return animated(fixture(), (LIGHT+'spot/innerConeAngle', [0, .25]),
                    (LIGHT+'spot/outerConeAngle', [.5, 1]), (LIGHT+'intensity', intensity),
                    (LIGHT+'range', [5, 7]), (LIGHT+'color', [[1, .5, 0], [1, 0, 1]]),
                    ('/nodes/1/translation', [[0, 1, 0], [2, 1, 0]]))


class SpotTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.source = Path(temp.name) / 'light.glb'
        self.output = Path(temp.name) / 'pack'

    def convert(self, data, enabled=True):
        self.source.write_bytes(data)
        report = bake(self.source, self.output, 'qa:spot', clip=1, fps=2, spot_lights=enabled)
        project = Project().include(self.output)
        result = project.inspect()
        self.assertFalse(result['errors'] or result['missing'], result)
        effect = json.loads(project.files['assets/qa/lumenfx/effects/spot.json'])
        return report, [e for e in effect['emitters'] if 'unity_renderer' in e]

    def test_animated_spot(self):
        report, emitters = self.convert(moving())
        self.assertEqual(len(emitters), 2)
        light = emitters[1]['unity_renderer']['lights']
        self.assertEqual((light['color'], light['intensity'], light['radius']), ([1, .25, .5], 3., 6.))
        self.assertEqual(emitters[1]['shape']['unity']['position'], [1, 1, 3])
        self.assertAlmostEqual(light['profile']['inner_angle'], math.degrees(.25))
        self.assertAlmostEqual(light['profile']['outer_angle'], math.degrees(1.5))
        self.assertFalse(any('report-only' in w for w in report['warnings']))

    def test_report_only(self):
        report, emitters = self.convert(moving(), False)
        self.assertFalse(emitters)
        self.assertTrue(any('--spot-lights' in w for w in report['warnings']))
        self.assertEqual(len(report['lights']['1']['keys']), 2)

    def test_dark_sample_keeps_time(self):
        _, emitters = self.convert(moving((0, 4)))
        self.assertEqual(len(emitters), 1)
        self.assertEqual(emitters[0]['bursts'][0]['time'], .5)

    def test_fixed_vertical_light(self):
        root, data = fixture()
        root['nodes'][1]['rotation'] = [-math.sqrt(.5), 0, 0, math.sqrt(.5)]
        root['extensions']['KHR_lights_punctual']['lights'][0]['spot']['outerConeAngle'] = math.pi/2
        report, emitters = self.convert(animated((root, data), ('/nodes/0/weights', [0, 1])))
        self.assertEqual(len(emitters), 1)
        light = emitters[0]['unity_renderer']['lights']
        self.assertAlmostEqual(light['profile']['forward'][1], -1)
        self.assertEqual(light['profile']['up'], [1, 0, 0])
        self.assertEqual(light['profile']['outer_angle'], 179)
        self.assertTrue(any('1..179' in w for w in report['warnings']))

    def test_reject_bad_static_cone(self):
        root, data = fixture()
        root['extensions']['KHR_lights_punctual']['lights'][0]['spot']['innerConeAngle'] = 1
        self.source.write_bytes(glb(root, data))
        with self.assertRaisesRegex(ValueError, 'cone angles'):
            bake(self.source, self.output, 'qa:spot', spot_lights=True)
        self.assertFalse(self.output.exists())
