"""Node transforms, animation sampling and joint palettes in glTF scene space."""
import math
import re

import numpy as np

from .document import check, item
from . import pointers


def vector(data, n):
    v = np.asarray(data, dtype=np.float64)
    check(v.shape == (n,) and np.isfinite(v).all(), f'Expected a finite {n}-vector')
    return v


def unit(v):
    length = np.linalg.norm(v)
    check(np.isfinite(length) and length > 1e-10, 'Invalid quaternion')
    return v / length


def slerp(a, b, t):
    a, b = unit(a), unit(b)
    dot = a @ b
    if dot < 0:
        b, dot = -b, -dot
    if dot > .9995:
        return unit(a + t * (b - a))
    angle = math.acos(dot)
    return (a * math.sin(angle * (1 - t)) + b * math.sin(angle * t)) / math.sin(angle)


def matrix(node):
    if 'matrix' in node:
        check(not any(k in node for k in ('translation', 'rotation', 'scale')), 'Matrix node also has TRS')
        return vector(node['matrix'], 16).reshape(4, 4).T
    x, y, z, w = unit(vector(node.get('rotation', (0, 0, 0, 1)), 4))
    result = np.eye(4)
    result[:3, :3] = np.array([
        [1-2*(y*y+z*z), 2*(x*y-w*z), 2*(x*z+w*y)],
        [2*(x*y+w*z), 1-2*(x*x+z*z), 2*(y*z-w*x)],
        [2*(x*z-w*y), 2*(y*z+w*x), 1-2*(x*x+y*y)]
    ]) * vector(node.get('scale', (1, 1, 1)), 3)
    result[:3, 3] = vector(node.get('translation', (0, 0, 0)), 3)
    return result


def interpolation(times, values, t, mode, quaternion):
    # The cubic sampler stores [in tangent, value, out tangent] for each key.
    i = max(0, int(np.searchsorted(times, t, side='right')) - 1)
    first = values[i, 1 if mode == 'CUBICSPLINE' else 0].astype(float, copy=False)
    if mode == 'STEP' or i == len(times)-1 or t <= times[i]:
        return unit(first) if quaternion else first
    dt = float(times[i+1]) - float(times[i])
    u = (t - float(times[i])) / dt
    if mode == 'LINEAR':
        last = values[i+1, 0]
        return slerp(first, last, u) if quaternion else first + u * (last - first)
    a = u*u*(3-2*u)
    v = (1-a)*first + a*values[i+1, 1] + dt*u*(1-u)*((1-u)*values[i, 2] - u*values[i+1, 0])
    return unit(v) if quaternion else v


class Scene:
    def __init__(self, document, scene=None, variant=None):
        self.doc = document
        root = document.root
        self.nodes = root.get('nodes', [])
        check(0 < len(self.nodes) <= 65536, 'Scene requires 1..65536 nodes')
        self.parents = {}
        for parent, node in enumerate(self.nodes):
            for child in node.get('children', []):
                item(self.nodes, child, 'child')
                check(child not in self.parents, 'Node has multiple parents')
                self.parents[child] = parent
        roots = [i for i in range(len(self.nodes)) if i not in self.parents]
        if scene is not None or 'scenes' in root:
            selected = root.get('scene', 0) if scene is None else scene
            roots = item(root['scenes'], selected, 'scene').get('nodes', [])
        self.order = []
        pending = [(i, None) for i in reversed(roots)]
        seen = set()
        while pending:
            i, parent = pending.pop()
            node = item(self.nodes, i, 'node')
            check(i not in seen and self.parents.get(i) == parent, 'Cycle, duplicate or non-root in scene')
            seen.add(i)
            self.order.append((i, parent))
            pending.extend((child, i) for child in reversed(node.get('children', [])))
        check(self.order, 'Empty scene or cycle in nodes')
        self.channels = {}
        self.light_sources = root.get('extensions', {}).get('KHR_lights_punctual', {}).get('lights', [])
        self.sources = {'light': self.light_sources, 'material': root.get('materials', []),
                        'camera': root.get('cameras', [])}
        self.selected_sources = set()
        seen_meshes = set()
        for i, _ in self.order:
            node = self.nodes[i]
            binding = node.get('extensions', {}).get('KHR_lights_punctual')
            if binding is not None:
                self.selected_sources.add(('light', binding['light']))
            if 'camera' in node:
                self.selected_sources.add(('camera', node['camera']))
            if 'mesh' in node and node['mesh'] not in seen_meshes:
                seen_meshes.add(node['mesh'])
                for prim in item(root['meshes'], node['mesh'], 'mesh')['primitives']:
                    index = pointers.material_index(prim, variant)
                    if index is not None:
                        self.selected_sources.add(('material', index))

    def weights(self, node):
        mesh = item(self.doc.root['meshes'], node['mesh'], 'mesh')
        count = len(mesh['primitives'][0].get('targets', []))
        return vector(node.get('weights', mesh.get('weights', [0] * count)), count)

    def _target(self, target):
        if target['path'] != 'pointer':
            return target['node'], target['path']
        pointer = target['extensions']['KHR_animation_pointer']['pointer']
        check('node' not in target, 'Animation pointer must not specify a target node')
        node = re.fullmatch(r'/nodes/(0|[1-9][0-9]*)/(translation|rotation|scale|weights(?:/(?:0|[1-9][0-9]*))?)', pointer)
        if node:
            return int(node[1]), node[2]
        return pointers.parse(pointer, self.sources)

    def clip(self, index):
        if index is None:
            return {}
        if index in self.channels:
            return self.channels[index]
        clip = item(self.doc.root['animations'], index, 'clip')
        tracks, partial_weights = {}, set()
        for channel in clip['channels']:
            pointer = channel['target']['path'] == 'pointer'
            i, path = self._target(channel['target'])
            check((i, path) not in tracks, f'Duplicate channel {i}.{path}')
            if isinstance(i, tuple):
                dim = pointers.width(i[0], path)
            else:
                node = item(self.nodes, i, 'target node')
                partial = pointer and path.startswith('weights/')
                check((path in ('translation', 'rotation', 'scale', 'weights') or partial)
                      and ('matrix' not in node or (pointer and path not in ('rotation', 'scale'))),
                      f'Unsupported channel {i}.{path}')
                if partial:
                    check((i, 'weights') not in tracks, 'Overlapping morph channels')
                    check(int(path[8:]) < len(self.weights(node)), 'Morph weight index out of bounds')
                    partial_weights.add(i)
                    dim = 1
                elif path == 'weights':
                    check(i not in partial_weights, 'Overlapping morph channels')
                    dim = len(self.weights(node))
                    check(dim > 0, 'No morph targets')
                else:
                    dim = 4 if path == 'rotation' else 3
            sampler = item(clip['samplers'], channel['sampler'], 'sampler')
            mode = sampler.get('interpolation', 'LINEAR')
            check(mode in ('LINEAR', 'STEP', 'CUBICSPLINE'), f'Unsupported interpolation {mode}')
            times = self.doc.accessor(sampler['input'], 'SCALAR', [5126])[:, 0]
            check(times[0] >= 0 and np.all(times[1:] > times[:-1]), 'Invalid keyframe times')
            kind = 'SCALAR' if path == 'weights' or dim == 1 else 'VEC' + str(dim)
            values = self.doc.accessor(sampler['output'], kind)
            check(pointer or values.dtype.kind == 'f', 'Animation values require float or normalized components')
            check(values.size == len(times) * (3 if mode == 'CUBICSPLINE' else 1) * dim,
                  f'Wrong output length for {i}.{path}')
            tracks[i, path] = times, values.reshape(len(times), 3 if mode == 'CUBICSPLINE' else 1, dim), mode
        check(tracks, 'Empty clip')
        self.channels[index] = tracks
        return tracks

    def duration(self, clip):
        return max((float(times[-1]) for times, _, _ in self.clip(clip).values()), default=0)

    def pose(self, t, clip=None, overlay=None, mix=1., mask=None):
        check(np.isfinite(t) and t >= 0 and 0 <= mix <= 1, 'Invalid time or blend weight')
        return self.blended(((clip, t, 1., None), (overlay, t, mix, mask)))

    def blended(self, layers):
        """Ordered local-space channels. Parent composition is deferred until all layers are mixed."""
        locals_ = {}
        shared = {key: {} for key in self.sources}
        material_keys = {}
        for index, t, mix, mask in layers:
            check(np.isfinite(t) and t >= 0 and 0 <= mix <= 1, 'Invalid time or blend weight')
            for (i, path), (times, values, mode) in self.clip(index).items():
                if mix == 0 or (mask is not None and i not in mask):
                    continue
                value = interpolation(times, values, t, mode, path == 'rotation')
                if isinstance(i, tuple):
                    kind, source_id = i
                    source = shared[kind].get(source_id, self.sources[kind][source_id])
                    shared[kind][source_id], result = pointers.blend(source, kind, path, value, mix)
                    if kind == 'material':
                        material_keys.setdefault(source_id, {})[path] = result
                    continue
                current = locals_.setdefault(i, self.nodes[i].copy())
                if path.startswith('weights/'):
                    weights = self.weights(current).copy()
                    k = int(path[8:])
                    weights[k] += mix * (value[0] - weights[k])
                    current['weights'] = weights
                    continue
                if path == 'translation' and 'matrix' in current:
                    m = vector(current['matrix'], 16).copy()
                    m[12:15] += mix * (value - m[12:15])
                    current['matrix'] = m
                    continue
                if mix < 1:
                    if path == 'weights':
                        original = self.weights(current)
                    else:
                        default = {'translation': [0]*3, 'rotation': [0, 0, 0, 1], 'scale': [1]*3}[path]
                        original = vector(current.get(path, default), len(default))
                    value = slerp(original, value, mix) if path == 'rotation' else original + mix * (value - original)
                current[path] = value
        worlds = {}
        for i, parent in self.order:
            local = matrix(locals_.get(i, self.nodes[i]))
            worlds[i] = local if parent is None else worlds[parent] @ local
        return Pose(self, worlds, locals_, shared, material_keys)


class Pose:
    def __init__(self, scene, worlds, locals_, shared, material_keys):
        self.scene = scene
        self.worlds = worlds
        self.locals = locals_
        self.lights = shared['light']
        self.materials = shared['material']
        self.material_keys = material_keys
        self.cameras = shared['camera']
        self.palettes = {}

    def palette(self, index):
        if index not in self.palettes:
            doc = self.scene.doc
            skin = item(doc.root['skins'], index, 'skin')
            joints = skin['joints']
            check(joints and all(type(i) is int and i in self.worlds for i in joints),
                  'Joint absent from selected scene')
            matrices = np.array([self.worlds[i] for i in joints])
            if 'inverseBindMatrices' in skin:
                bind = doc.accessor(skin['inverseBindMatrices'], 'MAT4', [5126])
                check(len(bind) >= len(joints), 'Too few inverse bind matrices')
                matrices = matrices @ bind[:len(joints)].reshape(-1, 4, 4).transpose(0, 2, 1)
            self.palettes[index] = matrices
        return self.palettes[index]
