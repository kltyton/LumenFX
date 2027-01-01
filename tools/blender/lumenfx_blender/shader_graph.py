# SPDX-License-Identifier: GPL-3.0-or-later
"""Export an editable particle material. Do not run a compiler in Blender."""
import math
from pathlib import Path
from tempfile import TemporaryDirectory

import bpy
from bpy.props import StringProperty
from bpy_extras.io_utils import ExportHelper

from .exporter import Pack, document, unchanged
from .material import png


def require(ok, node, detail):
    if not ok:
        raise ValueError(f"{node.name}: {detail}. Bake the surface for the mesh exporter")


class ShaderGraph:
    def __init__(self, name):
        self.pack = Pack(name, "LOW")
        self.name = name
        self.nodes = []
        self.images = {}
        self.sampled = {}
        self.textures = []
        self.cache = {}
        self.visiting = set()
        self.columns = {}
        self.depth = {}
        self.taps = 0

    def emit(self, kind, **ports):
        # Position by dependency depth, including generated casts. Even large
        # shared branches stay editable, without copying source UI metadata.
        col = 1 + max((self.depth[v["ref"]] for v in ports.values()
                       if isinstance(v, dict) and "ref" in v), default=-1)
        row = self.columns.get(col, 0)
        self.columns[col] = row + 1
        key = f"{kind}_{len(self.nodes)}"
        self.depth[key] = col
        self.nodes.append({"id": key, "op": kind, "in": ports, "at": [30 + col * 260, 30 + row * 340]})
        if len(self.nodes) > 128:
            raise ValueError("Particle material exceeds the 128 instruction budget. Bake complex branches")
        return {"ref": key}

    def read(self, slot, expected):
        if not slot.is_linked:
            if expected == "VALUE":
                return float(slot.default_value)
            return list(slot.default_value)
        require(len(slot.links) == 1 and slot.links[0].is_valid, slot.node, f"Invalid link to {slot.name}")
        source = slot.links[0].from_socket
        key = (source.as_pointer(), expected)
        if key in self.cache:
            return self.cache[key]
        n = source.node
        require(not n.mute and key not in self.visiting and len(self.visiting) < 64,
                n, "Muted, cyclic or excessively deep graph")
        self.visiting.add(key)
        if n.type == "REROUTE":
            value = self.read(n.inputs[0], expected)
        else:
            actual = source.type
            require(actual == expected or {actual, expected} == {"RGBA", "VALUE"}, n,
                    f"Cannot use {source.name} ({actual}) as {expected}")
            if actual == expected:
                value = self.lower(n, source)
            else:
                raw = self.read(slot, actual)
                value = (self.emit("luminance", color=raw) if expected == "VALUE" else
                         self.emit("color_rgba", rgb=self.emit("float3", x=raw, y=raw, z=raw)))
        self.visiting.remove(key)
        self.cache[key] = value
        return value

    def uv(self, slot):
        # Blender mapping works in bottom-origin UVs. Inputs to tex2d and PNG
        # rows use top-origin coordinates, so flip on both sides of the chain.
        if not slot.is_linked:
            return self.emit("uv")
        uv = self.read(slot, "VECTOR")
        return self.emit("uv_transform", uv=uv, tile=[1,-1])

    def image(self, n):
        if n.as_pointer() in self.sampled:
            return self.sampled[n.as_pointer()]
        img = n.image
        require(img and img.source in {"FILE", "GENERATED"} and n.projection == "FLAT", n, "Expected flat image")
        require(0 < img.size[0] * img.size[1] <= 4 * 1024 ** 2 and max(img.size) <= 4096, n,
                "Image exceeds the 4 megapixel budget or is unavailable")
        wrap = {"REPEAT":"repeat", "EXTEND":"clamp", "MIRROR":"mirror"}.get(n.extension)
        filt = {"Closest":"nearest", "Linear":"linear"}.get(n.interpolation)
        require(wrap and filt, n, "Unsupported addressing or filtering")
        if img.as_pointer() not in self.images:
            payload = png(img, [1,1,1,1], True)
            require(len(payload) <= 16 * 1024 ** 2, n, "PNG exceeds 16 MiB")
            self.images[img.as_pointer()] = self.pack.asset("textures/vfx", "png", payload)
        resource = self.images[img.as_pointer()]
        if resource not in self.textures:
            self.textures.append(resource)
        self.taps += 4 if filt == "linear" else 1
        require(self.taps <= 32 and len(self.textures) <= 16, n, "Texture tap or sampler budget exceeded")
        value = self.emit("tex2d", sampler=f"Sampler{self.textures.index(resource)}",
                          uv=self.uv(n.inputs["Vector"]), filter=filt, wrap=wrap, decode="srgb")
        self.sampled[n.as_pointer()] = value
        return value

    def lower(self, n, socket):
        kind = n.type
        v = lambda key: self.read(n.inputs[key], "VALUE")
        color = lambda key: self.read(n.inputs[key], "RGBA")
        if kind == "RGB":
            return list(socket.default_value)
        if kind == "VALUE":
            return float(socket.default_value)
        if kind == "TEX_COORD" and socket.name == "UV":
            return self.emit("uv_transform", uv=self.emit("uv"), tile=[1,-1])
        if kind == "MAPPING":
            require(n.vector_type == "POINT" and n.inputs[0].is_linked and
                    all(not n.inputs[i].is_linked for i in range(1,4)), n, "Expected UV and constant point transform")
            loc, rot, scale = (n.inputs[i].default_value for i in (1,2,3))
            require(rot[0] == rot[1] == 0, n, "Only Z rotation is supported in UV space")
            return self.emit("uv_transform", uv=self.read(n.inputs[0], "VECTOR"), pivot=[0,0],
                             offset=list(loc[:2]), degrees=math.degrees(rot[2]), tile=list(scale[:2]))
        if kind == "TEX_IMAGE":
            sample = self.image(n)
            return sample if socket.name == "Color" else self.emit("split_color", color=sample, axis="a")
        if n.bl_idname == "ShaderNodeSeparateXYZ" and socket.name in ("X", "Y"):
            require(n.inputs[0].is_linked, n, "Expected linked UV coordinates")
            return self.emit("split_uv", uv=self.read(n.inputs[0], "VECTOR"), axis=socket.name.lower())
        if kind == "MATH":
            ops = {"ADD":"add", "SUBTRACT":"subtract", "MULTIPLY":"multiply", "DIVIDE":"divide",
                   "MINIMUM":"min", "MAXIMUM":"max", "SINE":"sin", "COSINE":"cos", "ABSOLUTE":"abs",
                   "FLOOR":"floor", "CEIL":"ceil", "FRACT":"fract", "SIGN":"sign", "SQRT":"sqrt"}
            op = ops.get(n.operation)
            require(op, n, f"Unsupported Math {n.operation}")
            args = {"a":v(0)}
            if op in ("add","subtract","multiply","divide","min","max"):
                args["b"] = v(1)
            result = self.emit("expression", op=op, **args)
            return self.emit("expression", op="saturate", a=result) if n.use_clamp else result
        if kind == "VALTORGB":
            ramp = n.color_ramp
            require(ramp.color_mode == "RGB" and ramp.interpolation == "LINEAR" and len(ramp.elements) <= 32,
                    n, "Expected up to 32 linear RGB ramp keys")
            stops = [dict(time=e.position, color=list(e.color)) for e in ramp.elements]
            require(all(a["time"] < b["time"] for a,b in zip(stops,stops[1:])), n, "Duplicate ramp positions")
            key = n.as_pointer()
            if key not in self.sampled:
                self.sampled[key] = self.emit("gradient_at", t=v(0), stops=stops)
            return self.sampled[key] if socket.name == "Color" else self.emit("split_color", color=self.sampled[key], axis="a")
        if kind == "RGBTOBW":
            return self.emit("luminance", color=color(0))
        if kind == "MIX_RGB" or kind == "MIX" and n.data_type == "RGBA":
            mode = {"MIX":"mix", "ADD":"add", "MULTIPLY":"multiply", "SCREEN":"screen",
                    "DARKEN":"minimum", "LIGHTEN":"maximum"}.get(n.blend_type)
            require(mode and not getattr(n,"clamp_result",False) and not getattr(n,"use_clamp",False)
                    and not getattr(n,"use_alpha",False) and getattr(n,"clamp_factor",True),
                    n, "Unsupported blend mode, factor, alpha or clamping")
            inputs = [s for s in n.inputs if s.enabled]
            require(len(inputs)==3, n, "Ambiguous Mix sockets")
            return self.emit("color_mix", bottom=self.read(inputs[1],"RGBA"), top=self.read(inputs[2],"RGBA"),
                             weight=self.read(inputs[0],"VALUE"), mode=mode)
        raise ValueError(f"{n.name}.{socket.name}: unsupported {kind}. Bake this branch first")

    def build(self, mat):
        if not mat or not mat.node_tree:
            raise ValueError("Choose a material with an active surface")
        root = next((n for n in mat.node_tree.nodes if n.type == "OUTPUT_MATERIAL" and n.is_active_output), None)
        require(root and root.inputs["Surface"].is_linked, mat, "No active material surface")
        require(not any(s.is_linked for s in root.inputs if s.name != "Surface"), root, "Volume or displacement connected")
        n = root.inputs["Surface"].links[0].from_node
        require(not n.mute and n.type in {"BSDF_PRINCIPLED","EMISSION"}, n, "Expected Principled or Emission")
        emitter = self.emit("emitter", rate=1, capacity=2, simulation_policy="gpu_preferred")
        sprite = self.emit("initialize", source=emitter, width=1, height=1)
        if n.type == "EMISSION":
            alpha = 1
            result = self.emit("tint", color=self.read(n.inputs["Color"],"RGBA"), gain=self.read(n.inputs["Strength"],"VALUE"))
        else:
            inputs = n.inputs
            allowed = {"Base Color","Alpha","Roughness","Metallic","Emission Color","Emission Strength","Normal"}
            for s in inputs:
                require(not s.is_linked or s.name in allowed, n, f"Unsupported socket {s.name}")
            for name in ("Coat Weight","Transmission Weight","Sheen Weight","Subsurface Weight","Anisotropic IOR Level"):
                require(not inputs.get(name) or not inputs[name].default_value, n, f"Unsupported {name}")
            alpha = self.read(inputs["Alpha"],"VALUE")
            normal = [0,0,1]
            if inputs["Normal"].is_linked:
                bump = inputs["Normal"].links[0].from_node
                require(bump.type == "NORMAL_MAP" and not bump.mute and bump.space == "TANGENT" and not bump.uv_map,
                        bump, "Expected tangent-space Normal Map with default UV")
                normal = self.emit("unpack_normal", color=self.read(bump.inputs["Color"],"RGBA"),
                                   strength=self.read(bump.inputs["Strength"],"VALUE"))
            result = self.emit("surface_light", normal=normal, light=[-.45,.80,.38], radiance=[2,2,2],
                               view=self.emit("view_direction", space="camera"), ambient=[.2,.2,.2],
                               albedo=self.read(inputs["Base Color"],"RGBA"),
                               metallic=self.read(inputs["Metallic"],"VALUE"), roughness=self.read(inputs["Roughness"],"VALUE"))
            if inputs["Emission Strength"].is_linked or inputs["Emission Strength"].default_value:
                glow = self.emit("tint", color=self.read(inputs["Emission Color"],"RGBA"),
                                 gain=self.read(inputs["Emission Strength"],"VALUE"))
                result = self.emit("color_mix", bottom=result, top=glow, weight=1, mode="add")
        base = self.emit("color_rgba", rgb=self.emit("color_rgb", color=result), alpha=alpha)
        ports = dict(base=base, mask="texture", base_mode="replace", blend="alpha", hdr=True)
        if self.textures:
            ports.update(texture=self.textures[0], samplers={f"Sampler{i}":t for i,t in enumerate(self.textures) if i})
        self.emit("render", source=sprite, material=self.emit("material", **ports))
        return document(dict(version=1,id=self.name,nodes=self.nodes))

    def save(self, mat, path):
        if path.suffix != ".lfxgraph":
            raise ValueError("Choose an .lfxgraph destination")
        data = self.build(mat)
        if path.is_symlink():
            raise ValueError("Choose a regular project file")
        # Publish content-addressed textures first. Never replace a different
        # asset, and expose the new graph only after all inputs exist.
        with TemporaryDirectory(dir=path.parent) as folder:
            draft = Path(folder)/"project.lfxgraph"
            draft.write_bytes(data)
            for name,payload in self.pack.files.items():
                if name == "pack.mcmeta":
                    continue
                dest = path.parent
                for part in Path(name).parts[:-1]:
                    dest /= part
                    if dest.is_symlink() or dest.is_junction():
                        raise ValueError(f"Unexpected linked folder {dest}")
                    dest.mkdir(exist_ok=True)
                dest /= Path(name).name
                if dest.is_symlink():
                    raise ValueError(f"Unexpected link {dest}")
                if not unchanged(dest,payload):
                    with dest.open("xb") as stream:
                        stream.write(payload)
            if not unchanged(path,data):
                draft.replace(path)


class LUMENFX_OT_shader_graph(bpy.types.Operator, ExportHelper):
    bl_idname = "export_scene.lumenfx_graph"
    bl_label = "Export LumenFX Particle Shader Graph"
    filename_ext = ".lfxgraph"
    filter_glob: StringProperty(default="*.lfxgraph", options={"HIDDEN"})
    effect_id: StringProperty(name="Effect ID", default="my_mod:effects/surface")

    def execute(self, context):
        try:
            ShaderGraph(self.effect_id).save(getattr(context.object,"active_material",None), Path(self.filepath))
        except (ValueError, TypeError, OSError, RuntimeError) as error:
            self.report({"ERROR"}, str(error))
            return {"CANCELLED"}
        self.report({"INFO"}, "Editable sprite material, current frame, fixed preview light for Principled")
        return {"FINISHED"}
