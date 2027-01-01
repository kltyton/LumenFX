# SPDX-License-Identifier: MIT
"""Portable LFMesh v3 encoder shared by offline DCC bridges. No Blender imports."""
from io import BytesIO
import operator
import struct

import numpy as np


def encode(positions, normals, tangents, signs, colors, uvs, indices, sections):
    """Encode Y-up block-space corner data. Sections contain (name, index_count)."""
    count = len(positions)
    if not 0 < count <= 0x7fffffff or len(uvs) > 128:
        raise ValueError("Invalid LFMesh vertex or UV channel count")
    indices = np.asarray(indices).reshape(-1)
    if (indices.dtype.kind not in "iu" or not 0 < len(indices) <= 0x7fffffff
            or len(indices) % 3 or indices.min() < 0 or indices.max() >= count):
        raise ValueError("Expected in-range triangle indices")
    widths = [np.shape(uv)[-1] for uv in uvs]
    if any(w not in (2, 4) for w in widths):
        raise ValueError("LFMesh requires UV width 2 or 4")
    out = BytesIO()
    out.write(struct.pack("<4s6i", b"LFMH", 3, 1, count, len(indices), len(uvs), len(sections)))
    out.write(struct.pack(f"<{len(widths)}i", *widths))
    out.write(np.arange(count, dtype="<i4").tobytes())
    for name, values, width in [
        ("position", positions, 3), ("normal", normals, 3), ("tangent", tangents, 3),
        ("handedness", np.asarray(signs).reshape(-1, 1), 1), ("color", colors, 4),
        *((f"uv{i}", uv, widths[i]) for i, uv in enumerate(uvs)),
    ]:
        data = np.asarray(values, dtype="<f4")
        if data.shape != (count, width) or not np.isfinite(data).all():
            raise ValueError(f"Invalid LFMesh {name} (expected finite {count} x {width})")
        out.write(data.tobytes())
    out.write(indices.astype("<i4", copy=False).tobytes())
    first = 0
    for group, (name, size) in enumerate(sections):
        size = operator.index(size)
        slot = name.encode("utf-8")
        if not slot or size <= 0 or size % 3 or first + size > len(indices):
            raise ValueError(f"Invalid LFMesh section {group}")
        out.write(struct.pack("<ii", group, len(slot)))
        out.write(slot)
        out.write(struct.pack("<ii", first, size))
        first += size
    if first != len(indices):
        raise ValueError("LFMesh sections do not cover all triangles")
    return out.getvalue()
