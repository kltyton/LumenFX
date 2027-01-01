# SPDX-License-Identifier: GPL-3.0-or-later
"""Generate LFM2 assets and independent Blender position samples for the GPU check."""
import json
from pathlib import Path
import sys
from zipfile import ZipFile

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon

work = Path(sys.argv[-1])
assert bpy.app.background and work.is_dir()
addon.register()


def check(obj, name, rigid):
    scene = bpy.context.scene
    scene.frame_set(3, subframe=.25)
    settings = dict(mode="SKIN", animation=True, step=2, filepath=str(work / (name + ".zip")),
                    effect_id="qa:" + name)
    before = len(bpy.data.meshes), len(bpy.data.shape_keys)
    assert bpy.ops.export_scene.lumenfx(**settings) == {"FINISHED"}
    assert (len(bpy.data.meshes), len(bpy.data.shape_keys)) == before
    assert (scene.frame_current, scene.frame_subframe) == (3, .25)
    report = json.loads((work / (name + ".lumenfx-report.json")).read_bytes())
    assert report["skin"]["morph"]["rigid_node"] is rigid
    assert report["skin"]["morph"]["keys"] == ["Flex", "Fold", "Muted"]
    assert "gpu_morph" in report["sources"][0]["outputs"]
    with ZipFile(work / (name + ".zip")) as pack:
        data = pack.read("assets/qa/lumenfx/skins/" + name + ".lfmorph")
    weights = np.frombuffer(data, dtype="<f4", offset=56, count=9).reshape(3, 3)
    assert weights[-1, 0] > weights[0, 0] > 0 and np.all(weights[:, 2] == 0), weights
    assert abs(report["skin"]["step_seconds"] - 5/72) < 1e-12
    with (work / (name + ".bin")).open("wb") as file:
        for i in range(3):
            frame = 1 + i * 5 / 3
            scene.frame_set(int(frame), subframe=frame % 1)
            evaluated = obj.evaluated_get(bpy.context.evaluated_depsgraph_get())
            world = addon.geometry.basis(1) @ evaluated.matrix_world
            xyz = [tuple(world @ evaluated.data.vertices[loop.vertex_index].co) for loop in obj.data.loops]
            file.write(np.asarray(xyz, dtype="<f4").tobytes())


try:
    scene = bpy.context.scene
    scene.frame_start, scene.frame_end, scene.render.fps = 1, 5, 24
    bpy.ops.object.armature_add()
    rig = bpy.context.object
    bone = rig.pose.bones[0]
    bone.rotation_mode = "XYZ"
    data = bpy.data.meshes.new("Fin")
    data.from_pydata([(-1, 0, 0), (1, 0, 0), (1, 0, 2), (-1, 0, 2)], [], [(0, 1, 2), (2, 3, 0)])
    uv = data.uv_layers.new()
    for loop in data.loops:
        p = data.vertices[loop.vertex_index].co
        uv.data[loop.index].uv = ((p.x + 1) / 2, p.z / 2)
    obj = bpy.data.objects.new("Fin", data)
    scene.collection.objects.link(obj)
    obj.parent = rig
    obj.scale.x = -1
    obj.location.x = .12
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    obj.vertex_groups.new(name=bone.name).add([0, 1, 2, 3], 1., "REPLACE")
    obj.vertex_groups.new(name="mask").add([2, 3], .5, "REPLACE")
    obj.shape_key_add(name="Basis")
    flex = obj.shape_key_add(name="Flex", from_mix=False)
    flex.data[2].co.y += .4
    fold = obj.shape_key_add(name="Fold", from_mix=False)
    fold.relative_key = flex
    fold.data[3].co.x += .5
    fold.data[0].co.x += .4
    fold.vertex_group = "mask"
    muted = obj.shape_key_add(name="Muted", from_mix=False)
    muted.data[3].co.z += .6
    muted.value, muted.mute = 1., True
    for frame, value in ((1, .1), (5, .98)):
        rig.location.y = value
        rig.keyframe_insert("location", frame=frame)
        bone.rotation_euler.z = value
        bone.keyframe_insert("rotation_euler", frame=frame)
        for key, weight in ((flex, value), (fold, 1. - value)):
            key.value = weight
            key.keyframe_insert("value", frame=frame)
    check(obj, "rigid", True)
    mod = obj.modifiers.new("Armature", "ARMATURE")
    mod.object = rig
    check(obj, "joint", False)
    data.shape_keys.use_relative = False
    try:
        bpy.ops.export_scene.lumenfx(mode="SKIN", validate_only=True, animation=True)
        raise AssertionError("Absolute keys accepted")
    except RuntimeError as error:
        assert "relative shape" in str(error)
    print("PASS LFM2 rigid and joint, masked and chained keys, muted key, subframes, negative scale, cleanup")
finally:
    addon.unregister()
