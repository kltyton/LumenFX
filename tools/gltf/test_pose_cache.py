"""LFP1 source samples and bind topology. The two-panel rig also fits BlenderSkinCheck."""
import hashlib
import json
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest
import zipfile

import numpy as np

from .pack import bake
from .test_gltf import fixture, glb


def panels(directory):
    """Generate an independent reference for the existing streaming and resident GPU test."""
    data, views, accessors = bytearray(), [], []

    def stream(kind, values, component=5126):
        raw = np.array(values, dtype='<f4' if component == 5126 else '<u2').tobytes()
        data.extend(bytes(-len(data) % 4))
        views.append(dict(buffer=0, byteOffset=len(data), byteLength=len(raw)))
        data.extend(raw)
        accessors.append(dict(type=kind, count=len(values), componentType=component, bufferView=len(views)-1))
        return len(accessors)-1

    positions = [[0, 0, 0], [1, 0, 0], [1, 1, 0], [0, 1, 0]]
    xyz = stream('VEC3', positions)
    accessors[xyz].update(min=[0, 0, 0], max=[1, 1, 0])
    uv = stream('VEC2', [p[:2] for p in positions])
    indices = stream('SCALAR', [0, 1, 2, 0, 2, 3], 5123)
    weights = stream('VEC4', [[1, 0, 0, 0]] * 4)
    prims = []
    for joint in (0, 1):
        attrs = dict(POSITION=xyz, TEXCOORD_0=uv, WEIGHTS_0=weights,
                     JOINTS_0=stream('VEC4', [[joint, 0, 0, 0]] * 4, 5123))
        prims.append(dict(attributes=attrs, indices=indices, material=joint))
    times = stream('SCALAR', [0, 1])
    accessors[times].update(min=[0], max=[1])
    output = stream('VEC3', [[1, 0, 0], [1, 2, 0]])
    clip = dict(samplers=[dict(input=times, output=output)],
                channels=[dict(sampler=0, target=dict(node=2, path='translation'))])
    root = dict(asset=dict(version='2.0'), scene=0, scenes=[dict(nodes=[0, 1])],
                nodes=[dict(mesh=0, skin=0), dict(translation=[0, 0, 1], children=[2]), dict(translation=[1, 0, 0])],
                skins=[dict(joints=[1, 2])], meshes=[dict(primitives=prims)], animations=[clip],
                materials=[dict(pbrMetallicRoughness=dict(baseColorFactor=[0, .25, .5, 1])), {}],
                accessors=accessors, bufferViews=views, buffers=[dict(byteLength=len(data))])
    path = directory / 'panels.glb'
    path.write_bytes(glb(root, data))
    pack = directory / 'pack'
    report = bake(path, pack, 'qa:panels', clip=0, fps=5, skin_node=[0], skin_playback='compact')
    base = pack / 'assets/qa/lumenfx'
    with zipfile.ZipFile(directory / 'arm.zip', 'x') as z:
        for suffix in ('lfmesh', 'lfskin', 'lfpose'):
            sub = 'meshes' if suffix == 'lfmesh' else 'skins'
            z.write(base / sub / f'panels/node_0.{suffix}', f'assets/qa/lumenfx/{sub}/arm.{suffix}')
    expected = [[x + j, y + j * t * .4, z + 1] for t in range(5) for j in range(2) for x, y, z in positions]
    (directory / 'expected.bin').write_bytes(np.array(expected, '<f4').tobytes())
    return report


class PoseTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.source = self.folder / 'input.glb'
        self.source.write_bytes(glb(*fixture()))
        self.out = self.folder / 'pack'

    def test_compact(self):
        report = panels(self.folder)
        self.assertEqual((report['frames'], report['mesh_frames']), (5, 1))
        self.assertFalse(report['skins']['qa:panels/node_0']['playback']['animated_morphs'])
        base = self.out / 'assets/qa/lumenfx'
        effect = json.loads((base / 'effects/panels.json').read_bytes())
        self.assertEqual([e['lifetime'] for e in effect['emitters']], [1])
        self.assertFalse((base / 'meshes/panels/frame_001.lfmesh').exists())
        with zipfile.ZipFile(self.folder / 'arm.zip') as z:
            pose = z.read('assets/qa/lumenfx/skins/arm.lfpose')
            skin = z.read('assets/qa/lumenfx/skins/arm.lfskin')
            bind = z.read('assets/qa/lumenfx/meshes/arm.lfmesh')
        self.assertEqual(struct.unpack_from('<4sIIdd32s32s', pose),
                         (b'LFP1', 5, 2, .2, 1, hashlib.sha256(skin).digest(), hashlib.sha256(bind).digest()))
        self.assertEqual(pose[92:220], skin[160:288])
        values = np.frombuffer(pose, '<f4', offset=92).reshape(5, 2, 16)
        np.testing.assert_allclose(values[:, 1, 13], np.arange(5)*.4)
        np.testing.assert_allclose(values[:, :, 14], 1)
        self.assertEqual(struct.unpack_from('<4s6I', bind), (b'LFMH', 3, 1, 8, 12, 1, 2))
        self.assertEqual(bind[576:624], skin[-48:])

    def test_morph_warning_and_trim(self):
        report = bake(self.source, self.out, 'qa:rig', clip=0, fps=4, time=.25,
                      skin_node=[0], skin_playback='poses')
        meta = report['skins']['qa:rig/node_0']['playback']
        self.assertEqual((meta['frames'], meta['duration'], report['mesh_frames']), (3, .75, 3))
        self.assertTrue(meta['animated_morphs'])
        self.assertTrue(any('freezes' in s for s in report['warnings']))
        pose = (self.out / 'assets/qa/lumenfx/skins/rig/node_0.lfpose').read_bytes()
        np.testing.assert_allclose(np.frombuffer(pose, '<f4', offset=92).reshape(3, 16)[:, 12], [.5, 1, 1.5])

    def test_requirements(self):
        for args in (dict(skin_node=[0]), dict(fps=4)):
            with self.assertRaisesRegex(ValueError, 'require --skin-node'):
                bake(self.source, self.out, 'qa:rig', clip=0, skin_playback='poses', **args)
        self.assertFalse(self.out.exists())
