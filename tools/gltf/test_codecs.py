"""Optional integration test, using a local Blender executable specified by the author."""
import json
import os
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
import unittest

import numpy as np
from PIL import Image

from .pack import bake


def inspect(folder):
    """Compare Blender-exported UV cube geometry, image rows and codec reports."""
    for name in ('raw', 'draco', 'meshopt', 'basis', 'webp'):
        output = folder / (name + '_pack')
        data = next(output.rglob('*.lfmesh')).read_bytes()
        counts = np.frombuffer(data, '<i4', count=4, offset=12)
        n, indices, uv, sections = counts
        assert (n, indices, uv, sections) == (24, 36, 1, 1)
        positions = np.frombuffer(data, '<f4', count=int(n*3), offset=int(32+n*4)).reshape(n, 3)
        np.testing.assert_allclose(np.abs(positions), 1., atol=.005)
        np.testing.assert_allclose(positions.mean(axis=0), [0]*3, atol=.005)
        with Image.open(next(output.rglob('*.png'))) as tex:
            np.testing.assert_allclose(tex.getpixel((8, 8))[:3], [0, 77, 255], atol=10)
            np.testing.assert_allclose(tex.getpixel((8, 26))[:3], [255, 51, 0], atol=10)
        effect = json.loads(next(output.rglob('*.json')).read_bytes())
        assert effect['emitters'][0]['mesh']['entries'][0]['asset'] == f'test:{name}/frame_000'


@unittest.skipUnless(os.environ.get('LUMENFX_BLENDER'), 'Set LUMENFX_BLENDER for codec integration')
class CodecTests(unittest.TestCase):
    def test_local_codecs(self):
        exe = Path(os.environ['LUMENFX_BLENDER']).resolve(strict=True)
        with TemporaryDirectory(prefix='lfx-fixture-') as stage:
            folder = Path(stage)/'samples'
            script = Path(__file__).with_name('codec_samples.py').resolve()
            subprocess.run([str(exe), '--factory-startup', '--disable-autoexec', '--background',
                            '--python-exit-code', '1', '--python', str(script), '--', str(folder)],
                           check=True, cwd=stage, timeout=180, env=dict(os.environ, BLENDER_USER_RESOURCES=stage))
            for key, codec in [('raw', None), ('draco', 'KHR_draco_mesh_compression'),
                               ('meshopt', 'EXT_meshopt_compression'), ('basis', 'KHR_texture_basisu'),
                               ('webp', None)]:
                report = bake(folder/f'{key}.glb', folder/f'{key}_pack', f'test:{key}', blender=exe)
                if codec:
                    self.assertGreater(report['codecs']['decoded'][codec], 0)
            inspect(folder)
