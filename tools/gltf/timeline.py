"""Author-side animation layers and fixed-time socket events for the glTF baker."""
from dataclasses import dataclass
import json
import math
from pathlib import Path
import re

import numpy as np

from .document import check, integer
from .channels import point_emitter
from .motion import vector


def _fields(obj, allowed, label):
    check(isinstance(obj, dict), f'{label} must be an object')
    unknown = obj.keys() - set(allowed.split())
    check(not unknown, f'{label}: unknown fields {sorted(unknown)}')


def _scalar(value, label, maximum):
    check(type(value) in (int, float) and 0 <= value <= maximum and math.isfinite(value),
          f'{label} must be in [0, {maximum}]')
    return float(value)


@dataclass(frozen=True)
class Layer:
    clip: int
    start: float
    end: float
    offset: float
    speed: float
    period: float
    peak: float
    rise: float
    fall: float
    smooth: bool
    mask: frozenset | None

    def sample(self, seconds):
        elapsed = seconds - self.start
        if elapsed < 0 or seconds > self.end:
            return None
        value = 1.
        if self.rise:
            value = min(value, elapsed / self.rise)
        if self.fall:
            value = min(value, (self.end - seconds) / self.fall)
        if self.smooth:
            value = value * value * (3 - 2 * value)
        local = self.offset + self.speed * elapsed
        if self.period:
            local %= self.period
        return self.clip, local, value * self.peak, self.mask


class Timeline:
    """A bounded sidecar. There is no expression evaluation or asset-side script support."""
    def __init__(self, scene, source):
        if not isinstance(source, dict):
            path = Path(source)
            check(path.is_file() and path.stat().st_size <= 1024**2, 'Expected a timeline file up to 1 MiB')
            source = json.loads(path.read_bytes())
        _fields(source, 'version duration layers events', 'timeline')
        integer(source.get('version'), 'timeline version', 1, 1)
        self.duration = _scalar(source.get('duration'), 'duration', 3600)
        check(self.duration > 0, 'Timeline must have positive duration')
        self.scene = scene
        self.selected = {i for i, _ in scene.order}
        self.names = {}
        for i in self.selected:
            name = scene.nodes[i].get('name')
            if name:
                self.names.setdefault(name, []).append(i)
        layers, events = source.get('layers'), source.get('events', [])
        check(isinstance(layers, list) and 1 <= len(layers) <= 16, 'Expected 1..16 animation layers')
        check(isinstance(events, list) and len(events) <= 128, 'Expected at most 128 events')
        self.layers = [self._layer(row, i) for i, row in enumerate(layers)]
        self.events = sorted((self._event(row, i) for i, row in enumerate(events)), key=lambda e: e['time'])

    def _node(self, ref, label):
        if isinstance(ref, str):
            matches = self.names.get(ref, [])
            check(len(matches) == 1, f'{label}: absent or ambiguous node name {ref!r}')
            return matches[0]
        check(type(ref) is int and ref in self.selected, f'{label}: node {ref!r} absent from selected scene')
        return ref

    def _mask(self, row, label):
        if 'nodes' not in row and 'branches' not in row:
            return None
        exact, roots = row.get('nodes', []), row.get('branches', [])
        check(isinstance(exact, list) and isinstance(roots, list) and (exact or roots),
              f'{label}: expected nonempty nodes or branches')
        nodes = {self._node(ref, label) for ref in exact}
        branches = {self._node(ref, label) for ref in roots}
        # Parent-before-child order means overlapping subtrees are expanded only once.
        for node, parent in self.scene.order:
            if parent in branches:
                branches.add(node)
        return frozenset(nodes | branches)

    def _layer(self, row, i):
        label = f'layer {i}'
        _fields(row, 'clip start end offset speed loop weight fade_in fade_out curve nodes branches', label)
        clip = integer(row.get('clip'), label + ' clip')
        period = self.scene.duration(clip)
        start = _scalar(row.get('start', 0), label + ' start', self.duration)
        end = _scalar(row.get('end', self.duration), label + ' end', self.duration)
        rise = _scalar(row.get('fade_in', 0), label + ' fade_in', self.duration)
        fall = _scalar(row.get('fade_out', 0), label + ' fade_out', self.duration)
        check(start < end and rise + fall <= end - start + 1e-12, f'{label}: invalid interval or overlapping fades')
        speed = _scalar(row.get('speed', 1), label + ' speed', 64)
        offset = _scalar(row.get('offset', 0), label + ' offset', 3600)
        peak = _scalar(row.get('weight', 1), label + ' weight', 1)
        curve = row.get('curve', 'linear')
        check(curve in ('linear', 'smooth'), f'{label}: invalid curve')
        loop = row.get('loop', False)
        check(type(loop) is bool and (not loop or period > 0), f'{label}: invalid loop or zero-length clip')
        mask = self._mask(row, label)
        check(any((mask is None and n in self.scene.selected_sources) if isinstance(n, tuple)
                  else (n in self.selected and (mask is None or n in mask)) for n, _ in self.scene.clip(clip)),
              f'{label}: no targeted animation channels in selected scene')
        return Layer(clip, start, end, offset, speed, period if loop else 0, peak, rise, fall, curve == 'smooth', mask)

    def _event(self, row, i):
        label = f'event {i}'
        _fields(row, 'time name node offset flash', label)
        t = _scalar(row.get('time'), label + ' time', self.duration)
        check(t < self.duration, f'{label}: event at loop end would duplicate the next cycle')
        name = row.get('name')
        check(isinstance(name, str) and re.fullmatch(r'[a-z0-9_.-]{1,64}', name), f'{label}: invalid name')
        node = self._node(row.get('node'), label)
        offset = vector(row.get('offset', [0]*3), 3)
        event = {'name': name, 'time': t, 'node': node, 'offset': offset.tolist()}
        if 'flash' in row:
            flash = row['flash']
            _fields(flash, 'color radius lifetime', label + ' flash')
            rgb = vector(flash.get('color', [1]*3), 3)
            radius = _scalar(flash.get('radius', 3), label + ' radius', 64)
            lifetime = _scalar(flash.get('lifetime', .1), label + ' lifetime', self.duration)
            check(np.all((rgb >= 0) & (rgb <= 64)) and radius > 0 and lifetime > 0,
                  f'{label}: invalid flash')
            event['flash'] = {'color': rgb.tolist(), 'radius': radius, 'lifetime': lifetime}
        return event

    def pose(self, t):
        _scalar(t, 'timeline time', self.duration)
        active = (layer.sample(t) for layer in self.layers if layer.start <= t < layer.end
                  or t == self.duration == layer.end)
        return self.scene.blended(active)

    def emit(self, emitters, start, playback, duration):
        """Event anchors use the true event instant, even between baked mesh frames."""
        result = []
        for i, event in enumerate(self.events):
            t = event['time']
            if t < start or (not playback and t != start):
                continue
            world = self.pose(t).worlds[event['node']]
            point = (world @ [*event['offset'], 1])[:3].tolist()
            marker = dict(event, seconds=t - start, position=point)
            result.append(marker)
            if not playback or 'flash' not in event:
                continue
            flash = event['flash']
            check(len(emitters) < 256, 'Timeline events exceed 256 combined emitters')
            check(flash['lifetime'] <= duration, 'Flash lifetime exceeds trimmed loop duration')
            marker['emitter'] = f"event_{i}_{event['name']}"
            emitters.append(point_emitter(marker['emitter'], point, flash['color'], flash['radius'],
                                          t - start, flash['lifetime'], duration))
        return {'duration': self.duration, 'layers': len(self.layers), 'events': result}
