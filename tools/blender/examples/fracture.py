# SPDX-License-Identifier: GPL-3.0-or-later
"""Reproducible Blender-only ceramic fracture experiment and LumenFX mesh clip.

Run in a factory background process. The optional --render flag writes three
Blender previews. No Minecraft client or project assets are needed.
"""
from pathlib import Path
import sys

import bpy
from mathutils import Vector

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon


def material(name, color, roughness):
    mat = bpy.data.materials.new(name)
    shader = mat.node_tree.nodes.get("Principled BSDF")
    shader.inputs["Base Color"].default_value = (*color, 1)
    shader.inputs["Roughness"].default_value = roughness
    return mat


def aim(obj, target):
    obj.rotation_euler = (Vector(target) - obj.location).to_track_quat("-Z", "Y").to_euler()


def light(location, color, power, size):
    bpy.ops.object.light_add(type="AREA", location=location)
    lamp = bpy.context.object
    lamp.data.color, lamp.data.energy, lamp.data.size = color, power, size
    aim(lamp, (0, 0, .6))


def stage():
    scene = bpy.context.scene
    scene.render.fps = 24
    scene.frame_start, scene.frame_end = 1, 32
    scene.frame_set(1)
    # Keep any existing objects in the factory scene, out of this experiment.
    for obj in scene.objects:
        obj.hide_set(True)
        obj.hide_render = True
    bpy.ops.object.select_all(action="DESELECT")
    bpy.ops.mesh.primitive_plane_add(size=100)
    bpy.context.object.data.materials.append(material("Basalt", (.065, .08, .11), .6))
    bpy.ops.object.camera_add(location=(5.5, -7, 4.1))
    scene.camera = bpy.context.object
    scene.camera.data.lens = 43
    aim(scene.camera, (0, 0, .95))
    light((-3, -4, 6), (1, .91, .77), 820, 4)
    light((1, 3, 5), (.42, .73, 1), 1050, 3)
    light((5, -1, 2), (.95, .46, .2), 370, 2.5)
    scene.render.engine = "CYCLES"
    scene.cycles.samples = 8
    scene.render.resolution_x, scene.render.resolution_y = 768, 432
    scene.render.resolution_percentage = 100
    scene.render.image_settings.file_format = "PNG"
    return scene


def setup():
    scene = stage()
    bpy.ops.mesh.primitive_ico_sphere_add(subdivisions=2, radius=1, location=(0, 0, 1.55))
    source = bpy.context.object
    source.name = "Glazed stone"
    source.scale = (.9, .9, 1.05)
    source.data.materials.append(material("Petrol glaze", (.015, .205, .27), .22))
    cut = material("Fired clay", (.78, .315, .09), .86)
    bpy.context.view_layer.update()
    assert bpy.ops.object.lumenfx_fracture(count=7, frames=32, seed=79, impulse=2.7,
                                          fall=.5, interior=cut.name, hide_source=True) == {"FINISHED"}
    source.hide_render = True
    assert len(bpy.context.selected_objects) == 7
    return scene


def main():
    args = sys.argv[sys.argv.index("--") + 1:]
    work = Path(args[0]).resolve()
    if not bpy.app.background or bpy.data.filepath or not work.is_dir():
        raise ValueError("Use a factory background scene and an existing output directory")
    addon.register()
    try:
        scene = setup()
        path = work / "ceramic.zip"
        assert bpy.ops.export_scene.lumenfx(filepath=str(path), effect_id="experiment:fracture/ceramic",
                                            animation=True) == {"FINISHED"}
        bpy.ops.wm.save_as_mainfile(filepath=str(work / "ceramic.blend"), copy=True, compress=True)
        if "--render" in args:
            for frame in (1, 8, 30):
                scene.frame_set(frame)
                scene.render.filepath = str(work / f"ceramic-{frame:02d}.png")
                bpy.ops.render.render(write_still=True)
        print("LumenFX ceramic fracture exported", path)
    finally:
        addon.unregister()


if __name__ == "__main__":
    main()
