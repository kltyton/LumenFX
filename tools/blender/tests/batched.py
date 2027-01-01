# SPDX-License-Identifier: GPL-3.0-or-later
"""Compare the independent and batched exporters using the same evaluated clip."""
import json
from pathlib import Path
import struct
import sys
from zipfile import ZipFile

import bpy
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import lumenfx_blender as addon


def decode(pack, emitter):
    entry, = emitter["mesh"]["entries"]
    namespace, name = entry["asset"].split(":")
    raw = pack.read(f"assets/{namespace}/lumenfx/meshes/{name}.lfmesh")
    magic, version, kind, corners, count, layers, sections = struct.unpack_from("<4s6i", raw)
    assert magic == b"LFMH" and version == 3 and kind == 1
    widths = struct.unpack_from(f"<{layers}i", raw, 28)
    pos = 28 + 4 * layers
    ids = np.frombuffer(raw, "<i4", corners, pos)
    np.testing.assert_array_equal(ids, np.arange(corners))
    pos += 4 * corners
    attrs = []
    for width in (3, 3, 3, 1, 4, *widths):
        attrs.append(np.frombuffer(raw, "<f4", width * corners, pos).reshape(corners, width))
        pos += 4 * width * corners
    indices = np.frombuffer(raw, "<i4", count, pos)
    assert indices.min() >= 0 and indices.max() < corners
    pos += 4 * count
    materials = []
    assert len(entry["materials"]) == sections
    for i in range(sections):
        number, length = struct.unpack_from("<ii", raw, pos)
        assert number == i
        pos += 8
        key = raw[pos:pos + length].decode()
        assert entry["materials"][i]["default_material"] == key
        pos += length
        first, size = struct.unpack_from("<ii", raw, pos)
        assert first == len(materials) and size % 3 == 0
        materials.extend([key] * size)
        pos += 8
    assert pos == len(raw) and len(materials) == count
    return np.concatenate(attrs, axis=1), indices, materials


def effect(pack):
    return json.loads(pack.read(next(n for n in pack.namelist() if "/effects/" in n)))


def compare(original, batched):
    def report(path):
        return json.loads(path.with_suffix(".lumenfx-report.json").read_text(encoding="utf8"))
    old, new = report(original), report(batched)
    assert new["batch_fragments"] and new["emitters"] == len(old["frames"]) == len(new["frames"])
    total = 0
    with ZipFile(original) as initial, ZipFile(batched) as output:
        a, b = effect(initial), effect(output)
        assert a["materials"] == b["materials"]
        previous = {e["name"]: e for e in a["emitters"]}
        assert len(previous) == old["emitters"]
        for f0, f1, merged in zip(old["frames"], new["frames"], b["emitters"], strict=True):
            assert f0["frame"] == f1["frame"]
            attrs, indices, materials = decode(output, merged)
            v = k = 0
            for raw, item in zip(f0["objects"], f1["objects"], strict=True):
                assert item["surface"] == merged["name"]
                assert raw["fragment"] == item["fragment"] and raw["transform"] == item["transform"]
                single = previous.pop(raw["surface"])
                for key in ("delay", "duration", "lifetime", "bursts", "loop", "local_space"):
                    assert single[key] == merged[key]
                data, faces, slots = decode(initial, single)
                assert item["batch"] == dict(first_corner=v, corners=len(data), first_index=k, indices=len(faces))
                np.testing.assert_array_equal(attrs[v:v+len(data)], data)
                np.testing.assert_array_equal(indices[k:k+len(faces)] - v, faces)
                assert slots == materials[k:k+len(faces)]
                v += len(data)
                k += len(faces)
            assert v == len(attrs) and k == len(indices)
            total += k // 3
        assert not previous
    print("PASS", old["emitters"], "to", new["emitters"], "emitters,", total, "ordered triangles",
          old["bytes"], "to", new["bytes"], "raw bytes")


def run(work):
    scene = bpy.context.scene
    scene.frame_set(13, subframe=.25)
    bpy.context.object.scale = (-1, .5, .75)
    assert bpy.ops.object.lumenfx_fracture(method="GRID", grid=(3, 2, 2), frames=36,
                                          seed=17, impulse=4) == {"FINISHED"}
    selected = list(bpy.context.selected_objects)
    assert len(selected) == 12
    scene.frame_set(15, subframe=.375)
    def export(name, step, grouped, **options):
        dest = work / (name + ".zip")
        assert bpy.ops.export_scene.lumenfx(filepath=str(dest), effect_id="qa:batch", animation=True,
                                            batch_fragments=grouped, step=step, **options) == {"FINISHED"}
        assert scene.frame_current == 15 and scene.frame_subframe == .375
        return dest

    compare(export("single", 5, False, attributes=True), export("batch", 5, True, attributes=True))
    with ZipFile(export("dense", 1, True)) as dense:
        assert len(effect(dense)["emitters"]) == 36
    def reject(text, **options):
        try:
            export("invalid", 1, True, **options)
        except RuntimeError as error:
            assert text in str(error), error
        else:
            raise AssertionError("Invalid batch accepted")
        assert scene.frame_current == 15 and scene.frame_subframe == .375
    reject("distance fields off", distance_field=True)
    reject("animated fragment meshes", mode="Triangle")
    selected[-1].data.uv_layers.new(name="extra")
    reject("UV layouts differ")


if __name__ == "__main__":
    assert bpy.app.background and not bpy.data.filepath
    addon.register()
    try:
        run(Path(sys.argv[-1]))
        print("LumenFX frame batching PASS")
    finally:
        addon.unregister()
