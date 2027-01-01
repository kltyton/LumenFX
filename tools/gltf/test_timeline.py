"""Numeric checks on authored motion through LFMesh, LFSK and native emitter serialization."""
from copy import deepcopy
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from .document import Document
from .motion import Scene
from .pack import bake
from .test_gltf import fixture, glb
from .timeline import Timeline


def rig():
    root, data = fixture()
    for i, name in enumerate(('body', 'tip', 'arm')):
        root['nodes'][i]['name'] = name
    root['nodes'].append({'name': 'marker', 'translation': [0, 2, 0]})
    root['nodes'][1]['children'] = [3]
    other = deepcopy(root['animations'][0])
    root['animations'].append(other)
    for track, kind, values in [(0, 'VEC3', [[4, 1, 0], [4, 1, 0]]), (1, 'SCALAR', [0, 0])]:
        data += bytes(-len(data) % 4)
        binary = np.array(values, dtype='<f4').tobytes()
        other['samplers'][track]['output'] = len(root['accessors'])
        root['accessors'].append(dict(componentType=5126, type=kind, count=2, bufferView=len(root['bufferViews'])))
        root['bufferViews'].append(dict(buffer=0, byteOffset=len(data), byteLength=len(binary)))
        data += binary
    root['buffers'][0]['byteLength'] = len(data)
    return glb(root, data)


def example():
    return dict(version=1, duration=1, layers=[
        {'clip': 0}, {'clip': 1, 'fade_in': .5, 'fade_out': .5, 'branches': ['arm']}
    ], events=[{'time': .375, 'name': 'impact', 'node': 'marker', 'offset': [0, 0, .5],
                'flash': {'color': [3, .5, .2], 'lifetime': .1, 'radius': 5}},
               {'time': .125, 'name': 'prepare', 'node': 1}])


def light_asset():
    root, data = fixture()
    root['extensionsUsed'] += ['KHR_lights_punctual', 'KHR_animation_pointer']
    root['extensionsRequired'] = ['KHR_animation_pointer']
    root['extensions'] = {'KHR_lights_punctual': {'lights': [dict(type='point', range=4)]}}
    root['nodes'][2]['extensions'] = {'KHR_lights_punctual': dict(light=0)}
    clip = dict(samplers=[], channels=[])
    root['animations'].append(clip)
    for field, kind, values in [('intensity', 'SCALAR', [0, 4]), ('range', 'SCALAR', [2, 6]),
                                ('color', 'VEC3', [[1, 0, 0], [0, 0, 1]])]:
        data += bytes(-len(data) % 4)
        binary = np.array(values, dtype='<f4').tobytes()
        pointer = f'/extensions/KHR_lights_punctual/lights/0/{field}'
        target = dict(path='pointer', extensions={'KHR_animation_pointer': dict(pointer=pointer)})
        clip['channels'].append(dict(sampler=len(clip['samplers']), target=target))
        clip['samplers'].append(dict(input=4, output=len(root['accessors'])))
        root['accessors'].append(dict(componentType=5126, type=kind, count=2, bufferView=len(root['bufferViews'])))
        root['bufferViews'].append(dict(buffer=0, byteOffset=len(data), byteLength=len(binary)))
        data += binary
    root['buffers'][0]['byteLength'] = len(data)
    return root, data


class TimelineTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.path = self.folder / 'rig.glb'
        self.path.write_bytes(rig())
        self.scene = Scene(Document(self.path))
        self.out = self.folder / 'pack'

    def test_pack_and_off_grid_event(self):
        side = self.folder / 'timeline.json'
        side.write_text(json.dumps(example()), encoding='utf8')
        report = bake(self.path, self.out, 'test:swing', fps=4, timeline=side, root_motion=1)
        self.assertEqual([k['position'][0] for k in report['root_motion']], [0, 2.25, 4, 2.75])
        base = self.out / 'assets/test/lumenfx'
        frame = (base / 'meshes/swing/frame_001.lfmesh').read_bytes()
        np.testing.assert_allclose(np.frombuffer(frame, '<f4', 9, 44), [2.25, 0, 3, 3.25, 0, 3.5, 2.25, 1, 3])
        a, b = report['timeline']['events']
        self.assertNotIn('emitter', a)
        self.assertEqual(a['name'], 'prepare')
        self.assertEqual(b['position'], [3.1875, 3, 3.5])
        emitters = json.loads((base / 'effects/swing.json').read_bytes())['emitters']
        self.assertEqual(len(emitters), 5)
        flash = emitters[-1]
        self.assertEqual(flash['name'], b['emitter'])
        self.assertEqual(flash['shape']['unity']['position'], b['position'])
        self.assertEqual(flash['bursts'][0]['time'], .375)
        self.assertEqual(flash['light']['radius_scale'], 5)
        self.assertEqual(flash['start_color'], [3, .5, .2, 1])

    def test_trim_and_gpu_pose(self):
        report = bake(self.path, self.out, 'test:pose', time=.25, timeline=example(), fps=4, skin_node=[0])
        self.assertEqual(report['frames'], 3)
        self.assertEqual([e['seconds'] for e in report['timeline']['events']], [.125])
        payload = (self.out / 'assets/test/lumenfx/skins/pose/node_0.lfskin').read_bytes()
        np.testing.assert_equal(np.frombuffer(payload, '<f4', 16, 92)[12:], [2.25, 1, 3, 1])
        self.assertEqual(np.frombuffer(payload, '<f4', 24, 156).reshape(3, 8)[1, 2], .5)

    def test_clocks_masks_and_smoothing(self):
        spec = example()
        spec['layers'][0].update(loop=True, speed=2, offset=.25)
        spec['layers'][1].update(nodes=[1], curve='smooth')
        del spec['layers'][1]['branches']
        spec['layers'].append({'clip': 1, 'nodes': ['body'], 'weight': .5, 'start': .5, 'end': .875})
        t = Timeline(self.scene, spec)
        # .125 / .5 is a quarter fade -> .15625 smooth weight. Base time is .5.
        self.assertEqual(t.pose(.125).worlds[1][0, 3], 1.46875)
        self.assertEqual(t.pose(.125).locals[0]['weights'][0], .5)
        self.assertEqual(t.pose(.5).locals[0]['weights'][0], .125)
        self.assertEqual(t.pose(.875).locals[0]['weights'][0], 0)
        self.assertEqual(t.pose(1).worlds[1][0, 3], .5)
        self.assertNotIn('weights', self.scene.nodes[0])

    def test_quaternion_and_socket_offset(self):
        times = np.array([0., 1.])
        q = np.array([[[0., 0., 0., 1.]], [[0., 0., 1., 0.]]])
        self.scene.channels[2] = {(1, 'rotation'): (times, q, 'LINEAR')}
        timeline = Timeline(self.scene, dict(version=1, duration=1, layers=[
            dict(clip=2, offset=1, speed=0, weight=.5, nodes=['tip'])
        ], events=[dict(name='spin', time=.4, node='tip', offset=[1, 0, 0])]))
        event = timeline.emit([], 0, True, 1)['events'][0]
        np.testing.assert_allclose(event['position'], [0, 2, 3], atol=1e-7)

    def test_ambiguity_and_bad_fields(self):
        self.scene.nodes[3]['name'] = 'tip'
        for override in [dict(nodes=['tip']), dict(nodes=[99]), dict(nodes=[3]), dict(weight=-.1),
                         dict(loop='yes'), dict(fade_in=.8, fade_out=.5), dict(speed=float('nan')),
                         dict(curve='cubic'), dict(maks=[0])]:
            with self.subTest(override=override), self.assertRaises(ValueError):
                Timeline(self.scene, dict(version=1, duration=1, layers=[dict(clip=0, **override)]))
        for override in [dict(time=1), dict(time=-.1), dict(offset=[0, 0]), dict(flash={'lifetime': 0})]:
            spec = example()
            spec['events'][0].update(override)
            with self.subTest(override=override), self.assertRaises(ValueError):
                bake(self.path, self.out, 'test:invalid', timeline=spec)
        with self.assertRaisesRegex(ValueError, 'replaces'):
            bake(self.path, self.out, 'test:mixed', timeline=example(), clip=0)
        self.assertFalse(self.out.exists())

    def test_budget(self):
        spec = dict(version=1, duration=8, layers=[dict(clip=0, loop=True)],
                    events=[dict(name='pulse', time=1, node=1, flash={})])
        with self.assertRaisesRegex(ValueError, 'combined emitters'):
            bake(self.path, self.out, 'test:limit', timeline=spec, fps=32)
        self.assertFalse(self.out.exists())

    def test_light_pointers(self):
        root, data = light_asset()
        self.path.write_bytes(glb(root, data))
        spec = dict(version=1, duration=1, layers=[dict(clip=1)])
        report = bake(self.path, self.out, 'test:light', timeline=spec, fps=4)
        track = report['lights']['2']
        self.assertEqual(track['source'], {'type': 'point', 'range': 4})
        self.assertEqual(track['keys'][2]['parameters'], dict(color=[.5, 0, .5], intensity=2, range=4))
        fx = json.loads((self.out / 'assets/test/lumenfx/effects/light.json').read_bytes())
        lights = [e for e in fx['emitters'] if e['renderer'] == 'light']
        self.assertEqual([e['bursts'][0]['time'] for e in lights], [.25, .5, .75])
        self.assertEqual([e['light']['radius_scale'] for e in lights], [3, 4, 5])
        self.assertEqual([e['start_color'] for e in lights], [[.75, 0, .25, 1], [1, 0, 1, 1], [.75, 0, 2.25, 1]])

    def test_light_defaults_blend_and_range(self):
        root, data = light_asset()
        self.path.write_bytes(glb(root, data))
        scene = Scene(Document(self.path))
        light = scene.pose(.25, overlay=1, mix=.5).lights[0]
        self.assertEqual(light['color'], [.875, .5, .625])
        self.assertEqual(light['range'], 3.5)
        self.assertEqual(light['intensity'], 1)
        self.assertEqual(scene.pose(.25, overlay=1, mask=[2]).lights, {})
        self.assertEqual(scene.light_sources[0], {'type': 'point', 'range': 4})
        del root['extensions']['KHR_lights_punctual']['lights'][0]['range']
        self.path.write_bytes(glb(root, data))
        with self.assertRaisesRegex(ValueError, 'Undefined light range'):
            Scene(Document(self.path)).clip(1)


if __name__ == '__main__':
    unittest.main()
