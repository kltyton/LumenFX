# SPDX-License-Identifier: GPL-3.0-or-later
"""Convert the active surface socket, never search for an arbitrary Principled node."""
from dataclasses import dataclass
import struct
import zlib

import numpy as np


def chunk(kind, payload):
    return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", zlib.crc32(kind + payload))


def png(image, color, use_texture_alpha):
    if image:
        w, h = image.size
        if not w or not h or w * h > 4096 ** 2 or len(image.pixels) != w * h * 4:
            raise ValueError(f"{image.name}: missing image, unsupported channels or >16 megapixels")
        rgba = np.empty((h, w, 4), dtype=np.float32)
        image.pixels.foreach_get(rgba.ravel())
        if image.alpha_mode == "PREMUL":
            np.divide(rgba[..., :3], rgba[..., 3:], out=rgba[..., :3], where=rgba[..., 3:] > 0)
        if not use_texture_alpha:
            rgba[..., 3] = color[3]
    else:
        w = h = 1
        rgba = np.asarray(color, dtype=np.float32).reshape(1, 1, 4)
    return encode_png(rgba)


def encode_png(rgba, *, srgb=True):
    h, w, _ = rgba.shape
    if not np.isfinite(rgba).all():
        raise ValueError("Non-finite base color")
    np.clip(rgba, 0, 1, out=rgba)
    if srgb:
        rgb = rgba[..., :3]
        rgb[:] = np.where(rgb <= .0031308, rgb * 12.92, 1.055 * rgb ** (1 / 2.4) - .055)
    pixels = np.rint(rgba[::-1] * 255).astype(np.uint8)
    data = b"".join(b"\0" + row.tobytes() for row in pixels)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">2I5B", w, h, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(data)) + chunk(b"IEND", b""))


def linked(socket):
    return socket.links[0].from_node if socket and socket.is_linked else None


@dataclass(frozen=True)
class SurfaceBake:
    base: bytes
    parameters: bytes
    normal: bytes
    emission: bytes
    gain: float


def convert(mat, output, baked=None):
    info = {"source": mat.name if mat else "default", "bake_required": []}
    color = list(mat.diffuse_color) if mat else [1, 1, 1, 1]
    roughness = mat.roughness if mat else 1
    metal = mat.metallic if mat else 0
    emission = 0
    image = None
    use_texture_alpha = False
    if mat and mat.node_tree:
        node = next((n for n in mat.node_tree.nodes
                     if n.type == "OUTPUT_MATERIAL" and n.is_active_output), None)
        shader = linked(node.inputs.get("Surface")) if node else None
        if shader and shader.type == "BSDF_PRINCIPLED":
            inputs = shader.inputs
            color = list(inputs["Base Color"].default_value)
            color[3] = inputs["Alpha"].default_value
            roughness = inputs["Roughness"].default_value
            metal = inputs["Metallic"].default_value
            emission_color = list(inputs["Emission Color"].default_value)
            emission = max(emission_color[:3]) * inputs["Emission Strength"].default_value
            info.update(coat=inputs["Coat Weight"].default_value,
                        transmission=inputs["Transmission Weight"].default_value,
                        emission_color=emission_color)
            tex = linked(inputs["Base Color"])
            if (tex and tex.type == "TEX_IMAGE" and tex.image and tex.image.source in {"FILE", "GENERATED"}
                    and inputs["Base Color"].links[0].from_socket.name == "Color"):
                image = tex.image
                use_texture_alpha = (linked(inputs["Alpha"]) == tex
                                     and inputs["Alpha"].links[0].from_socket.name == "Alpha")
                info["image"] = image.name
                if tex.inputs["Vector"].is_linked:
                    info["bake_required"].append("Custom image coordinates")
            for socket in inputs:
                if (socket.is_linked and not (image and socket.name == "Base Color")
                        and not (use_texture_alpha and socket.name == "Alpha")):
                    info["bake_required"].append(socket.name)
            if info["coat"] or info["transmission"] or emission:
                info["bake_required"].append("Coat, transmission and emission appearance")
        else:
            info["bake_required"].append("Surface shader")
    if baked is not None:
        info["baked"] = ["Base Color", "Alpha"]
        info["bake_required"] = [key for key in info["bake_required"]
                                 if key not in {"Base Color", "Alpha", "Custom image coordinates"}]
    surface = baked if isinstance(baked, SurfaceBake) else None
    if surface:
        baked = surface.base
    texture = output.asset("textures/vfx", "png", baked if baked is not None else png(image, color, use_texture_alpha))
    definition = dict(blend="alpha", fragment_shader="lumenfx:core/effect",
                      textures={"Sampler0": texture}, parameters=[0, 1 + emission, roughness, metal],
                      hdr=emission > 0, depth_test=True, depth_write=False, cull=False)
    if surface:
        from .studio import SHADER
        path = f"core/blender/{output.path}/studio"
        output.add(f"assets/{output.namespace}/shaders/{path}.fsh", SHADER.encode("utf-8"))
        definition["fragment_shader"] = f"{output.namespace}:{path}"
        definition["parameters"][1] = surface.gain
        definition["hdr"] = surface.gain > 0
        for name, data in (("LfxChannels", surface.parameters), ("LfxNormal", surface.normal),
                           ("LfxEmission", surface.emission)):
            definition["textures"][name] = output.asset("textures/vfx", "png", data)
        info["baked"].extend(["Normal", "Roughness", "Metallic", "Coat Weight", "Transmission Weight",
                              "Emission Color", "Emission Strength"])
        info["bake_required"] = [name for name in info["bake_required"] if name not in info["baked"]
                                 and name != "Coat, transmission and emission appearance"]
        info["lighting"] = "studio_preview"
    return definition, info
