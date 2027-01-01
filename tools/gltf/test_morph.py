"""LFM1 fixture also used by the real OpenGL host."""
import copy
import hashlib
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from .test_gltf import fixture, glb
from .pack import bake


def make_rig(folder, *, rigid=False):
    root, data = fixture()
    prims = root['meshes'][0]['primitives']
    prim = copy.deepcopy(prims[0])
    prims.append(prim)
    # One primitive needs reconstruction. The other has explicit normal deltas.
    for dest, array in [(prim['attributes'], [0, 0, 1]), (prim['targets'][0], [1, 0, 0])]:
        data += bytes(-len(data) % 4)
        dest['NORMAL'] = len(root['accessors'])
        root['accessors'].append(dict(componentType=5126, count=3, type='VEC3', bufferView=len(root['bufferViews'])))
        root['bufferViews'].append(dict(buffer=0, byteOffset=len(data), byteLength=36))
        data += np.tile(array, (3, 1)).astype('<f4').tobytes()
    root['buffers'][0]['byteLength'] = len(data)
    if rigid:
        # The animated parent offsets the local -Y translation. There is no skin.
        del root['skins'], root['nodes'][0]['skin']
        root['scenes'][0]['nodes'] = [2]
        root['nodes'][1]['children'] = [0]
        root['nodes'][0]['translation'] = [0, -1, 0]
        for p in prims:
            del p['attributes']['JOINTS_0'], p['attributes']['WEIGHTS_0']
    path = folder / 'mixed.glb'
    path.write_bytes(glb(root, data))
    return path


def export(folder, *, rigid=False):
    return bake(make_rig(folder, rigid=rigid), folder / 'pack', 'qa:rig', clip=0, fps=4, time=.25,
                skin_node=[0], skin_playback='compact', morph_targets=True)


class MorphTests(unittest.TestCase):
    def test_sparse_trimmed(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            report = export(root)
            info = report['skins']['qa:rig/node_0']['playback']
            self.assertTrue(info['animated_morphs'])
            self.assertFalse(any('freezes' in s for s in report['warnings']))
            folder = root / 'pack/assets/qa/lumenfx/skins/rig'
            skin = (folder / 'node_0.lfskin').read_bytes()
            raw = (folder / 'node_0.lfmorph').read_bytes()
            self.assertEqual(info['morph'], dict(format='LFM1', targets=1, bytes=len(raw)))
            self.assertEqual(struct.unpack_from('<4sIIId32s', raw),
                             (b'LFM1', 6, 1, 3, .75, hashlib.sha256(skin).digest()))
            np.testing.assert_array_equal(np.frombuffer(raw, '<f4', 3, 56), [.25, .5, .75])
            self.assertEqual(raw[68:74], bytes([1, 1, 1, 0, 0, 0]))
            planes = np.frombuffer(raw, '<f4', offset=74).reshape(2, 6, 6)
            np.testing.assert_array_equal(planes[0, :, 2], 0)
            np.testing.assert_array_equal(planes[1, :, 2], [0, 2, 0, 0, 2, 0])
            np.testing.assert_array_equal(planes[1, :, 3], [0, 0, 0, 1, 1, 1])

    def test_unskinned_parent_animation(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            info = export(root, rigid=True)['skins']['qa:rig/node_0']
            self.assertEqual(info['binding'], 'rigid_node')
            self.assertEqual(info['playback']['joint_nodes'], [0])
            folder = root / 'pack/assets/qa/lumenfx/skins/rig'
            skin = (folder / 'node_0.lfskin').read_bytes()
            self.assertEqual(struct.unpack_from('<4s6I', skin), (b'LFSK', 1, 6, 1, 6, 6, 0))
            np.testing.assert_array_equal(np.frombuffer(skin, '<f4', 16, 28).reshape(4, 4), np.eye(4))
            self.assertEqual(skin[156 + 6*32:-24], struct.pack('<If', 0, 1.) * 6)
            pose = (folder / 'node_0.lfpose').read_bytes()
            frames = np.frombuffer(pose, '<f4', offset=92).reshape(3, 16)
            np.testing.assert_array_equal(frames[:, 12:15], [[.5, 0, 3], [1, 0, 3], [1.5, 0, 3]])
            data = (folder / 'node_0.lfmorph').read_bytes()
            self.assertEqual(data[24:56], hashlib.sha256(skin).digest())
            np.testing.assert_array_equal(np.frombuffer(data, '<f4', 3, 56), [.25, .5, .75])
            with self.assertRaisesRegex(ValueError, 'no skinned mesh'):
                bake(root / 'mixed.glb', root / 'legacy', 'qa:rig', skin_node=[0])

    def test_reject_empty_rigid_node(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            root, data = fixture()
            del root['nodes'][0]['skin'], root['meshes'][0]['primitives'][0]['targets']
            root['animations'][0]['channels'].pop()
            source = folder / 'rigid.glb'
            source.write_bytes(glb(root, data))
            with self.assertRaisesRegex(ValueError, 'no morph targets'):
                bake(source, folder / 'bad', 'qa:rig', clip=0, fps=4,
                     skin_node=[0], skin_playback='poses', morph_targets=True)
            self.assertFalse((folder / 'bad').exists())

    def test_reconstructed_fan_limit(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            root, data = fixture()
            prim = root['meshes'][0]['primitives'][0]
            prim['indices'] = len(root['accessors'])
            root['accessors'].append(dict(componentType=5121, count=3 * 4097, type='SCALAR',
                                          bufferView=len(root['bufferViews'])))
            data += bytes(-len(data) % 4)
            root['bufferViews'].append(dict(buffer=0, byteOffset=len(data), byteLength=3 * 4097))
            data += bytes([0, 1, 2]) * 4097
            root['buffers'][0]['byteLength'] = len(data)
            source = folder / 'fan.glb'
            source.write_bytes(glb(root, data))
            with self.assertRaisesRegex(ValueError, 'fan exceeds 4096'):
                bake(source, folder / 'bad', 'qa:rig', clip=0, fps=2,
                     skin_node=[0], skin_playback='compact', morph_targets=True)
            self.assertFalse((folder / 'bad').exists())

    def test_requires_skin_and_animation(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            with self.assertRaisesRegex(ValueError, 'Morph targets require'):
                bake(make_rig(folder), folder / 'pack', 'qa:rig', skin_node=[0], morph_targets=True)
            self.assertFalse((folder / 'pack').exists())
