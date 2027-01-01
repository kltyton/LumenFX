"""Typed mutable glTF properties. Paths never execute arbitrary JSON patches."""
import math
import re

import numpy as np

from .document import check, item


# A missing leaf may use its glTF default. Its enclosing object must exist,
# except for pbrMetallicRoughness which is itself defined by default.
PBR = 'pbrMetallicRoughness/'
MATERIAL = {
    PBR+'baseColorFactor': ([1.]*4, 'unit'),
    PBR+'metallicFactor': (1., 'unit'),
    PBR+'roughnessFactor': (1., 'unit'),
    'emissiveFactor': ([0.]*3, 'unit'),
    'alphaCutoff': (.5, 'nonnegative'),
    'normalTexture/scale': (1., 'finite'),
    'occlusionTexture/strength': (1., 'unit'),
}
TEXTURES = {PBR+'baseColorTexture', PBR+'metallicRoughnessTexture',
            'emissiveTexture', 'occlusionTexture', 'normalTexture'}


def _extension(name, fields, textures=()):
    prefix = f'extensions/KHR_materials_{name}/'
    MATERIAL.update({prefix + key: spec for key, spec in fields.items()})
    TEXTURES.update(prefix + key + 'Texture' for key in textures)


_extension('emissive_strength', {'emissiveStrength': (1., 'nonnegative')})
_extension('ior', {'ior': (1.5, 'ior')})
_extension('specular', {'specularFactor': (1., 'unit'), 'specularColorFactor': ([1.]*3, 'unit')},
           ('specular', 'specularColor'))
_extension('clearcoat', {'clearcoatFactor': (0., 'unit'), 'clearcoatRoughnessFactor': (0., 'unit'),
                         'clearcoatNormalTexture/scale': (1., 'finite')},
           ('clearcoat', 'clearcoatRoughness', 'clearcoatNormal'))
_extension('transmission', {'transmissionFactor': (0., 'unit')}, ('transmission',))
_extension('dispersion', {'dispersion': (0., 'nonnegative')})
_extension('anisotropy', {'anisotropyStrength': (0., 'unit'), 'anisotropyRotation': (0., 'finite')},
           ('anisotropy',))
_extension('iridescence', {'iridescenceFactor': (0., 'unit'), 'iridescenceIor': (1.3, 'film_index'),
                           'iridescenceThicknessMinimum': (100., 'nonnegative'),
                           'iridescenceThicknessMaximum': (400., 'nonnegative')},
           ('iridescence', 'iridescenceThickness'))
_extension('sheen', {'sheenColorFactor': ([0.]*3, 'unit'), 'sheenRoughnessFactor': (0., 'unit')},
           ('sheenColor', 'sheenRoughness'))
_extension('volume', {'thicknessFactor': (0., 'nonnegative'), 'attenuationDistance': (None, 'positive'),
                      'attenuationColor': ([1.]*3, 'unit')}, ('thickness',))
for texture in TEXTURES:
    for prop, default in (('offset', [0., 0.]), ('scale', [1., 1.]), ('rotation', 0.)):
        MATERIAL[texture + '/extensions/KHR_texture_transform/' + prop] = default, 'finite'

CAMERA = {mode+'/'+field: (None, 'positive')
          for mode, fields in (('perspective', ('aspectRatio', 'yfov', 'znear', 'zfar')),
                               ('orthographic', ('xmag', 'ymag', 'zfar')))
          for field in fields}
CAMERA['orthographic/znear'] = (None, 'nonnegative')
LIGHT = {'color': ([1.]*3, 'unit'), 'intensity': (1., 'nonnegative'), 'range': (None, 'positive'),
         'spot/innerConeAngle': (0., 'nonnegative'), 'spot/outerConeAngle': (math.pi/4, 'positive')}
TABLES = {'material': MATERIAL, 'camera': CAMERA, 'light': LIGHT}
PREFIX = {'materials': 'material', 'cameras': 'camera', 'extensions/KHR_lights_punctual/lights': 'light'}


def parse(pointer, sources):
    match = re.fullmatch(r'(.+)/(0|[1-9][0-9]*)/(.+)', pointer.removeprefix('/')) if pointer.startswith('/') else None
    check(match and match[1] in PREFIX, f'Unsupported animation pointer {pointer}')
    kind, index, path = PREFIX[match[1]], int(match[2]), match[3]
    check(path in TABLES[kind], f'Unsupported animation pointer {pointer}')
    source = item(sources[kind], index, kind)
    if kind == 'camera':
        check(path.startswith(source['type']+'/'), f'Wrong projection type: {pointer}')
    elif kind == 'light':
        check(path != 'range' or ('range' in source and source['type'] != 'directional'),
              f'Undefined light range: {pointer}')
        check(not path.startswith('spot/') or source['type'] == 'spot', f'Not a spot light: {pointer}')
    default, _ = TABLES[kind][path]
    parts = path.split('/')
    for part in parts[:-1]:
        source = source.get(part, {} if part == 'pbrMetallicRoughness' else None)
        check(isinstance(source, dict), f'Undefined enclosing object: {pointer}')
    check(parts[-1] in source or default is not None, f'Undefined property: {pointer}')
    return (kind, index), path


def width(kind, path):
    default, _ = TABLES[kind][path]
    return len(default) if isinstance(default, list) else 1


def blend(source, kind, path, value, mix):
    """Copy only the touched JSON path. Other samples and the shared document remain immutable."""
    default, domain = TABLES[kind][path]
    result = target = source.copy()
    *parents, field = path.split('/')
    for key in parents:
        target[key] = target.get(key, {}).copy()
        target = target[key]
    if mix < 1:
        base = np.asarray(target.get(field, default), dtype=float).reshape(-1)
        check(base.shape == value.shape, f'Invalid static {kind} {path}')
        value = base + mix * (value - base)
    valid = np.isfinite(value).all()
    if domain == 'unit':
        valid &= np.all((value >= 0) & (value <= 1))
    elif domain == 'nonnegative':
        valid &= np.all(value >= 0)
    elif domain == 'positive':
        valid &= np.all(value > 0)
    elif domain == 'ior':
        valid &= np.all((value == 0) | (value >= 1))
    elif domain == 'film_index':
        valid &= np.all(value >= 1)
    check(valid, f'Invalid sampled {kind} {path}')
    target[field] = value.tolist() if value.size > 1 else float(value[0])
    return result, tuple(value)


def material_index(primitive, variant):
    if variant is not None:
        ext = primitive.get('extensions', {}).get('KHR_materials_variants', {})
        for entry in ext.get('mappings', []):
            if variant in entry['variants']:
                return entry['material']
    return primitive.get('material')
