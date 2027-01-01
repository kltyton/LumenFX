"""Generated skinned instancing fixtures. No external assets or running game required."""
import json
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from ..assetkit.compose import Project
from ..assetkit.rig import batch_budget
from .document import Document, _glb
from .geometry import sample
from .motion import Scene
from .pack import Materials, bake
from .test_gltf import glb
from .test_morph import make_rig


def source(folder, *, rigid=False):
    path = make_rig(folder, rigid=rigid)
    doc, buf = _glb(path.read_bytes())
    root, raw = json.loads(doc), bytearray(buf)

    def stream(kind, code, values, norm=False):
        raw.extend(bytes(-len(raw) % 4))
        block = np.array(values, dtype={5126: '<f4', 5125: '<u4', 5121: 'u1'}[code]).tobytes()
        root['accessors'].append(dict(componentType=code, type=kind, count=len(values), normalized=norm,
                                      bufferView=len(root['bufferViews'])))
        root['bufferViews'].append(dict(buffer=0, byteOffset=len(raw), byteLength=len(block)))
        raw.extend(block)
        return len(root['accessors']) - 1

    attrs = dict(TRANSLATION=stream('VEC3', 5126, [[2, -1, 0], [-2, 0, 1]]),
                 SCALE=stream('VEC3', 5126, [[1, -1, 1], [2, 3, 1]]),
                 _ID=stream('SCALAR', 5125, [0x80000021, 0xFFFFFFFF]),
                 _COLOR=stream('VEC4', 5121, [[255, 128, 0, 255], [0, 64, 255, 64]], True))
    ext = 'EXT_mesh_gpu_instancing'
    root['nodes'][0]['extensions'] = {ext: dict(attributes=attrs)}
    root['extensionsUsed'].append(ext)
    root['extensionsRequired'] = [ext]
    if not rigid:
        # The skinned mesh node transform must not be applied to either copy.
        root['nodes'][0]['translation'] = [800, 300, 900]
        root['nodes'].append(dict(translation=[2, 0, 3], scale=[.75, 1, 1]))
        root['scenes'][0]['nodes'].append(3)
        inverse = np.eye(4)
        inverse[1, 3] = -1
        root['skins'][0] = dict(joints=[1, 3], inverseBindMatrices=stream('MAT4', 5126, [inverse.T, np.eye(4)]))
        joints = stream('VEC4', 5121, [[0, 1, 0, 0]] * 3)
        weights = stream('VEC4', 5121, [[255, 0, 0, 0], [128, 127, 0, 0], [0, 255, 0, 0]], True)
        for prim in root['meshes'][0]['primitives']:
            prim['attributes'].update(JOINTS_0=joints, WEIGHTS_0=weights)
        prim['attributes']['TANGENT'] = stream('VEC4', 5126, [[1, 0, 0, -1]] * 3)
        prim['targets'][0]['TANGENT'] = stream('VEC3', 5126, [[0, 1, 0]] * 3)
    root['buffers'][0]['byteLength'] = len(raw)
    path.write_bytes(glb(root, bytes(raw)))
    return path


def export(folder):
    return bake(source(folder), folder / 'pack', 'qa:rig', skin_node=[0], clip=0, fps=4,
                time=.25, skin_playback='compact', morph_targets=True)


class BatchTests(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.base = Path(folder.name)

    def test_joint_order_and_tangents(self):
        result = export(self.base)
        skin = result['skins']['qa:rig/node_0']
        self.assertEqual(skin['instances']['format'], 'LFI2')
        self.assertEqual(skin['playback']['joint_nodes'], [1, 3])
        self.assertEqual(skin['attributes']['channels'], ['_COLOR', '_ID'])
        folder = self.base / 'pack/assets/qa/lumenfx/skins/rig'
        data = (folder / 'node_0.lfmorph').read_bytes()
        self.assertEqual(data[:4], b'LFM2')
        rows = np.frombuffer(data, '<f4', offset=74).reshape(2, 6, 10)
        np.testing.assert_array_equal(rows[:, 3, 6:], [[1, 0, 0, -1], [0, 1, 0, 0]])
        np.testing.assert_array_equal(rows[0, :3, 9], np.ones(3))
        doc = Document(self.base / 'mixed.glb')
        pose = Scene(doc).pose(.25, 0)
        mat = Materials(doc, None, set())
        mat.begin_pose(pose)
        pos, normals, tangent, signs, _, _, indices, _ = sample(pose, mat)
        np.testing.assert_allclose(pos[[0, 2, 6, 8]], [[2.5, -1, 3], [3.5, -2, 3], [-1.5, 0, 4], [.5, 3, 4]])
        np.testing.assert_allclose(np.sum(normals * tangent, axis=1), 0, atol=1e-6)
        np.testing.assert_array_equal(signs[[3, 9]], [1, -1])
        np.testing.assert_array_equal(indices.reshape(-1, 3)[[0, 2]], [[0, 2, 1], [6, 7, 8]])

    def test_assetkit_links_and_ranges(self):
        export(self.base)
        project = Project().include(self.base / 'pack')
        report = project.inspect()
        self.assertFalse(report['errors'] or report['missing'])
        info = report['rigs']['qa:rig/node_0']
        self.assertEqual(info['lfmorph']['gpu']['buffers']['tangents'], 96)
        self.assertEqual(info['lfattributes']['channels']['_ID']['component_type'], 5125)
        self.assertTrue(info['lfattributes']['channels']['_COLOR']['normalized'])
        prefix = 'assets/qa/lumenfx/skins/rig/node_0.'
        for suffix, off, value in [('lfattributes', 12, bytes(32)), ('lfattributes', 44, bytes(2)),
                                   ('lfattributes', 58, struct.pack('<f', 2.0)), ('lfmorph', 110, bytes(4)),
                                   ('lfmorph', 350, struct.pack('<f', -1.0))]:
            key = prefix + suffix
            original = project.files[key]
            project.files[key] = original[:off] + value + original[off+len(value):]
            with self.subTest(suffix=suffix, offset=off):
                self.assertTrue(project.inspect()['errors'])
            project.files[key] = original
        self.assertEqual(struct.unpack_from('<2I', project.files[prefix + 'lfattributes'], -8), (0x80000021, 0xFFFFFFFF))

    def test_single_rigid_and_skeletal_groups(self):
        for rigid in (True, False):
            with self.subTest(rigid=rigid):
                project = Project().add_gltf(source(self.base, rigid=rigid), 'qa:rig', skin_node=[0])
                report = project.inspect()
                self.assertFalse(report['missing'] or report['errors'])
                self.assertEqual(set(report['rigs']['qa:rig/node_0']), {'lfinstances', 'lfattributes'})
                plan = report['rigs']['qa:rig/node_0']['lfinstances']['merged']
                self.assertEqual(plan['buffers_per_full_batch']['placements'], 128)
                self.assertNotIn('tangents', plan['buffers_per_full_batch'])

    def test_allocation_and_split(self):
        export(self.base)
        report = Project().include(self.base / 'pack').inspect()['rigs']['qa:rig/node_0']
        group = report['lfinstances']
        plan = group['merged']
        self.assertEqual(plan['copies_per_batch'], 2)
        self.assertEqual(plan['batches'], 1)
        self.assertEqual(plan['total_bytes'], 1972)
        self.assertLess(plan['total_bytes'], group['all_placed_morph_bytes'])
        self.assertEqual(plan['buffers_per_full_batch']['tangents'], 192)
        self.assertEqual(plan['particle_surface']['dynamic_area_bytes'], 8)

        # Larger topologies exercise both caps and a final one-copy group
        # without allocating the full geometry in this arithmetic unit test.
        def plan_for(vertices, faces):
            header = struct.pack('<4s5I', b'LFSK', 1, vertices, 2, vertices, faces * 3)
            return batch_budget(header, 5)
        split = plan_for(200_000, 8192)
        self.assertEqual((split['copies_per_batch'], split['batches']), (2, 3))
        self.assertEqual(split['particle_surface']['dynamic_area_bytes'], (3 + 2 * 256 + 128) * 4)
        self.assertIsNone(plan_for(3, 16_385)['particle_surface'])
        self.assertEqual(plan_for(3, 500_001)['copies_per_batch'], 1)
        self.assertNotIn('expanded_indices', plan_for(3, 500_001)['buffers_per_full_batch'])
