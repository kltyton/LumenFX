# SPDX-License-Identifier: GPL-3.0-or-later
"""Offline ribbons/tubes via Blender's native evaluated curves, including GN and hair."""
from contextlib import ExitStack

import bpy
import numpy as np

from . import geometry


def conversion(options):
    tree = bpy.data.node_groups.new("LumenFX curve bake", "GeometryNodeTree")
    try:
        for io in ("INPUT", "OUTPUT"):
            tree.interface.new_socket(name="Geometry", in_out=io, socket_type="NodeSocketGeometry")
        entry = tree.nodes.new("NodeGroupInput")
        output = tree.nodes.new("NodeGroupOutput")
        resample = tree.nodes.new("GeometryNodeResampleCurve")
        resample.inputs["Mode"].default_value = "Count"
        resample.inputs["Count"].default_value = options.curve_samples
        profile = tree.nodes.new("GeometryNodeCurveToMesh")
        if options.curve_profile == "RIBBON":
            shape = tree.nodes.new("GeometryNodeCurvePrimitiveLine")
            shape.mode = "POINTS"
            shape.inputs["Start"].default_value = (-options.curve_width / 2, 0, 0)
            shape.inputs["End"].default_value = (options.curve_width / 2, 0, 0)
        else:
            shape = tree.nodes.new("GeometryNodeCurvePrimitiveCircle")
            shape.mode = "RADIUS"
            shape.inputs["Resolution"].default_value = options.curve_sides
            shape.inputs["Radius"].default_value = options.curve_width / 2
            profile.inputs["Fill Caps"].default_value = True
        tree.links.new(entry.outputs[0], resample.inputs["Curve"])
        tree.links.new(resample.outputs["Curve"], profile.inputs["Curve"])
        tree.links.new(shape.outputs[0], profile.inputs["Profile Curve"])
        if options.curve_use_radius:
            radius = tree.nodes.new("GeometryNodeInputRadius")
            tree.links.new(radius.outputs[0], profile.inputs["Scale"])
        tree.links.new(profile.outputs["Mesh"], output.inputs[0])
        return tree
    except Exception:
        bpy.data.node_groups.remove(tree)
        raise


def bake(context, scene, tree, source, transform, options, output, delay, duration, record):
    # Keep the GeometrySet alive until the curves are copied. A bare RNA view
    # becomes invalid when Blender releases the underlying evaluated GeometrySet.
    geom = source.evaluated_geometry()
    curves = geom.curves
    if not curves or not len(curves.curves):
        raise ValueError("No evaluated curve component. Remove the bevel or choose Mesh particles")
    strands = len(curves.curves)
    sides = options.curve_sides if options.curve_profile == "TUBE" else 1
    corner_bound = (options.curve_samples * 4 + 2) * strands * sides
    if corner_bound > min(500000, output.budget * 1024 ** 2 // 76):
        raise ValueError(f"{strands} strands exceed corner budget. Reduce samples, sides or strand count")
    if ((geom.mesh and len(geom.mesh.vertices)) or (geom.pointcloud and len(geom.pointcloud.points))
            or geom.volume or geom.instance_references()):
        output.report["unsupported"].append(f"{source.name}: export non-curve components separately")
    with ExitStack() as cleanup:
        data = curves.copy()
        cleanup.callback(bpy.data.hair_curves.remove, data)
        obj = bpy.data.objects.new("LumenFX profile", data)
        cleanup.callback(bpy.data.objects.remove, obj, do_unlink=True)
        scene.collection.objects.link(obj)
        obj.modifiers.new("LumenFX curve conversion", "NODES").node_group = tree
        with context.temp_override(scene=scene, view_layer=scene.view_layers[0]):
            context.view_layer.update()
            graph = context.evaluated_depsgraph_get()
            result = obj.evaluated_get(graph).evaluated_geometry()
            mesh = result.mesh
            if not mesh or not mesh.polygons:
                raise ValueError("Empty resampled surface. Check curve length and radius")
            if len(mesh.loops) > 500000:
                raise ValueError("Curve conversion exceeds 500000 corners")
            slots = {}
            for i in np.unique(geometry.read(mesh.polygons, "material_index", 1, np.int32)):
                slot = int(i)
                mat = mesh.materials[slot] if slot < len(mesh.materials) else None
                if mat and mat.node_tree and any(n.type == "TEX_IMAGE" for n in mat.node_tree.nodes) and not mesh.uv_layers:
                    output.report["unsupported"].append(f"{record['name']}: {mat.name} requires authored UVs. "
                                                         "Use Curve to Mesh and unwrap before exporting Mesh particles")
                slots[slot] = output.bind(mat, None)
            if options.attributes:
                record["source"] = geometry.gather_attributes(mesh, obj)
            payload, names = geometry.surface(mesh, transform, slots, record.get("source"))
            record.update(strands=strands, triangles=len(mesh.loop_triangles),
                          surface=output.emit(payload, names, delay, duration, "MESH", 0))


def collect(context, selected, output, frames, options, base, fps):
    sources = sorted((o for o in selected if not o.get("lumenfx_guide")), key=lambda o: o.name)
    if not sources or len(frames) * len(sources) > 256:
        raise ValueError("Choose 1–256 curve objects × samples per clip")
    if options.bake_color != "OFF" or options.distance_field:
        raise ValueError("For texture or distance baking, first convert to a mesh and supply UVs or close the surface")
    output.report["curve_bake"] = dict(profile=options.curve_profile, samples=options.curve_samples,
        width=options.curve_width, use_radius=options.curve_use_radius,
        sides=options.curve_sides if options.curve_profile == "TUBE" else 1)
    scene = context.scene
    with ExitStack() as cleanup:
        temporary = bpy.data.scenes.new("LumenFX strand bake")
        cleanup.callback(bpy.data.scenes.remove, temporary)
        tree = conversion(options)
        cleanup.callback(bpy.data.node_groups.remove, tree)
        for frame in frames:
            if options.animation:
                scene.frame_set(frame)
            delay = (frame - frames[0]) / fps
            duration = min(options.step, scene.frame_end - frame + 1) / fps if options.animation else options.duration
            sample = dict(frame=frame, seconds=delay, objects=[])
            for source in sources:
                # Temporary materials can be released and their pointers reused between sources.
                output.frame_materials.clear()
                ev = source.evaluated_get(context.evaluated_depsgraph_get())
                transform = base @ ev.matrix_world
                record = dict(name=source.name, type=source.type, simulation="B",
                              transform=[list(row) for row in transform])
                try:
                    bake(context, temporary, tree, ev, transform, options, output, delay, duration, record)
                except (RuntimeError, ValueError, TypeError) as exc:
                    raise ValueError(f"{source.name} at frame {frame}: {exc}") from exc
                sample["objects"].append(record)
            output.report["frames"].append(sample)
    return output.finish()
