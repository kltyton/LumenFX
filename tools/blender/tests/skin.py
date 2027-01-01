# SPDX-License-Identifier: GPL-3.0-or-later
"""Generate bind mesh, two-joint pose sequence and independent Blender reference."""
from pathlib import Path
import sys

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon

work = Path(sys.argv[-1])
assert bpy.app.background and work.is_dir()
addon.register()
try:
    scene = bpy.context.scene
    scene.frame_start, scene.frame_end, scene.render.fps = 1, 5, 24
    bpy.ops.object.armature_add(enter_editmode=True)
    rig = bpy.context.object
    bottom = rig.data.edit_bones[0]
    bottom.name = "lower"
    upper = rig.data.edit_bones.new("upper")
    upper.parent = bottom
    upper.head, upper.tail = bottom.tail, (0, 0, 2)
    upper.use_connect = True
    bpy.ops.object.mode_set(mode="OBJECT")
    bone = rig.pose.bones["upper"]
    bone.rotation_mode = "XYZ"
    for frame, angle in [(1, .15), (5, 1.1)]:
        bone.rotation_euler.z = angle
        bone.keyframe_insert("rotation_euler", frame=frame)
        rig.location = (frame * .1, .1, .2)
        rig.keyframe_insert("location", frame=frame)
    data = bpy.data.meshes.new("Flag")
    data.from_pydata([(x, 0, z) for z in range(3) for x in (-.2, .2)], [], [(0, 1, 3, 2), (2, 3, 5, 4)])
    for name in ("a", "b"):
        data.materials.append(bpy.data.materials.new(name))
    data.polygons[0].material_index = 1
    uv = data.uv_layers.new()
    colors = data.color_attributes.new(name="Tint", type="FLOAT_COLOR", domain="CORNER")
    for loop in data.loops:
        i = loop.vertex_index
        uv.data[loop.index].uv = (i % 2, (i // 2) * .5)
        colors.data[loop.index].color = (i / 5, .25, .75, 1)
    obj = bpy.data.objects.new("Flag", data)
    scene.collection.objects.link(obj)
    obj.parent = rig
    obj.scale.x = -1
    obj.location.x = .2
    mod = obj.modifiers.new("Armature", "ARMATURE")
    mod.object = rig
    for name, indices, weight in (("lower", [0, 1], .25), ("upper", [4, 5], .75)):
        group = obj.vertex_groups.new(name=name)
        group.add(indices, 1, "REPLACE")
        group.add([2, 3], weight, "REPLACE")
    bpy.ops.object.select_all(action="DESELECT")
    bpy.context.view_layer.objects.active = obj
    obj.select_set(True)
    scene.frame_set(3, subframe=.25)
    settings = dict(mode="SKIN", filepath=str(work / "arm.zip"), effect_id="qa:arm", animation=True)
    assert bpy.ops.export_scene.lumenfx(**settings) == {"FINISHED"}
    assert scene.frame_current == 3 and scene.frame_subframe == .25
    mod.use_deform_preserve_volume = True
    try:
        bpy.ops.export_scene.lumenfx(**settings)
        raise AssertionError("Unsupported skinning accepted")
    except RuntimeError as error:
        assert "linear vertex-group" in str(error)
    mod.use_deform_preserve_volume = False
    assert scene.frame_current == 3 and scene.frame_subframe == .25
    with (work / "expected.bin").open("wb") as reference:
        for frame in range(1, 6):
            scene.frame_set(frame)
            evaluated = obj.evaluated_get(bpy.context.evaluated_depsgraph_get())
            transform = addon.geometry.basis(1) @ evaluated.matrix_world
            xyz = [tuple(transform @ evaluated.data.vertices[loop.vertex_index].co) for loop in data.loops]
            reference.write(np.asarray(xyz, dtype="<f4").tobytes())
    obj.keyframe_insert("location", frame=1)
    obj.location.x += .5
    obj.keyframe_insert("location", frame=5)
    scene.frame_set(2, subframe=.75)
    try:
        bpy.ops.export_scene.lumenfx(**settings, validate_only=True)
        raise AssertionError("Animated mesh offset accepted")
    except RuntimeError as error:
        assert "Animated mesh-to-rig offset" in str(error)
    assert scene.frame_current == 2 and scene.frame_subframe == .75
    print("PASS armature, mixed weights, mirrored mesh, two sections, 5 Blender poses and two fallbacks")
finally:
    addon.unregister()
