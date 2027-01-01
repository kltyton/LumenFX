"""Convert a selected glTF material into an editable, stand-alone sprite project."""
import argparse
import json
import math
from pathlib import Path
import re
from tempfile import TemporaryDirectory

from .channels import sampler
from .document import Document, check, integer, item
from .pack import Materials


def scalar(value, low=0, high=1):
    check(type(value) in (int, float) and low <= value <= high, f'Invalid scalar {value}')
    return value


def vec(values, length, low=0, high=1):
    check(isinstance(values, list) and len(values) == length, f'Expected {length} coordinates')
    return [scalar(v, low, high) for v in values]


class MaterialGraph:
    """Use the same document, image and sampler decoders as the mesh exporter."""

    def __init__(self, doc, identifier):
        check(len(identifier) <= 210 and re.fullmatch(
            r'[a-z0-9_-][a-z0-9_.-]*:[a-z0-9_-][a-z0-9_.-]*(/[a-z0-9_-][a-z0-9_.-]*)*', identifier)
            and all(not p.endswith('.') and not re.match(r'^(aux|con|prn|nul|lpt\d|com\d)(\.|$)', p)
                    for p in re.split('[:/]', identifier)), 'Expected a portable namespace:path')
        self.id = identifier
        ns, name = identifier.split(':')
        self.prefix = f'{ns}:textures/vfx/{name}/'
        self.messages = set()
        self.maps = Materials(doc, None, self.messages)
        self.nodes, self.positions, self.rows, self.refs = [], {}, {}, {}
        self.taps = 0

    def emit(self, op, **ports):
        index = len(self.nodes)
        check(index < 128, 'Material exceeds the graph instruction budget')
        key = f'{op}_{index}'
        col = 1 + max((self.positions[x['ref']] for x in ports.values()
                       if isinstance(x, dict) and 'ref' in x), default=-1)
        row = self.rows.get(col, 0)
        self.rows[col], self.positions[key] = row + 1, col
        self.nodes.append(dict(id=key, op=op, at=[30+col*265, 30+row*375], **{'in': ports}))
        return {'ref': key}

    def sample(self, info, decode='raw'):
        extensions = info.get('extensions', {})
        check(set(extensions) <= {'KHR_texture_transform'}, 'Unsupported texture info extension')
        xf = extensions.get('KHR_texture_transform', {})
        channel = integer(xf.get('texCoord', info.get('texCoord', 0)), 'UV set', maximum=1)
        offset = vec(xf.get('offset', [0, 0]), 2, -1e8, 1e8)
        scale = vec(xf.get('scale', [1, 1]), 2, -1e8, 1e8)
        degrees = math.degrees(scalar(xf.get('rotation', 0), -1e8, 1e8))
        doc = self.maps.doc
        texture = item(doc.root['textures'], info['index'], 'texture')
        settings = sampler(doc, texture, self.messages)
        modes = {'wrap': 'repeat', 'clamp': 'clamp', 'mirror': 'mirror'}
        addressing = {'wrap': modes[settings['address_x']]}
        if settings['address_y'] != settings['address_x']:
            addressing['wrap_y'] = modes[settings['address_y']]
        filt = 'nearest' if settings['min_mag_filter'] == 'point' else 'linear'
        self.messages.discard('No-mipmap request uses nearest mip level.')
        self.messages.add('Particle texture nodes use level zero and the magnification filter.')
        key = (info['index'], channel, tuple(scale), degrees, tuple(offset), decode)
        if key in self.refs:
            return self.refs[key]
        name = self.maps.image(info, False)
        slot = list(self.maps.images).index(name)
        self.taps += 4 if filt == 'linear' else 1
        check(self.taps <= 32 and slot < 16, 'Texture budget exceeded')
        uv = self.emit('uv', set=f'uv{channel}')
        if xf:
            uv = self.emit('uv_transform', uv=uv, pivot=[0, 0], tile=scale, degrees=degrees, offset=offset)
        self.refs[key] = self.emit('tex2d', sampler=f'Sampler{slot}', uv=uv, decode=decode,
                                   filter=filt, **addressing)
        return self.refs[key]

    def surface(self, m, pbr, albedo, ext):
        mr = pbr.get('metallicRoughnessTexture')
        def channel(name, axis):
            factor = scalar(pbr.get(name+'Factor', 1))
            if mr is None:
                return factor
            value = self.emit('split_color', color=self.sample(mr), axis=axis)
            return self.emit('formula', a=value, b=factor, formula='a*b')

        normal, ambient = [0, 0, 1], [.2]*3
        if 'normalTexture' in m:
            info = m['normalTexture']
            normal = self.emit('unpack_normal', color=self.sample(info),
                               strength=scalar(info.get('scale', 1), -1e8, 1e8))
        if 'occlusionTexture' in m:
            info = m['occlusionTexture']
            red = self.emit('split_color', color=self.sample(info), axis='r')
            weight = self.emit('formula', a=red, b=scalar(info.get('strength', 1)), formula='1+b*(a-1)')
            ambient = self.emit('vector_op', a=ambient, mode='scale', factor=weight)
        result = self.emit('surface_light', albedo=albedo, normal=normal, ambient=ambient,
                           light=[-.45, .8, .38], radiance=[2]*3, view=self.emit('view_direction'),
                           roughness=channel('roughness', 'g'), metallic=channel('metallic', 'b'))
        factor = vec(m.get('emissiveFactor', [0]*3), 3)
        strength = scalar(ext.get('KHR_materials_emissive_strength', {}).get('emissiveStrength', 1), 0, 1e8)
        if strength and any(factor):
            glow = self.sample(m['emissiveTexture'], 'srgb') if 'emissiveTexture' in m else [1]*4
            glow = self.emit('tint', color=glow, tint=factor+[1], gain=strength)
            result = self.emit('color_mix', bottom=result, top=glow, mode='add', weight=1)
        self.messages.add('Sprite tangent frame with editable preview light. Mesh tangents and world lighting are not baked.')
        return result

    def build(self, index):
        m = item(self.maps.doc.root['materials'], index, 'material')
        ext = m.get('extensions', {})
        unknown = set(ext) - {'KHR_materials_unlit', 'KHR_materials_emissive_strength'}
        check(not unknown, f'Material {index} needs the Studio mesh exporter or baking: {sorted(unknown)}')
        pbr = m.get('pbrMetallicRoughness', {})
        emitter = self.emit('emitter', rate=1, capacity=2, simulation_policy='gpu_preferred')
        sprite = self.emit('initialize', source=emitter, width=1, height=1)
        base = vec(pbr.get('baseColorFactor', [1]*4), 4)
        if 'baseColorTexture' in pbr:
            base = self.emit('tint', color=self.sample(pbr['baseColorTexture'], 'srgb'), tint=base)
        mode = m.get('alphaMode', 'OPAQUE')
        check(mode in ('OPAQUE', 'MASK', 'BLEND'), 'Unknown alpha mode')
        alpha = 1 if mode == 'OPAQUE' else self.emit('split_color', color=base, axis='a')
        if mode == 'MASK':
            alpha = self.emit('formula', a=alpha, b=scalar(m.get('alphaCutoff', .5), 0, 1e8),
                              formula='step(b,a)')
            self.messages.add('Mask becomes binary sprite opacity. No mesh depth writes.')
        color = base if 'KHR_materials_unlit' in ext else self.surface(m, pbr, base, ext)
        final = self.emit('color_rgba', rgb=self.emit('color_rgb', color=color), alpha=alpha)
        slots = {f'Sampler{i}': self.prefix+name for i, name in enumerate(self.maps.images)}
        inputs = dict(base=final, mask='texture', base_mode='replace', blend='alpha', hdr=True)
        if slots:
            inputs.update(texture=slots.pop('Sampler0'), samplers=slots)
        self.emit('render', source=sprite, material=self.emit('material', **inputs))
        return dict(version=1, id=self.id, nodes=self.nodes)


def export(source, directory, identifier, index):
    dest = Path(directory)
    check(not dest.exists() and not dest.is_symlink(), 'Choose a new project directory')
    graph = MaterialGraph(Document(source), identifier)
    project = graph.build(index)
    images = graph.maps.images
    check(sum(map(len, images.values())) <= 32*1024**2, 'PNG budget exceeds 32 MiB')
    report = dict(material=index, effect=identifier, textures=len(images), nodes=len(graph.nodes),
                  taps=graph.taps, warnings=sorted(graph.messages))
    with TemporaryDirectory(dir=dest.parent) as folder:
        temp = Path(folder)/'project'
        temp.mkdir()
        for name, data in images.items():
            w, h = (int.from_bytes(data[i:i+4], 'big') for i in (16, 20))
            check(max(w, h) <= 4096 and w*h <= 4*1024**2 and len(data) <= 16*1024**2,
                  f'{name} exceeds the graph texture budget')
            file = temp/'assets'/graph.prefix.replace(':', '/')/name
            file.parent.mkdir(parents=True, exist_ok=True)
            file.write_bytes(data)
        for filename, obj in [('surface.lfxgraph', project), ('report.json', report)]:
            (temp/filename).write_text(json.dumps(obj, indent=2, allow_nan=False)+'\n', encoding='utf8')
        temp.rename(dest)
    return report


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('source')
    cli.add_argument('directory')
    cli.add_argument('--id', dest='identifier', required=True)
    cli.add_argument('--material', dest='index', type=int, required=True)
    try:
        print(json.dumps(export(**vars(cli.parse_args())), indent=2))
    except (ValueError, OSError, LookupError, TypeError, OverflowError, ImportError) as exc:
        cli.error(f'{type(exc).__name__}: {exc}')
