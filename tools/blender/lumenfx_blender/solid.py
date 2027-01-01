# SPDX-License-Identifier: GPL-3.0-or-later
"""Opt-in offline partitions for connected solids with recesses or through-holes."""
from contextlib import ExitStack, contextmanager
from itertools import product

import bmesh
import bpy
from mathutils import Vector
from mathutils.bvhtree import BVHTree
import numpy as np

from .fracture import centroid, clip, finish_cap, validate
from .partition import copied, islands, keep


def bounds(mesh):
    points = np.asarray([tuple(v.co) for v in mesh.verts])
    return points.min(axis=0), points.max(axis=0)


def contains(tree, point):
    # For a manifold with outward normals the first hit from inside is an exit.
    for direction in _RAYS:
        _, normal, _, distance = tree.ray_cast(point, direction)
        if normal is None:
            return False
        cosine = normal.dot(direction)
        if abs(cosine) > 1.e-5 and distance > 1.e-6:
            return cosine > 0
    return False


_RAYS = tuple(Vector(v).normalized() for v in [(1, .37, .13), (-.23, 1, .51), (.71, -.43, 1)])


def hit(cell, point, reach):
    tree = BVHTree.FromBMesh(cell)
    nearest = tree.find_nearest(point)
    return (nearest[0] is not None and nearest[3] <= reach) or contains(tree, point)


def seeds(mesh, count, seed):
    """Bounded sampling in the material. A volume centroid may be inside a hole."""
    rng = np.random.default_rng(seed)
    low, high = bounds(mesh)
    tree = BVHTree.FromBMesh(mesh)
    samples = []
    for _ in range(128):
        for p in rng.uniform(low, high, (max(64, count * 8), 3)):
            if contains(tree, Vector(p)):
                samples.append(p)
                if len(samples) == count * 8:
                    break
        if len(samples) == count * 8:
            break
    if len(samples) < count:
        raise ValueError("Too little solid volume for Voronoi sampling. Use a grid or split thin parts")
    points = np.asarray(samples)
    distance = np.full(len(samples), np.inf)
    chosen = []
    for _ in range(count):
        p = points[distance.argmax()]
        chosen.append(Vector(p))
        np.minimum(distance, np.sum((points-p)**2, axis=1), out=distance)
    return chosen


@contextmanager
def box(lower, upper):
    mesh = bmesh.new()
    try:
        bmesh.ops.create_cube(mesh, size=2)
        for v in mesh.verts:
            v.co = tuple(lower[i] if v.co[i] < 0 else upper[i] for i in range(3))
        mesh.normal_update()
        yield mesh
    finally:
        mesh.free()


def cutters(source, divisions, count, seed, interior):
    lo, hi = bounds(source)
    if divisions is None:
        points = seeds(source, count, seed)
        for site in points:
            with box(lo - .1, hi + .1) as tool:
                for other in sorted(points, key=lambda p: (site-p).length_squared):
                    if other is not site:
                        clip(tool, site, other, interior)
                yield tool
    else:
        # Extend only the outer faces. Adjacent cells must share identical planes.
        planes = [np.linspace(a, b, n+1) for a, b, n in zip(lo, hi, divisions)]
        for p in planes:
            p[0] -= .1
            p[-1] += .1
        for index in product(*(range(n) for n in divisions)):
            a = [p[k] for p, k in zip(planes, index)]
            b = [p[k+1] for p, k in zip(planes, index)]
            with box(a, b) as tool:
                yield tool


def temporary(scene, mesh, slots, cleanup):
    data = bpy.data.meshes.new("LumenFX Boolean")
    cleanup.callback(bpy.data.meshes.remove, data, do_unlink=True)
    for material in slots:
        data.materials.append(material)
    mesh.to_mesh(data)
    obj = bpy.data.objects.new(data.name, data)
    cleanup.callback(bpy.data.objects.remove, obj, do_unlink=True)
    scene.collection.objects.link(obj)
    return obj


@contextmanager
def intersection(ctx, source, cutter, slots):
    interior = len(slots) - 1
    # No operator, active object or modifier is applied to the artist's scene.
    with ExitStack() as cleanup:
        scene = bpy.data.scenes.new("LumenFX Intersection")
        cleanup.callback(bpy.data.scenes.remove, scene)
        subject = temporary(scene, source, slots, cleanup)
        bmesh.ops.recalc_face_normals(cutter, faces=list(cutter.faces))
        for face in cutter.faces:
            face.material_index = interior
        tool = temporary(scene, cutter, slots, cleanup)
        op = subject.modifiers.new("LumenFX Cell", "BOOLEAN")
        op.operation = "INTERSECT"
        op.solver = "EXACT"
        op.material_mode = "INDEX"
        op.object = tool
        result = bmesh.new()
        cleanup.callback(result.free)
        view = scene.view_layers[0]
        with ctx.temp_override(scene=scene, view_layer=view):
            view.update()
            graph = ctx.evaluated_depsgraph_get()
            evaluated = subject.evaluated_get(graph)
            raw = evaluated.to_mesh(preserve_all_data_layers=True, depsgraph=graph)
            try:
                if raw is None:
                    raise ValueError("Blender could not evaluate the solid intersection")
                result.from_mesh(raw)
            finally:
                evaluated.to_mesh_clear()
        result.normal_update()
        for face in result.faces:
            if face.material_index == interior:
                finish_cap(result, face, Vector(), face.normal, interior)
        yield result


class SolidCuts:
    def __init__(self, context, interior, cleanup):
        self.context = context
        self.remaining = 192
        # Exact Booleans coalesce empty material slots. Use distinct temporary
        # identities so the evaluated cap index survives repeated intersections.
        self.slots = []
        for _ in range(interior + 1):
            slot = bpy.data.materials.new("LumenFX Boolean Slot")
            cleanup.callback(bpy.data.materials.remove, slot, do_unlink=True)
            self.slots.append(slot)

    def grid(self, source, divisions, interior):
        return self.split(source, cutters(source, divisions, 0, 0, interior))

    def voronoi(self, source, count, seed, interior):
        return self.split(source, cutters(source, None, count, seed, interior))

    def split(self, source, cells):
        total = centroid(source)[1]
        emitted = 0.
        for cutter in cells:
            self.remaining -= 1
            if self.remaining < 0:
                raise ValueError("Reduce levels or cells. More than 192 solid intersections requested")
            with intersection(self.context, source, cutter, self.slots) as result:
                # One cutter can isolate several disconnected pieces of an arch.
                for group, _ in islands(result):
                    with copied(result) as part:
                        keep(part, group)
                        validate(part, convex=False)
                        emitted += centroid(part)[1]
                        yield part
        if abs(emitted - total) > total * 1.e-4:
            raise ValueError("Solid partition changed volume. Check topology or choose a different cut")
