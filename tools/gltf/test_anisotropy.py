"""glTF tangent sources, animated lobe parameters and actual directional radiance."""
from copy import deepcopy
import importlib.util
import json
import math
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from .pack import bake
from .test_gltf import fixture, glb
from .test_pointers import animated
from .test_studio_gpu import VERTEX

EXT = 'KHR_materials_anisotropy'


def brushed(tangent=True, normal=False, **layer):
    root, data = fixture()
    material = dict(extensions={EXT: layer}, pbrMetallicRoughness=dict(roughnessFactor=.35))
    if normal:
        material['normalTexture'] = dict(index=0, scale=0)
    root.update(materials=[material], extensionsUsed=[EXT], extensionsRequired=[EXT])
    if tangent:
        attrs = root['meshes'][0]['primitives'][0]['attributes']
        for key, value in [('NORMAL', [0., 0., 1.]), ('TANGENT', [1., 0., 0., 1.])]:
            data += bytes(-len(data) % 4)
            raw = np.asarray(value*3, dtype='<f4').tobytes()
            attrs[key] = len(root['accessors'])
            root['accessors'].append(dict(componentType=5126, type='VEC'+str(len(value)),
                                          count=3, bufferView=len(root['bufferViews'])))
            root['bufferViews'].append(dict(buffer=0, byteOffset=len(data), byteLength=len(raw)))
            data += raw
        root['buffers'][0]['byteLength'] = len(data)
    return root, data


def shaders(asset, **opts):
    with TemporaryDirectory() as temp:
        folder = Path(temp)
        src = folder/'brushed.glb'
        src.write_bytes(asset if isinstance(asset, bytes) else glb(*asset))
        bake(src, folder/'out', 'qa:grain', light_direction=(0, 0, 1), ambient=0,
             material_mode='studio', **opts)
        fx = json.loads((folder/'out/assets/qa/lumenfx/effects/grain.json').read_bytes())
        return {name: mat['custom_glsl'] for name, mat in fx['materials'].items()}


class Anisotropy(unittest.TestCase):
    def test_basis_per_primitive(self):
        root, data = brushed(normal=True)
        parts = root['meshes'][0]['primitives']
        parts.append(deepcopy(parts[0]))
        del parts[1]['attributes']['TANGENT']
        for _ in range(2):
            src = shaders((root, data))
            self.assertIn('mat3 frame = meshFrame(N)', src['mat_0'])
            self.assertIn('mat3 frame = uvFrame(N,', src['mat_0_uvbasis'])
            parts.reverse()

    def test_invalid(self):
        for asset, message in [(brushed(False), 'requires NORMAL'),
                               (brushed(anisotropyStrength=1.2), 'strength'),
                               (brushed(anisotropyRotation='1'), 'rotation'),
                               (brushed(anisotropyTexture=dict(index=0, texCoord=1)), 'missing UV')]:
            with self.assertRaisesRegex(ValueError, message):
                shaders(asset)
        for conflict in ('KHR_materials_unlit', 'KHR_materials_pbrSpecularGlossiness'):
            root, data = brushed()
            root['materials'][0]['extensions'][conflict] = {}
            with self.assertRaisesRegex(ValueError, 'conflicts'):
                shaders((root, data))

    def test_rotation_track(self):
        path = '/materials/0/extensions/'+EXT+'/'
        src = animated(brushed(anisotropyTexture=dict(index=0, extensions={'KHR_texture_transform': {}})),
                       (path+'anisotropyStrength', [0., 1.]),
                       (path+'anisotropyRotation', [0., math.pi]),
                       (path+'anisotropyTexture/extensions/KHR_texture_transform/offset', [[0., 0.], [.5, .25]]))
        shader, = shaders(src, clip=1, time=.5).values()
        self.assertIn('grain.b*0.5', shader)
        self.assertIn('+vec2(0.25,0.125)', shader)
        self.assertNotIn('mat2(1.0,0.0,-0.0,1.0)*(grain', shader)

    @unittest.skipUnless(importlib.util.find_spec('moderngl'), 'Requires ModernGL')
    def test_gpu_axes(self):
        import moderngl as gl
        ctx = gl.create_standalone_context(require=430)
        self.addCleanup(ctx.release)
        target = ctx.simple_framebuffer((129, 129), components=4, dtype='f4')
        target.use()
        ubo = ctx.buffer(np.array([0., 0., 0., 0., 0., 1., .35, 1.], dtype='f4').tobytes())
        ubo.bind_to_uniform_block(0)
        tex = ctx.texture((1, 1), 4, dtype='f4')
        tex.use(0)

        def render(asset, rgb=(.5, .5, 1.), vertex=VERTEX):
            src, = shaders(asset).values()
            prog = ctx.program(vertex_shader=vertex, fragment_shader=src)
            vao = ctx.vertex_array(prog, [])
            tex.write(np.array([*rgb, 1.], dtype='f4').tobytes())
            target.clear()
            vao.render(mode=gl.TRIANGLES, vertices=3)
            red = np.frombuffer(target.read(components=4, dtype='f4'), dtype='f4').reshape(129, 129, 4)[:,:,0]
            self.assertTrue(np.isfinite(red).all())
            self.assertGreater(red.min(), 0)
            vao.release()
            prog.release()
            return red

        def same(a, b):
            np.testing.assert_allclose(a, b, rtol=2e-5, atol=2e-6)

        isotropic = render(brushed())
        same(isotropic, isotropic.T)
        x = render(brushed(anisotropyStrength=.85))
        y = render(brushed(anisotropyStrength=.85, anisotropyRotation=math.pi/2))
        self.assertGreater(x[64, 100], 5*x[100, 64])
        same(x, y.T)
        tex_asset = brushed(anisotropyStrength=.85, anisotropyTexture=dict(index=0))
        same(x, render(tex_asset, (1., .5, 1.)))
        same(y, render(tex_asset, (.5, 1., 1.)))
        same(isotropic, render(tex_asset, (.5, 1., 0.)))
        same(x, render(tex_asset, (.5, .5, 1.)))
        same(x, render(brushed(False, True, anisotropyStrength=.85)))
        diagonal = brushed(anisotropyStrength=.85, anisotropyRotation=math.pi/4)
        plus = render(diagonal)
        minus = render(diagonal, vertex=VERTEX.replace('1.,0.,0.,-1.', '1.,0.,0.,1.'))
        self.assertGreater(plus[90, 90], 5*plus[90, 38])
        same(plus, minus[:, ::-1])
