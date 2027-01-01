# SPDX-License-Identifier: GPL-3.0-or-later
"""Bounded Blender-only partitions. A yielded BMesh belongs to its generator."""
from contextlib import ExitStack, contextmanager
from dataclasses import dataclass
from itertools import product
from math import prod

import bmesh
from mathutils import Vector
from mathutils.bvhtree import BVHTree

from .fracture import centroid, clip, clip_plane, finish_cap, sites, validate


@dataclass(frozen=True)
class Partition:
    mode: str = "VORONOI"
    grid: tuple = (3, 1, 3)
    levels: int = 1
    impact: object = None
    reach: float = .25
    irregular: bool = False
    exact: bool = False

    def estimate(self, count):
        if self.exact and self.mode not in {"VORONOI", "IMPACT", "GRID"}:
            raise ValueError("Exact solid clipping requires grid, impact or Voronoi")
        if self.mode not in {"PARTS", "MATERIAL", "GRID", "IMPACT", "VORONOI"}:
            raise ValueError("Unknown partition method")
        if not 1 <= self.levels <= 3 or not 1 <= count <= 64:
            raise ValueError("Choose 1–3 levels and at most 64 fragments")
        if self.mode in {"GRID", "IMPACT"}:
            if len(self.grid) != 3 or min(self.grid) < 1 or prod(self.grid) > 64:
                raise ValueError("Choose 1–64 grid cells")
            if self.mode == "IMPACT":
                if self.impact is None or not self.reach > 0:
                    raise ValueError("A local impact requires a point and a positive radius")
                return 64
            count = prod(self.grid)
        if self.mode in {"PARTS", "MATERIAL"}:
            return 64
        leaves = count * 2 ** (self.levels - 1)
        if leaves > 64:
            raise ValueError("Reduce levels or divisions. At most 64 fragments are supported")
        return leaves


@contextmanager
def copied(mesh):
    other = mesh.copy()
    try:
        yield other
    finally:
        other.free()


def voronoi(source, count, seed, interior):
    points = sites(source, count, seed, centroid(source)[0])
    for point in points:
        with copied(source) as cell:
            for other in sorted(points, key=lambda p: (p - point).length_squared):
                if other is not point:
                    clip(cell, point, other, interior)
            bmesh.ops.recalc_face_normals(cell, faces=list(cell.faces))
            yield cell


def grid(source, divisions, interior):
    """Intersect grid boxes with the evaluated solid, skipping tangencies and empty boxes."""
    bounds = [(min(v.co[i] for v in source.verts), max(v.co[i] for v in source.verts)) for i in range(3)]
    for index in product(*(range(n) for n in divisions)):
        with copied(source) as cell:
            empty = False
            for i, j in enumerate(index):
                low, high = bounds[i]
                step = (high - low) / divisions[i]
                for side, boundary in ((-1, j), (1, j + 1)):
                    if boundary in (0, divisions[i]):
                        continue
                    axis, point = Vector(), Vector()
                    axis[i] = side
                    point[i] = low + boundary * step
                    if all(side * (v.co[i] - point[i]) >= -1.e-7 for v in cell.verts):
                        empty = True
                        break
                    clip_plane(cell, point, axis, interior)
                if empty:
                    break
            if not empty:
                bmesh.ops.recalc_face_normals(cell, faces=list(cell.faces))
                cell.normal_update()
                yield cell


def islands(mesh, by_material=False):
    """Stable connected face indices. Optional planar groups give convex material sectors."""
    mesh.faces.index_update()
    done = set()
    for start in mesh.faces:
        if start.index in done:
            continue
        group = set()
        pending = [start]
        while pending:
            face = pending.pop()
            if face.index in done:
                continue
            done.add(face.index)
            group.add(face.index)
            for edge in face.edges:
                for other in edge.link_faces:
                    if not by_material or (other.material_index == start.material_index and
                                           other.normal.dot(start.normal) >= .999999):
                        pending.append(other)
        yield group, start.material_index


def keep(mesh, indices):
    discard = [face for i, face in enumerate(mesh.faces) if i not in indices]
    if discard:
        bmesh.ops.delete(mesh, geom=discard, context="FACES")


def parts(source, mode, interior):
    if any(not edge.is_manifold for edge in source.edges) or any(not v.is_manifold for v in source.verts):
        raise ValueError("Part separation requires closed manifold solids")
    for region, _ in islands(source):
        with copied(source) as shell:
            keep(shell, region)
            validate(shell)
            slots = {face.material_index for face in shell.faces}
            if mode == "PARTS" or len(slots) == 1:
                yield shell, next(iter(slots)) if len(slots) == 1 else -1
                continue
            # A painted face has no thickness. Project its boundary down to the
            # volume centroid so the sectors tile the original convex solid.
            center = centroid(shell)[0]
            for section, slot in islands(shell, by_material=True):
                with copied(shell) as sector:
                    keep(sector, section)
                    apex = sector.verts.new(center)
                    for edge in [e for e in sector.edges if e.is_boundary]:
                        face = sector.faces.new((*edge.verts, apex))
                        face.normal_update()
                        finish_cap(sector, face, center, face.normal, interior)
                    validate(sector)
                    yield sector, slot


def hit(cell, point, reach):
    if all((point - f.verts[0].co).dot(f.normal) <= 1.e-7 for f in cell.faces):
        return True
    nearest = BVHTree.FromBMesh(cell).find_nearest(point)
    return nearest[0] is not None and nearest[3] <= reach


def partition(source, count, seed, interior, plan, offset, radius, *, context=None):
    serial = 0
    leaves = 0

    def subdivide(cell, path, depth, slot):
        nonlocal serial
        if depth == plan.levels:
            yield cell, path, False, slot
            return
        serial += 1
        for i, child in enumerate(split(cell, 2, seed + serial, interior)):
            yield from subdivide(child, path + (i,), depth + 1, slot)

    def roots():
        if plan.mode == "VORONOI":
            for i, cell in enumerate(split(source, count, seed, interior)):
                yield from subdivide(cell, (i,), 1, -1)
        elif plan.mode in {"MATERIAL", "PARTS"}:
            for i, (cell, slot) in enumerate(parts(source, plan.mode, interior)):
                yield from subdivide(cell, (i,), 1, slot)
        else:
            regions = (split(source, prod(plan.grid), seed, interior)
                       if plan.mode == "IMPACT" and plan.irregular else boxes(source, plan.grid, interior))
            for i, cell in enumerate(regions):
                if plan.mode == "GRID":
                    yield from subdivide(cell, (i,), 1, -1)
                elif touches(cell, (plan.impact - offset) / radius, plan.reach / radius):
                    for j, child in enumerate(split(cell, count, seed + 65537 + i * 257, interior)):
                        yield from subdivide(child, (i, j), 1, -1)
                else:
                    yield cell, (i,), True, -1

    with ExitStack() as cleanup:
        split, boxes, touches = voronoi, grid, hit
        if plan.exact:
            from .solid import SolidCuts, hit as solid_hit
            cuts = SolidCuts(context, interior, cleanup)
            split, boxes, touches = cuts.voronoi, cuts.grid, solid_hit
        for part in roots():
            leaves += 1
            if leaves > 64:
                raise ValueError("More than 64 fragments. Reduce cells, impact radius, or levels")
            yield part
