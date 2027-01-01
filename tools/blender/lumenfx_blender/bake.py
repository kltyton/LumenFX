# SPDX-License-Identifier: GPL-3.0-or-later
"""Compile Principled Base Color and Alpha into unlit image textures with Blender Cycles."""
from contextlib import ExitStack

import bpy
import numpy as np

from .material import SurfaceBake, encode_png, linked


def patch_slot(material, resolution, cleanup):
    tree = material.node_tree
    output = next((node for node in tree.nodes if node.type == "OUTPUT_MATERIAL"
                   and node.is_active_output and node.target in {"ALL", "CYCLES"}), None) if tree else None
    shader = linked(output.inputs["Surface"]) if output else None
    if not shader or shader.type != "BSDF_PRINCIPLED":
        raise ValueError(f"{material.name}: baking needs a Principled BSDF connected to the Cycles output")
    image = bpy.data.images.new("LumenFX Bake", resolution, resolution, alpha=True, float_buffer=True)
    cleanup.callback(bpy.data.images.remove, image)
    image.alpha_mode = "STRAIGHT"
    image.colorspace_settings.name = "Non-Color"
    target = tree.nodes.new("ShaderNodeTexImage")
    target.image = image
    emit = tree.nodes.new("ShaderNodeEmission")
    tree.links.new(emit.outputs[0], output.inputs["Surface"])
    for node in tree.nodes:
        node.select = node == target
    tree.nodes.active = target
    return tree, shader, emit.inputs["Color"], image


def bake_pass(slots, socket, resolution, uv):
    for tree, shader, color, image in slots:
        for link in list(color.links):
            tree.links.remove(link)
        source = shader.inputs[socket]
        if source.is_linked:
            tree.links.new(source.links[0].from_socket, color)
        else:
            value = source.default_value
            color.default_value = (value, value, value, 1) if source.type == "VALUE" else value
    return render_pass(slots, resolution, uv, "EMIT")


def render_pass(slots, resolution, uv, kind):
    status = bpy.ops.object.bake(type=kind, target="IMAGE_TEXTURES", save_mode="INTERNAL",
                                 margin=min(16, resolution // 16), margin_type="EXTEND",
                                 normal_space="TANGENT", normal_g="NEG_Y", use_clear=True, uv_layer=uv)
    if status != {"FINISHED"}:
        raise ValueError(f"Cycles cancelled the {kind} pass")
    result = []
    for _, _, _, image in slots:
        rgba = np.empty((resolution, resolution, 4), dtype=np.float32)
        image.pixels.foreach_get(rgba.ravel())
        result.append(rgba)
    return result


def surface_maps(slots, resolution, uv, bases):
    packed = [np.empty((resolution, resolution, 4), dtype=np.float32) for _ in slots]
    for channel, name in enumerate(("Roughness", "Metallic", "Coat Weight", "Transmission Weight")):
        linked_values = any(shader.inputs[name].is_linked for _, shader, _, _ in slots)
        results = bake_pass(slots, name, resolution, uv) if linked_values else None
        for i, (_, shader, _, _) in enumerate(slots):
            socket = shader.inputs[name]
            packed[i][..., channel] = results[i][..., 0] if socket.is_linked else socket.default_value
        del results
    parameters = [encode_png(pixels, srgb=False) for pixels in packed]
    del packed
    radiance = bake_pass(slots, "Emission Color", resolution, uv)
    power = bake_pass(slots, "Emission Strength", resolution, uv)
    emission = []
    for i, (tree, shader, _, _) in enumerate(slots):
        rgba = radiance[i]
        rgba[..., :3] *= power[i][..., :1]
        gain = float(np.max(rgba[..., :3]))
        if not np.isfinite(gain) or gain > 65504:
            raise ValueError("Emission radiance exceeds finite RGBA16F range")
        if gain > 0:
            rgba[..., :3] /= gain
        rgba[..., 3] = 1
        emission.append((encode_png(rgba, srgb=False), max(gain, 0)))
        output = next(node for node in tree.nodes if node.type == "OUTPUT_MATERIAL"
                      and node.is_active_output and node.target in {"ALL", "CYCLES"})
        tree.links.new(shader.outputs[0], output.inputs["Surface"])
    del radiance, power
    # Exported LFMesh flips the V coordinate. Flip tangent-space green with it.
    normals = render_pass(slots, resolution, uv, "NORMAL")
    return {i: SurfaceBake(bases[i], parameters[i], encode_png(normal, srgb=False), *emission[i])
            for i, normal in enumerate(normals)}


def bake_object(context, source, resolution, channels):
    with ExitStack() as cleanup:
        graph = context.evaluated_depsgraph_get()
        obj = source.evaluated_get(graph)
        world = obj.matrix_world.copy()
        mesh = bpy.data.meshes.new_from_object(obj, preserve_all_data_layers=True, depsgraph=graph)
        cleanup.callback(bpy.data.meshes.remove, mesh)
        uv = next((layer.name for layer in mesh.uv_layers if layer.active_render), None)
        if not uv or not mesh.polygons:
            raise ValueError("Expected a mesh with a non-overlapping render UV map")
        if not mesh.materials or any(not m for m in mesh.materials):
            raise ValueError("Assign a Principled material to each slot before baking")
        if len(mesh.materials) * resolution ** 2 > (2048 if channels else 4096) ** 2:
            raise ValueError("Bake exceeds the pixel budget. Reduce material slots or the texture size")
        scene = bpy.data.scenes.new("LumenFX Bake")
        cleanup.callback(bpy.data.scenes.remove, scene)
        scene.render.engine = "CYCLES"
        scene.cycles.samples = 1
        scene.cycles.use_denoising = False
        scene.frame_set(context.scene.frame_current, subframe=context.scene.frame_subframe)
        target = bpy.data.objects.new("LumenFX Bake", mesh)
        cleanup.callback(bpy.data.objects.remove, target, do_unlink=True)
        scene.collection.objects.link(target)
        target.matrix_world = world
        for name in source.keys():
            if isinstance(source[name], (int, float, str)):
                target[name] = source[name]
        slots = []
        for index in range(len(mesh.materials)):
            base = source.material_slots[index].material if index < len(source.material_slots) else None
            copy = (base or mesh.materials[index]).copy()
            cleanup.callback(bpy.data.materials.remove, copy, do_unlink=True)
            mesh.materials[index] = copy
            slots.append(patch_slot(copy, resolution, cleanup))
        view = scene.view_layers[0]
        view.objects.active = target
        target.select_set(True, view_layer=view)
        with context.temp_override(scene=scene, view_layer=view, active_object=target, object=target,
                                   selected_objects=[target], selected_editable_objects=[target]):
            view.update()
            colors = bake_pass(slots, "Base Color", resolution, uv)
            has_opacity = any(shader.inputs["Alpha"].is_linked for _, shader, _, _ in slots)
            alpha = bake_pass(slots, "Alpha", resolution, uv) if has_opacity else None
            result = {}
            for index, (_, shader, _, _) in enumerate(slots):
                color = colors[index]
                opacity = shader.inputs["Alpha"]
                color[..., 3] = alpha[index][..., 0] if opacity.is_linked else opacity.default_value
                result[index] = encode_png(color)
            del color, colors, alpha
            return surface_maps(slots, resolution, uv, result) if channels else result


def selection(context, objects, resolution, channels=False):
    if not bpy.app.build_options.cycles:
        raise ValueError("This Blender build does not include Cycles")
    result = {}
    for obj in objects:
        if obj.get("lumenfx_guide"):
            continue
        if obj.type != "MESH" or obj.is_instancer or obj.particle_systems:
            raise ValueError("For Cycles baking select only mesh objects. Realize instances first")
        try:
            images = bake_object(context, obj, resolution, channels)
        except (ValueError, RuntimeError) as exc:
            raise ValueError(f"{obj.name} at frame {context.scene.frame_current}: {exc}") from exc
        for index, png in images.items():
            result[(obj.as_pointer(), index)] = png
    return result
