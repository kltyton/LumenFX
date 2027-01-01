# SPDX-License-Identifier: MIT
"""Portable light proxy resources used by the Blender and glTF exporters."""
import math

import numpy as np


def cone(forward, inner, outer):
    """Build an orthonormal frame for a circular cone with full widths in degrees."""
    direction = np.asarray(forward, dtype=np.float64)
    length = np.linalg.norm(direction)
    if direction.shape != (3,) or not math.isfinite(length) or length < 1e-10:
        raise ValueError("Spot direction needs a nonzero local Z axis")
    if not 0 <= inner <= outer or not math.isfinite(outer):
        raise ValueError("Invalid spot cone widths")
    outer = max(1., min(179., outer))
    direction = direction / length
    up = np.array([0., 1., 0.] if abs(direction[1]) < .99 else [1., 0., 0.])
    up -= direction * (direction @ up)
    up /= np.linalg.norm(up)
    return dict(type="spot", forward=direction.tolist(), up=up.tolist(),
                inner_angle=min(inner, outer), outer_angle=outer, shadows="none")


def emitter(name, position, color, intensity, radius, profile, time, lifetime, duration, *, loop):
    lights = dict(ratio=1, maximum=1, random_distribution=False, color=color, radius=radius,
                  intensity=intensity, use_particle_color=False, size_affects_range=False,
                  alpha_affects_intensity=False, profile=profile)
    return dict(name=name, renderer="simulation", local_space=True, duration=duration,
                loop=loop, max_particles=1, rate=0, start_speed=0, lifetime=lifetime,
                shape=dict(type="point", unity=dict(position=position, rotation=[0, 0, 0, 1])),
                bursts=[dict(time=time, count=1)], unity_renderer=dict(lights=lights))
