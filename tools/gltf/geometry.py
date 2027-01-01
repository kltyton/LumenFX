"""Sample evaluated node geometry, in metres and Y up, for standalone LFMesh."""
import math

import numpy as np

from .document import check, integer, item
from .motion import matrix, vector


def triangles(doc, prim, count):
    if 'indices' in prim:
        raw = doc.accessor(prim['indices'], 'SCALAR', (5121, 5123, 5125), False)[:, 0]
        check(raw.max() < count and raw.max() != np.iinfo(raw.dtype).max, 'Triangle index out of bounds')
        ids = raw.astype(np.int32)
    else:
        ids = np.arange(count, dtype=np.int32)
    mode = prim.get('mode', 4)
    check(len(ids) >= 3, 'Expected at least one triangle')
    if mode == 4:
        check(len(ids) % 3 == 0, 'Incomplete triangle')
        return ids.reshape(-1, 3)
    if mode == 5:
        strip = np.column_stack((ids[:-2], ids[1:-1], ids[2:]))
        strip[1::2, :2] = strip[1::2, 1::-1].copy()
        return strip
    if mode == 6:
        return np.column_stack((np.full(len(ids)-2, ids[0]), ids[1:-1], ids[2:]))
    raise ValueError(f'Primitive mode {mode} cannot be rendered as triangles')


def normalize(values, fallback):
    length = np.linalg.norm(values, axis=1)
    good = length > 1e-12
    values[good] /= length[good, None]
    values[~good] = fallback if np.ndim(fallback) == 1 else fallback[~good]
    return values


def local_instances(doc, node):
    """Yield local transforms in accessor order. A custom-only batch has identity TRS."""
    ext = node.get('extensions', {}).get('EXT_mesh_gpu_instancing')
    check(isinstance(ext, dict) and isinstance(ext.get('attributes'), dict) and ext['attributes'],
          'Invalid instance attributes')
    arrays, count = {}, None
    for key, index in ext['attributes'].items():
        spec = item(doc.root['accessors'], index, 'instance accessor')
        size = integer(spec['count'], 'instance count', 1, 4096)
        check(count is None or size == count, 'Inconsistent instance attribute counts')
        count = size
        if key == 'ROTATION':
            arrays['rotation'] = doc.accessor(index, 'VEC4', (5120, 5122, 5126), spec['componentType'] != 5126)
        elif key in ('TRANSLATION', 'SCALE'):
            arrays[key.lower()] = doc.accessor(index, 'VEC3', (5126,), False)
        else:
            check(key.startswith('_'), 'Unknown instance semantic: ' + key)
            doc.accessor(index)  # Validate even when only a mesh preview is requested.
    for i in range(count):
        yield matrix({k: v[i] for k, v in arrays.items()})


def instances(doc, node, world):
    if 'EXT_mesh_gpu_instancing' not in node.get('extensions', {}):
        yield world
        return
    for local in local_instances(doc, node):
        yield world @ local


def influences(doc, joint_count, attrs, count):
    sets = sum(key.startswith('JOINTS_') for key in attrs)
    check(0 < sets <= 16 and sets == sum(k.startswith('WEIGHTS_') for k in attrs),
          'Missing or unpaired skin attributes')
    for i in range(sets):
        joints = doc.accessor(attrs[f'JOINTS_{i}'], 'VEC4', (5121, 5123), False)
        weights = doc.accessor(attrs[f'WEIGHTS_{i}'], 'VEC4', (5121, 5123, 5126))
        check(len(joints) == len(weights) == count and joints.max() < joint_count
              and weights.dtype.kind == 'f' and weights.min() >= 0, 'Invalid joint indices or weights')
        yield joints, weights


def _skin(doc, palette, attrs, count):
    blend = np.zeros((count, 3, 4))
    sums = np.zeros(count)
    for joints, weights in influences(doc, len(palette), attrs, count):
        for j in range(4):
            blend += palette[joints[:, j], :3] * weights[:, j, None, None]
            sums += weights[:, j]
    check(np.all(sums > 0), 'Vertex has zero total joint weight')
    return blend / sums[:, None, None]


def _uv(doc, attrs, count, material, preserve_uv=False):
    info = material.get('pbrMetallicRoughness', {}).get('baseColorTexture', {})
    ext = info.get('extensions', {}).get('KHR_texture_transform', {})
    channel = ext.get('texCoord', info.get('texCoord', 0))
    channels = [doc.accessor(attrs[f'TEXCOORD_{i}'], 'VEC2')
                for i in range(sum(k.startswith('TEXCOORD_') for k in attrs))]
    check(len(channels) <= 8 and all(len(a) == count for a in channels), 'Invalid texture coordinates')
    if preserve_uv or not info:
        return channels or [np.zeros((count, 2))]
    uv = item(channels, channel, 'base color UV set')
    if channel != 0:
        channels.append(channels[0])
    a = ext.get('rotation', 0)
    c, s = math.cos(a), math.sin(a)
    result = (uv * vector(ext.get('scale', [1, 1]), 2)) @ np.array([[c, s], [-s, c]])
    channels[0] = result + vector(ext.get('offset', [0, 0]), 2)
    return channels


def _geometry(doc, prim, transform, weights, material, preserve_uv=False, flip_instance=False):
    attrs = prim['attributes']
    xyz = doc.accessor(attrs['POSITION'], 'VEC3').astype(float)
    n = len(xyz)
    check(all(len(doc.accessor(a)) == n for a in attrs.values()), 'Inconsistent vertex counts')
    ids = triangles(doc, prim, n)
    normals = doc.accessor(attrs['NORMAL'], 'VEC3').astype(float) if 'NORMAL' in attrs else None
    signs = np.ones(n)
    tangents = None
    if 'TANGENT' in attrs:
        data = doc.accessor(attrs['TANGENT'], 'VEC4')
        tangents = data[:, :3].astype(float)
        signs = data[:, 3].astype(float)
    targets = prim.get('targets', [])
    check(len(weights) == len(targets), 'Morph weight count does not match targets')
    for weight, target in zip(weights, targets):
        for key, dest in (('POSITION', xyz), ('NORMAL', normals), ('TANGENT', tangents)):
            if key in target:
                delta = doc.accessor(target[key], 'VEC3')
                check(dest is not None and len(delta) == n, f'Invalid {key} morph target')
                dest += weight * delta
    linear = transform[..., :3, :3]
    xyz = (linear @ xyz[..., None])[..., 0] + transform[..., :3, 3]
    det = np.linalg.det(linear)
    if flip_instance or (np.ndim(det) == 0 and det < 0):
        ids = ids[:, [0, 2, 1]]
    signs *= np.where(det < 0, -1., 1.)
    if normals is None:
        a, b, c = xyz[ids].transpose(1, 0, 2)
        faces = np.cross(b-a, c-a)
        normals = np.zeros_like(xyz)
        for row in ids.T:
            np.add.at(normals, row, faces)
    else:
        # Cofactors transform normals without taking the inverse of singular scales.
        x, y, z = np.moveaxis(linear, -2, 0)
        cof = np.stack((np.cross(y, z), np.cross(z, x), np.cross(x, y)), axis=-2)
        normals = (cof @ normals[..., None])[..., 0] * np.where(det < 0, -1., 1.)[..., None]
    normals = normalize(normals, (0., 1., 0.))
    axis = np.where((np.abs(normals[:, 1]) > .9)[:, None], [1., 0., 0.], [0., 1., 0.])
    default = normalize(np.cross(axis, normals), (1., 0., 0.))
    if tangents is None:
        tangents = default
    else:
        tangents = (linear @ tangents[..., None])[..., 0]
        tangents -= normals * np.sum(normals * tangents, axis=1, keepdims=True)
        tangents = normalize(tangents, default)
    colors = np.ones((n, 4))
    if 'COLOR_0' in attrs:
        tint = doc.accessor(attrs['COLOR_0'])
        check(tint.shape[1] in (3, 4), 'Invalid COLOR_0')
        colors[:, :tint.shape[1]] = tint
    colors *= vector(material.get('pbrMetallicRoughness', {}).get('baseColorFactor', [1]*4), 4)
    if material.get('alphaMode', 'OPAQUE') == 'OPAQUE':
        colors[:, 3] = 1
    return xyz, normals, tangents, signs, colors, _uv(doc, attrs, n, material, preserve_uv), ids


def sample(pose, materials):
    doc = pose.scene.doc
    parts, sections, indices = [], [], []
    vertex_count, index_count = 0, 0
    for i, world in pose.worlds.items():
        node = pose.locals.get(i, pose.scene.nodes[i])
        if 'mesh' not in node:
            continue
        mesh = item(doc.root['meshes'], node['mesh'], 'mesh')
        weights = pose.scene.weights(node)
        # A skinned node's TRS is ignored. Instance transforms are in bind space,
        # after morphing and before the joint palette, just like the GPU host.
        skinned = 'skin' in node
        placed = 'EXT_mesh_gpu_instancing' in node.get('extensions', {})
        for transform in instances(doc, node, np.eye(4) if skinned else world):
            flip = skinned and placed and np.linalg.det(transform[:3, :3]) < 0
            for prim in mesh['primitives']:
                attrs = prim['attributes']
                n = len(doc.accessor(attrs['POSITION'], 'VEC3'))
                check(vertex_count+n <= 500_000, 'Frame exceeds 500,000 vertices')
                check(len(parts) < 4096, 'Frame exceeds 4096 mesh sections')
                slot, material = materials.resolve(prim)
                mapping = _skin(doc, pose.palette(node['skin']), attrs, n) if skinned else transform
                if skinned and placed:
                    mapping = mapping @ transform
                *streams, ids = _geometry(doc, prim, mapping, weights, material, materials.studio, flip)
                index_count += ids.size
                check(index_count <= 3_000_000, 'Frame exceeds index budget')
                indices.append(ids + vertex_count)
                sections.append((slot, ids.size))
                vertex_count += n
                parts.append(streams)
    return combine(parts, indices, sections)


def combine(parts, indices, sections):
    """Preserve primitive and triangle order for both the posed and bind surfaces."""
    check(parts, 'Scene contains no triangle meshes')
    channels = max(len(p[5]) for p in parts)
    uvs = [np.concatenate([p[5][i] if i < len(p[5]) else np.zeros((len(p[0]), 2)) for p in parts])
           for i in range(channels)]
    streams = [np.concatenate([p[i] for p in parts]) for i in range(5)]
    return (*streams, uvs, np.concatenate(indices), sections)
