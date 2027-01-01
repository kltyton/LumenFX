"""Map glTF material and scene channels onto existing resource and offline preview contracts."""
import math
import numpy as np

from .document import check, item
from .motion import vector, unit
from .portable import punctual


def sampler(doc, texture, warnings):
    s = item(doc.root.get('samplers', []), texture['sampler'], 'sampler') if 'sampler' in texture else {}
    addresses = {33071: 'clamp', 33648: 'mirror', 10497: 'wrap'}
    u, v = s.get('wrapS', 10497), s.get('wrapT', 10497)
    check(all(type(axis) is int and axis in addresses for axis in (u, v)), 'Invalid glTF wrapS or wrapT')
    mag = s.get('magFilter', 9729)
    mini = s.get('minFilter', 9987)
    check(mag in (9728, 9729) and mini in (9728, 9729, 9984, 9985, 9986, 9987), 'Invalid glTF filter')
    if (mini in (9728, 9984, 9986)) != (mag == 9728):
        warnings.add('Combined min/mag sampler uses magnification filter for both.')
    if mini in (9728, 9729):
        warnings.add('No-mipmap request uses nearest mip level.')
    return {'address_x': addresses[u], 'address_y': addresses[v],
            'min_mag_filter': 'point' if mag == 9728 else 'linear',
            'mip_filter': 'linear' if mini in (9986, 9987) else 'point', 'max_anisotropy': 1}


def material_channels(material, definition, warnings):
    pbr = material.get('pbrMetallicRoughness', {})
    extensions = material.get('extensions', {})
    rough, metal = float(pbr.get('roughnessFactor', 1)), float(pbr.get('metallicFactor', 1))
    check(0 <= rough <= 1 and 0 <= metal <= 1, 'Invalid metalness or roughness')
    definition['parameters'] = [0, 1, rough, metal]
    # Only numeric constants enter these snippets. Nothing from extras is executable.
    code = []
    if material.get('alphaMode') == 'MASK':
        cutoff = float(material.get('alphaCutoff', .5))
        check(0 <= cutoff < 1e20, 'Invalid alpha cutoff')
        code.append(f'if (fragColor.a < {cutoff!r}) discard; fragColor.a = 1.0;')
    if 'KHR_materials_unlit' not in extensions:
        warnings.add('Roughness and metalness are scalar material parameters. Core color rendering does not evaluate a PBR BRDF.')
        if 'metallicRoughnessTexture' in pbr or any(key in material for key in (
                'normalTexture', 'occlusionTexture', 'emissiveTexture')):
            warnings.add('Secondary maps require a custom mesh shader. See material report.')
        if 'emissiveTexture' not in material:
            strength = float(extensions.get('KHR_materials_emissive_strength', {}).get('emissiveStrength', 1))
            emission = vector(material.get('emissiveFactor', [0]*3), 3) * strength
            check(0 <= strength < 1e20 and np.all((emission >= 0) & (emission < 1e20)), 'Invalid emission')
            if np.any(emission):
                code.append('fragColor.rgb += vec3(' + ','.join(map(repr, emission.tolist())) + ');')
                definition['hdr'] = True
    if code:
        if 'textures' in definition:
            code.insert(0, 'fragColor *= texture(Sampler0, effectUV);')
        definition['custom_glsl'] = '\n'.join(code)


def capture_scene(pose, t, cameras, lights):
    ext = pose.scene.doc.root.get('extensions', {}).get('KHR_lights_punctual', {})
    for i, world in pose.worlds.items():
        node = pose.scene.nodes[i]
        binding = node.get('extensions', {}).get('KHR_lights_punctual')
        if binding is None and 'camera' not in node:
            continue
        pos = world[:3, 3].tolist()
        direction = unit(-world[:3, 2])
        if 'camera' in node:
            source = item(pose.scene.doc.root['cameras'], node['camera'], 'camera')
            spec = pose.cameras.get(node['camera'], source)
            mode = spec['type']
            check(mode in ('orthographic', 'perspective'), 'Invalid camera projection')
            projection = spec[mode]
            if mode == 'perspective':
                check(0 < projection['yfov'] < math.pi and projection['znear'] > 0 and
                      projection.get('aspectRatio', 1) > 0, 'Invalid camera frustum')
            else:
                check(projection['xmag'] > 0 and projection['ymag'] > 0 and 'zfar' in projection,
                      'Invalid orthographic camera')
            check(projection.get('zfar', math.inf) > projection['znear'], 'Camera near/far planes reversed')
            up = world[:3, 1]
            up = unit(up - direction * (direction @ up))
            track = cameras.setdefault(str(i), {'projection': mode, 'parameters': source[mode], 'keys': []})
            key = {'seconds': t, 'position': pos, 'forward': direction.tolist(), 'up': up.tolist()}
            if node['camera'] in pose.cameras:
                key['parameters'] = projection
            track['keys'].append(key)
        if binding is not None:
            source = item(ext['lights'], binding['light'], 'light')
            light = lights.setdefault(str(i), {'source': source, 'keys': []})
            key = {'seconds': t, 'position': pos, 'forward': direction.tolist()}
            if binding['light'] in pose.lights:
                dynamic = pose.lights[binding['light']]
                key['parameters'] = {k: dynamic[k] for k in ('color', 'intensity', 'range', 'spot') if k in dynamic}
            if source['type'] == 'spot':
                spot = key.get('parameters', source).get('spot', {})
                check(0 <= spot.get('innerConeAngle', 0) < spot.get('outerConeAngle', math.pi/4) <= math.pi/2 + 1e-7,
                      'Invalid sampled spot cone angles')
            light['keys'].append(key)


def point_emitter(name, position, rgb, radius, time, lifetime, duration):
    return {
        'name': name, 'renderer': 'light', 'material': '', 'integrator': 'niagara',
        'duration': duration, 'loop': True, 'max_particles': 1, 'local_space': True,
        'lifetime': lifetime, 'rate': 0, 'start_color': [*rgb, 1],
        'light': {'inverse_squared': True, 'affects_translucency': True, 'radius_scale': radius},
        'shape': {'type': 'point', 'size': [0, 0, 0],
                  'unity': {'position': position, 'rotation': [0, 0, 0, 1]}},
        'bursts': [{'time': time, 'min': 1, 'max': 1, 'cycles': 1}]
    }


def _spot_profile(forward, cone, warnings):
    # The shared light proxy consumes full widths in degrees, with a finite projection.
    outer = 2 * math.degrees(cone.get('outerConeAngle', math.pi/4))
    inner = 2 * math.degrees(cone.get('innerConeAngle', 0))
    if not 1 <= outer <= 179:
        warnings.add('The scene light proxy limits full outer spot widths to 1..179 degrees.')
    return punctual.cone(forward, inner, outer)


def emit_lights(tracks, emitters, duration, warnings, *, spot_lights=False, studio_sun=None):
    for key, track in tracks.items():
        light, keys = track['source'], track['keys']
        spot = light['type'] == 'spot'
        if spot and not spot_lights:
            warnings.add('Spot light tracks are report-only unless --spot-lights is enabled.')
            continue
        if light['type'] == 'directional':
            if key == str(studio_sun):
                track['binding'] = 'studio_mesh'
                warnings.add('The selected directional light drives Studio meshes only, without global shadows.')
            else:
                warnings.add('Unselected directional light tracks are exported in the report only.')
            continue
        check(spot or light['type'] == 'point', 'Unknown punctual light type')
        samples = []
        for data in keys:
            params = data.get('parameters', light)
            color = vector(params.get('color', [1]*3), 3)
            intensity = params.get('intensity', 1)
            radius = params.get('range', 4)
            check(np.all(color >= 0) and 0 <= intensity and math.isfinite(intensity)
                  and radius > 0 and math.isfinite(radius), 'Invalid punctual light')
            if spot:
                profile = _spot_profile(data['forward'], params.get('spot', {}), warnings)
                samples.append((data['position'], color.tolist(), intensity, radius, profile))
            else:
                rgb = color * intensity
                check(np.isfinite(rgb).all(), 'Invalid point light')
                samples.append((data['position'], rgb.tolist(), 1., radius, None))
        if all(sample == samples[0] for sample in samples):
            samples = samples[:1]
        step = duration / len(samples)
        for frame, (position, rgb, intensity, radius, profile) in enumerate(samples):
            if not intensity or not any(rgb):
                continue
            check(len(emitters) < 256, 'Combined light and mesh frames exceed 256 emitters')
            if spot:
                warnings.add('Spot lights use approximate photometry, no shadows and a default range of four blocks.')
                emitters.append(punctual.emitter(f'spot_{key}_{frame}', position, rgb, intensity, radius,
                                                 profile, frame * step, step, duration, loop=True))
            else:
                warnings.add('Point light intensity and falloff approximate glTF photometric units.')
                emitters.append(point_emitter(f'light_{key}_{frame}', position, rgb,
                                              radius, frame * step, step, duration))
