"""Shared KHR_animation_pointer properties through timelines, caches and render resources."""
from copy import deepcopy
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from .document import Document
from .motion import Scene
from .pack import bake
from .test_gltf import fixture, glb, scene_fixture, studio_fixture


PBR = '/materials/0/pbrMetallicRoughness/'
LIGHT = '/extensions/KHR_lights_punctual/lights/0/'


def animated(asset, *tracks):
    root, data = asset
    root['extensionsUsed'].append('KHR_animation_pointer')
    clip = dict(samplers=[], channels=[])
    root['animations'].append(clip)
    for path, keys, *mode in tracks:
        data += bytes(-len(data) % 4)
        array = np.asarray(keys)
        if array.dtype == np.uint8:
            raw, code = array.tobytes(), 5121
        else:
            raw, code = array.astype('<f4').tobytes(), 5126
        kind = 'SCALAR' if array.ndim == 1 else f'VEC{array.shape[1]}'
        target = dict(path='pointer', extensions={'KHR_animation_pointer': dict(pointer=path)})
        clip['channels'].append(dict(sampler=len(clip['samplers']), target=target))
        clip['samplers'].append(dict(input=4, output=len(root['accessors']), interpolation=mode[0] if mode else 'LINEAR'))
        root['accessors'].append(dict(componentType=code, type=kind, count=len(array), bufferView=len(root['bufferViews'])))
        root['bufferViews'].append(dict(buffer=0, byteOffset=len(data), byteLength=len(raw)))
        data += raw
    root['buffers'][0]['byteLength'] = len(data)
    return glb(root, data)


class PointerTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.source = self.folder / 'rig.glb'
        self.out = self.folder / 'pack'
        self.files = self.out / 'assets/qa/lumenfx'

    def test_timed_materials_and_uv(self):
        self.source.write_bytes(animated(scene_fixture(),
            (PBR+'roughnessFactor', [1, 0]), (PBR+'metallicFactor', [0, 1]),
            (PBR+'baseColorFactor', [[1, 0, 0, .5], [0, 1, 0, 1]]),
            (PBR+'baseColorTexture/extensions/KHR_texture_transform/offset', [[.25, 0], [.75, .5]]),
            ('/materials/0/extensions/KHR_materials_emissive_strength/emissiveStrength', np.array([4, 0], np.uint8))))
        report = bake(self.source, self.out, 'qa:hero', fps=2,
                      timeline=dict(version=1, duration=1, layers=[dict(clip=1)]))
        fx = json.loads((self.files / 'effects/hero.json').read_bytes())
        frame = fx['emitters'][1]
        mat = frame['material']
        self.assertEqual(frame['mesh']['entries'][0]['materials'][0]['default_material'], mat)
        self.assertEqual(fx['materials'][mat]['parameters'][2:], [.5, .5])
        self.assertEqual(len(report['materials']), 2)
        self.assertIn('vec3(2.0,1.0,0.0)', fx['materials'][mat]['custom_glsl'])
        raw = (self.files / 'meshes/hero/frame_001.lfmesh').read_bytes()
        self.assertIn(mat.encode(), raw)
        np.testing.assert_allclose(np.frombuffer(raw, '<f4', 4, 164), [.5, .5, 0, .75])
        np.testing.assert_allclose(np.frombuffer(raw, '<f4', 2, 212), [.5, .25])

    def test_studio_coat_and_uv(self):
        self.source.write_bytes(animated(studio_fixture(),
            ('/materials/0/extensions/KHR_materials_clearcoat/clearcoatFactor', [0, 1]),
            ('/materials/0/normalTexture/scale', [0, 2]),
            (PBR+'baseColorTexture/extensions/KHR_texture_transform/scale', [[1, 1], [0, 1]])))
        bake(self.source, self.out, 'qa:hero', material_mode='studio', clip=1, time=.25)
        fx = json.loads((self.files / 'effects/hero.json').read_bytes())
        shader = fx['materials'][fx['emitters'][0]['material']]['custom_glsl']
        self.assertIn('float coat = 0.25 *', shader)
        self.assertIn('vec3(0.5,0.5,1.0)', shader)
        self.assertIn('vec2(0.75,1.0)', shader)

    def test_pose_local_defaults_and_mask(self):
        root, data = fixture()
        root['materials'][0] = {}
        self.source.write_bytes(animated((root, data), (PBR+'roughnessFactor', [0, 0], 'STEP')))
        scene = Scene(Document(self.source))
        original = deepcopy(scene.doc.root)
        prop = scene.pose(.5, overlay=1, mix=.25).materials[0]
        self.assertEqual(prop['pbrMetallicRoughness']['roughnessFactor'], .75)
        self.assertEqual(scene.pose(.5, overlay=1, mask=[0]).materials, {})
        self.assertEqual(original, scene.doc.root)
        report = bake(self.source, self.out, 'qa:hero', clip=1, fps=8)
        self.assertEqual(len(report['materials']), 1)

    def test_scene_parameters(self):
        root, data = scene_fixture()
        root['extensions']['KHR_lights_punctual']['lights'][0].update(type='spot', spot={})
        self.source.write_bytes(animated((root, data),
            ('/cameras/0/perspective/yfov', [1, 2]), (LIGHT+'spot/innerConeAngle', [0, .25]),
            (LIGHT+'spot/outerConeAngle', [.5, 1])))
        report = bake(self.source, self.out, 'qa:hero', clip=1, fps=2)
        self.assertEqual(report['cameras']['1']['keys'][1]['parameters']['yfov'], 1.5)
        self.assertEqual(report['cameras']['1']['parameters']['yfov'], 1.1)
        self.assertEqual(report['lights']['1']['keys'][1]['parameters']['spot'],
                         dict(innerConeAngle=.125, outerConeAngle=.75))

    def test_matrix_translation_and_single_weight(self):
        root, data = fixture()
        root['nodes'][1] = dict(matrix=np.diag([-1, 2, 3, 1]).reshape(-1).tolist())
        self.source.write_bytes(animated((root, data),
            ('/nodes/1/translation', [[0, 1, 0], [2, 1, 0]]), ('/nodes/0/weights/0', [0, 1])))
        pose = Scene(Document(self.source)).pose(.5, overlay=1, mix=.5)
        np.testing.assert_allclose(pose.worlds[1].diagonal(), [-1, 2, 3, 1])
        np.testing.assert_allclose(pose.worlds[1][:3, 3], [.5, .5, 3])
        np.testing.assert_allclose(pose.locals[0]['weights'], [.25])

    def test_rejected(self):
        for tracks in [
            [('/cameras/0/perspective/zfar', [1, 2])],
            [('/materials/0/normalTexture/scale', [1, 2])],
            [(PBR+'baseColorFactor', [0, 1])],
            [(PBR+'metallicFactor', [-1, 0])],
            [('/nodes/0/weights/1', [0, 1])],
            [('/nodes/0/weights/0', [0, 1]), ('/nodes/0/weights', [1, 0])],
            [('/nodes/0/weights', [1, 0]), ('/nodes/0/weights/0', [0, 1])],
            [(LIGHT+'spot/innerConeAngle', [0, .5])],
            [('/materials/0/doubleSided', [0, 1])],
        ]:
            with self.subTest(tracks=tracks), self.assertRaises(ValueError):
                self.source.write_bytes(animated(scene_fixture(), *tracks))
                bake(self.source, self.out, 'qa:bad', clip=1)
            self.assertFalse(self.out.exists())
