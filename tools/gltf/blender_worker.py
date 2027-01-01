"""Background-only worker. Calls Blender's installed glTF-Blender-IO codecs on staged bytes."""
import json
from pathlib import Path
from types import SimpleNamespace

import numpy as np


def fail(*args):
    raise ValueError(' '.join(str(v) for v in args))


def draco(job, data):
    from io_scene_gltf2.blender.imp.draco_compression_extension import decode_primitive
    specs = [SimpleNamespace(count=c, component_type=t, type=k, buffer_view=None)
             for c, t, k in job['accessors']]
    view = SimpleNamespace(buffer=0, byte_offset=0, byte_length=len(data), extensions={})
    context = SimpleNamespace(buffers={0: data}, import_user_extensions=[],
        data=SimpleNamespace(accessors=specs, buffers=[None], buffer_views=[view]),
        log=SimpleNamespace(error=fail, warning=fail))
    ids = job['attributes']
    prim = SimpleNamespace(indices=0, attributes={key: i for i, key in enumerate(ids, 1)},
                           extensions={'KHR_draco_mesh_compression': {'bufferView': 0, 'attributes': ids}})
    decode_primitive(context, prim)
    return [context.buffers[context.data.buffer_views[s.buffer_view].buffer] for s in specs]


def meshopt(job, data):
    from io_scene_gltf2.io.imp.gltf2_io_binary_meshopt import MeshoptDecoder
    spec = dict(job['spec'], byteOffset=0, buffer=0)
    view = SimpleNamespace(extensions={job['kind']: spec})
    context = SimpleNamespace(buffers={0: data}, data=SimpleNamespace(buffer_views=[view]))
    return [MeshoptDecoder.get_buffer_view(context, 0)]


def basis(job, path):
    from io_scene_gltf2.io.imp.gltf2_io_ktx import KtxDecoder
    width, height, pixels = KtxDecoder.decode_file(SimpleNamespace(), str(path))
    if (width, height) != (job['width'], job['height']):
        raise ValueError('KTX2 dimensions changed during decode')
    # Blender gives bottom-up floats. Keep glTF's top-row-first UV convention.
    pixels = np.asarray(pixels).reshape(height, width, 4)[::-1]
    return [np.rint(np.clip(pixels, 0., 1.) * 255).astype('u1').tobytes()]


def main():
    from io_scene_gltf2 import bl_info
    from bpy.app import version_string
    jobs = json.loads(Path('jobs.json').read_text(encoding='utf-8'))
    for i, job in enumerate(jobs):
        path = Path(f'{i}.bin')
        if job['kind'] == 'KHR_texture_basisu':
            outputs = basis(job, path)
        elif job['kind'] == 'KHR_draco_mesh_compression':
            outputs = draco(job, path.read_bytes())
        else:
            outputs = meshopt(job, path.read_bytes())
        for j, payload in enumerate(outputs):
            Path(f'{i}_{j}.raw').write_bytes(payload)
    Path('version.json').write_text(json.dumps({'blender': version_string, 'gltf_io': bl_info['version']}))


if __name__ == '__main__':
    main()
