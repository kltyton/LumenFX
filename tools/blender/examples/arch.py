# SPDX-License-Identifier: GPL-3.0-or-later
"""Local impact on a continuous pierced ceramic arch. See README for usage."""
from math import cos, pi, sin
from pathlib import Path
import sys

import bpy

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fracture import addon, aim, material, stage


def boundary(radius, base):
    yield -radius, base
    yield radius, base
    for i in range(13):
        t = pi * i / 12
        yield radius * cos(t), 1.85 + radius * sin(t)


def arch():
    outer = list(boundary(2.1, 0))
    inner = list(boundary(1.35, .42))
    n = len(outer)
    depth = 2 * n
    vertices = [(x, y, z) for y in (-.24, .24) for x, z in outer + inner]
    faces = []
    for i in range(n):
        j = (i + 1) % n
        front = i, j, j + n, i + n
        faces.extend([front, tuple(k + depth for k in reversed(front)),
                      (j, i, i + depth, j + depth), (i + n, j + n, j + n + depth, i + n + depth)])
    mesh = bpy.data.meshes.new("Arch")
    mesh.from_pydata(vertices, [], faces)
    mesh.materials.append(material("Celadon", (.018, .26, .30), .22))
    mesh.materials.append(material("Dark rim", (.012, .068, .105), .24))
    for f in mesh.polygons:
        if f.index % 4 == 3:
            f.material_index = 1
    mesh.update()
    obj = bpy.data.objects.new(mesh.name, mesh)
    bpy.context.collection.objects.link(obj)
    bpy.ops.object.select_all(action="DESELECT")
    obj.select_set(True)
    bpy.context.view_layer.objects.active = obj
    bpy.context.view_layer.update()
    return obj


def main():
    args = sys.argv[sys.argv.index("--") + 1:]
    work = Path(args[0]).resolve()
    if not bpy.app.background or bpy.data.filepath or not work.is_dir():
        raise ValueError("Use a factory background scene and an existing output directory")
    scene = stage()
    scene.camera.location = (4.8, -10.3, 4.6)
    scene.camera.data.lens = 48
    aim(scene.camera, (.1, -.18, 1.91))
    source = arch()
    core = material("Ochre", (.84, .34, .078), .76)
    scene.cursor.location = (1.5, .21, 2.78)
    result = bpy.ops.object.lumenfx_fracture(method="IMPACT", exact=True, grid=(3, 1, 3),
                                            count=7, seed=121, impact_radius=.32,
                                            impulse=6.5, frames=32, fall=0,
                                            interior=core.name, hide_source=True)
    assert result == {"FINISHED"}
    source.hide_render = True
    pieces = bpy.context.selected_objects
    fixed = sum(bool(p["lumenfx_fixed"]) for p in pieces)
    assert 0 < fixed < len(pieces)
    print("Arch", fixed, "static and", len(pieces) - fixed, "moving fragments")
    scene.frame_set(1)
    result = bpy.ops.export_scene.lumenfx(filepath=str(work / "arch.zip"), effect_id="experiment:fracture/arch",
                                         animation=True, step=2, batch_fragments=True)
    assert result == {"FINISHED"}
    bpy.ops.wm.save_as_mainfile(filepath=str(work / "arch.blend"), copy=True, compress=True)
    if "--render" in args:
        for frame in (1, 7, 14, 30):
            scene.frame_set(frame)
            scene.render.filepath = str(work / f"arch-{frame:02d}.png")
            bpy.ops.render.render(write_still=True)
    print("LumenFX arch impact PASS")


if __name__ == "__main__":
    addon.register()
    try:
        main()
    finally:
        addon.unregister()
