"""Thin film fields, animation and rendered linear-light channel responses."""
import importlib.util
import unittest

import numpy as np

from .test_anisotropy import brushed, shaders
from .test_pointers import animated
from .test_studio_gpu import VERTEX

EXT = 'KHR_materials_iridescence'
PREFIX = '/materials/0/extensions/' + EXT + '/'


def film(*, anisotropic=False, **options):
    root, data = brushed(anisotropyStrength=.7)
    material = root['materials'][0]
    if not anisotropic:
        material['extensions'].clear()
    material['extensions'][EXT] = options
    root['extensionsUsed'] = list(material['extensions'])
    root['extensionsRequired'] = list(material['extensions'])
    return root, data


class ThinFilm(unittest.TestCase):
    def test_fields(self):
        for name, bad in [('iridescenceFactor', 2), ('iridescenceFactor', True), ('iridescenceIor', .8),
                          ('iridescenceThicknessMinimum', -1), ('iridescenceThicknessMaximum', '2')]:
            with self.subTest(name=name), self.assertRaisesRegex(ValueError, name):
                shaders(film(**{name: bad}))
        root, data = film()
        root['materials'][0]['extensions']['KHR_materials_unlit'] = {}
        with self.assertRaisesRegex(ValueError, 'conflicts'):
            shaders((root, data))
        with self.assertRaisesRegex(ValueError, 'missing UV'):
            shaders(film(iridescenceThicknessTexture=dict(index=0, texCoord=1)))

    def test_animated_film(self):
        info = dict(index=0, extensions={'KHR_texture_transform': {}})
        src = animated(film(iridescenceThicknessTexture=info, iridescenceTexture=info),
                       (PREFIX + 'iridescenceFactor', [0, 1]),
                       (PREFIX + 'iridescenceIor', [1, 2]),
                       (PREFIX + 'iridescenceThicknessMinimum', [100, 200]),
                       (PREFIX + 'iridescenceThicknessMaximum', [0, 100]),
                       (PREFIX + 'iridescenceTexture/extensions/KHR_texture_transform/offset', [[0, 0], [.5, 1]]))
        shader, = shaders(src, clip=1, time=.5).values()
        self.assertIn('mix(150.0, 50.0, texture(', shader)
        self.assertIn('strength = 0.5 * texture(', shader)
        self.assertIn('vec2(0.25,0.5)', shader)
        self.assertIn('filmReflectance(f0, cosine, 1.5, nm)', shader)
        invalid = animated(film(), (PREFIX + 'iridescenceIor', [1.3, 0]))
        with self.assertRaisesRegex(ValueError, 'sampled material'):
            shaders(invalid, clip=1, time=.5)

    @unittest.skipUnless(importlib.util.find_spec('moderngl'), 'Requires ModernGL')
    def test_gpu_interference(self):
        import moderngl as gl
        ctx = gl.create_standalone_context(require=430)
        self.addCleanup(ctx.release)
        target = ctx.simple_framebuffer((65, 65), components=4, dtype='f4')
        target.use()
        texture = ctx.texture((1, 1), 4, dtype='f4')
        texture.use(0)
        params = ctx.buffer(np.array([0., 0., 0., 0., 0., 1., .4, 1.], dtype='f4').tobytes())
        params.bind_to_uniform_block(0)

        def render(asset, factors=(1, 1)):
            src, = shaders(asset).values()
            program = ctx.program(vertex_shader=VERTEX.replace('.85,.7,.5', '.5,.5,.5'), fragment_shader=src)
            vao = ctx.vertex_array(program, [])
            texture.write(np.array([*factors, 0, 0], dtype='f4').tobytes())
            target.clear()
            vao.render(mode=gl.TRIANGLES, vertices=3)
            pixels = np.frombuffer(target.read(components=4, dtype='f4'), dtype='f4').reshape(65, 65, 4)
            self.assertTrue(np.isfinite(pixels).all())
            self.assertTrue((pixels >= 0).all())
            vao.release()
            program.release()
            return pixels[:, :, :3]

        plain = render(brushed())
        np.testing.assert_allclose(plain, render(film()), atol=1e-5)
        np.testing.assert_allclose(plain, render(film(iridescenceFactor=1, iridescenceThicknessMaximum=0)), atol=1e-5)
        masked = film(iridescenceFactor=1, iridescenceTexture={'index': 0},
                      iridescenceThicknessTexture={'index': 0}, iridescenceThicknessMinimum=400,
                      iridescenceThicknessMaximum=100)
        np.testing.assert_allclose(plain, render(masked, (0, 1)), atol=1e-5)
        thin, thick = render(masked), render(masked, (1, 0))
        np.testing.assert_allclose(thick, render(film(iridescenceFactor=1)), atol=1e-5)
        np.testing.assert_allclose((thin + plain) / 2, render(masked, (.5, 1)), atol=1e-5)
        # At normal incidence s and p agree. Scalar Airy solution for base
        # F0=.5, film index=1.3 and 100/400 nm, before the GGX multiplier.
        factor = 4 * np.pi * .4**4
        np.testing.assert_allclose(thin[32, 32] * factor, [.31819291, .30599427, .31825999], rtol=2e-5)
        np.testing.assert_allclose(thick[32, 32] * factor, [.39341700, .47736215, .40084402], rtol=2e-5)
        chroma = thick / thick.sum(axis=-1, keepdims=True)
        self.assertGreater(np.linalg.norm(chroma[32, 32] - chroma[0, 0]), .005)
        self.assertGreater(np.ptp(render(film(anisotropic=True, iridescenceFactor=1))[32, 32]), .01)
