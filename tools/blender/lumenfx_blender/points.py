# SPDX-License-Identifier: GPL-3.0-or-later
"""Map evaluated point attributes to LFMesh vertex births and emitter constants."""
import numpy as np

from . import geometry


def attribute(data, name, types, field, width):
    if not name:
        return None
    item = data.attributes.get(name)
    if item is None:
        raise ValueError(f"Missing point attribute {name!r}. Clear its mapping to omit this channel")
    if item.domain != "POINT" or item.data_type not in types:
        raise ValueError(f"{name!r} must be on POINT with type {' or '.join(types)}")
    values = geometry.read(item.data, field, width)
    if not np.isfinite(values).all():
        raise ValueError(f"{name!r} contains non-finite values")
    return values


def emit(output, data, obj, transform, options, record, delay, duration, *, cloud):
    count = len(data.points if cloud else data.vertices)
    if not 0 < count <= output.particles:
        raise ValueError(f"Point source has {count} particles. Preset allows {output.particles}")
    coords = geometry.positions(geometry.read(data.attributes["position"].data, "vector", 3), transform)
    mapped = getattr(options, "point_state", False)
    colors = None
    if mapped and options.point_color:
        colors = attribute(data, options.point_color, ("FLOAT_COLOR", "BYTE_COLOR"), "color", 4)
    elif cloud:
        layer = data.color_attributes.get("Color") or next(iter(data.color_attributes), None)
        colors = geometry.read(layer.data, "color", 4) if layer else None
    if cloud and options.attributes:
        record["point_source"] = geometry.gather_attributes(data, obj)
    key = "points" if cloud else "vertices"
    if not mapped:
        record[key] = output.emit(geometry.point_source(coords, colors), [], delay, duration, "CLOUD", count)
        return
    velocity = attribute(data, options.point_velocity, ("FLOAT_VECTOR",), "vector", 3)
    radius = attribute(data, options.point_radius, ("FLOAT",), "value", 1)
    life = attribute(data, options.point_lifetime, ("FLOAT",), "value", 1)
    linear = np.asarray(transform)[:3, :3]
    directions = np.tile((0., 1., 0.), (count, 1))
    speed = np.zeros(count)
    if velocity is not None:
        velocity = velocity @ linear.T
        speed = np.linalg.norm(velocity, axis=1)
        np.divide(velocity, speed[:, None], out=directions, where=speed[:, None] > 0)
    diameter = np.full(count, .035)
    if radius is not None:
        diameter = 2 * radius[:, 0] * abs(np.linalg.det(linear)) ** (1 / 3)
    lifetime = np.full(count, duration) if life is None else life[:, 0].astype(np.float64)
    if options.animation:
        # A sample replaces the previous state at its boundary.
        lifetime = np.minimum(lifetime, duration)
    if np.any(diameter <= 0) or np.any(lifetime <= 0):
        raise ValueError("Point radius and lifetime must be positive")
    if np.any(lifetime > 3600) or np.any(diameter > 4096) or np.any(speed > 65504):
        raise ValueError("Point limit exceeded (3600 s, 4096 block diameter, 65504 blocks/s)")
    # Keep every direction and RGBA in the vertex stream. Only actual emitter
    # constants require grouping. Never discretize attributes without consent.
    values = np.column_stack((speed, diameter, lifetime)).astype("<f4")
    keys, groups = np.unique(values, axis=0, return_inverse=True)
    groups = groups.ravel()
    if len(keys) + len(output.emitters) > 256:
        raise ValueError(f"{len(keys)} distinct speed/diameter/lifetime groups exceed remaining emitter "
                         "budget. Round these attributes in Geometry Nodes or split the clip")
    batches = []
    for i, (s, size, seconds) in enumerate(keys):
        index = np.flatnonzero(groups == i)
        mesh = geometry.point_source(coords[index], colors[index] if colors is not None else None, directions[index])
        emitter = output.emit(mesh, [], delay, duration, "CLOUD", len(index))
        output.emitters[-1].update(start_speed=float(s), width=float(size), height=float(size), lifetime=float(seconds))
        batches.append(dict(emitter=emitter, count=len(index), speed=float(s), diameter=float(size),
                            lifetime=float(seconds)))
    record[key] = batches[0]["emitter"]
    record[key + "_mapping"] = dict(mode="vertex_birth", samples=count, groups=batches,
        attributes={k: getattr(options, "point_" + k) for k in ("velocity", "radius", "color", "lifetime")},
        clip_to_sample=bool(options.animation))
    if options.attributes:
        record[key + "_mapping"]["group_by_point"] = groups.tolist()
