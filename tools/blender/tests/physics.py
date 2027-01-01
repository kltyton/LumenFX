# SPDX-License-Identifier: GPL-3.0-or-later
"""Run with Blender's factory startup. The output also feeds BlenderPhysicsCheck.java."""
import json
from pathlib import Path
import struct
import sys
from zipfile import ZipFile

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon


work = Path(sys.argv[-1])
assert bpy.app.background and work.is_dir()
scene = bpy.context.scene
scene.frame_start, scene.frame_end, scene.render.fps = 1, 5, 20


def export(name, **kwargs):
    path = work / (name + ".zip")
    assert bpy.ops.export_scene.lumenfx(effect_id="qa:" + name, mode="PHYSICS",
                                       filepath=str(path), **kwargs) == {"FINISHED"}
    report = json.loads(path.with_suffix(".lumenfx-report.json").read_text(encoding="utf-8"))
    with ZipFile(path) as archive:
        data = archive.read(report["physics"]["resource"])
    header = struct.unpack_from("<4s4I2d", data)
    assert header[0] == b"LPC1"
    assert len(data) == 36 + 2 * header[2] + header[4] * 4 + header[1] * (40 * header[2] + 12 * header[3])
    return header, data


def test():
    bpy.ops.mesh.primitive_plane_add(size=2, location=(0, 0, 1))
    plane = bpy.context.object
    plane.shape_key_add(name="Basis")
    pose = plane.shape_key_add(name="Lift")
    for p in pose.data:
        p.co.z += 2
    for frame, value in ((1, 0), (5, 1)):
        pose.value = value
        pose.keyframe_insert(data_path="value", frame=frame)
    bpy.ops.object.effector_add(type="WIND", location=(1, 2, 3))
    wind = bpy.context.object
    wind.field.use_max_distance = True
    wind.field.distance_max = 4
    for frame, strength in ((1, 2), (5, 6)):
        wind.field.strength = strength
        wind.keyframe_insert(data_path="field.strength", frame=frame)
        wind.location.x = frame
        wind.keyframe_insert(data_path="location", frame=frame)
    scene.frame_set(2, subframe=.25)
    plane.select_set(True)
    header, data = export("physics", animation=True, step=2)
    assert header[1:] == (3, 1, 4, 6, .1, .25)
    assert data[36:38] == bytes([1, 1])
    raw = np.frombuffer(data, dtype="<f4", offset=62).reshape(3, 22)
    assert np.allclose(raw[:, :3], [[1, 3, -2], [3, 3, -2], [5, 3, -2]])
    assert np.allclose(raw[:, 3:6], [0, 1, 0]) and np.allclose(raw[:, 6:8], 4)
    assert np.allclose(raw[:, 8], [2, 4, 6])
    assert np.allclose(raw[:, 10:].reshape(3, 4, 3)[:, :, 1], [[1], [2], [3]])
    assert scene.frame_current == 2 and scene.frame_subframe == .25
    plane.select_set(False)
    for kind in ("FORCE", "VORTEX", "DRAG", "MAGNET"):
        bpy.ops.object.effector_add(type=kind)
    for o in scene.objects:
        if o.field and o.field.type != "NONE":
            o.select_set(True)
    header, data = export("fields", field_radius=6)
    assert header[1:5] == (1, 5, 0, 0)
    assert sorted(data[36:46:2]) == [1, 2, 3, 4, 5]
    bpy.ops.object.select_all(action="DESELECT")
    plane.select_set(True)
    assert export("collider")[0][1:5] == (1, 0, 4, 6)
    modifier = plane.modifiers.new("Adaptive proxy", "SUBSURF")
    for frame, level in ((1, 0), (5, 1)):
        modifier.levels = level
        modifier.keyframe_insert(data_path="levels", frame=frame)
    try:
        export("adaptive", animation=True)
    except RuntimeError as exc:
        assert "changing topology" in str(exc), exc
    else:
        raise AssertionError("Adaptive collision proxy was accepted")
    assert scene.frame_current == 2 and scene.frame_subframe == .25
    assert not (work / "adaptive.zip").exists()


addon.register()
try:
    test()
    print("LumenFX Blender physics clip PASS")
finally:
    addon.unregister()
