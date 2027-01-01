# SPDX-License-Identifier: GPL-3.0-or-later
"""Two compound fracture studies. Use a fresh background scene for each export."""
from contextlib import ExitStack
import math
from pathlib import Path
from random import Random
import sys
from types import SimpleNamespace

import bmesh
import bpy
from mathutils import Vector

sys.path.insert(0, str(Path(__file__).resolve().parent))
from fracture import addon, aim, material, stage
from lumenfx_blender.fracture import cut
from lumenfx_blender.fracture_operator import key_object
from lumenfx_blender.rigid import simulate


def crystal(name, color, alpha, roughness):
    mat = material(name, color, roughness)
    shader = mat.node_tree.nodes.get("Principled BSDF")
    shader.inputs["Alpha"].default_value = alpha
    shader.inputs["Metallic"].default_value = .18
    return mat


def solid(name, points, surface, edge=None):
    """A convex component, with optional distinct sidewalls on front-facing prisms."""
    mesh = bpy.data.meshes.new(name)
    bm = bmesh.new()
    try:
        verts = [bm.verts.new(co) for co in points]
        bmesh.ops.convex_hull(bm, input=verts)
        bmesh.ops.recalc_face_normals(bm, faces=list(bm.faces))
        bmesh.ops.dissolve_limit(bm, angle_limit=.0001, verts=list(bm.verts), edges=list(bm.edges))
        bm.normal_update()
        mesh.materials.append(surface)
        if edge:
            mesh.materials.append(edge)
            for face in bm.faces:
                face.material_index = int(abs(face.normal.y) < .999)
        bm.to_mesh(mesh)
    finally:
        bm.free()
    obj = bpy.data.objects.new(name, mesh)
    bpy.context.scene.collection.objects.link(obj)
    return obj


def prism(name, outline, near, far, surface, edge=None):
    return solid(name, [(x, y, z) for y in (near, far) for x, z in outline], surface, edge)


def ice_owl():
    """A carved two-tier owl. Its eyes, ears and wings are separate convex bodies."""
    blue = crystal("Glacier", (.08, .43, .73), .66, .11)
    light = crystal("Frost", (.59, .93, 1), .79, .21)
    tip = crystal("Polar blue", (.025, .19, .5), .76, .14)
    iris = crystal("Midnight", (.004, .018, .065), 1, .09)
    gold = crystal("Amber", (1, .48, .06), 1, .21)

    def ring(w, d, z):
        return [(sx * w, sy * d, z) for sx, sy in (
            (-.66, -1), (.66, -1), (1, -.57), (1, .57), (.66, 1), (-.66, 1), (-1, .57), (-1, -.57))]

    body = solid("Breast", ring(.43, .32, .22) + ring(.63, .46, 1.16) + ring(.57, .42, 1.44), blue)
    head = solid("Mask", ring(.68, .465, 1.446) + ring(.72, .465, 2.25), light)
    parts = [(body, 3), (head, 3)]
    for s in (-1, 1):
        ear = prism("Ear", [(s * .24, 2.256), (s * .705, 2.256), (s * .73, 2.68)], -.23, .21, tip, blue)
        wing = prism("Wing", [(s * .65, 1.32), (s * .89, 1.04), (s * .77, .29), (s * .48, .31)],
                     -.18, .19, tip, light)
        disc = [(s * .298 + .169 * math.cos(i * math.pi / 5), 1.93 + .169 * math.sin(i * math.pi / 5))
                for i in range(10)]
        eye = prism("Eye", disc, -.543, -.468, iris, gold)
        parts.extend([(ear, 1), (wing, 1), (eye, 1)])
    beak = solid("Beak", [(0, -.77, 1.7), (0, -.47, 1.51), (-.127, -.47, 1.85), (.127, -.47, 1.85)], gold)
    parts.append((beak, 1))
    return parts, light, dict(frames=36, fall=.22, density=917, bounce=.23, impulse=0, impact=None)


def glass():
    """Design the fracture fan in the plane, then give each shard closed sidewalls."""
    pane = crystal("Sea glass", (.16, .68, .69), .16, .07)
    edge = crystal("Broken edge", (.66, 1, .95), .72, .14)
    border = [(-1.48, .48), (-.65, .48), (1.48, .48), (1.48, 1.12), (1.48, 2.54),
              (.24, 2.54), (-1.48, 2.54), (-1.48, 1.86)]
    impact = (-.22, 1.57)
    parts = []
    for i, start in enumerate(border):
        end = border[(i + 1) % len(border)]
        if i in (1, 3, 4, 7):
            left = Vector(impact).lerp(Vector(start), (.32, .41, .28)[i % 3])
            right = Vector(impact).lerp(Vector(end), (.52, .26, .39)[i % 3])
            parts.append((prism(f"Rim {i:02}", [left, start, end, right], -.029, .029, pane, edge), 1))
            start, end = left, right
        parts.append((prism(f"Ray {i:02}", [impact, start, end], -.029, .029, pane, edge), 1))
    return parts, edge, dict(frames=42, fall=.48, density=2500, bounce=.36, impulse=.42,
                             impact=Vector((impact[0], 0, impact[1])))


def bake(parts, interior, options):
    """Cut each convex part, then simulate all pieces together in one Bullet world."""
    scene = bpy.context.scene
    scene.render.fps = 30
    scene.frame_end = options.frames
    bpy.context.view_layer.update()
    with ExitStack() as cleanup:
        fragments, floors = [], []
        for i, (source, count) in enumerate(parts):
            pieces, _, bottom = cut(bpy.context, source, interior, count, 181 + i, cleanup)
            fragments.extend(pieces)
            floors.append(bottom)
        total = sum(piece.volume for piece in fragments)
        center = sum((p.center * p.volume for p in fragments), Vector()) / total
        assert abs(min(floors) - options.fall) < 1.e-5
        rng = Random(245)

        def motion(piece, center):
            if options.impact is not None:
                offset = piece.center - options.impact
                velocity = offset.normalized() * rng.uniform(1.65, 2.45)
                velocity.y = rng.uniform(-1.8, 2.2)
                spin = Vector((rng.uniform(-4, 4), rng.uniform(-1.25, 1.25), rng.uniform(-5, 5)))
            else:
                velocity = (piece.center - center).normalized() * rng.uniform(.85, 1.48)
                velocity.z += .28
                spin = Vector([rng.uniform(-2.4, 2.4) for _ in range(3)])
            return velocity, spin

        frames = simulate(bpy.context, fragments, center, min(floors), options, motion)
        assert all((end[0] - first[0]).length > .02 for first, end in zip(frames[0], frames[-1]))
        assert sum(abs(end[1].w) < .99 for end in frames[-1]) >= len(fragments) // 2
        if options.impact is not None:
            assert math.isclose(total, 2.96 * 2.06 * .058, rel_tol=.0001)
            assert max(abs(end[0].y) for end in frames[-1]) > .3
        bpy.ops.object.select_all(action="DESELECT")
        for source, _ in parts:
            source.hide_set(True)
            source.hide_render = True
        for i, piece in enumerate(fragments):
            item = bpy.data.objects.new(piece.mesh.name, piece.mesh)
            scene.collection.objects.link(item)
            item.rotation_mode = "QUATERNION"
            item["lumenfx_fragment"] = i
            item["lumenfx_clip_start"] = 1
            item["lumenfx_clip_end"] = options.frames
            item["lumenfx_mass_kg"] = piece.volume * options.density
            key_object(item, frames, i, 1, 1, cleanup)
            item.select_set(True)
            bpy.context.view_layer.objects.active = item
        cleanup.pop_all()
    scene.frame_set(1)
    assert all((frames[0][i][0] - p.center).length < 1.e-4 for i, p in enumerate(fragments))
    assert len(fragments) * len(range(1, options.frames + 1, 2)) <= 256
    print("Compound study", len(fragments), "pieces. Volume", total, "m3. Mass", options.density * total, "kg")


def main():
    args = sys.argv[sys.argv.index("--") + 1:]
    work, name = Path(args[0]).resolve(), args[1]
    designs = {"ice_owl": ice_owl, "glass": glass}
    if not bpy.app.background or bpy.data.filepath or not work.is_dir() or name not in designs:
        raise ValueError("Use a factory background scene, an output directory and ice_owl or glass")
    addon.register()
    try:
        scene = stage()
        scene.camera.location = (3.1, -8.8, 3.35)
        scene.camera.data.lens = 45
        aim(scene.camera, (0, 0, 1.22))
        parts, interior, settings = designs[name]()
        bake(parts, interior, SimpleNamespace(**settings))
        path = work / (name + ".zip")
        result = bpy.ops.export_scene.lumenfx(filepath=str(path), effect_id="experiment:fracture/" + name,
                                              animation=True, step=2)
        if result != {"FINISHED"}:
            raise RuntimeError("Mesh clip export failed")
        bpy.ops.wm.save_as_mainfile(filepath=str(work / (name + ".blend")), copy=True, compress=True)
        if "--render" in args:
            for frame in (1, 11, 17, scene.frame_end - 1):
                scene.frame_set(frame)
                scene.render.filepath = str(work / f"{name}-{frame:02d}.png")
                bpy.ops.render.render(write_still=True)
        print("LumenFX compound fracture exported", path)
    finally:
        addon.unregister()


if __name__ == "__main__":
    main()
