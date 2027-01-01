"""Rebuild the original lighting test stage. Requires Python 3 and NumPy, no DCC."""
from pathlib import Path
import sys

import numpy as np

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / 'tools/blender/lumenfx_blender'))
from lfmesh import encode


def build():
    vertices, normals, tangents, colors, uv, indices = [], [], [], [], [], []

    def face(center, right, up, albedo):
        right, up = np.asarray(right), np.asarray(up)
        tangent = right / np.linalg.norm(right)
        normal = np.cross(tangent, up / np.linalg.norm(up))
        assert np.isclose(normal @ normal, 1)
        first = len(vertices)
        for u, v in [(0, 0), (1, 0), (1, 1), (0, 1)]:
            vertices.append(center + (u - .5) * right + (v - .5) * up)
            normals.append(normal)
            tangents.append(tangent)
            colors.append([*albedo, 1])
            uv.append([u, v])
        indices.extend(first + i for i in [0, 1, 2, 0, 2, 3])

    def block(center, size, tint):
        axes = np.diag(size)
        for axis in range(3):
            for sign in [-1, 1]:
                face(center + sign * axes[axis] / 2, sign * axes[(axis+1) % 3],
                     axes[(axis+2) % 3], tint)

    chalk = (.69, .68, .65)
    ash = (.23, .245, .27)
    # Floor at the effect origin, front left open for the camera.
    block([0, -.08, 0], [8.32, .16, 6.32], (.41, .43, .46))
    block([0, 2, -3.08], [8.32, 4, .16], chalk)
    for side in [-1, 1]:
        block([4.08*side, 2, 0], [.16, 4, 6], chalk)
        block([3.92*side, .1, 0], [.16, .2, 6], ash)
    # Offset baffles make a moving shadow easy to distinguish from a diffuse lobe.
    for i in range(7):
        block([-2.7 + .9*i, 3.75, -.45], [.15, .38, 5.1], ash)
    for x, z, height in [(-2, -.84, 1.53), (0, -.58, .59), (1.87, -1.29, 1.04)]:
        block([x, height/2, z], [1.04, height, 1.04], chalk)
        block([x, height+.044, z], [1.16, .088, 1.16], ash)
    # The open, double-sided shell catches highlights at different incident angles.
    for i in range(18):
        theta = i * np.pi / 9
        radial = np.array([np.cos(theta), 0, np.sin(theta)])
        center = [0, 1.35, -.58] + .41 * radial
        right = 2 * .41 * np.tan(np.pi/18) * np.array([np.sin(theta), 0, -np.cos(theta)])
        face(center, right, [0, 1.344, 0], chalk)
    return encode(vertices, normals, tangents, np.ones(len(vertices)), colors, [uv],
                  indices, [('plaster', len(indices))])


if __name__ == '__main__':
    target = ROOT / 'examples/gpu-lighting-pack/assets/lfx_lighting/lumenfx/meshes/studio.lfmesh'
    target.parent.mkdir(parents=True, exist_ok=True)
    target.write_bytes(build())
    print(f'{target.name}: {target.stat().st_size} bytes')
