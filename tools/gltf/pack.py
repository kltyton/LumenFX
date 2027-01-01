"""Bake glTF into unmodified LumenFX effect resources. No Java or Blender runtime required."""
from io import BytesIO
import json
import math
from pathlib import Path
import re

import numpy as np

from .document import Document, check, integer, item, LIMIT
from .geometry import sample
from .motion import Scene, unit, vector
from .timeline import Timeline
from .studio import EXTENSIONS, shade
from .channels import sampler, material_channels, capture_scene, emit_lights
from .compressed import decode, CODECS, BASIS
from .morph import encode_morph
from .skinning import encode as encode_skin, encode_placements, encode_attributes, PoseCache
from .pointers import material_index

from .portable import lfmesh as _mesh

_SUPPORTED = {'EXT_mesh_gpu_instancing', 'KHR_mesh_quantization', 'KHR_texture_transform',
              'KHR_materials_variants', 'EXT_texture_webp', 'KHR_materials_unlit',
              'KHR_materials_emissive_strength', 'KHR_lights_punctual', 'KHR_animation_pointer'}


class Materials:
    def __init__(self, doc, variant, warnings, *, material_mode='core', light_direction=(.35, .8, .4),
                 ambient=.2, exposure=1., scene_transmission=False):
        check(material_mode in ('core', 'studio'), 'Unknown material mode')
        self.studio = material_mode == 'studio'
        check(not scene_transmission or self.studio, '--scene-transmission requires --material-mode studio')
        self.scene_transmission = scene_transmission
        check(0 <= ambient <= 16 and 0 < exposure <= 64, 'Invalid studio lighting')
        self.ambient, self.exposure = ambient, exposure
        self.light_direction = unit(vector(light_direction, 3))
        self.sun_states, self.sun_slot, self.sun_rgb = {}, None, None
        self.uvs = {}
        self.doc, self.variant, self.warnings = doc, variant, warnings
        self.definitions, self.images, self.metadata = {}, {}, {}
        self.states, self.active = {}, {}
        self.pixels = 0
        self.prefix = ""
        if variant is not None:
            ext = doc.root.get('extensions', {}).get('KHR_materials_variants', {})
            item(ext.get('variants', []), variant, 'variant')

    def image(self, info, opaque):
        tex = item(self.doc.root['textures'], info['index'], 'texture')
        webp = tex.get('extensions', {}).get('EXT_texture_webp', {})
        basis = tex.get('extensions', {}).get(BASIS, {}).get('source')
        index = basis if basis in self.doc.basis else webp.get('source', tex.get('source'))
        source = item(self.doc.root['images'], index, 'image')
        name = f'image_{index}' + ('_opaque' if opaque else '') + '.png'
        if name not in self.images:
            from PIL import Image
            if index in self.doc.basis:
                im = Image.frombytes('RGBA', *self.doc.basis[index])
            else:
                data = self.doc.uri(source['uri']) if 'uri' in source else self.doc.view(source['bufferView'])[0]
                im = Image.open(BytesIO(data), formats=('PNG', 'JPEG', 'WEBP'))
            with im:
                self.pixels += im.width * im.height
                check(self.pixels <= 32_000_000, 'Texture budget exceeds 32 megapixels')
                result = BytesIO()
                im.convert('RGB' if opaque else 'RGBA').save(result, 'PNG')
                self.images[name] = result.getvalue()
        return name

    def begin_pose(self, pose, studio_sun=None, sun_scale=1.):
        self.active = {}
        if studio_sun is not None:
            check(studio_sun in pose.worlds, 'Studio sun node is absent from the selected scene')
            binding = pose.scene.nodes[studio_sun].get('extensions', {}).get('KHR_lights_punctual')
            check(binding is not None, 'Studio sun must select a directional light node')
            index = binding['light']
            source = item(self.doc.root['extensions']['KHR_lights_punctual']['lights'], index, 'light')
            light = pose.lights.get(index, source)
            check(light.get('type') == 'directional', 'Studio sun must select a directional light node')
            color = vector(light.get('color', [1, 1, 1]), 3)
            intensity = light.get('intensity', 1)
            check(np.all((color >= 0) & (color <= 1)) and type(intensity) in (float, int)
                  and 0 <= intensity * sun_scale < 1e20, 'Invalid Studio sun color or intensity')
            # glTF lights emit along local -Z. The GGX term expects the vector to the light.
            self.light_direction = unit(pose.worlds[studio_sun][:3, 2])
            self.sun_rgb = color * (intensity * sun_scale)
            sample = (*self.light_direction, *self.sun_rgb)
            self.sun_slot = self.sun_states.setdefault(sample, len(self.sun_states))
        for index, material in pose.materials.items():
            if ('material', index) not in pose.scene.selected_sources:
                continue
            source = self.doc.root['materials'][index]
            if material == source:
                continue
            # Preserve fixed slot names when a STEP sampler holds its previous value.
            states = self.states.setdefault(index, {})
            values = tuple(sorted(pose.material_keys[index].items()))
            key = states.setdefault(values, len(states))
            self.active[index] = (f'mat_{index}_key_{key}', material)

    def resolve(self, prim):
        index = material_index(prim, self.variant)
        if index in self.active:
            name, material = self.active[index]
        else:
            material = {} if index is None else item(self.doc.root['materials'], index, 'material')
            name = 'default' if index is None else f'mat_{index}'
        uv_basis = (self.studio and 'KHR_materials_anisotropy' in material.get('extensions', {})
                    and not {'NORMAL', 'TANGENT'} <= prim['attributes'].keys())
        if uv_basis:
            check('normalTexture' in material,
                  f'{name} anisotropy requires NORMAL and TANGENT or a base normalTexture')
            # One material may appear on primitives with different tangent sources.
            name += '_uvbasis'
        if self.sun_slot is not None and 'KHR_materials_unlit' not in material.get('extensions', {}):
            name += f'_sun_{self.sun_slot}'
        if name not in self.definitions:
            if self.active or self.sun_slot is not None:
                check(len(self.definitions) < 1024, 'Too many animated material definitions. Trim the clip.')
            alpha = material.get('alphaMode', 'OPAQUE')
            check(alpha in ('OPAQUE', 'BLEND', 'MASK'), 'Invalid alpha mode')
            opaque = alpha == 'OPAQUE'
            definition = {'blend': 'alpha' if alpha == 'BLEND' else 'opaque', 'depth_write': alpha != 'BLEND',
                          'cull': not material.get('doubleSided', False)}
            pbr = material.get('pbrMetallicRoughness', {})
            if self.studio:
                self.required_uvs = set()
                shade(self, material, definition, uv_basis=uv_basis)
                self.uvs[name] = self.required_uvs
            elif 'baseColorTexture' in pbr:
                image = self.image(pbr['baseColorTexture'], opaque)
                definition['textures'] = {'Sampler0': self.prefix + image}
                tex = item(self.doc.root['textures'], pbr['baseColorTexture']['index'], 'texture')
                definition['texture_samplers'] = {'Sampler0': sampler(self.doc, tex, self.warnings)}
            if not self.studio:
                material_channels(material, definition, self.warnings)
            self.definitions[name] = definition
            self.metadata[name] = material
        for channel in self.uvs.get(name, ()):
            check(f'TEXCOORD_{channel}' in prim['attributes'], f'{name} missing UV set {channel}')
        return name, material


def _json(value):
    return (json.dumps(value, indent=2, allow_nan=False, ensure_ascii=False) + '\n').encode()


def bake(source, output, identifier, *, scene=None, variant=None, time=0., clip=None, fps=None,
         overlay=None, mix=1., mask=None, root_motion=None, blender=None, prefer_core=False,
         material_mode='core', light_direction=(.35, .8, .4), ambient=.2, exposure=1., skin_node=None,
         timeline=None, skin_playback='single', morph_targets=False, spot_lights=False,
         studio_sun=None, sun_scale=1., scene_transmission=False):
    """Sample a still or bake a short mesh sequence. Output must be a new directory."""
    check(re.fullmatch(r'[a-z0-9_][a-z0-9_.-]*:[a-z0-9_][a-z0-9_.-]*(/[a-z0-9_][a-z0-9_.-]*)*',
                       identifier) is not None, 'Expected namespace:path')
    ns, name = identifier.split(':')
    check(not any(s.endswith('.') for s in [ns, *name.split('/')]), 'Trailing dot in identifier')
    output = Path(output)
    check(not output.exists(), 'Choose a new output directory')
    if studio_sun is not None:
        integer(studio_sun, 'studio_sun')
        check(material_mode == 'studio', '--studio-sun requires --material-mode studio')
    check(type(sun_scale) in (int, float) and 0 < sun_scale <= 1e10 and (studio_sun is not None or sun_scale == 1),
          'Use a finite positive --sun-scale with --studio-sun')
    check(not morph_targets or (skin_node and skin_playback != 'single'),
          'Morph targets require --skin-node and --skin-playback poses or compact')
    check(skin_playback in ('single', 'poses', 'compact'), 'Unknown skin playback mode')
    check(skin_playback == 'single' or (skin_node and fps is not None),
          'GPU pose caches require --skin-node and --fps')
    doc = Document(source)
    supported = _SUPPORTED | (EXTENSIONS if material_mode == 'studio' else set())
    missing = set(doc.root.get('extensionsRequired', [])) - supported - CODECS
    check(not missing, f'Required extensions must be baked first: {sorted(missing)}')
    codecs = decode(doc, blender, prefer_core)
    warnings = {f'Optional extension uses fallback: {ext}' for ext in
                set(doc.root.get('extensionsUsed', [])) - supported - set(codecs.get('decoded', {}))}
    for node_id, node in enumerate(doc.root.get('nodes', [])):
        if 'EXT_mesh_gpu_instancing' in node.get('extensions', {}):
            check('mesh' in node, f'Instanced node {node_id} has no mesh')
            ext = node['extensions']['EXT_mesh_gpu_instancing']
            attrs = ext.get('attributes') if isinstance(ext, dict) else None
            if isinstance(attrs, dict) and any(k.startswith('_') for k in attrs):
                warnings.add(f'Node {node_id} uses custom instance attributes. The mesh preview does not interpret them.')
            if 'skin' in node:
                warnings.add(f'Node {node_id} applies instance TRS in bind space before skinning. Check authoring conventions.')
    graph = Scene(doc, scene, variant)
    if timeline is not None:
        check(clip is None and overlay is None and mask is None and mix == 1.,
              'A timeline replaces --clip, --overlay, --mask and --mix')
        timeline = Timeline(graph, timeline)
    materials = Materials(doc, variant, warnings, material_mode=material_mode, light_direction=light_direction,
                          ambient=ambient, exposure=exposure, scene_transmission=scene_transmission)
    materials.prefix = f'{ns}:textures/gltf/{name}/'
    frames, duration = 1, 10.
    if fps is not None:
        integer(fps, 'fps', 1, 60)
        duration = (timeline.duration if timeline else max(graph.duration(clip), graph.duration(overlay))) - time
        check(math.isfinite(duration) and duration > 0, 'Choose a clip and a start before its end')
        frames = math.ceil(duration * fps)
        check(frames <= 256, 'Clip exceeds 256 frames. Lower fps or split the clip.')
        if skin_playback == 'compact':
            warnings.add('Compact playback keeps the first mesh preview. Use the Java pose reader for joint animation.')
        else:
            warnings.add('Animation is a stepped mesh cache. Playback cadence depends on simulation updates.')
    emitters, files, samples = [], {}, []
    cameras, lights = {}, {}
    size, skins, caches = 0, {}, {}
    morph_tracks = {}
    mesh_frames = 1 if skin_playback == 'compact' else frames
    for i in range(frames):
        at = duration * i / frames
        pose = timeline.pose(time + at) if timeline else graph.pose(time + at, clip, overlay, mix, mask)
        if i < mesh_frames:
            materials.begin_pose(pose, studio_sun, sun_scale)
        if i == 0:
            initial_pose = pose
            for node_id in dict.fromkeys(skin_node or []):
                integer(node_id, 'skin node')
                key = f'{name}/node_{node_id}'
                if skin_playback == 'single':
                    payload = encode_skin(pose, node_id)
                else:
                    payload, streams = encode_skin(pose, node_id, surface_materials=materials,
                                                   allow_rigid_morph=morph_targets)
                    bind_mesh = _mesh.encode(*streams)
                    cache = caches[key] = PoseCache(pose, node_id, frames, duration)
                    size += len(bind_mesh) + cache.byte_size + 92
                    files[f'lumenfx/meshes/{key}.lfmesh'] = bind_mesh
                size += len(payload)
                check(size <= LIMIT, 'Skin cache exceeds 256 MiB')
                files[f'lumenfx/skins/{key}.lfskin'] = payload
                skins[f'{ns}:{key}'] = {'node': node_id, 'format': 1, 'bytes': len(payload), 'pose_time': time}
                if 'skin' not in graph.nodes[node_id]:
                    skins[f'{ns}:{key}']['binding'] = 'rigid_node'
                node = graph.nodes[node_id]
                if 'EXT_mesh_gpu_instancing' in node.get('extensions', {}):
                    legacy = 'skin' not in node and morph_targets and len(caches[key].weights) > 0
                    placements = encode_placements(doc, node, payload, rigid_clip=legacy)
                    attributes = encode_attributes(doc, node, placements)
                    size += len(placements) + len(attributes)
                    check(size <= LIMIT, 'Instance cache exceeds 256 MiB')
                    files[f'lumenfx/skins/{key}.lfinstances'] = placements
                    info = skins[f'{ns}:{key}']
                    info['instances'] = {'format': placements[:4].decode('ascii'),
                                         'count': (len(placements) - 40) // 64, 'bytes': len(placements)}
                    if attributes:
                        files[f'lumenfx/skins/{key}.lfattributes'] = attributes
                        attrs = node['extensions']['EXT_mesh_gpu_instancing']['attributes']
                        info['attributes'] = {'format': 'LFA1', 'bytes': len(attributes),
                                              'channels': sorted(k for k in attrs if k.startswith('_'))}
        for key, cache in caches.items():
            cache.append(pose)
            if morph_targets and len(cache.weights):
                check(len(cache.weights) <= 64, 'LFM1 exceeds 64 targets')
                node = pose.locals.get(cache.node, graph.nodes[cache.node])
                morph_tracks.setdefault(key, []).append(np.array(graph.weights(node), copy=True))
        capture_scene(pose, time + at, cameras, lights)
        if root_motion is not None:
            check(root_motion in pose.worlds, 'Root motion node is absent from scene')
            samples.append({'seconds': time + at, 'position': pose.worlds[root_motion][:3, 3].tolist()})
        if i >= mesh_frames:
            continue
        geometry = sample(pose, materials)
        binary = _mesh.encode(*geometry)
        size += len(binary)
        check(size <= LIMIT, 'Mesh cache exceeds 256 MiB')
        key = f'frame_{i:03}'
        files[f'lumenfx/meshes/{name}/{key}.lfmesh'] = binary
        slots = list(dict.fromkeys(s for s, _ in geometry[-1]))
        entry = {'asset': f'{identifier}/{key}',
                 'materials': [{'material': s, 'default_material': s} for s in slots]}
        emitters.append({'name': key, 'renderer': 'mesh', 'material': slots[0],
                         'local_space': True, 'loop': True, 'duration': duration,
                         'rate': 0, 'max_particles': 1, 'start_speed': 0,
                         'bursts': [{'time': at, 'min': 1, 'max': 1, 'cycles': 1}],
                         'lifetime': duration / mesh_frames, 'width': 1, 'height': 1, 'mesh': {'entries': [entry]}})
    for key, cache in caches.items():
        payload = cache.finish(files[f'lumenfx/skins/{key}.lfskin'], files[f'lumenfx/meshes/{key}.lfmesh'])
        files[f'lumenfx/skins/{key}.lfpose'] = payload
        skins[f'{ns}:{key}']['playback'] = {'format': 'LFP1', 'frames': frames, 'step': duration / frames,
            'duration': duration, 'bytes': len(payload), 'joint_nodes': cache.joints, 'bind_mesh': f'{ns}:{key}',
            'animated_morphs': cache.morph_changed}
        info = skins[f'{ns}:{key}']
        if 'instances' in info:
            info['playback']['instances'] = info['instances']
        if key in morph_tracks:
            morph = encode_morph(initial_pose, cache.node, files[f'lumenfx/skins/{key}.lfskin'],
                                 morph_tracks[key], duration, warnings, LIMIT - size)
            size += len(morph)
            files[f'lumenfx/skins/{key}.lfmorph'] = morph
            skins[f'{ns}:{key}']['playback']['morph'] = {
                'format': morph[:4].decode('ascii'), 'targets': len(cache.weights), 'bytes': len(morph)}
        elif cache.morph_changed:
            warnings.add(f'{key} has animated morph weights. LFP1 freezes them at the first sample.')
    # Scene reads need runtime includes. Deliver ordinary shader resources so
    # every client backend gets its own import and macro expansion.
    for slot, material in materials.definitions.items():
        if material.get('scene_color'):
            shader = f'core/gltf/{name}/{slot}'
            files[f'shaders/{shader}.fsh'] = material.pop('custom_glsl').encode('utf-8')
            material['fragment_shader'] = f'{ns}:{shader}'
    effect = {'format_version': 1, 'materials': materials.definitions, 'emitters': emitters}
    emit_lights(lights, emitters, duration, warnings, spot_lights=spot_lights, studio_sun=studio_sun)
    if studio_sun is not None:
        lights[str(studio_sun)].update(scale=sun_scale, sampled_states=len(materials.sun_states))
    if timeline:
        sequence = timeline.emit(emitters, time, fps is not None, duration)
        if timeline.events:
            warnings.add('Animation events are offline markers. Only flash events with --fps emit timed lights.')
    files[f'lumenfx/effects/{name}.json'] = _json(effect)
    for image, data in materials.images.items():
        files[f'textures/gltf/{name}/{image}'] = data
    decoded = codecs.get('decoded', {})
    paths = {key: ('blender' if key in decoded else 'fallback' if key not in supported
                   else 'studio' if key in EXTENSIONS else 'core')
             for key in sorted(set(doc.root.get('extensionsUsed', [])) |
                               set(doc.root.get('extensionsRequired', [])))}
    report = {'effect': identifier, 'frames': frames, 'mesh_frames': mesh_frames, 'bytes': sum(map(len, files.values())),
              'extension_routes': paths, 'skins': skins,
              'cameras': cameras, 'lights': lights, 'codecs': codecs, 'material_mode': material_mode,
              'materials': materials.metadata, 'warnings': sorted(warnings), 'root_motion': samples}
    if timeline:
        report['timeline'] = sequence
    _json(report)
    output.mkdir(parents=True)
    for rel, data in files.items():
        path = output / 'assets' / ns / rel
        path.parent.mkdir(parents=True, exist_ok=True)
        with path.open('xb') as stream:
            stream.write(data)
    meta = {'pack_format': 34, 'min_format': 15, 'max_format': 200, 'description': identifier,
            'supported_formats': {'min_inclusive': 15, 'max_inclusive': 200}}
    (output / 'pack.mcmeta').write_bytes(_json({'pack': meta}))
    return report
