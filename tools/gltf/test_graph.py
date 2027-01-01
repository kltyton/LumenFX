"""End-to-end checks for the editable material route. Requires Pillow and Node.js."""
import base64
from io import BytesIO
import json
import math
from pathlib import Path
import struct
import subprocess
import tempfile
import unittest
from zipfile import ZipFile

from PIL import Image

from .graph import export


class GraphTest(unittest.TestCase):
    cli = Path(__file__).resolve().parents[1]/'graph/cli.mjs'

    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        self.source = self.root/'panel.gltf'
        self.destination = self.root/'project'
        self.name = 'lfx_lab:surface/glass'
        self.project = self.destination/'surface.lfxgraph'
        self.m = {}
        self.doc = {'asset': {'version': '2.0'}, 'materials': [self.m]}


    def image(self, values):
        stream = BytesIO()
        im = Image.new('RGBA', (len(values)//4, 1))
        im.frombytes(bytes(values))
        im.save(stream, format='PNG')
        uri = 'data:image/png;base64,' + base64.b64encode(stream.getvalue()).decode()
        index = len(self.doc.get('textures', []))
        self.doc.setdefault('textures', []).append({'source': index})
        self.doc.setdefault('images', []).append({'uri': uri})
        return {'index': index}

    def build(self):
        self.source.write_text(json.dumps(self.doc), encoding='utf8')
        return export(self.source, self.destination, self.name, 0)

    def call(self, command, *args):
        result = subprocess.run(['node', self.cli, command, self.project, *args], capture_output=True, encoding='utf8')
        self.assertEqual(result.returncode, 0, result.stderr)
        return result.stdout

    def shade(self, **opts):
        frame = self.root/'frame.json'
        graph = json.loads(self.project.read_bytes())
        material = next(n['in'] for n in graph['nodes'] if n['op'] == 'material')
        textures = {}
        if 'texture' in material:
            slots = dict(material['samplers'], Sampler0=material['texture'])
            for slot, resource in slots.items():
                path = self.destination/'assets'/resource.replace(':', '/')
                with Image.open(path) as image:
                    textures[slot] = dict(width=image.width, height=image.height,
                                          pixels=[x/255 for x in image.convert('RGBA').tobytes()])
        frame.write_text(json.dumps(dict(textures=textures, **opts)), encoding='utf8')
        return json.loads(self.call('shade', frame))

    def test_packed_maps(self):
        base = self.image([255, 128, 0, 64])
        orm = self.image([51, 153, 204, 255])
        normal = self.image([128, 128, 255, 255])
        self.m.update(alphaMode='BLEND', pbrMetallicRoughness={
            'baseColorTexture': base, 'metallicRoughnessTexture': orm,
            'metallicFactor': .5, 'roughnessFactor': .75}, normalTexture=normal,
            occlusionTexture=dict(orm, strength=.5), emissiveFactor=[.5, .1, .2], emissiveTexture=base,
            extensions={'KHR_materials_emissive_strength': {'emissiveStrength': 4}})
        report = self.build()
        self.assertEqual((report['textures'], report['taps']), (3, 12))
        shot = self.shade()
        self.assertAlmostEqual(shot['color'][3], 64/255, places=6)
        self.assertGreater(shot['color'][0], 2)
        nodes = json.loads(self.project.read_text())['nodes']
        inputs = next(n['in'] for n in nodes if n['op'] == 'surface_light')
        values = {s['node']: s['value'] for s in shot['steps']}
        for key, expected in [('metallic', .4), ('roughness', .45)]:
            self.assertAlmostEqual(values[inputs[key]['ref']], expected, places=6)
        self.assertAlmostEqual(values[inputs['ambient']['ref']][0], .12, places=6)
        self.call('bundle-local', self.root/'pack.zip')
        with ZipFile(self.root/'pack.zip') as package:
            self.assertEqual(sum(x.endswith('.png') for x in package.namelist()), 3)
            self.assertFalse(any(x.endswith('.lfxgraph') for x in package.namelist()))

    def test_uv_mask(self):
        info = self.image([0, 0, 255, 110, 128, 0, 0, 120])
        self.doc['textures'][0]['sampler'] = 0
        self.doc['samplers'] = [dict(magFilter=9728, minFilter=9728, wrapS=33071, wrapT=33071)]
        info['extensions'] = {'KHR_texture_transform': dict(texCoord=1, offset=[1, 0],
                                                          rotation=math.pi/2, scale=[1, 2])}
        self.m.update(alphaMode='MASK', alphaCutoff=120/255, pbrMetallicRoughness=dict(baseColorTexture=info),
                      extensions={'KHR_materials_unlit': {}})
        self.build()
        red = self.shade(uv1=[0, .1])['color']
        self.assertAlmostEqual(red[0], ((128/255+.055)/1.055)**2.4, places=6)
        self.assertEqual(red[3], 1)
        self.assertEqual(self.shade(uv1=[0, .4])['color'], [0, 0, 1, 0])

    def test_mixed_axes(self):
        info = self.image([255, 0, 0, 255, 0, 0, 255, 255])
        self.doc['textures'][0]['sampler'] = 0
        self.doc['samplers'] = [dict(magFilter=9728, wrapS=33648, wrapT=10497)]
        self.m.update(pbrMetallicRoughness=dict(baseColorTexture=info), extensions={'KHR_materials_unlit': {}})
        self.build()
        tap = next(n['in'] for n in json.loads(self.project.read_bytes())['nodes'] if n['op'] == 'tex2d')
        self.assertEqual((tap['wrap'], tap['wrap_y']), ('mirror', 'repeat'))
        self.assertEqual(self.shade(uv=[1.12, -0.1])['color'], [0, 0, 1, 1])
        self.assertEqual(self.shade(uv=[1.8, 1.2])['color'], [1, 0, 0, 1])

    def test_bad_wrap(self):
        info = self.image([255, 0, 0, 255])
        self.doc['textures'][0]['sampler'] = 0
        self.doc['samplers'] = [dict(wrapT=9)]
        self.m.update(pbrMetallicRoughness=dict(baseColorTexture=info))
        with self.assertRaisesRegex(ValueError, 'wrapT'):
            self.build()
        self.assertFalse(self.project.exists())

    def test_glb(self):
        self.m.update(pbrMetallicRoughness=dict(baseColorFactor=[.5, .3, .2, 0]),
                      extensions={'KHR_materials_unlit': {}})
        raw = json.dumps(self.doc).encode()
        raw += b' '*(-len(raw) % 4)
        self.source.write_bytes(struct.pack('<4sIII4s', b'glTF', 2, 20+len(raw), len(raw), b'JSON') + raw)
        export(self.source, self.destination, self.name, 0)
        self.assertEqual(self.shade()['color'][3], 1)
        original = self.project.read_bytes()
        with self.assertRaises(ValueError):
            self.build()
        self.assertEqual(self.project.read_bytes(), original)

    def test_refuse_loss(self):
        for update in [dict(extensions={'KHR_materials_sheen': {}}), dict(alphaMode='UNKNOWN'),
                       dict(normalTexture={'index': 0, 'texCoord': 2}),
                       dict(pbrMetallicRoughness={'metallicFactor': 2})]:
            self.doc['materials'][0] = update
            with self.assertRaises(ValueError):
                self.build()
            self.assertFalse(self.destination.exists())
        self.name = 'demo:../../test'
        with self.assertRaisesRegex(ValueError, 'namespace'):
            self.build()
