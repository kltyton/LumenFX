"""Build a bounded shared-vertex GLB and check a desktop GPU readback against NumPy."""
import argparse
from pathlib import Path

import numpy as np

from .pack import bake
from .test_gltf import glb


SIDE, TARGETS, FRAMES = 201, 64, 256


def sheet():
    y, x = np.mgrid[:SIDE, :SIDE]
    positions = np.stack([x, y, np.zeros_like(x)], axis=-1).reshape(-1, 3).astype('<f4')
    a = (x + y * SIDE)[:-1, :-1].ravel()
    triangles = np.stack([a, a+1, a+SIDE, a+SIDE, a+1, a+SIDE+1], axis=-1).reshape(-1, 3)
    return positions, triangles.astype('<u4')


def offsets(xyz, j):
    delta = np.zeros_like(xyz)
    delta[:, 2] = .04 * np.sin(xyz[:, 0] * ((j % 8) + 1) * .03 + xyz[:, 1] * (1 + j//8) * .05)
    return delta


def create(folder):
    folder.mkdir(parents=True)
    xyz, tri = sheet()
    data, views, accessors = bytearray(), [], []

    def add(values, kind='VEC3', component=5126):
        views.append(dict(buffer=0, byteOffset=len(data), byteLength=values.nbytes))
        data.extend(values.tobytes())
        accessor = dict(bufferView=len(views)-1, type=kind, count=len(values), componentType=component)
        if component == 5126:
            accessor.update(min=values.min(axis=0).tolist(), max=values.max(axis=0).tolist())
        accessors.append(accessor)
        return len(accessors)-1

    position = add(xyz)
    indices = add(tri.reshape(-1, 1), 'SCALAR', 5125)
    targets = [dict(POSITION=add(offsets(xyz, i))) for i in range(TARGETS)]
    times = add(np.array([[0], [1]], '<f4'), 'SCALAR')
    weights = add(np.zeros((TARGETS * 2, 1), '<f4'), 'SCALAR')
    primitive = dict(attributes=dict(POSITION=position), indices=indices, targets=targets)
    clip = dict(samplers=[dict(input=times, output=weights)],
                channels=[dict(sampler=0, target=dict(node=0, path='weights'))])
    doc = dict(asset=dict(version='2.0'), scene=0, scenes=[dict(nodes=[0])], nodes=[dict(mesh=0)],
               meshes=[dict(primitives=[primitive])], animations=[clip], accessors=accessors,
               bufferViews=views, buffers=[dict(byteLength=len(data))])
    source = folder / 'dense.glb'
    source.write_bytes(glb(doc, bytes(data)))
    report = bake(source, folder / 'pack', 'qa:dense', clip=0, fps=4, skin_node=[0],
                  skin_playback='compact', morph_targets=True)
    print(report['skins']['qa:dense/node_0'])
    controls = np.random.default_rng(8392).uniform(-1, 1, (FRAMES, TARGETS)).astype('<f4')
    (folder / 'controls.bin').write_bytes(controls.tobytes())


def reference(folder):
    base, tri = sheet()
    weights = np.fromfile(folder / 'controls.bin', '<f4').reshape(FRAMES, TARGETS)[-1]
    positions = base.astype(float)
    for j, weight in enumerate(weights):
        positions += float(weight) * offsets(base, j).astype(float)
    a, b, c = positions[tri].transpose(1, 0, 2)
    areas = np.cross(b-a, c-a)
    normals = np.zeros_like(positions)
    for corners in tri.T:
        np.add.at(normals, corners, areas)
    normals /= np.linalg.norm(normals, axis=1, keepdims=True)
    return positions, normals, weights


def compare(actual, positions, normals):
    for name, result, ref in [('positions', actual[:, :3], positions), ('normals', actual[:, 4:7], normals)]:
        np.testing.assert_allclose(result, ref, rtol=0, atol=3e-6, equal_nan=False)
        print(name, len(actual), 'max absolute error', np.max(np.abs(result-ref)))


def verify(folder):
    positions, normals, _ = reference(folder)
    actual = np.fromfile(folder / 'surface.bin', '<f4').reshape(len(positions), 8)
    compare(actual, positions, normals)
    timings = np.loadtxt(folder / 'elapsed.ns', dtype=np.int64)
    assert timings.shape == (FRAMES,) and np.all(timings > 0)
    print('GPU elapsed ms P50/P95/P99/max', np.sort(timings)[[(FRAMES-1)*q//100 for q in (50, 95, 99, 100)]] / 1e6)


def verify_vulkan(folder, catalog, adapter):
    import hashlib
    import struct
    from ..shaders.vulkan_probe import Device, Kernel

    positions, normals, weights = reference(folder)
    _, tri = sheet()
    n = len(positions)
    path = folder / 'pack/assets/qa/lumenfx/skins/dense/node_0.lfmorph'
    raw = path.read_bytes()
    header = struct.Struct('<4sIIId32s')
    magic, vertices, targets, frames, duration, digest = header.unpack_from(raw)
    flags = header.size + 4 * frames * targets
    planes = memoryview(raw)[flags + n:]
    if ((magic, vertices, targets, frames, duration) != (b'LFM1', n, TARGETS, 4, 1.)
            or digest != hashlib.sha256(path.with_suffix('.lfskin').read_bytes()).digest()
            or raw[flags:flags+n] != bytes([1]) * n or len(planes) != (targets + 1) * n * 24):
        raise ValueError('Expected the exported dense sheet fixture')

    # Stable order preserves the original triangle order at each shared vertex.
    ids = tri.ravel()
    freq = np.bincount(ids, minlength=n)
    sorting = np.argsort(ids, kind='stable')
    fans = np.empty((n + len(ids), 2), dtype='<u4')
    fans[:n, 0] = n + np.cumsum(freq) - freq
    fans[:n, 1] = freq
    fans[n:, 0] = np.roll(tri, -1, axis=1).ravel()[sorting]
    fans[n:, 1] = np.roll(tri, -2, axis=1).ravel()[sorting]
    words = np.zeros((n, 8), '<u4')
    words[:, 3] = np.arange(n)
    words[:, 7] = 1
    with Device(catalog, adapter) as vk:
        mesh, shapes = vk.buffer(words), vk.buffer(planes)
        topology, coeff = vk.buffer(fans), vk.buffer(weights)
        for name, buffers in [('lfm1_blend', (shapes, coeff, mesh)), ('lfm1_normals', (topology, mesh))]:
            program = Kernel(vk, name)
            for i, buf in enumerate(buffers):
                buf.bind_to_storage_buffer(i)
            program.run((n + 63) // 64)
            vk.memory_barrier()
        got = np.frombuffer(mesh.read(), '<f4').reshape(n, 8)
        np.testing.assert_array_equal(got.view('<u4')[:, [3, 7]], words[:, [3, 7]])
        print(vk.name, vk.dispatches, 'dispatches, metadata unchanged, compared to NumPy')
        compare(got, positions, normals)
        gl = np.fromfile(folder / 'surface.bin', '<f4').reshape(n, 8)
        print('Compared to desktop GL')
        compare(got, gl[:, :3], gl[:, 4:7])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('folder', type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--verify', action='store_true')
    mode.add_argument('--compiled', type=Path, help='Directory containing the emitted Vulkan programs')
    parser.add_argument('--adapter', type=int, default=0)
    args = parser.parse_args()
    if args.compiled is not None:
        verify_vulkan(args.folder, args.compiled, args.adapter)
    else:
        (verify if args.verify else create)(args.folder)
