# SPDX-License-Identifier: GPL-3.0-or-later
"""Compare breakable child joints against a strong bond and an analytic inertia."""
from pathlib import Path
import sys

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon


def run():
    scene = bpy.context.scene
    source = bpy.context.object
    assert bpy.ops.object.lumenfx_fracture(method="GRID", grid=(2, 1, 1), frames=6, density=12) == {"FINISHED"}
    for child in bpy.context.selected_objects:
        # Each half has (x,y,z) = (1,2,2), mass = 48 kg. Ixx = m * (y² + z²) / 12.
        assert np.allclose(np.asarray(child["lumenfx_inertia"]).reshape(3, 3), np.diag([32, 20, 20]), atol=.00001)

    def deviation(force):
        bpy.ops.object.select_all(action="DESELECT")
        source.select_set(True)
        bpy.context.view_layer.objects.active = source
        scene.frame_set(1)
        assert bpy.ops.object.lumenfx_fracture(method="GRID", grid=(1, 1, 1), levels=2, bond=force, frames=20,
                                              density=5, impulse=1, fall=3) == {"FINISHED"}
        a, b = bpy.context.selected_objects
        distances = []
        for frame in range(1, 21):
            scene.frame_set(frame)
            distances.append((a.matrix_world.translation - b.matrix_world.translation).length)
        return max(abs(d - distances[0]) for d in distances)

    strong = deviation(100000.)
    weak = deviation(.00001)
    print("Sibling separation change in metres", strong, weak)
    assert strong < .005 and weak > .1
    print("LumenFX inertia and bond PASS")


assert bpy.app.background and not bpy.data.filepath
addon.register()
try:
    run()
finally:
    addon.unregister()
