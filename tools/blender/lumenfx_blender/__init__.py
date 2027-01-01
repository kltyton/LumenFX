# SPDX-License-Identifier: GPL-3.0-or-later
"""LumenFX export operators. Kept outside all Minecraft source sets."""
from pathlib import Path

import bpy
import numpy as np
from bpy.props import BoolProperty, EnumProperty, FloatProperty, IntProperty, StringProperty
from bpy_extras.io_utils import ExportHelper

from . import exporter, geometry
from .fracture_operator import LUMENFX_OT_fracture
from .shader_graph import LUMENFX_OT_shader_graph


class LUMENFX_OT_export(bpy.types.Operator, ExportHelper):
    bl_idname = "export_scene.lumenfx"
    bl_label = "Export LumenFX"
    bl_options = {"PRESET"}
    filename_ext = ".zip"

    filter_glob: StringProperty(default="*.zip", options={"HIDDEN"})
    effect_id: StringProperty(name="Effect ID", default="my_mod:effects/surface")
    mode: EnumProperty(name="Output", items=[
        ("MESH", "Mesh particles", "Bake the evaluated surfaces with their material slots"),
        ("CURVES", "Curve profiles", "Bake evaluated splines, hair and Geometry Nodes curves into ribbon or tube meshes"),
        ("SKIN", "GPU armature and shape keys", "Export sampled linear skinning or relative shape keys with a rest surface"),
        ("PHYSICS", "Particle fields and swept colliders", "Bake selected effectors and deforming triangle colliders"),
        ("Triangle", "Surface distribution", "Emit sprites weighted by triangle area"),
        ("Edge", "Edge distribution", "Emit along triangulated edges"),
        ("Vertex", "Vertex distribution", "Sample face corners, including split UVs"),
        ("VOLUME", "Sparse volume asset", "OpenVDB or Mantaflow density and flame for a volume material"),
    ])
    space: EnumProperty(name="Origin", items=[
        ("WORLD", "Scene origin", "Preserve evaluated world transforms"),
        ("ACTIVE", "Active object", "Use its current transform as a fixed local frame"),
    ])
    scale: FloatProperty(name="Blocks per metre", default=1, min=.0001, max=1000)
    field_radius: FloatProperty(name="Unbounded field radius (blocks)", default=8, min=.001, max=4096,
                                description="Physics clip extent for fields without maximum distance")
    duration: FloatProperty(name="Still lifetime (s)", default=5, min=.05, max=3600)
    animation: BoolProperty(name="Bake scene frame range")
    fragment_clip: BoolProperty(name="Use fragment clip when selected", default=True,
                                description="Sample only the generated keys instead of the scene range")
    batch_fragments: BoolProperty(name="Batch fragment meshes by frame", default=False,
                                  description="Share an emitter for all baked fragments of a frame. "
                                              "Requires Mesh particles without distance fields")
    step: IntProperty(name="Sample every N frames", default=1, min=1, max=1024)
    quality: EnumProperty(name="Budget", default="MEDIUM", items=[
        ("LOW", "Low", "32 MiB, 256 points per sample"),
        ("MEDIUM", "Medium", "96 MiB, 1024 points per sample"),
        ("HIGH", "High", "256 MiB, 4096 points per sample"),
    ])
    attributes: BoolProperty(name="Source attributes in companion report",
                             description="Include custom attributes, vertex groups and selected rig poses")
    point_state: BoolProperty(name="Map point attributes",
                              description="Map named point-cloud and loose-vertex attributes to particle birth state")
    point_velocity: StringProperty(name="Velocity", description="POINT vector in object units per second")
    point_radius: StringProperty(name="Radius", description="POINT float in object units")
    point_color: StringProperty(name="Tint", description="POINT color with alpha")
    point_lifetime: StringProperty(name="Lifetime", description="POINT float in seconds, clipped to each animated sample")
    curve_profile: EnumProperty(name="Cross section", default="RIBBON", items=[
        ("RIBBON", "Ribbon", "Two-sided strip using Blender curve frames"),
        ("TUBE", "Tube", "Capped circular profile"),
    ])
    curve_samples: IntProperty(name="Samples per strand", min=3, max=512, default=24)
    curve_width: FloatProperty(name="Width in local units", min=.00001, max=1024, default=.04, precision=5)
    curve_sides: IntProperty(name="Tube sides", min=3, max=32, default=6)
    curve_use_radius: BoolProperty(name="Multiply by curve radius",
                                   description="Use the evaluated radius as a scale multiplier for the profile")
    distance_field: BoolProperty(name="Bake signed mesh distance",
                                 description="Write voxel distances for closed manifold meshes and the mesh sampling API")
    bake_color: EnumProperty(name="Cycles color and opacity", default="OFF", items=[
        ("OFF", "Direct images", "Use constants or directly connected images"),
        *((str(n), f"Bake {n} × {n}", "Bake Base Color and Alpha on an isolated copy")
          for n in (128, 256, 512, 1024, 2048)),
    ])
    bake_surface: BoolProperty(name="Cycles surface channels",
                               description="Also bake normals, roughness, metal, coat, transmission and emission. "
                                           "Includes a mesh material with fixed studio lighting")
    scene_lights: BoolProperty(name="Scene lights", description="Sample selected point and spot lights as scene emitters")
    light_gain: FloatProperty(name="Intensity per watt", default=.08, min=.000001, max=1000, precision=6)
    light_range: FloatProperty(name="Fallback range (blocks)", default=8, min=.01, max=1024)
    light_shadows: EnumProperty(name="Shadow request", items=[
        ("NONE", "None", "Do not allocate lamp shadows"),
        ("HARD", "Hard", "Request hard shadows on lamps with shadows enabled in Blender"),
        ("SOFT", "Soft", "Request filtered shadows on lamps with shadows enabled in Blender"),
    ])
    validate_only: BoolProperty(name="Check selection without writing")

    def draw(self, context):
        layout = self.layout
        layout.use_property_split = True
        for key in ("effect_id", "mode", "space", "scale", "quality", "animation"):
            layout.prop(self, key)
        layout.prop(self, "step" if self.animation else "duration")
        if self.mode == "PHYSICS":
            layout.prop(self, "field_radius")
        elif self.mode == "CURVES":
            for key in ("curve_profile", "curve_samples", "curve_width", "curve_use_radius"):
                layout.prop(self, key)
            if self.curve_profile == "TUBE":
                layout.prop(self, "curve_sides")
        regular = self.mode not in {"SKIN", "VOLUME", "CURVES", "PHYSICS"}
        if regular:
            if self.animation:
                layout.prop(self, "fragment_clip")
        # Keep incompatible choices visible after switching mode or applying a preset.
        if self.batch_fragments or self.animation and self.mode == "MESH":
            layout.prop(self, "batch_fragments")
        if regular or self.distance_field:
            layout.prop(self, "distance_field")
        if self.mode == "MESH" or self.bake_color != "OFF":
            layout.prop(self, "bake_color")
        if self.bake_surface or self.bake_color != "OFF":
            layout.prop(self, "bake_surface")
        if self.mode == "MESH" or self.scene_lights:
            layout.prop(self, "scene_lights")
            if self.scene_lights:
                for key in ("light_gain", "light_range", "light_shadows"):
                    layout.prop(self, key)
        if regular:
            layout.prop(self, "point_state")
            if self.point_state:
                layout.label(text="Point attribute names, blank to skip")
                for key in ("point_velocity", "point_radius", "point_color", "point_lifetime"):
                    layout.prop(self, key)
        if self.mode not in {"SKIN", "PHYSICS", "VOLUME"}:
            layout.prop(self, "attributes")
        layout.prop(self, "validate_only")

    def execute(self, context):
        try:
            result = exporter.collect(context, self)
            status = "Checked"
            if not self.validate_only:
                path = Path(bpy.path.abspath(self.filepath))
                status = "Wrote" if result.write(path) else "Unchanged"
            warnings = len(result.report["unsupported"]) + sum(
                bool(v["bake_required"]) for v in result.report["materials"].values())
            if "physics" in result.report:
                data = result.report["physics"]
                content = f"{len(data['fields'])} fields, {data['triangles']} collider triangles"
            elif "skin" in result.report:
                content = f"{result.report['skin']['joint_count']} joints, {len(result.report['frames'])} poses"
            elif "volume" in result.report:
                content = f"{len(result.report['frames'])} sparse volume frames"
            else:
                content = f"{len(result.emitters)} emitters"
            self.report({"WARNING" if warnings else "INFO"},
                        f"{status} {content}, {result.bytes:,} bytes, "
                        f"{warnings} compatibility warnings")
            return {"FINISHED"}
        except (OSError, ValueError, RuntimeError, KeyError, TypeError, OverflowError) as error:
            self.report({"ERROR"}, str(error))
            return {"CANCELLED"}


class LUMENFX_OT_preview(bpy.types.Operator):
    bl_idname = "object.lumenfx_preview"
    bl_label = "LumenFX Surface Distribution Preview"
    bl_options = {"REGISTER", "UNDO"}

    count: IntProperty(name="Samples", default=256, min=1, max=4096)
    seed: IntProperty(name="Seed", default=1, min=0)

    @classmethod
    def poll(cls, context):
        return context.mode == "OBJECT" and context.object and context.object.type == "MESH"

    def execute(self, context):
        obj = context.object.evaluated_get(context.evaluated_depsgraph_get())
        mesh = obj.to_mesh()
        if not mesh:
            self.report({"ERROR"}, "Preview requires an evaluated mesh")
            return {"CANCELLED"}
        try:
            mesh.calc_loop_triangles()
            triangles = geometry.read(mesh.loop_triangles, "vertices", 3, np.int32)
            world = geometry.positions(geometry.read(mesh.vertices, "co", 3), obj.matrix_world)
            a, b, c = world[triangles].transpose(1, 0, 2)
            areas = np.linalg.norm(np.cross(b - a, c - a), axis=1)
            if not np.isfinite(areas).all() or areas.sum() <= 0:
                self.report({"ERROR"}, "Mesh has no usable triangles")
                return {"CANCELLED"}
            random = np.random.default_rng(self.seed)
            idx = random.choice(len(areas), self.count, p=areas / areas.sum())
            r, t = random.random((2, self.count, 1))
            s = np.sqrt(r)
            points = (1 - s) * a[idx] + s * ((1 - t) * b[idx] + t * c[idx])
            radius = .01 / context.scene.unit_settings.scale_length
            lines = (points[:, None, :] + np.vstack((np.eye(3), -np.eye(3))) * radius).reshape(-1, 3)
            edges = [(i + j, i + j + 3) for i in range(0, len(lines), 6) for j in range(3)]
            data = bpy.data.meshes.new("LumenFX Samples")
            data.from_pydata(lines.tolist(), edges, [])
            guide = bpy.data.objects.new(data.name, data)
            guide["lumenfx_guide"] = True
            guide.hide_render = True
            guide.show_in_front = True
            context.collection.objects.link(guide)
            return {"FINISHED"}
        finally:
            obj.to_mesh_clear()


class LUMENFX_OT_guides(bpy.types.Operator):
    bl_idname = "object.lumenfx_guides"
    bl_label = "LumenFX Block and Player Guides"
    bl_options = {"REGISTER", "UNDO"}

    def execute(self, context):
        units = 1 / context.scene.unit_settings.scale_length
        for name, half, offset in (("Block", (.5, .5, .5), (0, 0, .5)),
                                   ("Player", (.3, .3, .9), (1, 0, .9))):
            guide = bpy.data.objects.new(f"LumenFX {name}", None)
            guide["lumenfx_guide"] = True
            guide.empty_display_type = "CUBE"
            guide.empty_display_size = units
            guide.scale = half
            guide.location = [coord + delta * units for coord, delta in zip(context.scene.cursor.location, offset)]
            guide.show_name = True
            guide.hide_render = True
            context.collection.objects.link(guide)
        return {"FINISHED"}


def menu_export(self, context):
    self.layout.operator(LUMENFX_OT_shader_graph.bl_idname, text="LumenFX Particle Shader Graph (.lfxgraph)")
    self.layout.operator(LUMENFX_OT_export.bl_idname, text="LumenFX Resource Pack (.zip)")


def menu_add(self, context):
    self.layout.operator(LUMENFX_OT_guides.bl_idname, icon="EMPTY_AXIS")
    self.layout.operator(LUMENFX_OT_preview.bl_idname, icon="PARTICLES")
    self.layout.operator(LUMENFX_OT_fracture.bl_idname, icon="MOD_EXPLODE")


def register():
    bpy.utils.register_class(LUMENFX_OT_export)
    bpy.utils.register_class(LUMENFX_OT_shader_graph)
    bpy.utils.register_class(LUMENFX_OT_guides)
    bpy.utils.register_class(LUMENFX_OT_preview)
    bpy.utils.register_class(LUMENFX_OT_fracture)
    bpy.types.TOPBAR_MT_file_export.append(menu_export)
    bpy.types.VIEW3D_MT_add.append(menu_add)


def unregister():
    bpy.types.VIEW3D_MT_add.remove(menu_add)
    bpy.types.TOPBAR_MT_file_export.remove(menu_export)
    bpy.utils.unregister_class(LUMENFX_OT_fracture)
    bpy.utils.unregister_class(LUMENFX_OT_preview)
    bpy.utils.unregister_class(LUMENFX_OT_guides)
    bpy.utils.unregister_class(LUMENFX_OT_shader_graph)
    bpy.utils.unregister_class(LUMENFX_OT_export)
