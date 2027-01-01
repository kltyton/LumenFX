"""Bake independent GLB, glTF and LFMesh snapshots into a native effect and LFQ1 clock."""
import argparse
import json
import math
from pathlib import Path
import re
from tempfile import TemporaryDirectory

from ..assetkit.rig import (EMPTY, MAX_SEQUENCE_BYTES, SAMPLE, SEQUENCE_HEADER, STEP,
                            check_sequence, sequence_mesh)
from .document import check, integer
from .pack import bake, _json


def _source(base, frame):
    name = frame.get('source')
    check(isinstance(name, str) and name and not Path(name).is_absolute() and ':' not in name,
          'Expected a local snapshot path')
    path = (base / name).resolve()
    check(path.is_relative_to(base) and path.is_file(), 'Snapshot outside sequence folder or not found')
    check(path.suffix.lower() in ('.gltf', '.glb', '.lfmesh'), 'Expected glTF, GLB or LFMesh v3')
    return path


def _convert(path, frame, identifier, mode, blender, prefer_core):
    options = {k: integer(frame[k], k) for k in ('clip', 'scene', 'variant') if k in frame}
    if 'time' in frame:
        t = frame['time']
        check(type(t) in (int, float) and math.isfinite(t) and t >= 0, 'Invalid pose time')
        options['time'] = t
    if path.suffix.lower() == '.lfmesh':
        check(not options, 'Cannot sample an animation on a baked LFMesh')
        check(path.stat().st_size <= 64 << 20, 'LFMesh exceeds 64 MiB')
        return path.read_bytes(), None, {}, []
    # Use the normal converter for geometry, animated materials and optional external codecs.
    # Isolating per-snapshot names also keeps two independent glTF image_0 textures distinct.
    ns, key = identifier.split(':')
    with TemporaryDirectory() as folder:
        pack = Path(folder) / 'pose'
        result = bake(path, pack, identifier, material_mode=mode, blender=blender, prefer_core=prefer_core, **options)
        root = pack / 'assets' / ns
        src = (root / 'lumenfx/meshes' / key / 'frame_000.lfmesh').read_bytes()
        native = json.loads((root / 'lumenfx/effects' / (key + '.json')).read_bytes())
        extra = {file.relative_to(root).as_posix(): file.read_bytes() for category in ('shaders', 'textures')
                 for file in (root / category).rglob('*') if file.is_file()}
        notes = result['warnings']
        if result['lights'] or result['cameras']:
            notes.append('Only geometry and materials are sequenced. Camera and light tracks were omitted.')
        return src, native['materials'], extra, notes


def bake_sequence(source, output, identifier, *, material_mode='core', blender=None, prefer_core=False,
                  gpu_mib=256):
    """All validation, including the linked LFMesh budget, precedes writing the output."""
    check(re.fullmatch(r'[a-z0-9_][a-z0-9_.-]*:[a-z0-9_][a-z0-9_.-]*(/[a-z0-9_][a-z0-9_.-]*)*',
                       identifier) and not any(p.endswith('.') for p in identifier.replace(':', '/').split('/')),
          'Expected namespace:path')
    check(material_mode in ('core', 'studio'), 'Invalid material mode')
    budget = integer(gpu_mib, 'gpu_mib', 1, 256) << 20
    output, source = Path(output), Path(source).resolve()
    check(not output.exists(), 'Choose a new output directory')
    check(source.stat().st_size <= 1 << 20, 'Sequence manifest exceeds 1 MiB')
    doc = json.loads(source.read_text(encoding='utf-8-sig'))
    check(isinstance(doc, dict) and set(doc) == {'version', 'frames'} and type(doc['version']) is int
          and doc['version'] == 1 and isinstance(doc['frames'], list) and 1 <= len(doc['frames']) <= 256,
          'Expected a version 1 sequence with 1..256 frames')
    ns, key = identifier.split(':')
    prefix = f'assets/{ns}/'
    root = f'{prefix}lumenfx/meshes/{key}'
    files, materials, emitters, keys = {}, {}, [], []
    snapshots, unique, records, warnings = {}, {}, [], set()
    resident, sections, total, end = 0, 0, 0, 0.
    for i, frame in enumerate(doc['frames']):
        check(isinstance(frame, dict) and set(frame) <= {'source', 'duration', 'empty', 'time', 'clip', 'scene', 'variant'},
              f'Invalid frame {i}')
        dt = frame.get('duration')
        check(type(dt) in (int, float) and dt > 0 and end < end + dt <= 86400, f'Invalid duration at frame {i}')
        start, end = end, end + dt
        if 'empty' in frame:
            check(frame['empty'] is True and len(frame) == 2, 'An empty frame has only duration and empty:true')
            keys.append(STEP.pack(end, EMPTY))
            continue
        path = _source(source.parent, frame)
        snapshot = json.dumps({k: v for k, v in frame.items() if k != 'duration'}, sort_keys=True, allow_nan=False)
        if snapshot not in snapshots:
            label = f'pose_{i:03}'
            data, defs, extra, notes = _convert(path, frame, f'{identifier}/{label}', material_mode, blender, prefer_core)
            warnings.update(notes)
            record, slots, _ = sequence_mesh(data)
            digest = record[-1]
            if digest not in unique:
                total += len(data)
                resident += record[4]
                sections += len(slots)
                check(resident <= budget, f'Frame {i} exceeds the requested GPU budget ({resident} bytes)')
                check(sections <= 8192, 'LFQ1 section budget')
                unique[digest] = len(records)
                files[f'{root}/frame_{len(records):03}.lfmesh'] = data
                records.append(SAMPLE.pack(*record))
            for rel, content in extra.items():
                files[prefix + rel] = content
                total += len(content)
            check(total <= MAX_SEQUENCE_BYTES, 'Sequence and texture payload exceeds 256 MiB')
            if defs is None:
                warnings.add('Raw LFMesh uses vertex color and an opaque material. No textures or shader are embedded.')
                materials['vertex_color'] = dict(blend='opaque', depth_write=True, cull=False)
                names = ['vertex_color'] * len(set(slots))
            else:
                names = [f'{label}_{name}' for name in dict.fromkeys(slots)]
                materials.update({f'{label}_{name}': value for name, value in defs.items()})
            check(len(materials) <= 1024, 'Too many material definitions')
            snapshots[snapshot] = unique[digest], names
        slot, names = snapshots[snapshot]
        keys.append(STEP.pack(end, slot))
        entry = dict(asset=f'{identifier}/frame_{slot:03}',
                     materials=[dict(material=name, default_material=name) for name in names])
        emitters.append(dict(name=f'step_{i:03}', renderer='mesh', material=names[0], local_space=True,
                             loop=True, rate=0, max_particles=1, start_speed=0, lifetime=dt, width=1, height=1,
                             bursts=[dict(time=start, min=1, max=1, cycles=1)], mesh=dict(entries=[entry])))
    check(records, 'Sequence requires at least one visible sample')
    for emitter in emitters:
        emitter['duration'] = end
    index = SEQUENCE_HEADER.pack(b'LFQ1', len(keys), len(records)) + b''.join(records + keys)
    files[root + '.lfsequence'] = index
    report = check_sequence(index, root, files, set(), set(), set())
    check(report['linked'], 'Missing sequence mesh')
    files[f'{prefix}lumenfx/effects/{key}.json'] = _json(dict(format_version=1, materials=materials, emitters=emitters))
    files['pack.mcmeta'] = _json(dict(pack=dict(pack_format=34, min_format=15, max_format=200, description=identifier,
                                               supported_formats=dict(min_inclusive=15, max_inclusive=200))))
    report.update(effect=identifier, warnings=sorted(warnings), bytes=sum(map(len, files.values())))
    check(report['bytes'] <= MAX_SEQUENCE_BYTES, 'Sequence pack exceeds 256 MiB')
    output.mkdir(parents=True)
    for rel, data in files.items():
        target = output / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open('xb') as stream:
            stream.write(data)
    return report


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', help='Local JSON manifest')
    parser.add_argument('output', help='New resource pack folder')
    parser.add_argument('--id', dest='identifier', required=True)
    parser.add_argument('--material-mode', choices=('core', 'studio'), default='core')
    parser.add_argument('--gpu-mib', type=int, default=256, help='Resident geometry limit in MiB')
    parser.add_argument('--blender', help='Trusted executable for compressed glTF inputs')
    parser.add_argument('--prefer-core', action='store_true')
    try:
        print(json.dumps(bake_sequence(**vars(parser.parse_args())), indent=2, allow_nan=False))
    except (ValueError, OSError, LookupError, TypeError, OverflowError, ImportError) as exc:
        parser.error(f'{type(exc).__name__}: {exc}')
