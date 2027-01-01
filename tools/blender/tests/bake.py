# SPDX-License-Identifier: GPL-3.0-or-later
"""Blender background integration tests for isolated material and SDF baking."""
from pathlib import Path
import json
import struct
import sys
from zipfile import ZipFile
import zlib

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon

work = Path(sys.argv[-1])
assert bpy.app.background and work.is_dir()


def export(name, **kwargs):
    path = work / (name + ".zip")
    assert bpy.ops.export_scene.lumenfx(effect_id="qa:" + name, filepath=str(path), **kwargs) == {"FINISHED"}
    return path


def inventory():
    return tuple(tuple(sorted(item.name for item in getattr(bpy.data, data)))
                 for data in ("scenes", "objects", "meshes", "materials", "images"))


def test_texture():
    source = bpy.context.object
    tree = source.data.materials[0].node_tree
    pbr = tree.nodes.get("Principled BSDF")
    checker = tree.nodes.new("ShaderNodeTexChecker")
    checker.inputs["Color1"].default_value = (.95, .02, 0, 1)
    checker.inputs["Color2"].default_value = (.02, .95, 0, 1)
    value = tree.nodes.new("ShaderNodeValue")
    value.outputs[0].default_value = .25
    tree.links.new(checker.outputs["Color"], pbr.inputs["Base Color"])
    tree.links.new(value.outputs[0], pbr.inputs["Alpha"])
    before = inventory()
    nodes = set(tree.nodes)
    active = bpy.context.scene
    path = export("baked", bake_color="128")
    assert inventory() == before
    assert bpy.context.scene == active and bpy.context.object == source
    assert nodes == set(tree.nodes) and pbr.inputs["Base Color"].links[0].from_node == checker
    report = json.loads(path.with_suffix(".lumenfx-report.json").read_text(encoding="utf-8"))
    mat = next(iter(report["materials"].values()))
    assert mat["baked"] == ["Base Color", "Alpha"] and not mat["bake_required"]
    with ZipFile(path) as archive:
        image = archive.read(next(name for name in archive.namelist() if name.endswith(".png")))
        assert struct.unpack_from(">2I", image, 16) == (128, 128)
        offset = image.index(b"IDAT")
        length = struct.unpack_from(">I", image, offset - 4)[0]
        raw = zlib.decompress(image[offset + 4:offset + 4 + length])
        pixels = np.frombuffer(raw, dtype=np.uint8).reshape(128, 513)[:, 1:].reshape(-1, 4)
        assert np.count_nonzero(pixels[:, 0] > 230) > 512
        assert np.count_nonzero(pixels[:, 1] > 230) > 512
        assert np.count_nonzero(pixels[:, 3] == 64) > 1024
    # Force an error after creating the temporary scene and material copies.
    output = next(node for node in tree.nodes if node.type == "OUTPUT_MATERIAL")
    link = output.inputs["Surface"].links[0]
    tree.links.remove(link)
    try:
        export("invalid_shader", bake_color="128")
    except RuntimeError as err:
        assert "Principled" in str(err)
    else:
        raise AssertionError("Missing output was accepted")
    assert inventory() == before


def test_distance():
    path = export("sdf", distance_field=True)
    with ZipFile(path) as archive:
        field = archive.read(next(name for name in archive.namelist() if name.endswith(".lfdf")))
        assert struct.unpack_from("<4s3i", field) == (b"LFDF", 1, 0, 3)
        offset = 40
        for count in (8, 4, 2):
            x, y, z, tiles = struct.unpack_from("<4i", field, offset)
            assert (x, y, z) == (count,) * 3
            size = struct.unpack_from("<i", field, offset + 48)[0]
            assert size == x * y * z * 4 + tiles * 512
            offset += 52 + size
        assert offset == len(field)
    bpy.ops.mesh.primitive_plane_add()
    try:
        export("open", distance_field=True)
    except RuntimeError as err:
        assert "solid 3D mesh" in str(err)
    else:
        raise AssertionError("Open sheet accepted")
    bpy.ops.object.select_all(action="DESELECT")
    cube = bpy.data.objects["Cube"]
    cube.select_set(True)
    bpy.context.view_layer.objects.active = cube


addon.register()
try:
    test_distance()
    test_texture()
    print("LumenFX distance and procedural color bake PASS")
finally:
    addon.unregister()
