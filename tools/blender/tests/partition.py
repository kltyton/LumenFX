# SPDX-License-Identifier: GPL-3.0-or-later
"""Exercise the public operator, its isolated Bullet world and emitted resources."""
import json
from pathlib import Path
import sys
from zipfile import ZipFile

import bmesh
import bpy
from mathutils import Matrix

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon


def verify(work, name, count, volume, /, **options):
    scene = bpy.context.scene
    scene.frame_set(1)
    source = bpy.context.object
    sizes = (len(bpy.data.scenes), len(bpy.data.collections), len(bpy.data.objects))
    result = bpy.ops.object.lumenfx_fracture(frames=12, fall=.5, impulse=3, **options)
    assert result == {"FINISHED"}
    pieces = list(bpy.context.selected_objects)
    assert len(pieces) == count, (count, len(pieces))
    assert len({p["lumenfx_path"] for p in pieces}) == count
    assert sizes == (len(bpy.data.scenes), len(bpy.data.collections) - 1, len(bpy.data.objects) - count)
    assert source not in pieces and scene.rigidbody_world is None
    assert abs(sum(p["lumenfx_volume_m3"] for p in pieces) - volume) < 1.e-4
    for obj in pieces:
        assert obj["lumenfx_partition"] == options["method"]
        mesh = bmesh.new()
        try:
            mesh.from_mesh(obj.data)
            assert all(e.is_manifold for e in mesh.edges)
            assert all(f.normal.dot(f.calc_center_median()) > 0 for f in mesh.faces)
            assert abs(mesh.calc_volume(signed=True) - obj["lumenfx_volume_m3"]) < 1.e-4
            if options["method"] != "PARTS":
                cuts = [face for face in mesh.faces if face.material_index == len(obj.data.materials) - 1]
                assert cuts and all(not f.smooth for f in cuts)
                uv = mesh.loops.layers.uv.active
                assert uv and all(len({tuple(loop[uv].uv) for loop in f.loops}) >= 3 for f in cuts)
        finally:
            mesh.free()
    scene.frame_set(1)
    start = {p: p.matrix_world.translation.copy() for p in pieces}
    scene.frame_set(12)
    moved = {p: (p.matrix_world.translation - start[p]).length for p in pieces}
    assert any(n > .01 for n in moved.values())
    assert all(moved[p] < 1.e-5 for p in pieces if p["lumenfx_fixed"])
    assert bpy.ops.export_scene.lumenfx(filepath=str(work / (name + ".zip")),
                                        effect_id="partition:" + name, animation=True) == {"FINISHED"}
    report = json.loads((work / (name + ".lumenfx-report.json")).read_text(encoding="utf8"))
    records = [o["fragment"] for o in report["frames"][0]["objects"]]
    assert {o["path"] for o in records} == {p["lumenfx_path"] for p in pieces}
    with ZipFile(work / (name + ".zip")) as pack:
        effect = json.loads(pack.read("assets/partition/lumenfx/effects/" + name + ".json"))
        assert len(effect["emitters"]) == count * 12
    print("Verified", name, count, "fragments", volume, "m³")
    return pieces


def run(work):
    scene = bpy.context.scene
    cube = bpy.context.object
    cube.name = "Panel"
    scene.cursor.location = (0, -1, 0)
    pieces = verify(work, "impact", 12, 8, method="IMPACT", grid=(3, 1, 3), count=4, impact_radius=.1)
    assert sum(bool(p["lumenfx_fixed"]) for p in pieces) == 8

    def select(obj):
        bpy.ops.object.select_all(action="DESELECT")
        obj.select_set(True)
        bpy.context.view_layer.objects.active = obj
        scene.frame_set(1)

    select(cube)
    pieces = verify(work, "grid", 8, 8, method="GRID", grid=(2, 2, 2), reassemble=True)
    assert all(abs(p["lumenfx_volume_m3"] - 1) < 1.e-5 for p in pieces)
    assert all(all(abs(abs(x) - .5) < 1.e-5 for x in p.matrix_world.translation) for p in pieces)
    select(cube)
    pieces = verify(work, "levels", 8, 8, method="GRID", grid=(2, 1, 1), levels=3, bond=20)
    assert all(len(p["lumenfx_path"].split("/")) == 3 for p in pieces)
    select(cube)
    cube.data.materials.clear()
    for label in ("Stone", "Metal"):
        cube.data.materials.append(bpy.data.materials.new(label))
    for face in cube.data.polygons:
        face.material_index = int(face.normal.z > .5)
    pieces = verify(work, "material", 6, 8, method="MATERIAL")
    assert sorted(p["lumenfx_source_slot"] for p in pieces) == [0, 0, 0, 0, 0, 1]
    select(cube)
    bm = bmesh.new()
    try:
        bm.from_mesh(cube.data)
        added = bmesh.ops.create_cube(bm, size=1, matrix=Matrix.Translation((2, 0, 0)))
        for vertex in added["verts"]:
            for face in vertex.link_faces:
                face.material_index = 1
        bm.to_mesh(cube.data)
    finally:
        bm.free()
    bpy.context.view_layer.update()
    pieces = verify(work, "parts", 2, 9, method="PARTS")
    assert sorted(p["lumenfx_source_slot"] for p in pieces) == [-1, 1]
    bpy.ops.mesh.primitive_cube_add()
    scene.cursor.location = (99, 0, 0)
    for options, expected in ((dict(method="IMPACT"), "missed"), (dict(method="GRID", grid=(5, 5, 5)), "grid")):
        def sizes():
            return tuple(len(getattr(bpy.data, key)) for key in ("objects", "meshes", "materials", "actions", "scenes"))
        before = sizes()
        try:
            bpy.ops.object.lumenfx_fracture(**options)
        except RuntimeError as exc:
            assert expected in str(exc), exc
        else:
            raise AssertionError("Invalid partition accepted")
        assert before == sizes()


assert bpy.app.background and not bpy.data.filepath
addon.register()
try:
    run(Path(sys.argv[-1]))
    print("LumenFX partition PASS")
finally:
    addon.unregister()
