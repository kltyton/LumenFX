# SPDX-License-Identifier: GPL-3.0-or-later
"""Validate editable Voronoi shards, Bullet poses, and a timed LFMesh clip."""
import json
from pathlib import Path
import sys
from zipfile import ZipFile

import bmesh
import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon

work = Path(sys.argv[-1])
assert bpy.app.background and work.is_dir()


def inventory():
    return tuple(len(getattr(bpy.data, name)) for name in
                 ("objects", "materials", "scenes", "meshes", "collections", "actions"))


def closed(mesh):
    test = bmesh.new()
    try:
        test.from_mesh(mesh)
        assert all(edge.is_manifold for edge in test.edges)
        assert any(face.material_index == 1 for face in test.faces)
        assert abs(test.calc_volume(signed=True)) > 1.e-6
    finally:
        test.free()


def check():
    scene = bpy.context.scene
    cube = bpy.context.object
    cube.location = (2, 3, 4)
    cube.scale = (-1, .5, .75)
    scene.frame_set(8)
    original = cube.matrix_world.copy()
    before = inventory()
    assert bpy.ops.object.lumenfx_fracture(count=5, frames=48, seed=42, impulse=3,
                                          density=400, fall=.5) == {"FINISHED"}
    pieces = list(bpy.context.selected_objects)
    assert len(pieces) == 5 and cube not in pieces
    assert not cube.hide_get() and cube.matrix_world == original and cube.animation_data is None
    assert scene.rigidbody_world is None and scene.frame_current == 8
    assert np.array_equal(np.subtract(inventory(), before), [5, 1, 0, 5, 1, 5])
    assert abs(sum(p["lumenfx_volume_m3"] for p in pieces) - 3) < 1.e-4
    assert abs(sum(p["lumenfx_mass_kg"] for p in pieces) - 1200) < .05
    for obj in pieces:
        closed(obj.data)
        assert obj.animation_data.action.frame_range[:] == (8., 55.)
        assert obj.rigid_body is None
        assert len(obj.data.uv_layers) == 1
    initial = np.array([tuple(p.matrix_world.translation) for p in pieces])
    scene.frame_set(15)
    moving = np.array([tuple(p.matrix_world.translation) for p in pieces])
    assert np.max(abs(moving[:, :2] - initial[:, :2])) > .1
    scene.frame_set(55)
    rest = np.array([(obj.matrix_world @ vertex.co).z for obj in pieces for vertex in obj.data.vertices])
    assert 2.71 < rest.min() < 2.81, rest.min()
    assert any(abs(o.rotation_quaternion.w) < .97 for o in pieces)
    archive = work / "fragments.zip"
    assert bpy.ops.export_scene.lumenfx(filepath=str(archive), effect_id="qa:fragments",
                                        animation=True, step=5) == {"FINISHED"}
    assert scene.frame_current == 55
    with ZipFile(archive) as pack:
        effect = json.loads(pack.read("assets/qa/lumenfx/effects/fragments.json"))
        assert len(effect["emitters"]) == 50
        last = effect["emitters"][-1]
        assert last["duration"] == 3 / 24 and last["delay"] == 45 / 24
        assert len(last["mesh"]["entries"][0]["materials"]) == 2
    bpy.ops.mesh.primitive_plane_add()
    before = inventory()
    try:
        bpy.ops.object.lumenfx_fracture()
    except RuntimeError as error:
        assert "closed manifold" in str(error)
    else:
        raise AssertionError("Open mesh was accepted")
    assert inventory() == before


addon.register()
try:
    check()
    print("LumenFX fracture geometry, simulation, animation and rollback PASS")
finally:
    addon.unregister()
