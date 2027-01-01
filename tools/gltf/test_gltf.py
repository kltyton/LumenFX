"""Generated, self-contained test assets. No downloads or DCC host needed."""
import base64
from io import BytesIO
import json
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest

import numpy as np
from PIL import Image

from .document import Document
from .geometry import sample
from .motion import Scene, interpolation
from .pack import Materials, bake


def glb(root, data):
    header = json.dumps(root).encode()
    header += b' ' * (-len(header) % 4)
    data += b'\0' * (-len(data) % 4)
    return (struct.pack('<4sIII4s', b'glTF', 2, 28 + len(header) + len(data), len(header), b'JSON')
            + header + struct.pack('<I4s', len(data), b'BIN\0') + data)


def fixture():
    data = bytearray()
    views, accessors = [], []

    def view(raw):
        data.extend(b'\0' * (-len(data) % 4))
        views.append(dict(buffer=0, byteOffset=len(data), byteLength=len(raw)))
        data.extend(raw)
        return len(views)-1

    def floats(kind, values):
        accessors.append(dict(componentType=5126, type=kind, count=len(values),
                              bufferView=view(np.array(values, dtype='<f4').tobytes())))
        return len(accessors)-1

    pos = floats('VEC3', [[0, 0, 0, 8], [1, 0, 0, 9], [0, 1, 0, 10]])
    views[0]['byteStride'] = 16
    accessors[pos].update(min=[0, 0, 0], max=[1, 1, 0])
    accessors.extend([
        dict(type='VEC4', count=3, componentType=5121, bufferView=view(bytes(12))),
        dict(type='VEC4', count=3, componentType=5121, normalized=True,
             bufferView=view(bytes([255, 0, 0, 0]*3))),
        dict(type='VEC3', count=3, componentType=5126, sparse=dict(
            count=1, indices=dict(componentType=5121, bufferView=view(b'\x01')),
            values=dict(bufferView=view(struct.pack('<fff', 0, 0, 2))))),
    ])
    times = floats('SCALAR', [0, 1])
    accessors[times].update(min=[0], max=[1])
    translation = floats('VEC3', [[0, 1, 0], [2, 1, 0]])
    weights = floats('SCALAR', [0, 1])
    inverse = np.eye(4)
    inverse[1, 3] = -1
    bind = floats('MAT4', [inverse.T])
    uv = floats('VEC2', [[0, 0], [1, 0], [0, 1]])
    image = BytesIO()
    Image.new('RGBA', (2, 1), (170, 40, 0, 51)).save(image, 'PNG')
    picture = view(image.getvalue())
    primitive = dict(attributes=dict(POSITION=pos, JOINTS_0=1, WEIGHTS_0=2, TEXCOORD_0=uv),
                     targets=[dict(POSITION=3)], material=0)
    clip = dict(samplers=[dict(input=times, output=translation), dict(input=times, output=weights)],
                channels=[dict(sampler=0, target=dict(node=1, path='translation')),
                          dict(sampler=1, target=dict(node=0, path='weights'))])
    texture = dict(index=0, extensions={'KHR_texture_transform': dict(offset=[.25, 0])})
    root = dict(asset=dict(version='2.0'), scene=0, scenes=[dict(nodes=[0, 2])],
                nodes=[dict(mesh=0, skin=0), dict(translation=[0, 1, 0]),
                       dict(children=[1], translation=[0, 0, 3])],
                skins=[dict(joints=[1], inverseBindMatrices=bind)],
                meshes=[dict(primitives=[primitive])], animations=[clip],
                materials=[dict(pbrMetallicRoughness=dict(baseColorTexture=texture))],
                textures=[dict(source=0)], images=[dict(bufferView=picture, mimeType='image/png')],
                extensionsUsed=['KHR_texture_transform'],
                accessors=accessors, bufferViews=views, buffers=[dict(byteLength=len(data))])
    return root, bytes(data)


def scene_fixture():
    root, data = fixture()
    root['materials'][0].update(alphaMode='MASK', emissiveFactor=[1, .5, 0],
        extensions={'KHR_materials_emissive_strength': dict(emissiveStrength=3)})
    root['textures'][0]['sampler'] = 0
    root['samplers'] = [dict(wrapS=33648, wrapT=33071, magFilter=9728, minFilter=9984)]
    root['cameras'] = [dict(type='perspective', perspective=dict(znear=.1, yfov=1.1))]
    root['nodes'][1].update(camera=0, extensions={'KHR_lights_punctual': dict(light=0)})
    root['extensions'] = {'KHR_lights_punctual': dict(lights=[dict(type='point', range=5)])}
    root['extensionsUsed'] += ['KHR_lights_punctual', 'KHR_materials_emissive_strength']
    return root, data


def studio_fixture():
    root, data = scene_fixture()
    mat = root['materials'][0]
    mat.update(normalTexture=dict(index=0), emissiveTexture=dict(index=0),
               occlusionTexture=dict(index=0))
    mat['extensions'].update({
        'KHR_materials_clearcoat': dict(clearcoatFactor=.9, clearcoatNormalTexture=dict(index=0)),
        'KHR_materials_specular': dict(specularFactor=.5),
        'KHR_materials_sheen': dict(sheenColorFactor=[.2, .3, .4]),
        'KHR_materials_ior': dict(ior=1.4),
        'KHR_materials_transmission': dict(transmissionFactor=.5),
        'KHR_materials_volume': dict(thicknessFactor=.15, attenuationDistance=3)
    })
    root['extensionsRequired'] = ['KHR_materials_clearcoat']
    root['extensionsUsed'] = sorted(set(root['extensionsUsed']) | set(mat['extensions']))
    return root, data


class ImportTests(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.folder = Path(temp.name)
        self.path = self.folder / 'source.glb'
        self.root, self.data = fixture()
        self.out = self.folder / 'pack'

    def source(self):
        self.path.write_bytes(glb(self.root, self.data))
        return self.path

    def test_pack(self):
        report = bake(self.source(), self.out, 'test:hero', clip=0, fps=2, root_motion=1)
        self.assertEqual(report['frames'], 2)
        self.assertEqual(report['root_motion'][1]['position'], [1, 1, 3])
        assets = self.out / 'assets/test'
        fx = json.loads((assets / 'lumenfx/effects/hero.json').read_bytes())
        self.assertEqual(fx['emitters'][1]['bursts'][0]['time'], .5)
        self.assertEqual(fx['emitters'][1]['mesh']['entries'][0]['asset'], 'test:hero/frame_001')
        raw = (assets / 'lumenfx/meshes/hero/frame_001.lfmesh').read_bytes()
        self.assertEqual(struct.unpack_from('<4s6i', raw), (b'LFMH', 3, 1, 3, 3, 1, 1))
        np.testing.assert_allclose(np.frombuffer(raw, '<f4', 9, 44), [1, 0, 3, 2, 0, 4, 1, 1, 3])
        np.testing.assert_allclose(np.frombuffer(raw, '<f4', 6, 44+3*14*4), [.25, 0, 1.25, 0, .25, 1])
        with Image.open(assets / 'textures/gltf/hero/image_0_opaque.png') as tex:
            self.assertEqual(tex.getpixel((0, 0)), (170, 40, 0))
        with self.assertRaisesRegex(ValueError, 'new output'):
            bake(self.path, self.out, 'test:hero')

    def test_skin_stream(self):
        report = bake(self.source(), self.out, 'test:hero', clip=0, time=.5, skin_node=[0])
        payload = (self.out / 'assets/test/lumenfx/skins/hero/node_0.lfskin').read_bytes()
        self.assertEqual(report['skins']['test:hero/node_0']['bytes'], len(payload))
        self.assertEqual(struct.unpack_from('<4s6I', payload), (b'LFSK', 1, 3, 1, 3, 3, 1))
        self.assertEqual(np.frombuffer(payload, '<f4', 16, 28)[13], -1)
        np.testing.assert_equal(np.frombuffer(payload, '<f4', 16, 92)[12:], [1, 1, 3, 1])
        vertices = np.frombuffer(payload, '<f4', 24, 156).reshape(3, 8)
        np.testing.assert_equal(vertices[:, :3], [[0, 0, 0], [1, 0, 1], [0, 1, 0]])
        np.testing.assert_equal(vertices.view('<u4')[:, [3, 7]], [[0, 1], [1, 1], [2, 1]])
        np.testing.assert_equal(np.frombuffer(payload, '<u4', 3, 276), [0, 1, 2])

    def test_invalid_skin_transform(self):
        offset = self.root['bufferViews'][self.root['accessors'][7]['bufferView']]['byteOffset']
        data = bytearray(self.data)
        struct.pack_into('<f', data, offset + 60, 1.0000105)
        self.data = bytes(data)
        with self.assertRaisesRegex(ValueError, 'non-affine'):
            bake(self.source(), self.out, 'test:hero', skin_node=[0])
        self.assertFalse(self.out.exists())

    def test_skin_multi_set(self):
        self.root['skins'][0] = {'joints': [1, 2]}
        attrs = self.root['meshes'][0]['primitives'][0]['attributes']
        attrs.update(JOINTS_1=len(self.root['accessors']), WEIGHTS_1=2)
        self.root['accessors'].append(dict(self.root['accessors'][1], bufferView=len(self.root['bufferViews'])))
        self.root['bufferViews'].append(dict(buffer=0, byteOffset=len(self.data), byteLength=12))
        self.data += bytes([1, 0, 0, 0] * 3)
        self.root['buffers'][0]['byteLength'] = len(self.data)
        bake(self.source(), self.out, 'test:hero', skin_node=[0])
        payload = (self.out / 'assets/test/lumenfx/skins/hero/node_0.lfskin').read_bytes()
        self.assertEqual(struct.unpack_from('<4s5I', payload), (b'LFSK', 1, 3, 2, 6, 3))
        stream = np.frombuffer(payload, '<f4', 12, 24 + 132*2 + 32*3).reshape(6, 2)
        np.testing.assert_equal(stream.view('<u4')[:, 0], [0, 1, 0, 1, 0, 1])
        np.testing.assert_allclose(stream[:, 1], .5)

    def test_external_and_data_uri(self):
        (self.folder / 'test file.bin').write_bytes(self.data)
        for uri in ['test%20file.bin', 'data:application/octet-stream;base64,' +
                    base64.b64encode(self.data).decode()]:
            self.root['buffers'][0]['uri'] = uri
            self.path.write_text(json.dumps(self.root))
            doc = Document(self.path)
            self.assertEqual(doc.accessor(0)[:, 0].tolist(), [0, 1, 0])
            self.assertEqual(doc.accessor(2)[0, 0], 1.)
            self.assertEqual(doc.accessor(3)[:, 2].tolist(), [0, 2, 0])

    def test_masked_overlay(self):
        scene = Scene(Document(self.source()))
        pose = scene.pose(.5, overlay=0, mix=.5, mask=[1])
        np.testing.assert_allclose(pose.palette(0)[0, :3, 3], [.5, 0, 3])
        self.assertIs(pose.palette(0), pose.palette(0))
        self.assertNotIn(0, pose.locals)

    def test_interpolation(self):
        times = np.array([0., 2.])
        values = np.array([[[0], [1], [2]], [[0], [3], [0]]])
        self.assertEqual(interpolation(times, values, 1., 'CUBICSPLINE', False)[0], 2.5)
        q = np.array([[[0., 0., 0., 1.]], [[0., 1., 0., 0.]]])
        np.testing.assert_allclose(interpolation(times, q, 1., 'LINEAR', True),
                                   np.sqrt([0., .5, 0., .5]))
        np.testing.assert_array_equal(interpolation(times, q, 1., 'STEP', True), q[0, 0])

    def test_variants_instances_and_reflection(self):
        self.root['nodes'][0] = dict(mesh=0, scale=[-1, 1, 1],
            extensions={'EXT_mesh_gpu_instancing': dict(attributes=dict(TRANSLATION=0))})
        self.root['extensions'] = {'KHR_materials_variants': dict(variants=[dict(name='green')])}
        self.root['materials'].append(dict(pbrMetallicRoughness=dict(baseColorFactor=[0, 1, 0, 1])))
        prim = self.root['meshes'][0]['primitives'][0]
        prim['extensions'] = {'KHR_materials_variants': dict(mappings=[dict(material=1, variants=[0])])}
        doc = Document(self.source())
        result = sample(Scene(doc).pose(0), Materials(doc, 0, set()))
        self.assertEqual(result[-1], [('mat_1', 3)]*3)
        np.testing.assert_array_equal(result[-2], [[0, 2, 1], [3, 5, 4], [6, 8, 7]])
        np.testing.assert_array_equal(result[4][0], [0, 1, 0, 1])
        np.testing.assert_array_equal(result[1][0], [0, 0, 1])

    def test_scene(self):
        self.root, self.data = scene_fixture()
        report = bake(self.source(), self.out, 'test:scene', clip=0, fps=2)
        self.assertEqual(report['cameras']['1']['keys'][1]['position'], [1, 1, 3])
        self.assertEqual(report['cameras']['1']['keys'][1]['forward'], [0, 0, -1])
        fx = json.loads((self.out / 'assets/test/lumenfx/effects/scene.json').read_bytes())
        self.assertEqual(fx['emitters'][3]['shape']['unity']['position'], [1, 1, 3])
        mat = fx['materials']['mat_0']
        self.assertEqual(mat['texture_samplers']['Sampler0']['address_x'], 'mirror')
        self.assertIn('vec3(3.0,1.5,0.0)', mat['custom_glsl'])
        self.assertIn('discard', mat['custom_glsl'])

    def test_studio(self):
        self.root, self.data = studio_fixture()
        with self.assertRaisesRegex(ValueError, 'KHR_materials_clearcoat'):
            bake(self.source(), self.out, 'test:studio')
        report = bake(self.path, self.out, 'test:studio', material_mode='studio', exposure=2)
        self.assertEqual(report['material_mode'], 'studio')
        fx = json.loads((self.out / 'assets/test/lumenfx/effects/studio.json').read_bytes())
        mat = fx['materials']['mat_0']
        self.assertEqual(len(mat['textures']), 1)
        self.assertEqual(mat['parameters'][1], 2)
        self.assertEqual(mat['blend'], 'alpha')
        self.assertIn('coatSpec', mat['custom_glsl'])
        self.assertIn('surfaceNormal', mat['custom_glsl'])
        self.assertIn('vec2(0.25,0.0)', mat['custom_glsl'])

    def test_animation_pointer(self):
        self.root['extensionsRequired'] = ['KHR_animation_pointer']
        target = dict(path='pointer', extensions={'KHR_animation_pointer': dict(pointer='/nodes/1/translation')})
        self.root['animations'][0]['channels'][0]['target'] = target
        report = bake(self.source(), self.out, 'test:pointer', time=.25, clip=0, root_motion=1)
        self.assertEqual(report['root_motion'][0]['position'], [.5, 1, 3])
        self.assertEqual(report['extension_routes']['KHR_animation_pointer'], 'core')
        target['extensions']['KHR_animation_pointer']['pointer'] = '/materials/0/doubleSided'
        with self.assertRaisesRegex(ValueError, 'Unsupported animation pointer'):
            Scene(Document(self.source())).clip(0)

    def test_invalid_inputs(self):
        self.path.write_bytes(glb(self.root, self.data)[:-1])
        with self.assertRaisesRegex(ValueError, 'GLB header'):
            Document(self.path)
        with self.assertRaisesRegex(ValueError, 'namespace'):
            bake(self.source(), self.out, 'test:../bad')
        with self.assertRaisesRegex(ValueError, 'relative local'):
            Document(self.path).uri('https://example.org/resource')
        self.root['extensionsRequired'] = ['KHR_draco_mesh_compression']
        with self.assertRaisesRegex(ValueError, 'Required extensions'):
            bake(self.source(), self.out, 'test:hero')
        self.root['bufferViews'][0]['byteLength'] = 12
        with self.assertRaisesRegex(ValueError, 'exceeds bufferView'):
            Document(self.source()).accessor(0)
        self.root['nodes'][0]['children'] = [0]
        with self.assertRaisesRegex(ValueError, 'Cycle'):
            Scene(Document(self.source()))
        self.assertFalse(self.out.exists())
