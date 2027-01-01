# SPDX-License-Identifier: GPL-3.0-or-later
"""Build an actual OpenVDB file with a nonzero origin and two sparse pages."""
from pathlib import Path
import json
import sys

import bpy
import numpy as np
import openvdb

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon

work = Path(sys.argv[-1])
assert bpy.app.background and work.is_dir()
grids = []
for name, value in (("density", .5), ("flame", .75)):
    grid = openvdb.FloatGrid()
    grid.name = name
    data = np.zeros((19, 5, 7), dtype=np.float32)
    data[0, 0, 0], data[-1, -1, -1] = value, 1
    data[15:17, 1, 1] = value
    grid.copyFromArray(data, ijk=(-4, 3, 5))
    grids.append(grid)
openvdb.write(str(work / "test.vdb"), grids)
bpy.ops.object.select_all(action="DESELECT")
volume = bpy.data.volumes.new("Test volume")
volume.filepath = str(work / "test.vdb")
obj = bpy.data.objects.new("Volume", volume)
bpy.context.collection.objects.link(obj)
obj.select_set(True)
bpy.context.view_layer.objects.active = obj
bpy.context.view_layer.update()
addon.register()
try:
    result = bpy.ops.export_scene.lumenfx(filepath=str(work / "volume.zip"), mode="VOLUME", effect_id="qa:volume")
    assert result == {"FINISHED"}
    report = json.loads((work / "volume.lumenfx-report.json").read_text(encoding="utf-8"))
    assert report["volume"]["resolution"] == [19, 5, 7]
    assert report["frames"][0]["tiles"] == 2
    print("LumenFX Blender OpenVDB PASS")
finally:
    addon.unregister()
