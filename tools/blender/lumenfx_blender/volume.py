# SPDX-License-Identifier: GPL-3.0-or-later
"""Single-mip sparse volume data for LumenFX's existing LFST resource loader."""
from io import BytesIO
import math
import struct

import bpy
from mathutils import Matrix
import numpy as np


def dimensions(shape, limit):
    if len(shape) != 3 or any(n <= 0 or n > limit for n in shape):
        raise ValueError(f"Volume needs 1–{limit} voxels per axis. Resize the source or raise the budget")


def openvdb_frame(obj, limit):
    try:
        import openvdb
    except ImportError as error:
        raise ValueError("This Blender installation lacks the optional openvdb module") from error
    volume = obj.data
    if not volume.grids.is_loaded:
        volume.grids.load()
    filename = volume.grids.frame_filepath or volume.filepath
    if not filename or volume.grids.error_message:
        raise ValueError(volume.grids.error_message or "Select a file-backed OpenVDB volume")
    filename = bpy.path.abspath(filename, library=volume.library)
    names = {item.name for item in volume.grids}
    if "density" not in names:
        raise ValueError("OpenVDB needs a scalar density grid")
    grids = [openvdb.read(filename, name) for name in ("density", "flame") if name in names]
    if any(not isinstance(grid, openvdb.FloatGrid) or grid.background != 0 for grid in grids):
        raise ValueError("Use float density/flame grids with zero background")
    boxes = [grid.evalActiveVoxelBoundingBox() for grid in grids if grid.activeVoxelCount() > 0]
    if not boxes:
        raise ValueError("The VDB has no active density or flame voxels")
    low = np.min(boxes, axis=(0, 1))
    high = np.max(boxes, axis=(0, 1))
    shape = tuple(int(n) for n in high - low + 1)
    dimensions(shape, limit)
    result = np.zeros((*shape, 2), dtype=np.float32)
    mappings = []
    for i, grid in enumerate(grids):
        if not grid.transform.isLinear:
            raise ValueError("Resample a nonlinear OpenVDB transform to a uniform lattice first")
        raw = np.empty(shape, dtype=np.float32)
        grid.copyToArray(raw, ijk=tuple(map(int, low)))
        result[..., i] = raw
        corner = np.array(grid.transform.indexToWorld(tuple(float(n) - .5 for n in low)))
        basis = np.array([grid.transform.indexToWorld(tuple(low - .5 + row)) for row in np.eye(3)])
        matrix = np.eye(4)
        matrix[:3, :3] = (basis - corner).T
        matrix[:3, 3] = corner
        mappings.append(matrix)
    if not np.allclose(mappings[0], mappings[-1]):
        raise ValueError("Resample density and flame onto one OpenVDB grid before export")
    return result, Matrix(mappings[0])


def gas_frame(obj, limit):
    domain = next((m.domain_settings for m in obj.modifiers if m.type == "FLUID" and
                   m.fluid_type == "DOMAIN" and m.domain_settings and m.domain_settings.domain_type == "GAS"), None)
    if domain is None:
        raise ValueError("Select one file-backed OpenVDB volume or a baked Mantaflow gas domain")
    shape = tuple(domain.domain_resolution)
    dimensions(shape, limit)
    if domain.use_adaptive_domain or domain.use_noise:
        raise ValueError("Convert adaptive or noise-upsampled gas caches to OpenVDB first")
    data = np.zeros((*shape, 2), dtype=np.float32)
    for i, grid in enumerate((domain.density_grid, domain.flame_grid)):
        if i == 1 and not len(grid):
            continue
        if len(grid) != np.prod(shape):
            raise ValueError("Mantaflow cell count does not match the current domain. Bake the cache first")
        data[..., i] = np.asarray(grid).reshape(shape[::-1]).transpose(2, 1, 0)
    low, high = np.min(obj.bound_box, axis=0), np.max(obj.bound_box, axis=0)
    return data, Matrix.Translation(low) @ Matrix.Diagonal([*((high - low) / shape), 1])


def encode_frame(data, transform, index):
    if not np.isfinite(data).all() or np.max(np.abs(data)) > 65504:
        raise ValueError("Volume samples must fit finite half floats")
    # Volume coordinates are Blender (X,Y,Z). Encode source centimetres (X,-Y,Z)
    # and reverse the Y texels as well, keeping the transform right-handed.
    flip = Matrix.Diagonal((1, -1, 1, 1))
    source = flip @ transform @ Matrix.Translation((0, data.shape[1], 0)) @ flip
    pos, rotation, scale = source.decompose()
    if not np.allclose(source, Matrix.LocRotScale(pos, rotation, scale), atol=1.e-5) or min(map(abs, scale)) <= 0:
        raise ValueError("Volume transform contains shear or a collapsed axis")
    field = data[:, ::-1].transpose(2, 1, 0, 3).astype("<f2")
    pages = tuple((n + 15) // 16 for n in field.shape[:3])
    padding = [(1, count * 16 - size + 1) for count, size in zip(pages, field.shape)]
    padded = np.pad(field, padding + [(0, 0)], mode="constant")
    tiles = BytesIO()
    table = BytesIO()
    count = 0
    for z, y, x in np.ndindex(*pages):
        tile = padded[z * 16:z * 16 + 18, y * 16:y * 16 + 18, x * 16:x * 16 + 18].reshape(-1, 2)
        used = (tile != 0).any(axis=1)
        if not used.any():
            continue
        table.write(struct.pack("<2I", x | y << 11 | z << 22, count))
        tiles.write(struct.pack("<I", used.sum()))
        tiles.write(np.packbits(used, bitorder="little").tobytes().ljust(732, b"\0"))
        tiles.write(tile[used].tobytes())
        count += 1
    placement = [*(p * 100 for p in pos), rotation.x, rotation.y, rotation.z, rotation.w, *(s * 100 for s in scale)]
    frame = struct.pack("<9i10dI", *pages[::-1], 0, 0, 0, index, 1, count, *placement, count)
    return frame + table.getvalue() + bytes(4) + tiles.getvalue(), placement, count


def collect(context, selected, output, frames, options, base):
    if len(selected) != 1:
        raise ValueError("Select a single volume or Mantaflow domain")
    source = next(iter(selected))
    limit = {"LOW": 64, "MEDIUM": 128, "HIGH": 192}[options.quality]
    stream = BytesIO()
    shape = None
    active_tiles = 0
    resident = 0
    for i, frame in enumerate(frames):
        if options.animation:
            context.scene.frame_set(frame)
        obj = source.evaluated_get(context.evaluated_depsgraph_get())
        try:
            data, index_matrix = openvdb_frame(obj, limit) if obj.type == "VOLUME" else gas_frame(obj, limit)
            if shape is None:
                shape = data.shape[:3]
                stream.write(struct.pack("<4s9i", b"LFST", 1, *shape, len(frames), int(len(frames) == 1), 1, 1, 1))
                stream.write(struct.pack("<i5s3i", 5, b"RG16F", 4, 0, 0))
            if shape != data.shape[:3]:
                raise ValueError("Frame dimensions changed. Bake a fixed domain or export individual frames")
            encoded, placement, tiles = encode_frame(data, base @ obj.matrix_world @ index_matrix, i)
            active_tiles += tiles
            # SparseVolumeTextureLoader expands occupancy to rectangular GPU atlases.
            x = math.ceil(math.cbrt(tiles + 1))
            y = math.ceil(math.sqrt((tiles + 1) / x))
            z = math.ceil((tiles + 1) / (x * y))
            resident += x * y * z * 18 ** 3 * 4 + math.prod((n + 15) // 16 for n in shape) * 4
            stream.write(encoded)
            if max(stream.tell(), resident) > output.budget * 1024 ** 2:
                raise ValueError("Sparse volume cache or expanded atlases exceed the chosen budget")
            output.report["frames"].append(dict(frame=frame, tiles=tiles, transform=placement))
        except (RuntimeError, ValueError, OSError) as exc:
            raise ValueError(f"{source.name} at frame {frame}: {exc}") from exc
    if not active_tiles:
        raise ValueError("All simulated density and flame samples are zero")
    output.add(f"assets/{output.namespace}/lumenfx/sparse_volumes/{output.path}.lfst", stream.getvalue())
    output.report["volume"] = dict(resolution=shape, channels=["density", "flame"], format="RG16F",
                                   mips=1, expanded_bytes=resident)
    return output.finish()
