# SPDX-License-Identifier: GPL-3.0-or-later
"""Offline solid clipping and volume-preserving fragment extraction, in metres."""
from dataclasses import dataclass

import bmesh
import bpy
from mathutils import Matrix, Vector
import numpy as np


@dataclass
class Fragment:
    mesh: object
    center: Vector
    volume: float
    path: tuple = ()
    fixed: bool = False
    source_slot: int = -1
    inertia: tuple = ()


def triangles(mesh):
    return np.asarray([[tuple(loop.vert.co) for loop in tri] for tri in mesh.calc_loop_triangles()])


def centroid(mesh):
    # Tetrahedra from the origin. Signed volumes permit an origin outside a shard.
    faces = triangles(mesh)
    volume = np.linalg.det(faces) / 6
    total = volume.sum()
    if not np.isfinite(total) or total <= 1.e-10:
        raise ValueError("Degenerate or inverted cell. Reduce the piece count or change the seed")
    return Vector((faces.sum(axis=1) * volume[:, None]).sum(axis=0) / (4 * total)), float(total)


def inertia_per_mass(cell):
    """Integrate each signed tetrahedron about the already centered mesh in metres."""
    tri = triangles(cell)
    weights = np.linalg.det(tri)
    weights /= weights.sum()
    sums = tri.sum(axis=1)
    moment = (np.einsum("i,ijk,ijl->kl", weights, tri, tri) +
              np.einsum("i,ik,il->kl", weights, sums, sums)) / 20
    tensor = np.eye(3) * moment.trace() - moment
    if not np.isfinite(tensor).all() or np.linalg.eigvalsh(tensor).min() <= 0:
        raise ValueError("Invalid moment of inertia. Check for degenerate shards")
    return tuple(tensor.ravel())


def sites(mesh, count, seed, center):
    """Choose evenly spread random seeds inside a convex solid without a rejection loop."""
    rng = np.random.default_rng(seed)
    faces = triangles(mesh) - np.asarray(center)
    weights = np.abs(np.linalg.det(faces))
    drawn = rng.choice(len(faces), size=(count, 8), p=weights / weights.sum())
    bary = rng.dirichlet(np.ones(4), size=(count, 8))
    candidates = np.einsum("ijq,ijqk->ijk", bary[:, :, :3], faces[drawn]) + np.asarray(center)
    chosen = np.empty((count, 3))
    chosen[0] = candidates[0, 0]
    for i in range(1, count):
        delta = candidates[i, :, None] - chosen[None, :i]
        distance = (delta * delta).sum(axis=2).min(axis=1)
        chosen[i] = candidates[i, distance.argmax()]
    return [Vector(co) for co in chosen]


def validate(mesh, *, convex=True):
    if not mesh.faces or not all(edge.is_manifold for edge in mesh.edges):
        raise ValueError("Fracture requires a closed manifold. Weld seams and fill boundary loops")
    if any(not vertex.is_manifold for vertex in mesh.verts):
        raise ValueError("Fracture does not support loose or non-manifold vertices")
    bmesh.ops.recalc_face_normals(mesh, faces=list(mesh.faces))
    mesh.normal_update()
    if convex and any(edge.calc_face_angle_signed(0) < -1.e-4 for edge in mesh.edges):
        raise ValueError("Use one convex piece at a time or enable Exact solid intersections for Grid, Voronoi or Impact")
    visited = set()
    pending = [next(iter(mesh.faces))]
    while pending:
        face = pending.pop()
        if face not in visited:
            visited.add(face)
            pending.extend(other for edge in face.edges for other in edge.link_faces if other not in visited)
    if len(visited) != len(mesh.faces):
        raise ValueError("Fracture needs one connected solid")


def clip(mesh, site, neighbor, interior):
    normal = (neighbor - site).normalized()
    middle = (neighbor + site) * .5
    clip_plane(mesh, middle, normal, interior)


def clip_plane(mesh, middle, normal, interior):
    if all((vertex.co - middle).dot(normal) <= 1.e-7 for vertex in mesh.verts):
        return
    bmesh.ops.bisect_plane(mesh, geom=[*mesh.verts, *mesh.edges, *mesh.faces],
                           plane_co=middle, plane_no=normal, dist=1.e-7, clear_outer=True)
    boundary = [edge for edge in mesh.edges if edge.is_boundary]
    if not boundary:
        raise ValueError("Clipping produced no cap. Change the seed or remove sliver triangles")
    caps = bmesh.ops.holes_fill(mesh, edges=boundary, sides=0)["faces"]
    if not caps or not all(edge.is_manifold for edge in mesh.edges):
        raise ValueError("Could not close the cut. Check input topology or change the seed")
    for face in caps:
        finish_cap(mesh, face, middle, normal, interior)


def finish_cap(mesh, face, middle, normal, interior):
    u = normal.orthogonal().normalized()
    v = normal.cross(u)
    face.smooth = False
    face.material_index = interior
    for loop in face.loops:
        for layer in mesh.loops.layers.uv.values():
            point = loop.vert.co - middle
            loop[layer].uv = (.5 + point.dot(u) * .25, .5 + point.dot(v) * .25)


def shard(cell, materials, offset, radius, name, cleanup):
    bmesh.ops.recalc_face_normals(cell, faces=list(cell.faces))
    center, size = centroid(cell)
    cell.transform(Matrix.Scale(radius, 4) @ Matrix.Translation(-center))
    cell.normal_update()
    mesh = bpy.data.meshes.new(name)
    cleanup.callback(bpy.data.meshes.remove, mesh, do_unlink=True)
    for mat in materials:
        mesh.materials.append(mat)
    cell.to_mesh(mesh)
    return Fragment(mesh, center * radius + offset, size * radius ** 3, inertia=inertia_per_mass(cell))


def cut(context, source, interior, count, seed, cleanup, plan=None):
    from .partition import Partition, partition

    plan = plan or Partition()
    graph = context.evaluated_depsgraph_get()
    evaluated = source.evaluated_get(graph)
    unit = context.scene.unit_settings.scale_length
    base = bmesh.new()
    raw = evaluated.to_mesh(preserve_all_data_layers=True, depsgraph=graph)
    try:
        if raw is None or not raw.polygons:
            raise ValueError("The evaluated object has no mesh faces")
        if len(raw.loops) * plan.estimate(count) > 8_000_000:
            raise ValueError("Reduce the input mesh or piece count before offline clipping")
        materials = [slot.material.original if slot.material else None for slot in evaluated.material_slots]
        if not materials:
            materials = [None]
        if any(mat is None for mat in materials):
            fallback = bpy.data.materials.new("LumenFX Surface")
            cleanup.callback(bpy.data.materials.remove, fallback, do_unlink=True)
            materials = [mat or fallback for mat in materials]
        base.from_mesh(raw)
        base.transform(Matrix.Scale(unit, 4) @ evaluated.matrix_world)
        coords = np.array([tuple(vertex.co) for vertex in base.verts])
        low, high = coords.min(axis=0), coords.max(axis=0)
        radius = float((high - low).max()) * .5
        if radius < 1.e-5 or not np.isfinite(coords).all():
            raise ValueError("Invalid or collapsed object dimensions")
        offset = Vector((high + low) * .5)
        base.transform(Matrix.Scale(1 / radius, 4) @ Matrix.Translation(-offset))
        if not base.loops.layers.uv:
            base.loops.layers.uv.new("UVMap")
        if plan.mode not in {"PARTS", "MATERIAL"}:
            validate(base, convex=not plan.exact)
        else:
            bmesh.ops.recalc_face_normals(base, faces=list(base.faces))
        center, size = centroid(base)
        fragments = []
        for cell, path, fixed, slot in partition(base, count, seed, len(materials), plan, offset, radius, context=context):
            fragment = shard(cell, [*materials, interior], offset, radius,
                             f"{source.name} · {len(fragments) + 1:02d}", cleanup)
            fragment.path, fragment.fixed, fragment.source_slot = path, fixed, slot
            fragments.append(fragment)
        if all(piece.fixed for piece in fragments):
            raise ValueError("Impact missed the mesh. Move the 3D cursor or increase the hit radius")
        volume = size * radius ** 3
        if abs(sum(item.volume for item in fragments) - volume) > volume * 1.e-4:
            raise ValueError("Fracture did not preserve volume. Check the source or use a different seed")
        return fragments, offset + center * radius, float(low[2])
    finally:
        base.free()
        if raw is not None:
            evaluated.to_mesh_clear()
