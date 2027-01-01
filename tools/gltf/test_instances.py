"""Rigid EXT_mesh_gpu_instancing with an animated parent and a sparse shape delta."""
import hashlib
import json
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from .document import _glb
from .pack import bake
from .test_gltf import glb
from .test_morph import make_rig


def batch(folder, change=None):
    path = make_rig(folder, rigid=True)
    source, data = _glb(path.read_bytes())
    root, raw = json.loads(source), bytearray(data)
    attrs = {}
    for key, kind, code, block in [
        ('TRANSLATION', 'VEC3', 5126, struct.pack('<6f', 2, -1, 0, -2, 0, 1)),
        ('ROTATION', 'VEC4', 5120, bytes([0, 0, 0, 127, 0, 0, 90, 90])),
        ('SCALE', 'VEC3', 5126, struct.pack('<6f', 1, -1, 1, 2, 3, 1)),
        ('_ID', 'SCALAR', 5121, bytes([8, 12])),
    ]:
        attrs[key] = len(root['accessors'])
        root['accessors'].append(dict(componentType=code, count=2, type=kind, normalized=code == 5120,
                                      bufferView=len(root['bufferViews'])))
        root['bufferViews'].append(dict(buffer=0, byteOffset=len(raw), byteLength=len(block)))
        raw.extend(block)
    extension = 'EXT_mesh_gpu_instancing'
    root['buffers'][0]['byteLength'] = len(raw)
    root['nodes'][0]['extensions'] = {extension: dict(attributes=attrs)}
    root['extensionsUsed'].append(extension)
    root['extensionsRequired'] = [extension]
    if change:
        change(root, attrs)
    path.write_bytes(glb(root, bytes(raw)))
    return path


def export(folder, change=None):
    return bake(batch(folder, change), folder / 'pack', 'qa:rig', clip=0, fps=4, time=.25,
                skin_node=[0], skin_playback='poses', morph_targets=True)


class InstancingTest(unittest.TestCase):
    def test_placements(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            info = export(folder)
            self.assertEqual(info['mesh_frames'], 3)
            self.assertTrue(any('custom instance' in w for w in info['warnings']))
            self.assertEqual(info['skins']['qa:rig/node_0']['playback']['instances'],
                             dict(format='LFI1', count=2, bytes=168))
            files = folder / 'pack/assets/qa/lumenfx/skins/rig'
            data = (files / 'node_0.lfinstances').read_bytes()
            skin = (files / 'node_0.lfskin').read_bytes()
            self.assertEqual(struct.unpack_from('<4sI32s', data), (b'LFI1', 2, hashlib.sha256(skin).digest()))
            local = np.frombuffer(data, '<f4', offset=40).reshape(2, 4, 4).transpose(0, 2, 1)
            np.testing.assert_allclose(local[0], [[1, 0, 0, 2], [0, -1, 0, -1], [0, 0, 1, 0], [0, 0, 0, 1]])
            np.testing.assert_allclose(local[1], [[0, -3, 0, -2], [2, 0, 0, 0], [0, 0, 1, 1], [0, 0, 0, 1]],
                                       atol=1e-6)
            self.assertEqual(len(list(files.glob('*.lfmorph'))), 1)

    def test_custom_only_batch(self):
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            def change(root, attrs):
                for name in ('TRANSLATION', 'ROTATION', 'SCALE'):
                    attrs.pop(name)
            export(folder, change)
            data = (folder / 'pack/assets/qa/lumenfx/skins/rig/node_0.lfinstances').read_bytes()
            np.testing.assert_array_equal(np.frombuffer(data, '<f4', offset=40).reshape(2, 4, 4), [np.eye(4)] * 2)

    def test_invalid_extensions(self):
        for change, msg in [
            (lambda root, a: root['accessors'][a['_ID']].update(count=1), 'counts'),
            (lambda root, a: root['accessors'][a['ROTATION']].update(normalized=False), 'wrong format'),
            (lambda root, a: root['accessors'][a['SCALE']].update(componentType=5122), 'wrong format'),
            (lambda root, a: a.update(NORMAL=a["TRANSLATION"]), 'Unknown instance'),
            (lambda root, a: root['accessors'][a['TRANSLATION']].update(count=4097), 'instance count'),
            (lambda root, a: a.clear(), 'Invalid instance attributes'),
        ]:
            with self.subTest(msg=msg), TemporaryDirectory() as temp:
                folder = Path(temp)
                with self.assertRaisesRegex(ValueError, msg):
                    export(folder, change)
                self.assertFalse((folder / 'pack').exists())
