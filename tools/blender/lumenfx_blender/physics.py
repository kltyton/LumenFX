# SPDX-License-Identifier: GPL-3.0-or-later
"""Sample Blender fields and stable-topology colliders for ParticleFields and SweptMesh."""
import math
import struct

import numpy as np
from mathutils import Vector

from . import geometry


# Stable wire identifiers, independent of enum order in the consuming host.
KINDS = {"WIND": 1, "FORCE": 2, "VORTEX": 3, "DRAG": 4, "MAGNET": 5}
SHAPES = {"SPHERE": 1, "TUBE": 2, "CONE": 3}


def field_sample(obj, transform, default_radius, scale):
    field = obj.field
    if field.type not in KINDS or field.falloff_type not in SHAPES:
        raise ValueError(f"{obj.name}: unsupported physics field {field.type} / {field.falloff_type}")
    axis = transform.to_3x3() @ Vector((0, 0, 1))
    if not math.isfinite(axis.length) or axis.length < 1e-8:
        raise ValueError(f"{obj.name}: invalid field axis")
    axis.normalize()
    extent = field.distance_max * scale if field.use_max_distance else default_radius
    radius = field.radial_max * scale if field.falloff_type != "SPHERE" and field.use_radial_max else extent
    strength = field.linear_drag if field.type == "DRAG" else field.strength
    if not field.apply_to_location:
        strength = 0
    center = transform.translation
    if not (center.length <= 1e8 and .001 <= radius <= 4096 and .001 <= extent <= 4096
            and abs(strength) <= 4096 and 0 <= field.falloff_power <= 16):
        raise ValueError(f"{obj.name}: field position, radius, strength or falloff exceeds ParticleFields limits")
    tag = (KINDS[field.type], SHAPES[field.falloff_type])
    return tag, struct.pack("<10f", *center, *axis, radius, extent, strength, field.falloff_power)


def collider_sample(graph, obj, transform, reference):
    mesh = obj.to_mesh(depsgraph=graph)
    if mesh is None:
        raise ValueError(f"{obj.name}: no collision surface")
    try:
        count = len(mesh.vertices)
        triangles = len(mesh.loops) - 2 * len(mesh.polygons)
        if not 3 <= count <= 6144 or not 1 <= triangles <= 2048:
            raise ValueError(f"{obj.name}: collider needs 1–2048 triangles, up to 6144 vertices")
        sign = np.sign(transform.to_3x3().determinant())
        if not sign:
            raise ValueError(f"{obj.name}: singular collision transform")
        # Blender can choose another diagonal when a quad deforms. Freeze triangulation
        # at the bind frame but reject changes in polygon membership or vertex order.
        topology = (count, sign, geometry.read(mesh.loops, "vertex_index", 1, np.int32).tobytes(),
                    geometry.read(mesh.polygons, "loop_total", 1, np.int32).tobytes())
        if reference is not None and topology != reference:
            raise ValueError(f"{obj.name}: changing topology requires a stable collision proxy")
        xyz = geometry.positions(geometry.read(mesh.vertices, "co", 3), transform)
        if not np.isfinite(xyz).all() or np.max(np.abs(xyz)) > 4096:
            raise ValueError(f"{obj.name}: collider outside ±4096 local blocks")
        indices = None
        if reference is None:
            mesh.calc_loop_triangles()
            indices = geometry.read(mesh.loop_triangles, "vertices", 3, np.int32)
            if sign < 0:
                indices = indices[:, ::-1]
        return xyz, indices, topology
    finally:
        obj.to_mesh_clear()


def collect(context, selected, output, frames, options, base, fps):
    names = sorted((o for o in selected if not o.get("lumenfx_guide")), key=lambda o: o.name)
    fields = [o for o in names if o.field and o.field.type != "NONE"]
    meshes = [o for o in names if o.type == "MESH" and o not in fields]
    if not names or len(fields) + len(meshes) != len(names) or any(o.is_instancer for o in names):
        raise ValueError("Select only force fields and realized collision meshes")
    if len(fields) > 32 or len(meshes) > 256:
        raise ValueError("Physics clip exceeds 32 fields or 256 collider objects")
    if options.bake_color != "OFF" or options.distance_field:
        raise ValueError("Physics clips use swept triangles. Disable texture and distance baking")
    scale = output.report["scale"]
    step = options.step / fps if options.animation else options.duration
    duration = (context.scene.frame_end - frames[0] + 1) / fps if options.animation else options.duration
    poses = bytearray()
    references = {}
    tags, indices = [], []
    for sample, frame in enumerate(frames):
        if options.animation:
            context.scene.frame_set(frame)
        graph = context.evaluated_depsgraph_get()
        vertex_count = 0
        for index, source in enumerate(fields):
            obj = source.evaluated_get(graph)
            tag, data = field_sample(obj, base @ obj.matrix_world, options.field_radius, scale)
            if not sample:
                tags.append(tag)
                field = obj.field
                if (field.use_min_distance or field.use_radial_min or field.noise or field.use_absorption
                        or field.z_direction != "BOTH" or field.type == "DRAG" and field.quadratic_drag):
                    output.report["unsupported"].append(f"{source.name}: extra Blender falloff, noise, "
                                                         "one-sided, absorption or quadratic drag terms omitted")
            elif tag != tags[index]:
                raise ValueError(f"{source.name} at frame {frame}: animated field types are unsupported")
            poses.extend(data)
        for source in meshes:
            obj = source.evaluated_get(graph)
            try:
                xyz, faces, topology = collider_sample(graph, obj, base @ obj.matrix_world, references.get(source))
            except ValueError as exc:
                raise ValueError(f"Frame {frame}: {exc}") from exc
            if not sample:
                references[source] = topology
                indices.extend((faces.ravel() + vertex_count).tolist())
            vertex_count += len(xyz)
            if vertex_count > 6144 or len(indices) > 6144:
                raise ValueError("Merged collider exceeds 2048 triangles or 6144 vertices")
            poses.extend(xyz.astype("<f4").tobytes())
        output.report["frames"].append(dict(frame=frame, seconds=sample * step))
    header = struct.pack("<4s4I2d", b"LPC1", len(frames), len(tags), vertex_count, len(indices), step, duration)
    payload = header + bytes(v for tag in tags for v in tag) + np.asarray(indices, dtype="<u4").tobytes() + poses
    path = f"assets/{output.namespace}/lumenfx/physics/{output.path}.lfpc"
    output.add(path, payload)
    output.report["physics"] = dict(resource=path, format="LPC1", step=step, duration=duration,
        fields=[dict(name=o.name, kind=o.field.type, shape=o.field.falloff_type) for o in fields],
        colliders=[o.name for o in meshes], triangles=len(indices) // 3, vertices=vertex_count)
    return output.finish()
