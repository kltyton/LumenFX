# SPDX-License-Identifier: GPL-3.0-or-later
"""A single local strike through a glazed slab, staged in a clean background scene."""
from pathlib import Path
import sys

import bpy

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fracture import addon, aim, material, stage


def main():
    args = sys.argv[sys.argv.index("--") + 1:]
    work = Path(args[0]).resolve()
    if not bpy.app.background or bpy.data.filepath or not work.is_dir():
        raise ValueError("Use a factory background scene and an existing output directory")
    scene = stage()
    scene.frame_end = 36
    scene.camera.location = (3.6, -9.5, 4.15)
    scene.camera.data.lens = 49
    aim(scene.camera, (0, -.6, 1.2))
    bpy.ops.mesh.primitive_cube_add(location=(0, 0, 1.35))
    slab = bpy.context.object
    slab.name = "Glazed slab"
    slab.scale = (2.25, .15, 1.35)
    slab.data.materials.append(material("Cobalt", (.025, .12, .31), .27))
    core = material("Biscuit", (.9, .44, .18), .82)
    scene.cursor.location = (-.04, .15, 1.43)
    bpy.context.view_layer.update()
    irregular = "--irregular" in args
    name = "ceramic_impact" if irregular else "slab"
    result = bpy.ops.object.lumenfx_fracture(method="IMPACT", grid=(5, 1, 3), irregular=irregular,
                                            regions=12, count=4 if irregular else 6, seed=19,
                                            impact_radius=.33, impulse=7.5, frames=36, fall=0,
                                            interior=core.name, hide_source=True)
    assert result == {"FINISHED"}
    slab.hide_render = True
    pieces = bpy.context.selected_objects
    fixed = sum(bool(p["lumenfx_fixed"]) for p in pieces)
    assert 0 < fixed < len(pieces) if irregular else (len(pieces) == 20 and fixed == 14)
    print(name, fixed, "static and", len(pieces) - fixed, "moving fragments")
    assert abs(sum(p["lumenfx_volume_m3"] for p in pieces) - 4.5 * .3 * 2.7) < .0001
    scene.frame_set(10)
    assert min(obj.location.y for obj in pieces) < -.18
    scene.frame_set(1)
    step = 3
    result = bpy.ops.export_scene.lumenfx(filepath=str(work / (name + ".zip")),
                                          effect_id="experiment:fracture/" + name, animation=True, step=step,
                                          batch_fragments=True)
    assert result == {"FINISHED"}
    bpy.ops.wm.save_as_mainfile(filepath=str(work / (name + ".blend")), copy=True, compress=True)
    if "--render" in args:
        for frame in (1, 7, 16, 34):
            scene.frame_set(frame)
            scene.render.filepath = str(work / f"{name}-{frame:02d}.png")
            bpy.ops.render.render(write_still=True)
    print("LumenFX local impact PASS")


if __name__ == "__main__":
    addon.register()
    try:
        main()
    finally:
        addon.unregister()
