# SPDX-License-Identifier: GPL-3.0-or-later
"""Cycles procedural mask, animated radiance, shape keys and validation."""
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


def pixels(archive, resource):
    data = archive.read("assets/" + resource.replace(":", "/"))
    pos = data.index(b"IDAT")
    size = struct.unpack_from(">I", data, pos - 4)[0]
    raw = zlib.decompress(data[pos+4:pos+4+size])
    return np.frombuffer(raw, dtype=np.uint8).reshape(128, 513)[:, 1:].reshape(-1, 4)


def test():
    cube = bpy.context.object
    scene = bpy.context.scene
    scene.frame_start, scene.frame_end = 1, 2
    tree = cube.data.materials[0].node_tree
    shader = tree.nodes.get("Principled BSDF")
    checker = tree.nodes.new("ShaderNodeTexChecker")
    tree.links.new(checker.outputs["Fac"], shader.inputs["Roughness"])
    shader.inputs["Metallic"].default_value = .25
    shader.inputs["Coat Weight"].default_value = .6
    shader.inputs["Transmission Weight"].default_value = .2
    shader.inputs["Emission Color"].default_value = (.5, 1, .25, 1)
    cube.shape_key_add(name="Basis")
    pose = cube.shape_key_add(name="Stretch")
    for p in pose.data:
        p.co.z *= 2
    for i in (1, 2):
        pose.value = i - 1
        pose.keyframe_insert(data_path="value", frame=i)
        strength = shader.inputs["Emission Strength"]
        strength.default_value = 2 * i
        strength.keyframe_insert(data_path="default_value", frame=i)
    scene.frame_set(1, subframe=.5)
    state = tuple(len(group) for group in (bpy.data.scenes, bpy.data.images, bpy.data.materials))
    path = work / "studio.zip"
    assert bpy.ops.export_scene.lumenfx(filepath=str(path), effect_id="qa:studio", animation=True,
                                      bake_color="128", bake_surface=True) == {"FINISHED"}
    assert scene.frame_current == 1 and scene.frame_subframe == .5
    assert tuple(len(group) for group in (bpy.data.scenes, bpy.data.images, bpy.data.materials)) == state
    assert shader.inputs["Roughness"].links[0].from_node == checker
    with ZipFile(path) as archive:
        definition = json.loads(archive.read("assets/qa/lumenfx/effects/studio.json"))
        assert len(definition["emitters"]) == 2
        seen = []
        for i, entry in enumerate(definition["emitters"]):
            mat = definition["materials"][entry["material"]]
            assert mat["fragment_shader"] == "qa:core/blender/studio/studio"
            assert abs(mat["parameters"][1] - 2 * (i + 1)) < .02, mat["parameters"]
            seen.append(entry["mesh"]["entries"][0]["asset"])
            maps = {name: pixels(archive, uri) for name, uri in mat["textures"].items()}
            rmct = maps["LfxChannels"]
            assert np.allclose(rmct[:, 1:], [64, 153, 51], atol=1)
            assert (rmct[:, 0] > 250).sum() > 512 and (rmct[:, 0] < 5).sum() > 512
            assert np.allclose(maps["LfxNormal"][1000], [128, 128, 255, 255], atol=1)
            assert (maps["LfxEmission"][:, 1] > 250).sum() > 512
        assert seen[0] != seen[1]
        assert archive.read("assets/qa/shaders/core/blender/studio/studio.fsh").startswith(b"#version 330")


addon.register()
try:
    test()
    print("LumenFX Blender animated Cycles channels PASS")
finally:
    addon.unregister()
