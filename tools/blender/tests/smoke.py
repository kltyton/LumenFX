# SPDX-License-Identifier: GPL-3.0-or-later
"""Run only in a disposable Blender --background --factory-startup process."""
import hashlib
import json
from pathlib import Path
import struct
import sys
from zipfile import ZipFile

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon
from lumenfx_blender.exporter import identifier

work = Path(sys.argv[-1])
assert bpy.app.background and work.is_dir()


def export(name, **options):
    path = work / (name + ".zip")
    result = bpy.ops.export_scene.lumenfx(filepath=str(path), effect_id="qa:" + name, **options)
    assert result == {"FINISHED"}, result
    report = json.loads(path.with_suffix(".lumenfx-report.json").read_text(encoding="utf-8"))
    assert report["archive_sha256"] == hashlib.sha256(path.read_bytes()).hexdigest()
    with ZipFile(path) as archive:
        assert archive.testzip() is None
        assert set(archive.namelist()) == set(report["dependencies"])
        for file, checksum in report["dependencies"].items():
            assert hashlib.sha256(archive.read(file)).hexdigest() == checksum
        effect = json.loads(archive.read(f"assets/qa/lumenfx/effects/{name}.json"))
        for material in effect["materials"].values():
            for ref in material.get("textures", {}).values():
                assert archive.read("assets/" + ref.replace(":", "/")).startswith(b"\x89PNG")
        for emitter in effect["emitters"]:
            assert emitter["material"] in effect["materials"]
            if emitter["renderer"] == "mesh":
                ref = emitter["mesh"]["entries"][0]["asset"]
            else:
                ref = emitter["shape"]["unity"]["mesh"]["asset"]
            mesh = archive.read("assets/qa/lumenfx/meshes/" + ref.split(":")[1] + ".lfmesh")
    return report, effect, mesh


def test_surface(cube):
    cube.scale = (-1, .5, 1)
    cube.location = (3, 4, 5)
    cube.data.materials.append(bpy.data.materials.new("Other"))
    cube.data.polygons[0].material_index = 1
    mat = cube.data.materials[0]
    shader = mat.node_tree.nodes.get("Principled BSDF")
    shader.inputs["Roughness"].default_value = .125
    shader.inputs["Metallic"].default_value = .5
    tex = mat.node_tree.nodes.new("ShaderNodeTexImage")
    tex.image = bpy.data.images.new("Base", width=2, height=2)
    tex.image.generated_color = (1, .5, 0, 1)
    mat.node_tree.links.new(tex.outputs["Color"], shader.inputs["Base Color"])
    group = cube.vertex_groups.new(name="Mask")
    group.add([0], .5, "REPLACE")
    layer = cube.data.color_attributes.new("Tint", "FLOAT_COLOR", "POINT")
    layer.data[0].color = (.25, .5, .75, 1)
    bpy.context.view_layer.update()
    assert bpy.ops.object.lumenfx_preview(count=32) == {"FINISHED"}
    assert len(bpy.data.objects["LumenFX Samples"].data.edges) == 96
    report, effect, mesh = export("surface", attributes=True)
    path = work / "surface.zip"
    stamp = path.stat().st_mtime_ns
    export("surface", attributes=True)
    assert stamp == path.stat().st_mtime_ns, "Unchanged pack was overwritten"
    info = report["frames"][0]["objects"][0]
    assert info["source"]["groups"][0]["Mask"] == .5
    assert len(effect["materials"]) == 2
    assert any(m["parameters"][2:] == [.125, .5] for m in effect["materials"].values())
    assert struct.unpack_from("<4s7i", mesh) == (b"LFMH", 3, 1, 24, 36, 1, 2, 2)
    values = np.frombuffer(mesh, "<f4", 24 * 16, 32 + 24 * 4)
    coords = values[:72].reshape(-1, 3)
    normals = values[72:144].reshape(-1, 3)
    colors = values[240:336].reshape(-1, 4)
    assert np.allclose(coords.mean(axis=0), [3, 5, -4])
    assert any(np.allclose(color, [.25, .5, .75, 1]) for color in colors)
    idx = np.frombuffer(mesh, "<i4", 36, 32 + 24 * 68).reshape(-1, 3)
    a, b, c = coords[idx].transpose(1, 0, 2)
    assert np.all(np.sum(normals[idx[:, 0]] * np.cross(b - a, c - a), axis=1) > 0)
    bevel = cube.modifiers.new("Rounded", "BEVEL")
    bevel.width = .1
    bpy.context.view_layer.update()
    report, effect, _ = export("emitter", mode="Triangle", space="ACTIVE")
    assert report["frames"][0]["objects"][0]["triangles"] > 12
    assert effect["emitters"][0]["shape"]["unity"]["mesh"]["placement"] == "Triangle"
    cube.modifiers.remove(bevel)


def test_animation(cube):
    scene = bpy.context.scene
    scene.frame_start, scene.frame_end = 1, 2
    scene.render.fps = 24
    for frame in (1, 2):
        cube.location.x = frame
        cube.keyframe_insert(data_path="location", frame=frame)
    scene.frame_set(7, subframe=.25)
    report, effect, _ = export("motion", animation=True)
    assert [f["objects"][0]["transform"][0][3] for f in report["frames"]] == [1, 2]
    assert effect["emitters"][1]["delay"] == 1 / 24
    assert scene.frame_current == 7 and scene.frame_subframe == .25
    cube.scale.z = 0
    try:
        export("expect_error", animation=True)
    except RuntimeError as error:
        assert "Singular transform" in str(error), error
    else:
        raise AssertionError("Collapsed mesh accepted")
    assert scene.frame_current == 7 and scene.frame_subframe == .25
    cube.scale.z = 1


def test_nodes(cube):
    tree = bpy.data.node_groups.new("Point distribution", "GeometryNodeTree")
    for io in ("INPUT", "OUTPUT"):
        tree.interface.new_socket(name="Geometry", in_out=io, socket_type="NodeSocketGeometry")
    node = tree.nodes.new("GeometryNodeMeshToPoints")
    tree.links.new(tree.nodes.new("NodeGroupInput").outputs[0], node.inputs["Mesh"])
    tree.links.new(node.outputs["Points"], tree.nodes.new("NodeGroupOutput").inputs[0])
    cube.modifiers.new("Distribution", "NODES").node_group = tree
    bpy.context.view_layer.update()
    report, effect, mesh = export("cloud")
    assert report["frames"][0]["objects"][0]["points"] == "sample_0"
    assert effect["emitters"][0]["max_particles"] == 8
    assert struct.unpack_from("<i", mesh, 12)[0] == 8


def test_curve():
    bpy.ops.object.select_all(action="DESELECT")
    bpy.ops.curve.primitive_bezier_curve_add()
    curve = bpy.context.object
    curve.data.bevel_depth = .02
    bpy.context.view_layer.update()
    report, _, _ = export("curve")
    assert report["frames"][0]["objects"][0]["triangles"] > 0


def test_particles():
    bpy.ops.mesh.primitive_plane_add()
    bpy.ops.object.particle_system_add()
    settings = bpy.context.object.particle_systems[0].settings
    settings.count = 4
    settings.frame_start = settings.frame_end = 1
    bpy.context.scene.frame_set(2)
    report, effect, _ = export("particles", attributes=True)
    state = report["frames"][0]["objects"][0]["particles"][0]
    assert state["count"] == len(state["velocities"]) == 4
    assert len(effect["emitters"]) == 2


def test_instances():
    data = bpy.data.collections.new("Instances")
    item = bpy.data.objects.new("Reference", bpy.data.objects["Cube"].data)
    data.objects.link(item)
    bpy.ops.object.select_all(action="DESELECT")
    for x in (0, 2):
        instance = bpy.data.objects.new("Group", None)
        instance.instance_type = "COLLECTION"
        instance.instance_collection = data
        instance.location.x = x
        bpy.context.collection.objects.link(instance)
        instance.select_set(True)
    bpy.context.view_layer.update()
    _, effect, _ = export("instances")
    assert len(effect["emitters"]) == 2


def test_field():
    grid = bpy.data.meshes.new("Grid")
    grid.from_pydata([(x, y, z) for x in (0, 1) for y in (0, 1) for z in (0, 1)], [], [])
    field = grid.attributes.new("lumenfx_field", "FLOAT_VECTOR", "POINT")
    for i, item in enumerate(field.data):
        item.vector = (i, 2, 3)
    obj = bpy.data.objects.new("Field", grid)
    bpy.context.collection.objects.link(obj)
    obj.select_set(True)
    bpy.context.view_layer.update()
    _, effect, _ = export("field")
    ref = effect["emitters"][0]["noise"]["field"].split(":")[1]
    with ZipFile(work / "field.zip") as archive:
        field = archive.read("assets/qa/lumenfx/vector_fields/" + ref + ".lfvf")
        assert struct.unpack_from("<4s4i", field) == (b"LFVF", 1, 2, 2, 2)
        assert struct.unpack_from("<4e", field, 48) == (2, 3, -2, 0)


addon.register()
try:
    for value in ("abc:../bad", "abc:foo//bar", "a:a/..", "A:b", "abc:x\\y"):
        try:
            identifier(value)
        except ValueError:
            continue
        raise AssertionError(value)
    assert bpy.ops.object.lumenfx_guides() == {"FINISHED"}
    assert sum(bool(o.get("lumenfx_guide")) for o in bpy.context.scene.objects) == 2
    cube = bpy.context.object
    test_surface(cube)
    test_animation(cube)
    test_nodes(cube)
    test_curve()
    test_particles()
    test_instances()
    test_field()
    print("LumenFX Blender smoke PASS", bpy.app.version_string)
finally:
    addon.unregister()
