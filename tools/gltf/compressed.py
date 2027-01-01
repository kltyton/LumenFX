"""Opt-in external codec adapter. Never import a model as a .blend or run asset code."""
import json
import os
from pathlib import Path
import struct
import subprocess
from tempfile import TemporaryDirectory

from .document import check, integer, item, LIMIT

DRACO = 'KHR_draco_mesh_compression'
BASIS = 'KHR_texture_basisu'
MESHOPT = ('EXT_meshopt_compression', 'KHR_meshopt_compression')
CODECS = {DRACO, BASIS, *MESHOPT}


def _draco(doc, prim, ext):
    check(prim.get('mode', 4) == 4 and 'indices' in prim, 'Expected an indexed Draco triangle mesh')
    ids = ext['attributes']
    check('POSITION' in ids and len(set(ids.values())) == len(ids), 'Invalid Draco attribute IDs')
    for key, value in ids.items():
        check(key in prim['attributes'], f'Missing Draco attribute {key}')
        integer(value, 'Draco attribute ID')
    specs, targets, sizes = [], [], []
    for i in [prim['indices'], *(prim['attributes'][k] for k in ids)]:
        spec = item(doc.root['accessors'], i, 'Draco accessor')
        count = integer(spec['count'], 'Draco count', 1, 500_000 if specs else 3_000_000)
        kind = spec['type']
        code = spec['componentType']
        check('sparse' not in spec and ((not specs and kind == 'SCALAR' and code in (5121, 5123, 5125))
              or (specs and kind in ('SCALAR', 'VEC2', 'VEC3', 'VEC4') and code in
                  (5120, 5121, 5122, 5123, 5126))), 'Invalid Draco accessor format')
        specs.append([count, code, kind])
        targets.append(spec)
        sizes.append(count * {'SCALAR': 1, 'VEC2': 2, 'VEC3': 3, 'VEC4': 4}[kind] *
                     {5120: 1, 5121: 1, 5122: 2, 5123: 2, 5125: 4, 5126: 4}[code])
    raw = doc.view(ext['bufferView'])[0]
    check(bytes(raw[:5]) == b'DRACO', 'Missing Draco marker')
    return {'kind': DRACO, 'attributes': ids, 'accessors': specs}, raw, sizes, targets


def _meshopt(doc, view, key, ext):
    count = integer(ext['count'], 'meshopt count', 1, 4_000_000)
    stride = integer(ext['byteStride'], 'meshopt stride', 2, 256)
    n = integer(ext['byteLength'], 'compressed size', 1)
    offset = integer(ext.get('byteOffset', 0))
    data = item(doc.buffers, ext['buffer'], 'meshopt buffer')[offset:offset+n]
    check(len(data) == n and count * stride == view['byteLength'] and
          view.get('byteStride', stride) == stride, 'Invalid meshopt view size or stride')
    mode, filt = ext['mode'], ext.get('filter', 'NONE')
    if mode == 'ATTRIBUTES':
        check(stride % 4 == 0 and (filt in ('NONE', 'EXPONENTIAL') or
              (filt == 'OCTAHEDRAL' and stride in (4, 8)) or (filt == 'QUATERNION' and stride == 8)),
              f'Unsupported meshopt filter/stride: {filt}/{stride}')
    else:
        check((mode == 'INDICES' or (mode == 'TRIANGLES' and count % 3 == 0))
              and stride in (2, 4) and filt == 'NONE', 'Invalid meshopt index layout')
    spec = dict(byteLength=n, count=count, byteStride=stride, mode=mode)
    if filt != 'NONE':
        spec['filter'] = filt
    return {'kind': key, 'spec': spec}, data, [count*stride], [view]


def _basis(doc, index):
    source = item(doc.root['images'], index, 'KTX image')
    data = doc.uri(source['uri']) if 'uri' in source else doc.view(source['bufferView'])[0]
    check(len(data) >= 80 and bytes(data[:12]) == b'\xabKTX 20\xbb\r\n\x1a\n', 'Invalid KTX2 signature')
    width, height, depth, layers, faces, mips = struct.unpack_from('<6I', data, 20)
    check(width and height and width * height <= 32_000_000 and depth == layers == 0 and faces == 1
          and mips <= 32, 'Expected a bounded, 2D KTX2 texture')
    return {'kind': BASIS, 'width': width, 'height': height}, data, [width*height*4], [index]


def _jobs(doc, selected):
    for view in doc.root.get('bufferViews', []):
        for key in MESHOPT:
            ext = view.get('extensions', {}).get(key)
            if ext and key in selected:
                yield _meshopt(doc, view, key, ext)
    if DRACO in selected:
        for mesh in doc.root.get('meshes', []):
            for prim in mesh['primitives']:
                ext = prim.get('extensions', {}).get(DRACO)
                if ext:
                    yield _draco(doc, prim, ext)
    if BASIS in selected:
        seen = set()
        for tex in doc.root.get('textures', []):
            ext = tex.get('extensions', {}).get(BASIS)
            if ext and ext['source'] not in seen:
                seen.add(ext['source'])
                yield _basis(doc, ext['source'])


def _run(folder, blender):
    exe = Path(blender).resolve(strict=True)
    worker = Path(__file__).resolve().with_name('blender_worker.py')
    env = dict(os.environ, BLENDER_USER_RESOURCES=str(folder/'user'), BLENDER_USER_CONFIG=str(folder/'config'),
               BLENDER_USER_SCRIPTS=str(folder/'scripts'), TEMP=str(folder), TMP=str(folder))
    try:
        proc = subprocess.run([str(exe), '--factory-startup', '--disable-autoexec', '--background',
                               '--python-exit-code', '1', '--python', str(worker)],
                              cwd=folder, env=env, timeout=180, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                              stderr=subprocess.STDOUT, creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))
    except subprocess.TimeoutExpired as exc:
        raise ValueError('Blender codec timeout after 180 seconds') from exc
    check(proc.returncode == 0, 'Blender codec failed: ' + proc.stdout[-1500:].decode('utf-8', errors='replace'))
    return json.loads((folder/'version.json').read_text())


def decode(doc, blender, prefer_core=False):
    required = set(doc.root.get('extensionsRequired', []))
    selected = CODECS & (required | (set() if prefer_core else set(doc.root.get('extensionsUsed', []))))
    check(blender or not required & CODECS, 'Required extensions need --blender PATH: ' + str(sorted(required & CODECS)))
    doc.basis = {}
    if not blender or not selected:
        return {}
    with TemporaryDirectory(prefix='lfx-codecs-') as stage:
        folder, tasks, requested = Path(stage), [], 0
        for info, data, sizes, destinations in _jobs(doc, selected):
            requested += len(data)
            doc.bytes_left -= sum(sizes)
            check(requested <= LIMIT and doc.bytes_left >= 0 and len(tasks) < 4096, 'Codec budget exceeded')
            (folder/f'{len(tasks)}.bin').write_bytes(data)
            tasks.append((info, sizes, destinations))
        if not tasks:
            return {}
        (folder/'jobs.json').write_text(json.dumps([j[0] for j in tasks]), encoding='utf-8')
        report = _run(folder, blender)
        report['decoded'] = {}
        for i, (info, sizes, destinations) in enumerate(tasks):
            kind = info['kind']
            report['decoded'][kind] = report['decoded'].get(kind, 0) + 1
            for j, (size, target) in enumerate(zip(sizes, destinations)):
                path = folder/f'{i}_{j}.raw'
                check(path.stat().st_size == size, f'{kind} decoded size mismatch')
                data = path.read_bytes()
                if kind == BASIS:
                    doc.basis[target] = (info['width'], info['height']), data
                    continue
                view = dict(buffer=len(doc.buffers), byteLength=size)
                doc.buffers.append(memoryview(data))
                if kind == DRACO:
                    target.update(bufferView=len(doc.root['bufferViews']), byteOffset=0)
                    doc.root['bufferViews'].append(view)
                else:
                    target.update(view, byteOffset=0)
        return report
