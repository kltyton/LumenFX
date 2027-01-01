"""LFM1/2 companions. Raw glTF target offsets in the same vertex order as LFSK."""
import hashlib
import struct

import numpy as np

from .document import check


def encode_morph(pose, node_index, skin, weights, duration, warnings, remaining):
    doc = pose.scene.doc
    node = pose.scene.nodes[node_index]
    primitives = doc.root['meshes'][node['mesh']]['primitives']
    vertices = struct.unpack_from('<I', skin, 8)[0]
    targets, frames = len(weights[0]), len(weights)
    check(1 <= targets <= 64 and 1 <= frames <= 256, 'LFM1 requires 1..64 targets and 1..256 frames')
    tangents = any('TANGENT' in prim['attributes'] for prim in primitives)
    stride = 10 if tangents else 6
    size = 4 * stride * vertices * (targets + 1)
    check(size <= 64 << 20 and size + vertices + 56 + 4 * frames * targets <= remaining,
          'LFM1 exceeds 64 MiB target or combined skin cache budget')
    samples = np.asarray(weights, dtype=float)
    check(samples.shape == (frames, targets) and np.all(np.abs(samples) <= 1e6), 'Invalid LFM1 weights')
    # First plane is the unmodified base, even for clips trimmed to a non-zero starting weight.
    planes = np.zeros((targets + 1, vertices, stride), dtype='<f4')
    if tangents:
        # Mixed meshes can contain primitives without authored tangents. The GPU
        # synthesizes a stable perpendicular for zero-length base directions.
        planes[0, :, 9] = 1
    generate = np.zeros(vertices, dtype='u1')
    offset = 0
    for prim in primitives:
        attrs = prim['attributes']
        count = len(doc.accessor(attrs['POSITION'], 'VEC3'))
        span = slice(offset, offset + count)
        check(len(prim['targets']) == targets and offset + count <= vertices, 'Inconsistent LFM1 primitive')
        if 'NORMAL' not in attrs:
            generate[span] = 1
        for plane, source in enumerate([attrs, *prim['targets']]):
            if 'TANGENT' in source:
                check('TANGENT' in attrs, 'LFM2 tangent target requires a base tangent')
                values = doc.accessor(source['TANGENT'], 'VEC3' if plane else 'VEC4')
                check(len(values) == count and np.all(np.abs(values) <= 1e6), 'Invalid LFM2 tangent')
                if not plane:
                    check(np.all(np.abs(values[:, 3]) == 1), 'Invalid LFM2 tangent handedness')
                planes[plane, span, 6:6 + values.shape[1]] = values
            for key, start, limit in (('POSITION', 0, 1e15), ('NORMAL', 3, 1e6)):
                if key in source:
                    values = doc.accessor(source[key], 'VEC3')
                    check(len(values) == count and np.all(np.abs(values) <= limit), 'Invalid LFM1 ' + key)
                    planes[plane, span, start:start+3] = values
        offset += count
    check(offset == vertices, 'LFM1 vertex count differs from LFSK')
    if generate.any():
        index_count, = struct.unpack_from('<I', skin, 20)
        indices = np.frombuffer(skin, '<u4', offset=len(skin) - 4 * index_count)
        # The encoder already range-checked the indices. Only reconstructed
        # normals traverse incident triangles on the device.
        fan = np.bincount(indices, minlength=vertices)
        check(np.all(fan[generate != 0] <= 4096), 'LFM1 vertex fan exceeds 4096')
    header = struct.pack('<4sIIId32s', b'LFM2' if tangents else b'LFM1', vertices, targets, frames, duration,
                         hashlib.sha256(skin).digest())
    return b''.join((header, samples.astype('<f4').tobytes(), generate.tobytes(), planes.tobytes()))
