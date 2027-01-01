"""Generated glTF glass, real LumenFX shader includes and sampled scene gradients."""
import importlib.util
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import numpy as np

from ..assetkit.compose import Project
from .pack import bake
from .test_gltf import fixture, glb
from .test_pointers import animated
from .test_studio_gpu import VERTEX

EXT = 'KHR_materials_dispersion'
INCLUDES = Path(__file__).resolve().parents[2] / 'common/src/main/resources/assets/lumenfx/shaders/include'


def glass(amount=1, depth=.8, transmission=1):
    root, data = fixture()
    layers = {EXT: dict(dispersion=amount), 'KHR_materials_transmission': dict(transmissionFactor=transmission),
              'KHR_materials_volume': dict(thicknessFactor=depth)}
    root['materials'] = [dict(extensions=layers, pbrMetallicRoughness=dict(metallicFactor=0))]
    root['extensionsUsed'] = list(layers)
    root['extensionsRequired'] = list(layers)
    return root, data


def clear(*, thin=False, transmission=1):
    root, data = glass(transmission=transmission)
    layers = root['materials'][0]['extensions']
    del layers[EXT]
    layers['KHR_materials_ior'] = dict(ior=1.5)
    if thin:
        del layers['KHR_materials_volume']
    root['extensionsUsed'] = root['extensionsRequired'] = list(layers)
    return root, data


def convert(asset, folder, **options):
    source, target = folder / 'glass.glb', folder / 'pack'
    source.write_bytes(asset if isinstance(asset, bytes) else glb(*asset))
    report = bake(source, target, 'qa:glass', material_mode='studio', light_direction=(0, 0, -1),
                  ambient=0, **options)
    root = target / 'assets/qa'
    effect = json.loads((root / 'lumenfx/effects/glass.json').read_bytes())
    material, = effect['materials'].values()
    key = material.get('fragment_shader')
    if key:
        shader = (root / 'shaders' / (key.split(':')[1] + '.fsh')).read_text(encoding='utf-8')
    else:
        shader = material['custom_glsl']
    return report, material, shader


def expand(shader, active):
    for lib in ('srgb', 'material_view', 'material_scene_color'):
        src = (INCLUDES / (lib + '.glsl')).read_text(encoding='utf-8')
        shader = shader.replace(f'#moj_import <lumenfx:{lib}.glsl>', src)
    return shader.replace('#version 330', '#version 330\n#define LFX_SCENE_COLOR ' + str(int(active)))


class Dispersion(unittest.TestCase):
    def test_clear_transmission(self):
        animated_glass = animated(clear(), ('/materials/0/extensions/KHR_materials_ior/ior', [1.25, 1.75]))
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            _, mat, shader = convert(animated_glass, folder, clip=1, time=.5, scene_transmission=True)
            self.assertTrue(mat['scene_color'])
            self.assertIn('#define LFX_GLTF_DISPERSION 0', shader)
            self.assertIn('studioGlass(V,Ns,vec3(1.5)', shader)
            info = Project().include(folder / 'pack').inspect()
            self.assertFalse(info['errors'] or info['missing'], info)
        for source, enabled in [(clear(), False), (clear(transmission=0), True)]:
            with TemporaryDirectory() as temp:
                _, mat, _ = convert(source, Path(temp), scene_transmission=enabled)
                self.assertNotIn('scene_color', mat)

    def test_resource(self):
        track = animated(glass(), ('/materials/0/extensions/'+EXT+'/dispersion', [0., 8.]))
        with TemporaryDirectory() as temp:
            folder = Path(temp)
            result, mat, shader = convert(track, folder, clip=1, time=.5)
            self.assertEqual(result['extension_routes'][EXT], 'studio')
            self.assertEqual(mat['blend'], 'alpha')
            self.assertTrue(mat['scene_color'])
            self.assertFalse(mat['depth_write'])
            self.assertNotIn('custom_glsl', mat)
            self.assertIn('studioGlass(V,Ns,vec3(1.45,1.5,1.55)', shader)
            report = Project().include(folder / 'pack').inspect()
            self.assertFalse(report['errors'] or report['missing'], report)

    def test_invalid_and_disabled(self):
        root, raw = glass()
        del root['materials'][0]['extensions']['KHR_materials_volume']
        with TemporaryDirectory() as temp, self.assertRaisesRegex(ValueError, 'requires volume'):
            convert((root, raw), Path(temp))
        for invalid in (-1, True, '2'):
            with TemporaryDirectory() as temp, self.assertRaisesRegex(ValueError, 'Invalid dispersion'):
                convert(glass(invalid), Path(temp))
        for src in (glass(amount=0), glass(depth=0), glass(transmission=0)):
            with TemporaryDirectory() as temp:
                _, material, _ = convert(src, Path(temp))
                self.assertNotIn('scene_color', material)

    @unittest.skipUnless(importlib.util.find_spec('moderngl'), 'Requires ModernGL')
    def test_gpu_sample(self):
        import moderngl as gl
        ctx = gl.create_standalone_context(require=430)
        self.addCleanup(ctx.release)
        size = 129
        target = ctx.simple_framebuffer((size, size), components=4, dtype='f4')
        target.use()
        params = ctx.buffer(np.array([0., 0., 0., 0., 0., 1., .5, 0.], dtype='f4').tobytes())
        params.bind_to_uniform_block(0)
        frame = ctx.buffer(np.array([1.,0.,0.,0.,0.,1.,0.,1./size,0.,0.,0.,1./size], dtype='f4').tobytes())
        frame.bind_to_uniform_block(1)
        view = np.zeros(512, dtype='f4')
        view[6] = 1.
        exposure = ctx.buffer(view.tobytes())
        exposure.bind_to_uniform_block(2)
        gradient = (np.arange(size, dtype='f4') + .5)/size
        image = np.tile(((gradient / 10) ** .25)[None,:,None], (size, 1, 4))
        texture = ctx.texture((size, size), 4, image.tobytes(), dtype='f4')
        texture.use(0)

        def render(amount=None, active=True, *, asset=None):
            with TemporaryDirectory() as temp:
                _, _, shader = convert(asset or glass(amount), Path(temp), scene_transmission=asset is not None)
            vertex = VERTEX.replace('.85,.7,.5', '1.,1.,1.')
            program = ctx.program(vertex_shader=vertex, fragment_shader=expand(shader, active))
            vao = ctx.vertex_array(program, [])
            program['EffectFrame'].binding = 0
            if active:
                program['EffectView'].binding = 1
                program['MaterialView'].binding = 2
                program['LfxSceneColor'].value = 0
            target.clear()
            vao.render(mode=gl.TRIANGLES, vertices=3)
            out = np.frombuffer(target.read(components=4, dtype='f4'), dtype='f4').reshape(size, size, 4)
            self.assertTrue(np.isfinite(out).all())
            vao.release()
            program.release()
            return out

        mild, strong = render(1), render(16)
        np.testing.assert_allclose(strong[64, 64, :3], strong[64, 64, 1], atol=1e-5)
        np.testing.assert_allclose(strong[:, :, 1], mild[:, :, 1], atol=1e-5)
        self.assertGreater(strong[64, 100, 0], strong[64, 100, 1])
        self.assertGreater(strong[64, 100, 1], strong[64, 100, 2])
        self.assertGreater(np.ptp(strong[64, 100, :3]), 5*np.ptp(mild[64, 100, :3]))
        self.assertGreater(strong[64, 28, 2], strong[64, 28, 0])
        self.assertEqual(strong[64, 100, 3], 1)
        fallback = render(1, False)
        self.assertLess(fallback[64, 100, 3], 1)
        single = render(asset=clear())
        thin = render(asset=clear(thin=True))
        np.testing.assert_allclose(single[:, :, :3], np.repeat(mild[:, :, 1:2], 3, axis=2), atol=1e-5)
        self.assertGreater(abs(single[64, 100, 0] - thin[64, 100, 0]), .01)
        np.testing.assert_allclose(thin[64, 64, :3], .48, atol=1e-5)
        filtered = clear()
        filtered[0]['materials'][0]['extensions']['KHR_materials_volume'].update(
            attenuationColor=[.25, .5, 1.], attenuationDistance=.8)
        np.testing.assert_allclose(render(asset=filtered)[64, 64, :3], [.12, .24, .48], atol=1e-5)
        np.testing.assert_allclose(render(asset=clear(), active=False), fallback, atol=1e-5)
        print('Thin pane and clear volume RGB at x=100:', thin[64, 100, :3], single[64, 100, :3])
