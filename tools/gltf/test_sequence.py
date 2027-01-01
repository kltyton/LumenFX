"""LFQ1 from genuinely independent geometries. Includes the offline OpenGL fixture."""
import json
from pathlib import Path
from struct import pack
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from ..assetkit.compose import Project
from ..assetkit.rig import sequence_mesh
from .pack import _mesh
from .sequence import bake_sequence
from .test_gltf import glb


def triangle(path):
    data = pack('<9f', -1, -1, 0, 1, -1, 0, -1, 1, 0)
    root = dict(asset=dict(version='2.0'), scene=0, scenes=[dict(nodes=[0])], nodes=[dict(mesh=0)],
                meshes=[dict(primitives=[dict(attributes=dict(POSITION=0), material=0)])],
                accessors=[dict(componentType=5126, count=3, type='VEC3', bufferView=0,
                                min=[-1, -1, 0], max=[1, 1, 0])],
                bufferViews=[dict(buffer=0, byteLength=len(data))], buffers=[dict(byteLength=len(data))],
                materials=[dict(pbrMetallicRoughness=dict(baseColorFactor=[1, 0, 0, 1]))])
    path.write_bytes(glb(root, data))


def quad(other=False, count=1):
    n = 4 * count
    xyz = np.tile([[-1, -1, 0], [1, -1, 0], [1, 1, 0], [-1, 1, 0]], (count, 1))
    ids = [0, 1, 3, 1, 2, 3] if other else [0, 1, 2, 0, 2, 3]
    ids = np.ravel(np.arange(count)[:, None] * 4 + np.array(ids))
    slots = [('blue', 3), ('blue_edge', 3)] if other else [('green', len(ids))]
    return _mesh.encode(xyz, np.tile([0, 0, 1], (n, 1)), np.tile([1, 0, 0], (n, 1)), np.ones(n),
                        np.tile([0, 0, 1, 1] if other else [0, 1, 0, 1], (n, 1)),
                        [xyz[:, :2] * .5 + .5], ids, slots)


def manifest(folder):
    triangle(folder / 'triangle.glb')
    (folder / 'a.lfmesh').write_bytes(quad())
    (folder / 'b.lfmesh').write_bytes(quad(True))
    (folder / 'repeat.lfmesh').write_bytes(quad())
    frames = [dict(source='triangle.glb', duration=.25), dict(source='a.lfmesh', duration=.125),
              dict(source='b.lfmesh', duration=.125), dict(empty=True, duration=.25),
              dict(source='repeat.lfmesh', duration=.25)]
    path = folder / 'sequence.json'
    path.write_text(json.dumps(dict(version=1, frames=frames)), encoding='utf-8')
    return path


def export(folder):
    return bake_sequence(manifest(folder), folder / 'pack', 'qa:spray')


class SequenceTests(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.base = Path(folder.name)

    def test_native_effect_and_index(self):
        report = export(self.base)
        self.assertEqual((report['frames'], report['unique_meshes'], report['empty_frames']), (5, 3, 1))
        self.assertEqual(report['topology_changes'], 4)
        self.assertEqual(report['resident_bytes'], 268 + 360 + 536)
        project = Project().include(self.base / 'pack')
        result = project.inspect()
        self.assertFalse(result['errors'] or result['missing'], result)
        self.assertEqual(result['rigs']['qa:spray']['lfsequence']['resident_bytes'], report['resident_bytes'])
        effect = json.loads(project.files['assets/qa/lumenfx/effects/spray.json'])
        self.assertEqual([e['bursts'][0]['time'] for e in effect['emitters']], [0., .25, .375, .75])
        self.assertEqual([e['lifetime'] for e in effect['emitters']], [.25, .125, .125, .25])
        self.assertEqual([e['mesh']['entries'][0]['asset'][-3:] for e in effect['emitters']], ['000', '001', '002', '001'])

    def test_kit_rejects_corruption(self):
        export(self.base)
        project = Project().include(self.base / 'pack')
        root = 'assets/qa/lumenfx/meshes/spray'
        index = root + '.lfsequence'
        original = project.files[index]
        for offset, bad in [(0, b'NOPE'), (4, pack('<I', 257)), (12, pack('<I', 1 << 28)),
                            (28, pack('<I', 2048)), (32, bytes(32)), (168, pack('<d', 1.5)),
                            (176, pack('<I', 9)), (192, pack('<d', float('nan')))]:
            with self.subTest(offset=offset):
                project.files[index] = original[:offset] + bad + original[offset+len(bad):]
                self.assertTrue(project.inspect()['errors'])
        project.files[index] = original
        ref = root + '/frame_001.lfmesh'
        project.files[ref] = quad(True)
        self.assertTrue(project.inspect()['errors'])
        del project.files[ref]
        self.assertIn(ref, project.inspect()['missing'])

    def test_invalid_mesh(self):
        original = quad()
        for offset, bad in [(12, 500001), (28, 3), (36, 0), (48, 0x7f800000), (304, 4), (len(original)-4, 5)]:
            with self.subTest(offset=offset), self.assertRaises(ValueError):
                sequence_mesh(original[:offset] + pack('<I', bad) + original[offset+4:])

    def test_reject_before_output(self):
        path = manifest(self.base)
        (self.base / 'large.lfmesh').write_bytes(quad(count=3300))
        for frame in [dict(empty=True), dict(empty=True, duration=.2), dict(source='../unsafe.glb', duration=1),
                      dict(source='large.lfmesh', duration=1), dict(source='a.lfmesh', time=3, duration=.5),
                      dict(source='a.lfmesh', duration=float('nan')), dict(source='a.lfmesh', duration=True)]:
            path.write_text(json.dumps(dict(version=1, frames=[frame])), encoding='utf-8')
            with self.subTest(frame=frame), self.assertRaises(ValueError):
                bake_sequence(path, self.base / 'out', 'qa:spray', gpu_mib=1)
            self.assertFalse((self.base / 'out').exists())
