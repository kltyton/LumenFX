# SPDX-License-Identifier: GPL-3.0-or-later
"""Bake closed Blender meshes to LumenFX LFDF v1 in centimetre source space."""
from io import BytesIO
import struct

from mathutils.bvhtree import BVHTree
import numpy as np

from . import geometry


def check_shell(coords, faces):
    # Winding may be globally mirrored. Each directed edge still needs a unique reverse.
    if not len(faces):
        raise ValueError("Distance field needs triangle faces")
    a, b, c = coords[faces].transpose(1, 0, 2)
    if np.any(np.linalg.norm(np.cross(b - a, c - a), axis=1) < 1e-12):
        raise ValueError("Distance field needs non-degenerate triangles")
    edges = np.concatenate((faces[:, [0, 1]], faces[:, [1, 2]], faces[:, [2, 0]]))
    keys = edges[:, 0].astype(np.int64) * len(coords) + edges[:, 1]
    reverse = edges[:, 1].astype(np.int64) * len(coords) + edges[:, 0]
    ordered = np.sort(keys)
    if (ordered[1:] == ordered[:-1]).any() or not np.array_equal(ordered, np.sort(reverse)):
        raise ValueError("Signed distance needs a closed, consistently wound manifold. Weld seams or disable SDF")


def crossings(tree, start, end, y, z, limit):
    # One scanline per YZ sample. A tiny deterministic offset avoids shared edges.
    result = []
    x = start
    while x < end:
        hit, _, _, _ = tree.ray_cast((x, y, z), (1, 0, 0), end - x)
        if hit is None:
            break
        result.append(hit.x)
        x = max(hit.x, x) + 1.e-6
        if len(result) > limit:
            raise ValueError("Distance field has overlapping or unresolved faces")
    return result


def sample(tree, dims, half, face_count):
    axes = [np.linspace(-radius, radius, size * 7 + 1) for radius, size in zip(half, dims)]
    xs, ys, zs = (axis.tolist() for axis in axes)
    values = np.empty((len(zs), len(ys), len(xs)), np.float32)
    for iz, z in enumerate(zs):
        for iy, y in enumerate(ys):
            for jitter in (1.e-5, -1.7e-5, 3.1e-5):
                hits = crossings(tree, xs[0], xs[-1], y + jitter, z + .713 * jitter, face_count)
                if len(hits) % 2 == 0:
                    break
            else:
                raise ValueError("Distance field parity could not be resolved. Check self-intersections")
            signs = 1 - 2 * (np.searchsorted(hits, axes[0]) % 2)
            values[iz, iy] = [tree.find_nearest((x, y, z))[3] for x in xs] * signs
    if not np.isfinite(values).all() or not (values < 0).any():
        raise ValueError("No resolved solid interior. Increase SDF resolution or thicken the surface")
    return values


def mip(dims, half, values):
    # Neighbours overlap by one texel. The runtime interpolates 7 intervals per 8³ brick.
    limit = min(1.25, 4 * np.max(2 * half / (dims * 7)))
    encoded = np.rint(np.clip(.5 + .5 * values / limit, 0, 1) * 255).astype(np.uint8)
    bricks = np.lib.stride_tricks.sliding_window_view(encoded, (8, 8, 8))[::7, ::7, ::7]
    bricks = bricks.reshape(-1, 512)
    # A missing brick means positive saturation. Keep fully negative bricks.
    used = (bricks != 255).any(axis=1)
    table = np.full(len(bricks), -1, dtype="<i4")
    table[used] = np.arange(used.sum())
    payload = table.tobytes() + bricks[used].tobytes()
    return (struct.pack("<4i8fi", *dims, used.sum(), *(.5 / half), .5, .5, .5,
                        limit * 2, -limit, len(payload)) + payload)


def bake(mesh, transform, quality):
    coords = geometry.positions(geometry.read(mesh.vertices, "co", 3), transform)[:, [0, 2, 1]] * 100
    faces = geometry.read(mesh.loop_triangles, "vertices", 3, np.int32)
    if not len(faces):
        raise ValueError("SDF requires a closed surface")
    surface = coords[np.unique(faces)]
    low, high = surface.min(axis=0), surface.max(axis=0)
    origin = (low + high) * .5
    extent = (high - low) * .5
    if not np.isfinite(extent).all() or extent.min() <= 0:
        raise ValueError("Distance field needs a solid 3D mesh")
    max_bricks = {"LOW": 4, "MEDIUM": 8, "HIGH": 12}[quality]
    dims = np.ceil(extent / extent.max() * (max_bricks // 4)).astype(int) * 4
    # The field bounds include a one-cell margin. Extra border texels keep the
    # upper bound strictly below UV=1 even after float conversion.
    half = extent / (1 - 4 / (dims * 7))
    bounds = half * (1 - 2 / (dims * 7))
    unit = bounds.max()
    normalized = (coords - origin) / unit
    check_shell(normalized, faces)
    tree = BVHTree.FromPolygons(normalized.tolist(), faces.tolist(), all_triangles=True)
    values = sample(tree, dims, half / unit, len(faces))
    output = BytesIO()
    output.write(struct.pack("<4s3i6f", b"LFDF", 1, 0, 3, *(origin - bounds), *(origin + bounds)))
    for step in (1, 2, 4):
        output.write(mip(dims // step, half / unit, values[::step, ::step, ::step]))
    mesh_bounds = dict(origin=origin.tolist(), extent=extent.tolist(), radius=float(np.linalg.norm(extent)))
    return output.getvalue(), mesh_bounds
