# SPDX-License-Identifier: GPL-3.0-or-later
"""Public operator, Blender exact booleans, multi-island cells, caps, bonds and LFMesh export."""
from pathlib import Path
import sys
from zipfile import ZipFile

import bmesh
import bpy
from mathutils import Vector
from mathutils.bvhtree import BVHTree
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon
from lumenfx_blender.solid import contains


def select(obj):
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    bpy.context.scene.frame_set(1)


def frame(name, closed):
    mesh = bpy.data.meshes.new(name)
    obj = bpy.data.objects.new(name, mesh)
    bpy.context.collection.objects.link(obj)
    verts = [(x, y, z) for z in (-.5, .5)
             for x, y in [(-2, -2), (2, -2), (2, 2), (-2, 2), (-1, -1), (1, -1), (1, 1), (-1, 1)]]
    faces = []
    for i in range(4 if closed else 3):
        j = (i + 1) % 4
        quad = (i, j, j + 4, i + 4)
        faces.extend([tuple(reversed(quad)), tuple(k + 8 for k in quad),
                      (i, j, j + 8, i + 8), (j + 4, i + 4, i + 12, j + 12)])
    if not closed:
        faces.extend([(3, 7, 15, 11), (4, 0, 8, 12)])
    mesh.from_pydata(verts, [], faces)
    mesh.materials.append(bpy.data.materials.new(name))
    mesh.materials.append(bpy.data.materials.new(name + " trim"))
    for face in mesh.polygons:
        if face.index % 4 == 3:
            face.material_index = 1
    mesh.uv_layers.new()
    mesh.update()
    select(obj)
    return obj


def counts():
    return tuple(len(getattr(bpy.data, key)) for key in
                 ("objects", "meshes", "materials", "actions", "scenes", "collections"))


def reject(obj, text, **opts):
    select(obj)
    before = counts()
    try:
        bpy.ops.object.lumenfx_fracture(**opts)
    except RuntimeError as e:
        assert text in str(e), e
    else:
        raise AssertionError("Invalid fracture was accepted")
    assert before == counts() and bpy.context.object == obj


def verify(obj, expected_volume, **opts):
    select(obj)
    scene = bpy.context.scene
    before = counts()
    source = [(tuple(v.co), v.index) for v in obj.data.vertices]
    assert bpy.ops.object.lumenfx_fracture(exact=True, frames=8, **opts) == {"FINISHED"}
    pieces = list(bpy.context.selected_objects)
    assert counts() == tuple(x+y for x, y in zip(before, (len(pieces), len(pieces), 1, len(pieces), 0, 1)))
    assert scene == bpy.context.scene and scene.rigidbody_world is None and not obj.modifiers
    assert source == [(tuple(v.co), v.index) for v in obj.data.vertices]
    assert obj not in pieces and len({p["lumenfx_path"] for p in pieces}) == len(pieces)
    volume = 0.
    scene.frame_set(1)
    caps = 0
    original_slots = set()
    for p in pieces:
        assert list(p.data.materials)[:-1] == list(obj.data.materials)
        mesh = bmesh.new()
        try:
            mesh.from_mesh(p.data)
            assert all(e.is_manifold for e in mesh.edges) and all(v.is_manifold for v in mesh.verts)
            amount = mesh.calc_volume(signed=True)
            assert amount > 0 and abs(amount - p["lumenfx_volume_m3"]) < 1.e-4
            volume += amount
            assert np.linalg.eigvalsh(np.asarray(p["lumenfx_inertia"]).reshape(3, 3)).min() > 0
            uv = mesh.loops.layers.uv.active
            for f in mesh.faces:
                if f.material_index < len(obj.data.materials):
                    original_slots.add(f.material_index)
                else:
                    assert f.material_index == len(obj.data.materials)
                    caps += 1
                    assert not f.smooth and len({tuple(loop[uv].uv) for loop in f.loops}) >= 3
            mesh.transform(p.matrix_world)
            assert not contains(BVHTree.FromBMesh(mesh), Vector((.29, .23, .17)))
        finally:
            mesh.free()
    print(opts, "pieces", len(pieces), "volume", volume, "cap faces", caps)
    assert original_slots == {0, 1}
    assert caps > 0 and abs(volume-expected_volume) < 1.e-4
    return pieces


def run(work):
    arch = frame("Notch", False)
    reject(arch, "convex", method="GRID", grid=(2, 1, 1))
    pieces = verify(arch, 9, method="GRID", grid=(2, 1, 1))
    assert len(pieces) == 3
    ring = frame("Through hole", True)
    pieces = verify(ring, 12, method="GRID", grid=(1, 1, 2))
    assert len(pieces) == 2 and all(abs(p["lumenfx_volume_m3"] - 6) < .0001 for p in pieces)
    bpy.context.scene.cursor.location = (0., 0., 0.)
    reject(ring, "missed", method="IMPACT", exact=True, grid=(1, 1, 1), impact_radius=.1)
    bpy.context.scene.cursor.location = (1.5, .2, 0.)
    pieces = verify(ring, 12, method="IMPACT", grid=(2, 1, 1), impact_radius=.1, count=3)
    assert sum(p["lumenfx_fixed"] for p in pieces) == 1
    pieces = verify(ring, 12, method="VORONOI", count=4, levels=2, bond=10)
    assert len(pieces) >= 8 and all(len(p["lumenfx_path"].split("/")) == 2 for p in pieces)
    scene = bpy.context.scene
    scene.frame_start, scene.frame_end = 1, 8
    assert bpy.ops.export_scene.lumenfx(filepath=str(work / "ring.zip"), effect_id="solid:ring",
                                       animation=True) == {"FINISHED"}
    with ZipFile(work / "ring.zip") as pack:
        assert "assets/solid/lumenfx/effects/ring.json" in pack.namelist()
    print("LumenFX solid PASS")


assert bpy.app.background and not bpy.data.filepath
addon.register()
try:
    run(Path(sys.argv[-1]))
finally:
    addon.unregister()
