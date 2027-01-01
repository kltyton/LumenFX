# SPDX-License-Identifier: GPL-3.0-or-later
"""Extract evaluated surfaces and point distributions without editing source data."""
import struct

import numpy as np
from mathutils import Matrix

from .lfmesh import encode


def basis(scale):
    return Matrix(((scale, 0, 0, 0), (0, 0, scale, 0),
                   (0, -scale, 0, 0), (0, 0, 0, 1)))


def read(items, field, width, dtype=np.float32):
    result = np.empty(len(items) * width, dtype=dtype)
    items.foreach_get(field, result)
    return result.reshape(-1, width)


def normalized(data):
    length = np.linalg.norm(data, axis=1, keepdims=True)
    if np.any(length < 1e-12):
        raise ValueError("Zero-length basis vector. Remove collapsed faces or zero scales")
    return data / length


def positions(coords, transform):
    matrix = np.asarray(transform)
    return coords @ matrix[:3, :3].T + matrix[:3, 3]


def vector_field(data, transform):
    """LFVF v1 stores block-space bounds and X-fastest, centred RGBA16F texels."""
    field = data.attributes["lumenfx_field"]
    if field.domain != "POINT" or field.data_type != "FLOAT_VECTOR":
        raise ValueError("lumenfx_field must be a point-domain vector")
    if not 0 < len(field.data) <= 128 ** 3:
        raise ValueError("Vector field must contain 1 to 128³ samples")
    coords = positions(read(data.attributes["position"].data, "vector", 3), transform)
    vectors = read(field.data, "vector", 3) @ np.asarray(transform)[:3, :3].T
    if not np.isfinite(coords).all() or not np.isfinite(vectors).all() or np.max(np.abs(vectors)) > 65504:
        raise ValueError("Non-finite field or vector outside half-float range")
    axes = [np.unique(axis, return_inverse=True) for axis in coords.T]
    sizes = tuple(len(axis) for axis, _ in axes)
    if min(sizes) < 2 or max(sizes) > 128 or np.prod(sizes) != len(coords):
        raise ValueError("Use a complete axis-aligned XYZ field grid, 2–128 samples per dimension")
    order = np.ravel_multi_index(tuple(index for _, index in axes), sizes, order="F")
    if len(np.unique(order)) != len(coords):
        raise ValueError("Duplicate field samples")
    low, high = [], []
    for axis, _ in axes:
        step = np.diff(axis)
        if not np.allclose(step, step[0], rtol=1e-4, atol=1e-6):
            raise ValueError("Uneven field spacing")
        low.append(axis[0] - step[0] * .5)
        high.append(axis[-1] + step[0] * .5)
    rgba = np.zeros((len(coords), 4), dtype="<f2")
    rgba[order, :3] = vectors
    return struct.pack("<4s4i6fi", b"LFVF", 1, *sizes, *low, *high, 8) + rgba.tobytes()


def point_source(coords, colors=None, directions=None):
    # Vertex placement uses unique referenced vertex IDs. An individual point
    # has no incident face. Repeated indices introduce no spurious surface.
    n = len(coords)
    indices = np.repeat(np.arange(n), 3)
    if colors is None:
        colors = np.ones((n, 4))
    if directions is None:
        directions = np.tile((0, 1, 0), (n, 1))
        tangents = np.tile((1, 0, 0), (n, 1))
    else:
        tangents = normalized(np.cross(directions, np.eye(3)[np.argmin(np.abs(directions), axis=1)]))
    return encode(coords, directions, tangents,
                  np.ones(n), colors, [], indices, [("points", n * 3)])


def gather_attributes(mesh, obj):
    """Optional offline source data, indexed by source domain, not runtime vertices."""
    fields = {"FLOAT": ("value", 1), "INT": ("value", 1), "BOOLEAN": ("value", 1),
              "FLOAT_VECTOR": ("vector", 3), "FLOAT_COLOR": ("color", 4),
              "BYTE_COLOR": ("color", 4), "FLOAT2": ("vector", 2)}
    data = {}
    unsupported = []
    for attr in mesh.attributes:
        if attr.is_internal or attr.name.startswith(".") or attr.name == "position":
            continue
        if attr.data_type not in fields:
            unsupported.append(attr.name)
            continue
        field, width = fields[attr.data_type]
        dtype = {"INT": np.int32, "BOOLEAN": np.bool_}.get(attr.data_type, np.float32)
        data[attr.name] = dict(domain=attr.domain, type=attr.data_type,
                               data=read(attr.data, field, width, dtype).tolist())
    groups = {g.index: g.name for g in obj.vertex_groups}
    result = dict(attributes=data, unsupported=unsupported)
    if groups and hasattr(mesh, "vertices"):
        result["groups"] = [{groups[g.group]: g.weight for g in v.groups if g.group in groups}
                            for v in mesh.vertices]
    return result


def polygon_tangents(coords, normals, uv, triangles):
    """Blender's calc_tangents rejects n-gons. Accumulate their triangulated UV derivatives per corner."""
    a, b, c = triangles.T
    p, q = coords[b] - coords[a], coords[c] - coords[a]
    u, v = uv[b] - uv[a], uv[c] - uv[a]
    det = u[:, 0] * v[:, 1] - u[:, 1] * v[:, 0]
    inverse = np.divide(1, det, out=np.zeros_like(det), where=np.abs(det) > 1.e-10)
    weight = (inverse * np.linalg.norm(np.cross(p, q), axis=1))[:, None]
    s = (p * v[:, 1:] - q * u[:, 1:]) * weight
    t = (q * u[:, :1] - p * v[:, :1]) * weight
    tangent = np.zeros_like(normals)
    bitangent = np.zeros_like(normals)
    for corner in (a, b, c):
        np.add.at(tangent, corner, s)
        np.add.at(bitangent, corner, t)
    tangent -= normals * (tangent * normals).sum(axis=1, keepdims=True)
    sign = (np.cross(normals, tangent) * bitangent).sum(axis=1, keepdims=True)
    return tangent, np.where(sign < 0, -1., 1.)


def surface(mesh, transform, slots, capture=None, source_space=False, skin=None):
    channels = surface_channels(mesh, transform, slots, capture, source_space, skin)
    return encode(*channels), [name for name, _ in channels[-1]]


def surface_channels(mesh, transform, slots, capture=None, source_space=False, skin=None):
    mesh.calc_loop_triangles()
    if not mesh.loop_triangles:
        raise ValueError("No triangles. Add bevel to a curve or use a point source")
    matrix = np.asarray(transform)[:3, :3]
    orientation = np.sign(np.linalg.det(matrix))
    if not orientation:
        raise ValueError("Singular transform")
    corners = read(mesh.loops, "vertex_index", 1, np.int32).ravel()
    coords = positions(read(mesh.vertices, "co", 3)[corners], transform)
    normals = normalized(read(mesh.corner_normals, "vector", 3) @ np.linalg.inv(matrix))
    triangles = read(mesh.loop_triangles, "loops", 3, np.int32)
    if orientation < 0:
        triangles = triangles[:, ::-1]
    groups = read(mesh.loop_triangles, "material_index", 1, np.int32).ravel()
    order = np.argsort(groups, kind="stable")
    keys, counts = np.unique(groups, return_counts=True)
    sections = [(slots[int(slot)], int(num) * 3) for slot, num in zip(keys, counts)]
    layers = sorted(mesh.uv_layers, key=lambda uv: not uv.active_render)
    uv_data = []
    for layer in layers:
        uv = read(layer.uv, "vector", 2)
        uv[:, 1] = 1 - uv[:, 1]
        uv_data.append(uv)
    if layers and np.any(read(mesh.polygons, "loop_total", 1, np.int32) > 4):
        tangents, signs = polygon_tangents(coords, normals, uv_data[0], triangles)
    elif layers:
        mesh.calc_tangents(uvmap=layers[0].name)
        tangents = read(mesh.loops, "tangent", 3) @ matrix.T
        tangents -= normals * (tangents * normals).sum(axis=1, keepdims=True)
        # Flipping V also reverses UV handedness.
        signs = -orientation * read(mesh.loops, "bitangent_sign", 1)
        mesh.free_tangents()
    else:
        tangents = np.zeros_like(normals)
        signs = np.ones((len(normals), 1))
    missing = np.linalg.norm(tangents, axis=1) < 1e-10
    if missing.any():
        n = normals[missing]
        tangents[missing] = np.cross(n, np.eye(3)[np.argmin(np.abs(n), axis=1)])
        signs[missing] = 1
    rgba = None
    layer = mesh.color_attributes.active_color
    if layer is not None:
        rgba = read(layer.data, "color", 4)
        if layer.domain == "POINT":
            rgba = rgba[corners]
    if rgba is None:
        rgba = np.ones((len(corners), 4))
    if capture is not None:
        capture["corner_vertices"] = corners.tolist()
        capture["triangle_faces"] = read(mesh.loop_triangles, "polygon_index", 1, np.int32).ravel()[order].tolist()
    if skin is not None:
        # Preserve split normals, material ordering and mirrored winding in both streams.
        skin.update(corners=corners, positions=coords, normals=normals, indices=triangles[order])
    if source_space:
        # Explicit mesh manifests use centimetre source coordinates, just like
        # StaticMeshAssetLoader.toSourceCentimetres for standalone geometry.
        coords = coords[:, [0, 2, 1]] * 100
        normals = normals[:, [0, 2, 1]]
        tangents = tangents[:, [0, 2, 1]]
        signs = -signs
    return coords, normals, normalized(tangents), signs, rgba, uv_data, triangles[order], sections


class FragmentBatch:
    """Share a single timed draw source while retaining the ordered material sections."""
    def __init__(self, byte_limit):
        self.byte_limit = byte_limit
        self.parts = []
        self.vertices = self.indices = self.bytes = 0

    def add(self, channels, record):
        coords, normals, tangents, signs, colors, uvs, indices, sections = channels
        if self.parts and len(uvs) != len(self.parts[0][1]):
            raise ValueError("Fragment UV layouts differ. Export fragments separately")
        if len(self.parts) >= 64:
            raise ValueError("At most 64 fragments per frame batch")
        self.bytes += len(coords) * (60 + 8 * len(uvs)) + indices.size * 4
        if self.bytes > self.byte_limit:
            raise ValueError("Frame batch exceeds the mesh budget")
        record["batch"] = dict(first_corner=self.vertices, corners=len(coords),
                               first_index=self.indices, indices=int(indices.size))
        data = tuple(np.asarray(row, dtype="<f4") for row in (coords, normals, tangents, signs, colors))
        self.parts.append((data, uvs, indices + self.vertices, sections, record))
        self.vertices += len(coords)
        self.indices += indices.size

    def emit(self, output, delay, duration):
        if not self.parts:
            raise ValueError("No visible fragment meshes to batch")
        # Avoid sorting by material. Even sections with identical shaders may
        # carry translucent textures and depend on submission order.
        rows, layers, indices, groups, records = zip(*self.parts)
        attrs = [np.concatenate(values) for values in zip(*rows)]
        uvs = [np.concatenate(values) for values in zip(*layers)]
        sections = []
        for group in groups:
            for key, size in group:
                if sections and sections[-1][0] == key:
                    sections[-1] = (key, sections[-1][1] + size)
                else:
                    sections.append((key, size))
        payload = encode(*attrs, uvs, np.concatenate(indices), sections)
        emitter = output.emit(payload, [key for key, _ in sections], delay, duration, "MESH", 0)
        for record in records:
            record["surface"] = emitter


def evaluated_objects(context, selected):
    """Yield only live dependency graph entries, respecting selected instancers."""
    graph = context.evaluated_depsgraph_get()
    for item in graph.object_instances:
        owner = item.parent if item.is_instance else item.object
        if not item.show_self or not owner or owner.original not in selected:
            continue
        yield graph, item.object, item.matrix_world.copy()
