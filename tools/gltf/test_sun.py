"""Expose an authored directional light to the actual Studio material shader."""
import importlib.util
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from .pack import bake
from .test_gltf import scene_fixture
from .test_pointers import animated, LIGHT
from .test_studio_gpu import VERTEX


def sun(*tracks):
    root, data = scene_fixture()
    root['extensions']['KHR_lights_punctual']['lights'][0] = dict(type='directional')
    root['materials'][0] = dict(emissiveFactor=[.075]*3, extensions={
        'KHR_materials_clearcoat': dict(clearcoatFactor=.2, clearcoatRoughnessFactor=.3),
        'KHR_materials_sheen': dict(sheenColorFactor=[.2]*3)})
    root['extensionsUsed'].extend(['KHR_materials_clearcoat', 'KHR_materials_sheen'])
    return animated((root, data), *tracks)


class SunTests(unittest.TestCase):
    def export(self, payload, **kwargs):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        folder = Path(temp.name)
        source = folder / 'light.glb'
        source.write_bytes(payload)
        report = bake(source, folder / 'pack', 'qa:sun', clip=1, fps=4, **kwargs)
        effect = json.loads((folder / 'pack/assets/qa/lumenfx/effects/sun.json').read_bytes())
        return report, effect['materials']

    def test_constant_slots_and_unselected(self):
        data = sun((LIGHT+'intensity', [3, 0], 'STEP'))
        report, materials = self.export(data, material_mode='studio', studio_sun=1)
        self.assertEqual(len(materials), 1)
        self.assertEqual(report['lights']['1']['sampled_states'], 1)
        self.assertEqual(report['lights']['1']['binding'], 'studio_mesh')
        report, _ = self.export(data)
        self.assertTrue(any('Unselected directional' in w for w in report['warnings']))
        for options in [dict(studio_sun=1), dict(studio_sun=0, material_mode='studio'),
                        dict(sun_scale=0), dict(studio_sun=7, material_mode='studio')]:
            with self.subTest(options=options), self.assertRaises(ValueError):
                self.export(data, **options)

    @unittest.skipUnless(importlib.util.find_spec('moderngl'), 'Optional ModernGL not installed')
    def test_gpu_direction_and_rgb(self):
        import moderngl as gl
        ctx = gl.create_standalone_context(require=430)
        self.addCleanup(ctx.release)
        target = ctx.simple_framebuffer((32, 32), components=4, dtype='f4')
        target.use()
        ubo = ctx.buffer(np.asarray([0, 0, 0, 0, 0, 1, .6, .25], 'f4').tobytes())
        ubo.bind_to_uniform_block(0)

        def draw(payload, scale=1.):
            _, materials = self.export(payload, material_mode='studio', studio_sun=1, sun_scale=scale, ambient=0)
            values = []
            for mat in materials.values():
                program = ctx.program(vertex_shader=VERTEX, fragment_shader=mat['custom_glsl'])
                vao = ctx.vertex_array(program, [])
                target.clear()
                vao.render(mode=gl.TRIANGLES, vertices=3)
                pixels = np.frombuffer(target.read(components=4, dtype='f4'), np.float32).reshape(-1, 4)
                self.assertTrue(np.isfinite(pixels).all())
                values.append(pixels[:, :3].mean(axis=0))
                vao.release()
                program.release()
            return np.array(values)

        colors = sun((LIGHT+'color', [[1, 0, 0], [0, 1, 0]]), (LIGHT+'intensity', [2, 1]))
        rgb = draw(colors)
        self.assertTrue(np.all(np.diff(rgb[:, 0]) < 0) and np.all(np.diff(rgb[:, 1]) > 0))
        np.testing.assert_allclose(rgb[:, 2], rgb[0, 2], atol=1e-6)
        scaled = draw(colors, .5)
        np.testing.assert_allclose(scaled - rgb[0, 2], (rgb - rgb[0, 2]) * .5, atol=2e-5)
        turn = draw(sun(('/nodes/1/rotation', [[0, 0, 0, 1], [0, 1, 0, 0]])))
        self.assertGreater(turn[0, 0], turn[1, 0])
        np.testing.assert_allclose(turn[-1], rgb[0, 2], atol=2e-5)
        print('Studio directional light', ctx.info['GL_RENDERER'], 'mean RGB', rgb.tolist(),
              'rotated red', turn[:, 0].tolist())
