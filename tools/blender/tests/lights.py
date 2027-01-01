# SPDX-License-Identifier: GPL-3.0-or-later
"""Generate an animated scene-light pack for BlenderLightCheck, without an open window."""
import json
import math
from pathlib import Path
import sys
from zipfile import ZipFile

import bpy

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon

work = Path(sys.argv[-1])
assert bpy.app.background and work.is_dir()
addon.register()


def lamp(kind):
    data = bpy.data.lights.new(kind, kind)
    obj = bpy.data.objects.new(kind, data)
    bpy.context.collection.objects.link(obj)
    obj.select_set(True)
    return obj


try:
    bpy.ops.object.select_all(action="DESELECT")
    scene = bpy.context.scene
    scene.frame_start, scene.frame_end, scene.render.fps = 1, 4, 4
    point = lamp("POINT")
    point.location = (1, 2, 3)
    point.data.color = (1, .5, .25)
    point.data.energy, point.data.exposure = 8, 1
    point.data.use_custom_distance, point.data.cutoff_distance = True, 5
    point.data.use_shadow = False
    spot = lamp("SPOT")
    spot.data.color = (0, .5, 1)
    spot.data.use_shadow = True
    spot.data.spot_size, spot.data.spot_blend = math.radians(60), .5
    for frame, energy in enumerate((0, 4, 0, 8), 1):
        spot.location.x = frame
        spot.keyframe_insert("location", frame=frame)
        spot.rotation_euler.x = math.pi/2 if frame == 4 else 0
        spot.keyframe_insert("rotation_euler", frame=frame)
        spot.data.energy = energy
        spot.data.keyframe_insert("energy", frame=frame)
    lamp("AREA")
    scene.frame_set(3, subframe=.5)
    result = bpy.ops.export_scene.lumenfx(mode="MESH", animation=True, scene_lights=True,
                    filepath=str(work / "lights.zip"), effect_id="qa:lights",
                    light_gain=.125, light_range=7, light_shadows="SOFT")
    assert result == {"FINISHED"} and (scene.frame_current, scene.frame_subframe) == (3, .5)
    report = json.loads((work / "lights.lumenfx-report.json").read_bytes())
    assert report["lights"]["emitters"] == 3 and report["emitters"] == 3
    assert any("AREA light" in msg for msg in report["unsupported"])
    assert sum("scene_light" in obj["outputs"] for obj in report["sources"]) == 2
    with ZipFile(work / "lights.zip") as pack:
        raw = json.loads(pack.read("assets/qa/lumenfx/effects/lights.json"))
    assert sorted((e["bursts"][0]["time"], e["lifetime"]) for e in raw["emitters"]) == [
        (0., 1.), (.25, .25), (.75, .25)]
    assert all(not e["loop"] for e in raw["emitters"])
    # A mixed selection must remain report-only by default. Use a separate still export.
    bpy.data.objects["Cube"].select_set(True)
    assert bpy.ops.export_scene.lumenfx(mode="MESH", filepath=str(work / "still.zip"),
                                       effect_id="qa:still") == {"FINISHED"}
    still = json.loads((work / "still.lumenfx-report.json").read_bytes())
    assert "lights" not in still and still["emitters"] == 1
    print("PASS point run, intermittent moving spot, exposure, shadow flags, AREA report and opt-out")
finally:
    addon.unregister()
