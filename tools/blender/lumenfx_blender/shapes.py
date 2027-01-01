# SPDX-License-Identifier: GPL-3.0-or-later
"""Blender relative shape keys as LFM2 split-corner displacement planes."""
import hashlib
import struct

import bpy
import numpy as np

from . import geometry


class Shapes:
    def __init__(self, obj, transform, slots, channels, budget):
        keys = obj.data.shape_keys
        if not keys.use_relative or obj.show_only_shape_key:
            raise ValueError("Use relative shape keys with Show Only Shape Key off, or bake Mesh particles")
        blocks = list(keys.key_blocks)[1:]
        n = len(channels[0])
        if not 1 <= len(blocks) <= 64 or 40 * n * (1 + len(blocks)) > min(64, budget) << 20:
            raise ValueError("LFM2 requires 1–64 relative keys and at most 64 MiB of shape planes")
        self.names = [key.name for key in blocks]
        self.samples = []
        self.planes = np.zeros((len(blocks) + 1, n, 10), dtype="<f4")
        self.planes[0] = np.concatenate(channels[:4], axis=1)
        basis = geometry.read(keys.reference_key.data, "co", 3)
        if not np.array_equal(basis, geometry.read(obj.data.vertices, "co", 3)):
            raise ValueError("Object vertices differ from the shape-key basis. Use Mesh particles")
        # Use a detached copy to get Blender's split corner normals and tangents for
        # each shape, keeping all drivers, masks and current values on the source.
        mesh = obj.data.copy()
        try:
            for i, key in enumerate(blocks, 1):
                delta = geometry.read(key.data, "co", 3) - geometry.read(key.relative_key.data, "co", 3)
                if key.vertex_group:
                    group = obj.vertex_groups.get(key.vertex_group)
                    if group is None:
                        raise ValueError(f"{key.name} refers to a missing shape-key vertex group")
                    mask = np.zeros((len(delta), 1), dtype=np.float32)
                    for v in obj.data.vertices:
                        for weight in v.groups:
                            if weight.group == group.index:
                                mask[v.index, 0] = weight.weight
                                break
                    delta *= mask
                mesh.vertices.foreach_set("co", (basis + delta).ravel())
                mesh.update()
                target = geometry.surface_channels(mesh, transform, slots)
                if not np.array_equal(channels[3], target[3]):
                    raise ValueError(f"{key.name} changes tangent handedness. Use Mesh particles")
                self.planes[i, :, :9] = np.concatenate(target[:3], axis=1) - np.concatenate(channels[:3], axis=1)
        finally:
            bpy.data.meshes.remove(mesh)
        if not (np.all(np.abs(self.planes[:, :, :3]) <= 1e15) and np.isfinite(self.planes).all()):
            raise ValueError("Invalid relative shape-key position or tangent frame")

    def sample(self, obj, graph):
        data = obj.data.shape_keys.evaluated_get(graph)
        keys = list(data.key_blocks)[1:]
        if not data.use_relative or [key.name for key in keys] != self.names:
            raise ValueError("Shape-key layout changed during export")
        weights = np.asarray([0 if key.mute else key.value for key in keys], dtype="<f4")
        if not np.all(np.abs(weights) <= 1e6):
            raise ValueError("Invalid shape-key weight")
        self.samples.append(weights)

    def encode(self, skin, duration):
        n = self.planes.shape[1]
        header = struct.pack("<4sIIId32s", b"LFM2", n, len(self.names), len(self.samples), duration,
                             hashlib.sha256(skin).digest())
        # LFM2 asks for a per-vertex normal rebuild flag. Blender supplies split normals.
        return b"".join((header, np.asarray(self.samples, dtype="<f4").tobytes(), bytes(n), self.planes.tobytes()))
