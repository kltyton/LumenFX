"""Verify the compiled morph programs on a chosen Vulkan device, including workgroup tails."""
import argparse
from pathlib import Path

import numpy as np

from vulkan_probe import Device, Kernel


def run(folder, adapter):
    with Device(folder, adapter) as vk:
        blend, normals = (Kernel(vk, name) for name in ('lfm1_blend', 'lfm1_normals'))
        rng = np.random.default_rng(419)
        maximum = 0
        for triangles, targets in ((1, 1), (21, 2), (22, 3), (129, 64)):
            n = triangles * 3
            # Multiple co-resident primitives with explicit and computed normals.
            planes = rng.uniform(-.025, .025, (targets + 1, n, 6)).astype('<f4')
            planes[0, :, :3] = np.tile([[0, 0, 0], [1, 0, 0], [0, 1, 0]], (triangles, 1))
            planes[0, :, 3:] = [0, 0, 1]
            pairs = np.arange(n, dtype='<u4').reshape(-1, 3)
            fan = np.zeros((2 * n, 2), dtype='<u4')
            fan[:n, 0] = n + np.arange(n)
            fan[:n, 1] = (np.arange(n) // 3) % 2 == 0
            fan[n:, 0] = np.roll(pairs, -1, axis=1).ravel()
            fan[n:, 1] = np.roll(pairs, -2, axis=1).ravel()
            vertices = np.zeros((n, 8), dtype='<f4')
            words = vertices.view('<u4')
            words[:, 3] = np.arange(n) * 5
            words[:, 7] = 5
            mesh = vk.buffer(vertices)
            shapes = vk.buffer(planes)
            topology = vk.buffer(fan)
            coeff = vk.buffer(reserve=4 * targets)
            for sample in (np.zeros(targets, '<f4'), rng.uniform(-.5, .75, targets).astype('<f4'),
                           np.ones(targets, '<f4'), np.zeros(targets, '<f4')):
                coeff.write(sample)
                for program, buffers in ((blend, (shapes, coeff, mesh)), (normals, (topology, mesh))):
                    for i, buf in enumerate(buffers):
                        buf.bind_to_storage_buffer(i)
                    program.run((n + 63) // 64)
                    vk.memory_barrier()
                expected = planes[0].astype(float) + np.einsum('t,tij->ij', sample.astype(float), planes[1:])
                a, b, c = expected[:, :3].reshape(-1, 3, 3).transpose(1, 0, 2)
                area = np.cross(b - a, c - a)
                area /= np.linalg.norm(area, axis=1, keepdims=True)
                expected.reshape(-1, 3, 6)[::2, :, 3:] = area[::2, None, :]
                got = np.frombuffer(mesh.read(), '<f4').reshape(n, 8)
                np.testing.assert_array_equal(got.view('<u4')[:, [3, 7]], words[:, [3, 7]])
                result = got[:, [0, 1, 2, 4, 5, 6]]
                np.testing.assert_allclose(result, expected, rtol=0, atol=3e-6)
                maximum = max(maximum, np.max(np.abs(result - expected)))
        print(vk.name, 'LFM1', vk.dispatches, 'dispatches, max abs error', maximum)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('catalog', type=Path)
    parser.add_argument('--adapter', type=int, default=0)
    args = parser.parse_args()
    run(args.catalog, args.adapter)
