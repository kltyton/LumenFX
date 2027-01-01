# SPDX-License-Identifier: GPL-3.0-or-later
"""Small native graph, curve and particle-state probes. No renderer or GPU context."""
import json
from pathlib import Path
import struct
import sys
from zipfile import ZipFile

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon

out = Path(sys.argv[-1])
assert bpy.app.background and out.is_dir()
scene = bpy.context.scene
scene.frame_start, scene.frame_end = 1, 2
scene.render.fps = 20


def original_state():
    return (scene.frame_current, scene.frame_subframe, bpy.context.object.name,
            *(len(group) for group in (bpy.data.hair_curves, bpy.data.objects, bpy.data.scenes,
                                       bpy.data.node_groups, bpy.data.meshes)))


def export(name, **kw):
    scene.frame_set(7, subframe=.25)
    before = original_state()
    path = out / (name + ".zip")
    try:
        assert bpy.ops.export_scene.lumenfx(filepath=str(path), effect_id="qa:" + name,
                                           attributes=True, **kw) == {"FINISHED"}
    finally:
        assert original_state() == before, (original_state(), before)
    report = json.loads(path.with_suffix(".lumenfx-report.json").read_text(encoding="utf8"))
    streams = []
    with ZipFile(path) as z:
        effect = json.loads(z.read(f"assets/qa/lumenfx/effects/{name}.json"))
        for emitter in effect["emitters"]:
            ref = (emitter["mesh"]["entries"][0] if "mesh" in emitter else emitter["shape"]["unity"]["mesh"])["asset"]
            buf = z.read("assets/qa/lumenfx/meshes/" + ref.split(":")[1] + ".lfmesh")
            n, index_count, uv = struct.unpack_from("<3i", buf, 12)
            data = np.frombuffer(buf, "<f4", n * 14, 28 + 4 * (n + uv))
            streams.append((data[:3*n].reshape(n, 3), data[3*n:6*n].reshape(n, 3),
                            data[10*n:14*n].reshape(n, 4), index_count))
    assert report["compatibility"]["runtime"] == ["effect"]
    assert not report["compatibility"]["omitted"], report["compatibility"]["omitted"]
    return report, effect["emitters"], streams


def group(obj):
    tree = bpy.data.node_groups.new("Source", "GeometryNodeTree")
    for io in ("INPUT", "OUTPUT"):
        tree.interface.new_socket(name="Geometry", in_out=io, socket_type="NodeSocketGeometry")
    obj.modifiers.new("Simulation source", "NODES").node_group = tree
    return tree


def test_curves():
    bpy.ops.curve.primitive_bezier_curve_add()
    curve = bpy.context.object
    for frame in (1, 2):
        curve.location.z = frame
        curve.keyframe_insert(data_path="location", frame=frame)
    report, emitters, geometry = export("ribbon", mode="CURVES", curve_samples=9, animation=True)
    assert [s[3] for s in geometry] == [48, 48]
    assert np.allclose(geometry[1][0] - geometry[0][0], [0, 1, 0])
    assert all(np.allclose(np.linalg.norm(s[1], axis=1), 1) for s in geometry)
    assert len(emitters) == 2 and emitters[1]["delay"] == .05
    assert "curve_profile_mesh" in report["sources"][0]["outputs"]
    bpy.ops.mesh.primitive_cube_add()
    obj = bpy.context.object
    tree = group(obj)
    node = tree.nodes.new("GeometryNodeCurvePrimitiveLine")
    node.mode = "POINTS"
    node.inputs["End"].default_value = (0, 0, 1)
    radius = tree.nodes.new("GeometryNodeSetCurveRadius")
    radius.inputs["Radius"].default_value = .25
    tree.links.new(node.outputs[0], radius.inputs[0])
    tree.links.new(radius.outputs[0], tree.nodes.new("NodeGroupOutput").inputs[0])
    tree.nodes.new("GeometryNodeMeshToPoints")  # A disconnected branch must stay out of the source report.
    report, _, geometry = export("tube", mode="CURVES", curve_profile="TUBE", curve_width=.4,
                                 curve_sides=6, curve_samples=5, curve_use_radius=True)
    assert report["sources"][0]["geometry_nodes"][0]["nodes"] == ["GeometryNodeCurvePrimitiveLine",
                                                               "GeometryNodeSetCurveRadius"]
    xyz = geometry[0][0]
    assert np.allclose(np.linalg.norm(xyz[:, [0, 2]], axis=1), .05)
    assert geometry[0][3] == (4 * 6 * 2 + 2 * 4) * 3
    obj.modifiers.clear()
    try:
        export("no_curves", mode="CURVES", animation=True)
    except RuntimeError as exc:
        assert "No evaluated curve" in str(exc)
    else:
        raise AssertionError("An empty curve geometry was accepted")


def test_points():
    mesh = bpy.data.meshes.new("Birth data")
    mesh.from_pydata([(0, 0, 0), (1, 0, 0), (0, 1, 0)], [], [])
    velocity = mesh.attributes.new("wind", "FLOAT_VECTOR", "POINT")
    for el, v in zip(velocity.data, [(1, 0, 0), (0, 1, 0), (0, 0, 0)]):
        el.vector = v
    radius = mesh.attributes.new("amount", "FLOAT", "POINT")
    for el, size in zip(radius.data, [.2, .2, .1]):
        el.value = size
    alpha = mesh.attributes.new("life", "FLOAT", "POINT")
    for el in alpha.data:
        el.value = .4
    color = mesh.attributes.new("ink", "FLOAT_COLOR", "POINT")
    for i, el in enumerate(color.data):
        el.color = (i/4, .5, .75, .25)
    obj = bpy.data.objects.new("Particle cloud", mesh)
    bpy.context.collection.objects.link(obj)
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    kw = dict(point_state=True, point_velocity="wind", point_radius="amount",
              point_lifetime="life", point_color="ink", scale=2)
    report, emitters, geometry = export("vertices", **kw)
    assert report["frames"][0]["objects"][0]["vertices_mapping"]["group_by_point"] == [1, 1, 0]
    assert len(emitters) == 2
    assert np.isclose(emitters[0]["lifetime"], .4)
    assert np.isclose(emitters[1]["width"], .8) and emitters[1]["start_speed"] == 2
    assert np.allclose(geometry[1][1], [(1, 0, 0), (0, 0, -1)])
    assert np.allclose(geometry[1][2], [(0, .5, .75, .25), (.25, .5, .75, .25)])
    tree = group(obj)
    node = tree.nodes.new("GeometryNodeMeshToPoints")
    tree.links.new(tree.nodes.new("NodeGroupInput").outputs[0], node.inputs["Mesh"])
    tree.links.new(node.outputs["Points"], tree.nodes.new("NodeGroupOutput").inputs[0])
    report, emitters, geometry = export("birth", animation=True, **kw)
    assert len(emitters) == 4 and all(np.isclose(e["lifetime"], .05) for e in emitters)
    assert np.allclose(geometry[0][0], [(0, 0, -2)])
    assert "point_birth" in report["sources"][0]["outputs"]
    assert report["frames"][0]["objects"][0]["point_source"]["attributes"]["life"]["domain"] == "POINT"
    for name in ("absent", "life"):
        try:
            export("bad_name", point_state=True, point_velocity=name, animation=True)
        except RuntimeError as exc:
            assert name in str(exc) and "frame 1" in str(exc)
        else:
            raise AssertionError("Missing or wrongly typed mapping accepted")


addon.register()
try:
    test_curves()
    test_points()
    print("PASS curves, evaluated graph, attributes, velocity, radius, lifetime, restoration", bpy.app.version_string)
finally:
    addon.unregister()
