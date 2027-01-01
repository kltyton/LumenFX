# SPDX-License-Identifier: GPL-3.0-or-later
"""Editable, local fragment keys. No changes to the user's rigid body world."""
from contextlib import ExitStack
import math

import bpy
from bpy.props import BoolProperty, EnumProperty, FloatProperty, IntProperty, IntVectorProperty, StringProperty
from mathutils import Matrix

from .fracture import cut
from .partition import Partition
from .rigid import simulate


def key_object(obj, frames, index, start, units, cleanup):
    previous = None
    for offset, sample in enumerate(frames):
        location, rotation = sample[index]
        if previous and rotation.dot(previous) < 0:
            rotation = -rotation
        obj.location = location / units
        obj.rotation_quaternion = rotation
        obj.keyframe_insert(data_path="location", frame=start + offset)
        if previous is None:
            cleanup.callback(bpy.data.actions.remove, obj.animation_data.action, do_unlink=True)
        obj.keyframe_insert(data_path="rotation_quaternion", frame=start + offset)
        previous = rotation
    action = obj.animation_data.action
    for layer in action.layers:
        for strip in layer.strips:
            for channelbag in strip.channelbags:
                for curve in channelbag.fcurves:
                    for point in curve.keyframe_points:
                        point.interpolation = "LINEAR"


def build(context, options):
    scene = context.scene
    source = context.active_object
    start = scene.frame_current
    units = scene.unit_settings.scale_length
    if not math.isfinite(units) or units <= 0:
        raise ValueError("Expected a positive scene unit scale")
    if start + options.frames - 1 > 1048574:
        raise ValueError("Move the playhead earlier before baking the clip")
    with ExitStack() as cleanup:
        if options.interior:
            interior = bpy.data.materials.get(options.interior)
            if interior is None:
                raise ValueError(f"Interior material not found: {options.interior}")
        else:
            interior = bpy.data.materials.new("LumenFX Cut")
            cleanup.callback(bpy.data.materials.remove, interior, do_unlink=True)
            interior.diffuse_color = (.23, .18, .14, 1)
            interior.roughness = .8
            shader = next(node for node in interior.node_tree.nodes if node.type == "BSDF_PRINCIPLED")
            shader.inputs["Base Color"].default_value = interior.diffuse_color
            shader.inputs["Roughness"].default_value = interior.roughness
        divisions = ((options.regions, 1, 1) if options.method == "IMPACT" and options.irregular
                     else tuple(options.grid))
        plan = Partition(options.method, divisions, options.levels,
                         scene.cursor.location * units, options.impact_radius, options.irregular,
                         options.exact and options.method in {"VORONOI", "GRID", "IMPACT"})
        pieces, center, bottom = cut(context, source, interior, options.count, options.seed, cleanup, plan)

        def impact_motion(piece, _center):
            delta = piece.center - plan.impact
            outward = delta.normalized()
            # A radial-only impulse wedges thin shards into the untouched
            # neighbours. Bias motion toward the far side of the struck solid.
            through = (center - plan.impact).normalized()
            direction = (through * .8 + outward * .2).normalized()
            velocity = direction * (options.impulse / (1 + delta.length / plan.reach))
            spin = outward.cross((piece.center - center).normalized()) * options.impulse
            return velocity, spin

        frames = simulate(context, pieces, center, bottom, options,
                          impact_motion if plan.mode == "IMPACT" else None)
        if options.reassemble:
            frames.reverse()
        collection = bpy.data.collections.new(f"LumenFX · {source.name}")
        cleanup.callback(bpy.data.collections.remove, collection, do_unlink=True)
        outputs = []
        for index, fragment in enumerate(pieces):
            mesh = fragment.mesh
            mesh.transform(Matrix.Scale(1 / units, 4))
            item = bpy.data.objects.new(mesh.name, mesh)
            cleanup.callback(bpy.data.objects.remove, item, do_unlink=True)
            collection.objects.link(item)
            item.rotation_mode = "QUATERNION"
            item["lumenfx_fragment"] = index
            item["lumenfx_partition"] = plan.mode
            item["lumenfx_path"] = "/".join(map(str, fragment.path))
            item["lumenfx_fixed"] = fragment.fixed
            item["lumenfx_source_slot"] = fragment.source_slot
            item["lumenfx_volume_m3"] = fragment.volume
            item["lumenfx_mass_kg"] = max(.001, fragment.volume * options.density)
            item["lumenfx_inertia"] = [float(x * item["lumenfx_mass_kg"]) for x in fragment.inertia]
            item["lumenfx_clip_start"] = start
            item["lumenfx_clip_end"] = start + len(frames) - 1
            key_object(item, frames, index, start, units, cleanup)
            outputs.append(item)
        scene.collection.children.link(collection)
        context.view_layer.update()
        for obj in context.selected_objects:
            obj.select_set(False)
        for item in outputs:
            item.select_set(True)
        context.view_layer.objects.active = outputs[0]
        if options.hide_source:
            source.hide_set(True)
        # The new, keyframed collection is deliberately retained for editing.
        cleanup.pop_all()
    return outputs


class LUMENFX_OT_fracture(bpy.types.Operator):
    bl_idname = "object.lumenfx_fracture"
    bl_label = "LumenFX Fracture and Bake"
    bl_description = "Clip a closed solid, simulate fragments offline and create editable transform keys"
    bl_options = {"REGISTER", "UNDO"}

    method: EnumProperty(name="Partition", items=[
        ("VORONOI", "Voronoi", "Partition the entire solid by seeded Voronoi sites"),
        ("GRID", "Grid", "Clip a regular world-axis grid to the solid"),
        ("PARTS", "Loose parts", "Use each connected closed convex shell as one piece"),
        ("MATERIAL", "Material sectors", "Split mixed shells by connected planar material patches"),
        ("IMPACT", "3D cursor impact", "Fracture only cells touching the sphere at the 3D cursor"),
    ], default="VORONOI")
    exact: BoolProperty(name="Exact solid intersections", default=False,
                        description="Use Blender Boolean for closed concave meshes. Each island becomes a fragment")
    grid: IntVectorProperty(name="Grid XYZ", size=3, min=1, max=64, default=(3, 1, 3))
    impact_radius: FloatProperty(name="Impact radius (m)", min=.0001, max=1000, default=.25)
    irregular: BoolProperty(name="Irregular hit boundary", default=False,
                            description="Use Voronoi regions instead of rectangular grid cells")
    regions: IntProperty(name="Initial regions", min=2, max=64, default=12)
    levels: IntProperty(name="Cut levels", min=1, max=3, default=1,
                        description="Each extra level cuts each moving piece into two Voronoi children")
    bond: FloatProperty(name="Sibling break impulse", min=0, max=1000000, default=0,
                        description="Bullet fixed bonds between children, zero leaves children independent")
    reassemble: BoolProperty(name="Reverse clip for reassembly", default=False)
    count: IntProperty(name="Fragments", min=2, max=64, default=6)
    seed: IntProperty(name="Seed", min=0, default=42)
    frames: IntProperty(name="Frames from playhead", min=4, max=240, default=36)
    impulse: FloatProperty(name="Radial burst", min=0, max=20, default=2.5,
                           description="Relative strength of a one-frame radial field below the centre")
    density: FloatProperty(name="Density (kg/m³)", min=.01, max=20000, default=600)
    bounce: FloatProperty(name="Restitution", min=0, max=1, default=.3)
    fall: FloatProperty(name="Floor gap (m)", min=0, max=100, default=.35)
    interior: StringProperty(name="Cut material", description="Optional material. Leave empty to create a neutral cut")
    hide_source: BoolProperty(name="Hide source in viewport", default=False)

    @classmethod
    def poll(cls, context):
        return (context.mode == "OBJECT" and context.object is not None and
                context.object.type == "MESH" and context.object.select_get())

    def draw(self, context):
        self.layout.prop(self, "method")
        if self.method in {"GRID", "VORONOI", "IMPACT"}:
            self.layout.prop(self, "exact")
            if self.exact:
                self.layout.label(text="Bullet uses a convex hull per piece", icon="INFO")
        if self.method == "IMPACT":
            self.layout.prop(self, "irregular")
            self.layout.prop(self, "impact_radius")
        if self.method in {"GRID", "IMPACT"}:
            self.layout.prop(self, "regions" if self.method == "IMPACT" and self.irregular else "grid")
        if self.method in {"VORONOI", "IMPACT"}:
            self.layout.prop(self, "count", text="Per hit cell" if self.method == "IMPACT" else "Fragments")
        self.layout.prop(self, "levels")
        if self.levels > 1:
            self.layout.prop(self, "bond")
        for prop in ("seed", "frames", "impulse", "density", "bounce", "fall", "reassemble"):
            self.layout.prop(self, prop)
        self.layout.prop_search(self, "interior", bpy.data, "materials")
        self.layout.prop(self, "hide_source")
        estimate = (math.prod(self.grid) if self.method == "GRID" else self.count) * 2 ** (self.levels - 1)
        if self.method in {"GRID", "VORONOI"} and estimate > 64:
            self.layout.label(text="Reduce to 64 fragments or less", icon="ERROR")
        elif self.method in {"GRID", "VORONOI"} and self.frames * estimate > 256:
            step = math.ceil(self.frames / (256 // estimate))
            self.layout.label(text=f"Export with a frame step of at least {step}", icon="INFO")

    def invoke(self, context, event):
        return context.window_manager.invoke_props_dialog(self)

    def execute(self, context):
        try:
            outputs = build(context, self)
        except (ValueError, TypeError, RuntimeError, ArithmeticError) as error:
            self.report({"ERROR"}, str(error))
            return {"CANCELLED"}
        self.report({"INFO"}, f"Baked {len(outputs)} fragments × {self.frames} frames. Export with animation enabled")
        return {"FINISHED"}
