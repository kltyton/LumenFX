"""LFSK v1: compact variable influence streams, world pose and inverse bind data."""
import hashlib
import re
import struct

import numpy as np

from .document import check, item
from .geometry import _geometry, combine, influences, local_instances


def _check_matrices(matrices):
    check(np.isfinite(matrices).all() and np.allclose(matrices[:, 3::4], [0, 0, 0, 1], rtol=0, atol=1e-6)
          and np.max(np.abs(matrices)) < 1e15, 'Invalid or non-affine joint transform')


def _worlds(pose, joints):
    matrices = np.array([pose.worlds[j].T.reshape(16) for j in joints])
    _check_matrices(matrices)
    return matrices.astype('<f4').tobytes()


def encode_placements(doc, node, skin, *, rigid_clip=False):
    """Retain LFI1 for the legacy rigid clip host. LFI2 uses the GPU palette directly."""
    rows = np.array([local.T.reshape(16) for local in local_instances(doc, node)])
    _check_matrices(rows)
    version = b'LFI1' if rigid_clip else b'LFI2'
    return struct.pack('<4sI32s', version, len(rows), hashlib.sha256(skin).digest()) + rows.astype('<f4').tobytes()


def encode_attributes(doc, node, placements):
    """LFA1 stores decoded, tightly packed channels. UINT values never pass through float32."""
    attrs = node['extensions']['EXT_mesh_gpu_instancing']['attributes']
    keys = sorted(name for name in attrs if name.startswith('_'))
    if not keys:
        return b''
    count, = struct.unpack_from('<I', placements, 4)
    check(len(keys) <= 64, 'LFA1 exceeds 64 custom attributes')
    parts = [struct.pack('<4sII32s', b'LFA1', count, len(keys), hashlib.sha256(placements).digest())]
    shapes = ('SCALAR', 'VEC2', 'VEC3', 'VEC4', 'MAT2', 'MAT3', 'MAT4')
    for key in keys:
        check(re.fullmatch(r'_[A-Za-z0-9_]{1,127}', key), 'Invalid LFA1 semantic ' + key)
        spec = item(doc.root['accessors'], attrs[key], 'custom attribute')
        values = doc.accessor(attrs[key])
        check(len(values) == count, 'Inconsistent LFA1 attribute count')
        shape = shapes.index(spec['type']) + 1
        normalized = spec.get('normalized', False)
        dtype = '<f4' if normalized or spec['componentType'] == 5126 else (
            '<i4' if spec['componentType'] in (5120, 5122) else '<u4')
        parts.extend((struct.pack('<HBBI', len(key), shape, normalized, spec['componentType']),
                      key.encode('ascii'), values.astype(dtype, copy=False).tobytes()))
    return b''.join(parts)


class PoseCache:
    """Write the same bounded LFP1 companion consumed by the external BlenderPoseClip host."""
    def __init__(self, pose, node_index, frames, duration):
        self.node = node_index
        self.frames, self.duration = frames, duration
        node = pose.scene.nodes[node_index]
        self.joints = (pose.scene.doc.root['skins'][node['skin']]['joints']
                       if 'skin' in node else [node_index])
        self.weights = pose.scene.weights(pose.locals.get(node_index, node))
        self.morph_changed = False
        self.samples = []
        self.byte_size = len(self.joints) * 64 * frames
        check(self.byte_size <= 64 << 20, 'LFP1 pose cache exceeds 64 MiB')

    def append(self, pose):
        node = pose.locals.get(self.node, pose.scene.nodes[self.node])
        self.morph_changed |= not np.array_equal(self.weights, pose.scene.weights(node))
        self.samples.append(_worlds(pose, self.joints))

    def finish(self, skin, mesh):
        check(len(self.samples) == self.frames, 'Incomplete pose cache')
        header = struct.pack('<4sIIdd32s32s', b'LFP1', self.frames, len(self.joints),
                             self.duration / self.frames, self.duration,
                             hashlib.sha256(skin).digest(), hashlib.sha256(mesh).digest())
        return b''.join([header, *self.samples])


def encode(pose, node_index, *, surface_materials=None, allow_rigid_morph=False):
    """Bake morph weights at this pose only. Skeletal transforms remain fully dynamic."""
    scene = pose.scene
    doc = scene.doc
    check(node_index in pose.worlds, 'Skin node absent from selected scene')
    node = pose.locals.get(node_index, scene.nodes[node_index])
    rigid = 'skin' not in node
    instanced = 'EXT_mesh_gpu_instancing' in node.get('extensions', {})
    check('mesh' in node and (not rigid or allow_rigid_morph or instanced), 'Selected node has no skinned mesh')
    mesh = item(doc.root['meshes'], node['mesh'], 'mesh')
    if rigid:
        # The node's world transform already includes its ancestors. Bind local
        # vertices to that one transform and leave the input document intact.
        check(instanced or len(scene.weights(node)) > 0, 'Selected unskinned node has no morph targets')
        skin = {'joints': [node_index]}
    else:
        skin = item(doc.root['skins'], node['skin'], 'skin')
    joints = skin['joints']
    check(0 < len(joints) <= 65536 and len(set(joints)) == len(joints), 'Invalid joint table')
    if not rigid:
        pose.palette(node['skin'])
    if 'inverseBindMatrices' in skin:
        bind = doc.accessor(skin['inverseBindMatrices'], 'MAT4', [5126])[:len(joints)]
    else:
        bind = np.tile(np.eye(4).reshape(1, 16), (len(joints), 1))
    worlds = _worlds(pose, joints)
    _check_matrices(bind)
    vertex_blocks, weight_blocks, index_blocks = [], [], []
    parts, sections, mesh_indices = [], [], []
    vertices = records = indices = 0
    weights = scene.weights(node)
    for prim in mesh['primitives']:
        attrs = prim['attributes']
        count = len(doc.accessor(attrs['POSITION'], 'VEC3'))
        check(vertices+count <= 500_000, 'Skin exceeds vertex budget')
        if surface_materials is None:
            xyz, normals, *_, tri = _geometry(doc, prim, np.eye(4), weights, {}, True)
        else:
            check(len(parts) < 4096, 'Skin exceeds 4096 mesh sections')
            slot, material = surface_materials.resolve(prim)
            *streams, tri = _geometry(doc, prim, np.eye(4), weights, material, surface_materials.studio)
            xyz, normals = streams[:2]
            parts.append(streams)
            sections.append((slot, tri.size))
            mesh_indices.append(tri + vertices)
        check(indices + tri.size <= 3_000_000, 'Skin exceeds triangle budget')
        check(np.all(np.isfinite(xyz)) and np.max(np.abs(xyz)) < 1e15, 'Invalid bind positions')
        # Prefix sums avoid padding all vertices to the maximum number of weights.
        totals = np.zeros(count)
        lengths = np.zeros(count, dtype='<u4')
        sets = ([(np.zeros((count, 1), dtype='<u4'), np.ones((count, 1), dtype='<f4'))]
                if rigid else list(influences(doc, len(joints), attrs, count)))
        for _, values in sets:
            totals += values.sum(axis=1, dtype=float)
            lengths += np.count_nonzero(values, axis=1).astype('<u4')
        check(np.all(totals > 0) and np.isfinite(totals).all(), 'Invalid total skin weight')
        n = int(lengths.sum())
        check(n + records <= 8_000_000, 'Skin exceeds joint-weight budget')
        offsets = np.cumsum(lengths, dtype='<u4') - lengths
        block = np.zeros((count, 8), dtype='<f4')
        block[:, :3] = xyz
        block[:, 4:7] = normals
        block.view('<u4')[:, 3] = offsets + records
        block.view('<u4')[:, 7] = lengths
        pairs = np.zeros((n, 2), dtype='<f4')
        for ids, values in sets:
            for column in range(values.shape[1]):
                mask = values[:, column] > 0
                at = offsets[mask]
                pairs.view('<u4')[at, 0] = ids[mask, column]
                pairs[at, 1] = values[mask, column] / totals[mask]
                offsets[mask] += 1
        check(np.all(pairs[:, 1] > 0), 'Joint weight too small for float32')
        weight_blocks.append(pairs.tobytes())
        vertex_blocks.append(block.tobytes())
        index_blocks.append((tri + vertices).astype('<u4').tobytes())
        vertices += count
        records += n
        indices += tri.size
    check(vertices and indices, 'Empty skin')
    header = struct.pack('<4s5I', b'LFSK', 1, vertices, len(joints), records, indices)
    skin = b''.join([header, np.asarray(joints, '<u4').tobytes(), np.asarray(bind, '<f4').tobytes(),
                     worlds, *vertex_blocks, *weight_blocks, *index_blocks])
    if surface_materials is not None:
        return skin, combine(parts, mesh_indices, sections)
    return skin
