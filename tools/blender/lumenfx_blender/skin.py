# SPDX-License-Identifier: GPL-3.0-or-later
"""Linear armatures as one LFSK bind mesh and a bounded world-pose clip."""
import hashlib
import struct

import numpy as np

from . import geometry, lfmesh, shapes


def palette(matrices):
    # Blender rows -> LFSK column-major, with one 4x4 matrix per compact joint.
    values = np.array([np.asarray(m).T for m in matrices], dtype="<f4")
    if not np.all(np.abs(values) <= 1e15):
        raise ValueError("Non-finite or out-of-range armature transform")
    return values.tobytes()


def weights(obj, streams, groups):
    if not np.all(np.abs(streams["positions"]) <= 1e15):
        raise ValueError("Bind mesh lies outside the LFSK coordinate range")
    block = np.zeros((len(streams["corners"]), 8), dtype="<f4")
    block[:, :3] = streams["positions"]
    block[:, 4:7] = streams["normals"]
    counts = block.view("<u4")
    pairs = bytearray()
    for row, vertex in enumerate(streams["corners"]):
        influences = ([(0, 1.)] if groups is None else
                      [(groups[g.group], g.weight) for g in obj.data.vertices[int(vertex)].groups
                       if g.group in groups and g.weight > 0])
        total = sum(weight for _, weight in influences)
        if not 1 <= len(influences) <= 64 or not 1e-4 < total < np.inf:
            raise ValueError(f"Vertex {vertex} needs 1–64 valid bone weights. Use Mesh particles for rigid regions")
        if len(pairs) // 8 + len(influences) > 8_000_000:
            raise ValueError("More than 8 million split vertex influences")
        counts[row, 3], counts[row, 7] = len(pairs) // 8, len(influences)
        for joint, weight in influences:
            pairs.extend(struct.pack("<If", joint, weight / total))
    return block.tobytes(), pairs


def collect(context, selected, output, frames, options, base, fps):
    meshes = [o for o in selected if o.type == "MESH"]
    if len(meshes) != 1:
        raise ValueError("Select a single mesh with an Armature modifier or relative shape keys")
    obj = meshes[0]
    modifiers = [m for m in obj.modifiers if m.show_viewport]
    keys = obj.data.shape_keys
    morph = keys is not None and len(keys.key_blocks) > 1
    rigid = not modifiers and morph
    if not rigid and (len(modifiers) != 1 or modifiers[0].type != "ARMATURE" or not modifiers[0].object):
        raise ValueError("Use a single enabled Armature modifier or bake with Mesh particles")
    mod = None if rigid else modifiers[0]
    rig = obj if rigid else mod.object
    if selected - {obj, rig} or not rigid and rig.type != "ARMATURE":
        raise ValueError("Select only the mesh and optionally its armature")
    if not rigid and (not mod.use_vertex_groups or mod.vertex_group or mod.use_bone_envelopes or mod.use_multi_modifier
                      or mod.use_deform_preserve_volume or rig.data.pose_position != "POSE"):
        raise ValueError("Only linear vertex-group skinning is supported. Use Mesh particles for other deformers")
    if options.distance_field or options.bake_color != "OFF":
        raise ValueError("SDF and Cycles baking require Mesh particles output")
    joints = [] if rigid else [bone for bone in rig.data.bones if bone.use_deform and bone.name in obj.vertex_groups]
    if any(bone.bbone_segments > 1 for bone in joints):
        raise ValueError("Use Mesh particles for segmented B-Bones")
    names = [obj.name] if rigid else [bone.name for bone in joints]
    groups = None if rigid else {obj.vertex_groups[name].index: idx for idx, name in enumerate(names)}
    if not 1 <= len(names) <= 65536 or not 1 <= len(obj.data.loops) <= 500_000:
        raise ValueError("LFSK requires 1–65536 joints and 1–500000 mesh corners")
    if len(frames) * len(names) * 64 > min(64, output.budget) * 1024 ** 2:
        raise ValueError("Pose clip exceeds budget. Increase the frame step")
    scene = context.scene
    poses = []
    streams = {}
    clip_shapes = None
    span = scene.frame_end - frames[0] + 1
    duration = span / fps if options.animation else options.duration
    # LFM2 uses evenly spaced samples. Preserve exact loop length when the
    # requested step does not divide the selected range.
    step = duration / len(frames) if morph else options.step / fps
    for index, frame in enumerate(frames):
        if options.animation:
            if morph:
                offset, remainder = divmod(index * span, len(frames))
                frame = frames[0] + offset + remainder / len(frames)
                scene.frame_set(frames[0] + offset, subframe=remainder / len(frames))
            else:
                scene.frame_set(frame)
        graph = context.evaluated_depsgraph_get()
        evaluated = rig.evaluated_get(graph)
        source = obj.evaluated_get(graph)
        active = [modifier for modifier in source.modifiers if modifier.show_viewport]
        if (bool(active) if rigid else
                (len(active) != 1 or active[0].name != mod.name or active[0].use_deform_preserve_volume
                 or not active[0].use_vertex_groups or active[0].use_bone_envelopes or active[0].vertex_group)):
            raise ValueError(f"Animated deformer settings at frame {frame}. Bake with Mesh particles")
        world = source.matrix_world
        relative = np.array(evaluated.matrix_world.inverted() @ world)
        root = base @ evaluated.matrix_world
        if not poses:
            bind_relative = relative
            slots = {p.material_index: f"slot_{p.material_index}" for p in obj.data.polygons}
            channels = geometry.surface_channels(obj.data, base @ world, slots, skin=streams)
            mesh, sections = lfmesh.encode(*channels), [name for name, _ in channels[-1]]
            if morph:
                clip_shapes = shapes.Shapes(obj, base @ world, slots, channels, output.budget)
            del channels
            a, b, c = (streams["positions"].astype("<f4")[streams["indices"][:, k]] for k in range(3))
            if np.any(np.all(np.cross(b - a, c - a) == 0, axis=1)):
                raise ValueError("Remove degenerate bind triangles before exporting a GPU particle source")
            inverse = palette([root.inverted()]) if rigid else palette((root @ bone.matrix_local).inverted() for bone in joints)
            vertices, pairs = weights(obj, streams, groups)
        elif not np.allclose(bind_relative, relative, atol=1e-5, rtol=1e-5):
            raise ValueError(f"Animated mesh-to-rig offset at frame {frame}. Bake with Mesh particles")
        poses.append(palette([root]) if rigid else palette(root @ evaluated.pose.bones[name].matrix for name in names))
        if clip_shapes:
            clip_shapes.sample(obj, graph)
        output.report["frames"].append(dict(frame=frame, time=(frame - frames[0]) / fps))

    indices = streams["indices"].astype("<u4")
    header = struct.pack("<4s5I", b"LFSK", 1, len(streams["corners"]), len(names), len(pairs) // 8, indices.size)
    asset = b"".join((header, np.arange(len(names), dtype="<u4").tobytes(), inverse,
                      poses[0], vertices, pairs, indices.tobytes()))
    clip = struct.pack("<4sIIdd32s32s", b"LFP1", len(poses), len(names), step, duration,
                       hashlib.sha256(asset).digest(), hashlib.sha256(mesh).digest()) + b"".join(poses)
    if indices.size // 3 > 16384:
        output.report["unsupported"].append("Skin is valid for the GPU but exceeds the 16384 triangle particle budget")
    root_path = f"assets/{output.namespace}/lumenfx"
    output.add(f"{root_path}/skins/{output.path}.lfskin", asset)
    output.add(f"{root_path}/skins/{output.path}.lfpose", clip)
    output.add(f"{root_path}/meshes/{output.path}.lfmesh", mesh)
    output.report["skin"] = dict(joint_count=len(names), joints=names, sections=sections,
                                 triangles=indices.size // 3, vertices=len(streams["corners"]),
                                 influences=len(pairs) // 8, duration=duration, step_seconds=step,
                                 sample_mode="hold", clip_format="LFP1")
    if clip_shapes:
        payload = clip_shapes.encode(asset, duration)
        output.add(f"{root_path}/skins/{output.path}.lfmorph", payload)
        output.report["skin"]["morph"] = dict(format="LFM2", keys=clip_shapes.names, rigid_node=rigid,
                                               bytes=len(payload), frames=len(poses), normal_mode="split_deltas")
    return output.finish()
