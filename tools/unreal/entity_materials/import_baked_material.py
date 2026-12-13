"""Import a UE glTF material bake into an existing LumenFX resource pack."""

import argparse
import base64
from io import BytesIO
import json
import math
from pathlib import Path
import re
import sys
from tempfile import TemporaryDirectory
from urllib.parse import unquote, urlsplit

import numpy as np
from PIL import Image


METAL_CODES = {"generic": 255, "iron": 230, "gold": 231, "aluminum": 232, "chrome": 233,
               "copper": 234, "lead": 235, "platinum": 236, "silver": 237}


def resource_id(value):
    if not re.fullmatch(r"[a-z0-9_.-]+:[a-z0-9_./-]+", value):
        raise ValueError(f"Expected a Minecraft resource ID, got {value!r}")
    namespace, path = value.split(":")
    if namespace in (".", "..") or any(part in ("", ".", "..") for part in path.split("/")):
        raise ValueError(f"Invalid resource path {value!r}")
    return namespace, path


def select_material(document, name):
    materials = document.get("materials", [])
    if name is None and len(materials) == 1:
        return materials[0]
    matches = [m for m in materials if name is not None and m.get("name") == name]
    if len(matches) == 1:
        return matches[0]
    names = ", ".join(str(m.get("name", "(unnamed)")) for m in materials)
    raise ValueError(f"Select one exported material with --material. Available materials: {names}")


def load_map(gltf, document, info):
    if info is None:
        return None
    transform = info.get("extensions", {}).get("KHR_texture_transform", {})
    if (info.get("texCoord", 0) != 0 or transform.get("texCoord", 0) != 0
            or transform.get("offset", [0, 0]) != [0, 0] or transform.get("scale", [1, 1]) != [1, 1]
            or transform.get("rotation", 0) != 0):
        raise ValueError("Bake the material onto the entity's UV0 with texture transforms disabled in the UE exporter.")
    texture = document["textures"][info["index"]]
    uri = document["images"][texture["source"]].get("uri", "")
    if uri.startswith("data:image/") and ";base64," in uri:
        stream = BytesIO(base64.b64decode(uri.split(",", 1)[1], validate=True))
    else:
        parsed = urlsplit(uri)
        path = (gltf.parent / unquote(parsed.path)).resolve()
        if not uri or parsed.scheme or parsed.netloc or not path.is_relative_to(gltf.parent.resolve()):
            raise ValueError("Export a .gltf with local PNG textures beside the document.")
        stream = path
    with Image.open(stream) as image:
        return image.convert("RGBA")


def pixels(image, size):
    if image.size != size:
        image = image.resize(size, Image.Resampling.BILINEAR)
    return np.asarray(image, dtype=np.float32) / 255


def byte_image(*channels):
    channels = np.broadcast_arrays(*channels)
    return Image.fromarray(np.uint8(np.rint(255 * np.clip(np.stack(channels, axis=-1), 0, 1))))


def convert(args):
    gltf = args.source.resolve()
    document = json.loads(gltf.read_text(encoding="utf-8-sig"))
    if document.get("asset", {}).get("version") != "2.0":
        raise ValueError("Expected a glTF 2.0 .gltf exported from Unreal Editor.")
    material = select_material(document, args.material)
    pbr = material.get("pbrMetallicRoughness", {})
    extensions = material.get("extensions", {})
    spec = extensions.get("KHR_materials_specular", {})
    coat = extensions.get("KHR_materials_clearcoat", {})
    aniso = extensions.get("KHR_materials_anisotropy", {})
    if ("KHR_materials_unlit" in extensions or "KHR_materials_pbrSpecularGlossiness" in extensions):
        raise ValueError("Export a lit metallic-roughness material for this conversion.")
    varying = [key for block in (coat, aniso) for key in block if key.endswith("Texture")]
    if varying or spec.get("specularColorTexture") or spec.get("specularColorFactor", [1, 1, 1]) != [1, 1, 1]:
        raise ValueError("Spatial coat/anisotropy and coloured dielectric specular require separate authored profiles.")
    if aniso.get("anisotropyRotation", 0) != 0:
        raise ValueError("Align the exported anisotropy with the model tangent, or provide its direction in a LumenFX flow map.")
    additional = sorted(set(extensions) - {"KHR_materials_ior", "KHR_materials_specular", "KHR_materials_clearcoat", "KHR_materials_anisotropy"})
    if additional:
        raise ValueError("Unmapped glTF material extensions: " + ", ".join(additional))

    ns, profile_path = resource_id(args.id)
    _, texture_path = resource_id(args.texture)
    if not texture_path.startswith("textures/") or not texture_path.endswith(".png"):
        raise ValueError("--texture must identify the entity's rendered textures/...png")
    if not (args.pack / "pack.mcmeta").is_file():
        raise ValueError("--pack must point to an existing resource pack containing pack.mcmeta")
    if not 0 <= args.porosity <= 1:
        raise ValueError("--porosity must be between 0 and 1")
    parts = {"mr": pbr.get("metallicRoughnessTexture"), "ao": material.get("occlusionTexture"),
             "normal": material.get("normalTexture"), "spec": spec.get("specularTexture")}
    maps = {key: load_map(gltf, document, info) for key, info in parts.items() if info is not None}
    size = tuple(max((im.size[axis] for im in maps.values()), default=1) for axis in range(2))
    data = {key: pixels(image, size) for key, image in maps.items()}
    ones = np.ones((size[1], size[0]), dtype=np.float32)
    roughness = pbr.get("roughnessFactor", 1.0) * (data["mr"][:, :, 1] if "mr" in data else ones)
    metalness = pbr.get("metallicFactor", 1.0) * (data["mr"][:, :, 2] if "mr" in data else ones)
    ao_strength = (parts["ao"] or {}).get("strength", 1.0)
    ao = 1.0 - ao_strength * (1.0 - data["ao"][:, :, 0]) if "ao" in data else ones
    nx = ny = ones * 0
    if "normal" in data:
        n = data["normal"][:, :, :3] * 2 - 1
        n[:, :, :2] *= parts["normal"].get("scale", 1.0)
        n /= np.maximum(np.linalg.norm(n, axis=2, keepdims=True), 1e-6)
        nx, ny = n[:, :, 0], -n[:, :, 1]
    ior = extensions.get("KHR_materials_ior", {}).get("ior", 1.5)
    if not math.isfinite(ior) or ior < 1:
        raise ValueError("Expected a finite index of refraction of at least 1")
    f0 = ((ior - 1) / (ior + 1))**2 * spec.get("specularFactor", 1)
    f0 = f0 * (data["spec"][:, :, 3] if "spec" in data else ones)
    metal = metalness >= 0.5
    normal = byte_image(nx * 0.5 + 0.5, ny * 0.5 + 0.5, ao, ones)
    specular = byte_image(1 - roughness, np.where(metal, METAL_CODES[args.metal] / 255, np.minimum(f0, 229 / 255)),
                          np.where(metal, 0, args.porosity * 64 / 255), ones)
    if np.any((metalness > 0.01) & (metalness < 0.99)):
        print("Intermediate metallic texels classified at 0.5 for the LabPBR metal ID channel.", file=sys.stderr)
    image_path = "textures/entity_surfaces/" + profile_path
    profile = {"targets": {"textures": [args.texture]},
               "textures": {"normal": f"{ns}:{image_path}_n.png", "specular": f"{ns}:{image_path}_s.png"}}
    ue = {}
    if coat:
        ue.update(clear_coat=coat.get("clearcoatFactor", 0), clear_coat_roughness=coat.get("clearcoatRoughnessFactor", 0))
    if aniso:
        ue["anisotropy"] = aniso.get("anisotropyStrength", 0)
    if ue:
        profile["unreal_material"] = ue
    if args.preset:
        profile["material"] = {"preset": args.preset}
    root = args.pack / "assets" / ns
    destinations = [root / (image_path + "_n.png"), root / (image_path + "_s.png"),
                    root / ("lumenfx/entity_surfaces/" + profile_path + ".json")]
    if not args.replace and any(path.exists() for path in destinations):
        raise ValueError("The profile or its maps already exist. Use --replace to update this import.")
    with TemporaryDirectory(dir=args.pack) as folder:
        staged = [Path(folder) / name for name in ("normal.png", "specular.png", "profile.json")]
        normal.save(staged[0])
        specular.save(staged[1])
        staged[2].write_text(json.dumps(profile, indent=2) + "\n", encoding="utf-8")
        for source, destination in zip(staged, destinations):
            destination.parent.mkdir(parents=True, exist_ok=True)
            source.replace(destination)
    return destinations[-1]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="UE glTF 2.0 .gltf file")
    parser.add_argument("--pack", type=Path, required=True)
    parser.add_argument("--id", required=True, help="resource ID for the generated profile")
    parser.add_argument("--texture", required=True, help="texture ID used by the entity renderer")
    parser.add_argument("--material", help="material name when the .gltf contains multiple materials")
    parser.add_argument("--metal", choices=METAL_CODES, default="generic")
    parser.add_argument("--porosity", type=float, default=0, help="dielectric porosity from 0 to 1")
    parser.add_argument("--preset", help="optional LumenFX surface material preset")
    parser.add_argument("--replace", action="store_true")
    try:
        print(convert(parser.parse_args()))
    except (OSError, ValueError, KeyError, IndexError, TypeError) as exc:
        parser.exit(1, f"Material import failed: {exc}\n")
