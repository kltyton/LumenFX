"""Offline URP compilation of texture-free NodeReference examples from an installed Unity package."""
import argparse
import json
from pathlib import Path
import re
import subprocess

from check_nodes import build, FOG


def subgraph_map(data):
    root = data / 'Resources/PackageManager/BuiltInPackages/com.unity.shadergraph/Samples~'
    result = {}
    for meta in sorted(root.rglob('*.shadersubgraph.meta')):
        source = meta.with_suffix('')
        guid = re.search(r'^guid: ([0-9a-fA-F]{32})\s*$', meta.read_text(encoding='utf-8-sig'), re.M)
        if not guid or not source.is_file():
            continue
        key = guid[1].lower()
        if key in result:
            raise ValueError(f'Duplicate subgraph {key} in {meta} and {result[key]}')
        result[key] = source
    return result


def drives_stack(docs, by_id):
    return any(by_id[e['m_InputSlot']['m_Node']['m_Id']].get('m_SerializedDescriptor', '').startswith(
        ('VertexDescription.', 'SurfaceDescription.')) for e in docs[0]['m_Edges'])


def branch_rows(path, docs, by_id):
    edges = docs[0]['m_Edges']
    sources = {e['m_OutputSlot']['m_Node']['m_Id'] for e in edges}
    sinks = {e['m_InputSlot']['m_Node']['m_Id'] for e in edges}
    if drives_stack(docs, by_id):
        return
    for key in sorted(sinks - sources):
        for slot in by_id[key]['m_Slots']:
            pin = by_id[slot['m_Id']]
            if pin['m_SlotType'] == 1:
                name = f"{path.stem}-{key[:8]}-{pin['m_Id']}"
                matrix = 'matrix' if 'Matrix' in pin['m_Type'] else 'numeric'
                yield str(path), name, key, str(pin['m_Id']), matrix


def candidates(data, extended=False, branches=False, routing=None):
    root = data / 'Resources/PackageManager/BuiltInPackages/com.unity.shadergraph/Samples~/NodeReference'
    if extended or branches:
        root = root.parent
    for path in sorted(root.rglob('*.shadergraph')):
        text = path.read_text(encoding='utf-8-sig')
        offset, decoder, docs = 0, json.JSONDecoder(), []
        while offset < len(text):
            if text[offset].isspace():
                offset += 1
                continue
            doc, offset = decoder.raw_decode(text, offset)
            docs.append(doc)
        # Only standalone surface graphs with no dependencies on the native asset database.
        if not docs[0].get('m_Edges'):
            continue
        types = {d['m_Type'].split('.')[-1] for d in docs}
        if any(re.search(r'Texture|CustomFunction|Virtual|Sampler|UserDefined|Cubemap', k) for k in types):
            continue
        requires_graph_data = any(re.search(r'Gradient|SubGraphNode|ShaderKeyword|PropertyNode|KeywordNode', k)
                                  for k in types)
        if not branches and requires_graph_data != extended:
            continue
        by_id = {d['m_ObjectId']: d for d in docs}
        for ref in docs[0].get('m_ActiveTargets', []):
            target = by_id[ref['m_Id']]
            key = target.get('m_ActiveSubTarget', {}).get('m_Id')
            if key and by_id[key]['m_Type'].split('.')[-1] in ('UniversalUnlitSubTarget', 'UniversalLitSubTarget'):
                if routing is not None:
                    routing[str(path)] = drives_stack(docs, by_id)
                if branches:
                    yield from branch_rows(path, docs, by_id)
                else:
                    yield (str(path),)
                break


def expand_imports(source):
    seen = set()
    matrices = {'minecraft:fog.glsl': '#error No host fog in the offline sprite check',
                'minecraft:dynamictransforms.glsl': 'uniform mat4 ModelViewMat; uniform vec4 ColorModulator; uniform vec3 ModelOffset; uniform mat4 TextureMat;',
                'minecraft:projection.glsl': 'uniform mat4 ProjMat;'}

    def expand(match):
        key = match[1]
        if key in seen:
            return ''
        seen.add(key)
        if key in matrices:
            return matrices[key]
        if not key.startswith('lumenfx:'):
            raise ValueError(f'Unresolved shader import {key}')
        source_path = (FOG.parent/key.split(':')[1]).resolve()
        source_path.relative_to(FOG.parent.resolve())
        return re.sub(pattern, expand, source_path.read_text(encoding='utf8'))

    pattern = r'#moj_import <([^>]+)>'
    return re.sub(pattern, expand, source)


def surface_shader(fragment):
    # Mirror OpaqueParticleSurfaces for the ordinary four-target URP variant.
    if 'default_lit_surface.glsl' not in fragment:
        raise ValueError('Expected a lit fragment with a surface writer')
    source = (Path(__file__).resolve().parents[3] / 'common/src/main/java/com/kltyton/lumenfx/client'
              / 'render/scene/surface/OpaqueParticleSurfaces.java').read_text(encoding='utf8')
    outputs = source.split('String OUTPUTS = """', 1)[1].split('"""', 1)[0]
    header = """#version 330
#define LFX_PARTICLE_SURFACE 1
#define LFX_PARTICLE_GBUFFER 0
#define LFX_PARTICLE_ANISOTROPY_TARGET -1
#define LFX_PARTICLE_CUSTOM_DATA_TARGET -1
#define LFX_PARTICLE_PROFILE_INDEX -1
#define LFX_PARTICLE_LIGHT_CHANNELS 1
#define LFX_PARTICLE_CONTACT_SHADOW 0
"""
    return fragment.replace('#version 330', header + outputs, 1)


def sprite(vertex, fragment, surface=False):
    if surface:
        fragment = surface_shader(fragment)
    source = (FOG.parent.parent / 'core/instance_sprite.vsh').read_text(encoding='utf8')
    # The probe derives the required streams from the stage declarations for previously exported pairs.
    channels = set(re.findall(r'\blfxSg(?:Vertex)?UV([0-3])\b', vertex + fragment))
    mask = sum(1 << int(c) for c in channels)
    header = f'#version 330\n#define LFX_SG_UV4_MASK {mask}\n'
    if 'vec4 DepthTransform;' in fragment:
        header += '#define LFX_DEPTH_PROJECTION 1\n'
    if vertex:
        header += '#define LFX_VERTEX_MATERIAL 1\n'
        if 'vec3 lfxVertexMaterialNormal;' in vertex:
            header += '#define LFX_MATERIAL_BASIS 1\n'
        vertex = vertex.removeprefix('#version 330\n')
        anchor = '#moj_import <lumenfx:niagara_sprite_main.glsl>'
        source = source.replace(anchor, '#moj_import <lumenfx:material_sg_uv4.glsl>\n'
                                '#moj_import <lumenfx:material_vertex.glsl>\n' + vertex + '\n' + anchor)
    return expand_imports(source.replace('#version 330', header, 1)), expand_imports(fragment)


def check(directory, names, paired=False, surface=False):
    import moderngl
    context = moderngl.create_standalone_context(require=330)
    print(context.info['GL_RENDERER'])
    fog = FOG.read_text(encoding='utf8')
    errors = 0
    for name in names:
        try:
            source = (directory / (name+'.fsh')).read_text(encoding='utf8')
            if paired:
                vertex_path = directory / (name+'.vsh')
                vs, fs = sprite(vertex_path.read_text(encoding='utf8') if vertex_path.exists() else '', source, surface)
            else:
                fs = source.replace('#moj_import <lumenfx:material_fog.glsl>', fog)
                # The standalone stage is the exact fragment emitted for this project. Supply just its inputs.
                varyings = re.findall(r'^(?:flat )?in (?:vec[234]|float) \w+;', fs, re.M)
                vs = '#version 330\n' + '\n'.join(v.replace('in ', 'out ') for v in varyings)
                vs += '\nvoid main(){gl_Position=vec4(0,0,0,1);}'
            context.program(vertex_shader=vs, fragment_shader=fs).release()
            print('LINK', name)
        except (OSError, moderngl.Error) as error:
            print('FAIL', name, error)
            errors += 1
    if errors:
        raise SystemExit(f'{errors} failed fragment checks')


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('data', type=Path)
    cli.add_argument('out', type=Path)
    cli.add_argument('--only', nargs='+')
    cli.add_argument('--link-only', action='store_true')
    cli.add_argument('--extended', action='store_true', help='Only additional sample graphs with subgraphs, gradients or blackboard data')
    cli.add_argument('--host', type=Path, help='Explicit .lfxhost.json with scene inputs for these samples')
    cli.add_argument('--branches', action='store_true', help='Inspect disconnected sample terminals using explicit test wires')
    cli.add_argument('--target', choices=['urp', 'builtin', 'hdrp'], default='urp',
                     help='Select the matching target in a multi-pipeline URP sample')
    cli.add_argument('--surface', action='store_true', help='Require lit URP samples and link the particle MRT writer')
    args = cli.parse_args()
    if args.target != 'urp' and (not args.only or args.surface):
        cli.error('Select multi-target samples with --only. The surface check needs URP Lit.')
    data, out = args.data.resolve(), args.out.resolve()
    def label(row):
        return row[1] if args.branches else Path(row[0]).stem
    routing = {}
    files = [row for row in candidates(data, args.extended, args.branches, routing) if not args.only or label(row) in args.only]
    names = [label(row) for row in files]
    if not names or len(set(names)) != len(names) or args.only and set(names) != set(args.only):
        cli.error('Expected unique, matching URP sample names')
    selected = {row[0] for row in files}
    connected = sum(routing[path] for path in selected)
    print(f'{len(selected)} graphs, {connected} wired to Master Stack, {len(selected)-connected} disconnected, '
          f'{len(names) if args.branches else 0} test wires')
    if not args.link_only:
        out.mkdir(parents=True)
        listing = out/'inputs.txt'
        listing.write_text(''.join('\t'.join(row)+'\n' for row in files), encoding='utf8')
        dependency_list = out/'subgraphs.tsv'
        dependencies = subgraph_map(data) if args.extended or args.branches else {}
        dependency_list.write_text(''.join(f'{key}\t{path}\n' for key, path in dependencies.items()), encoding='utf8')
        cmd, env = build(data, out, 'PackageGraphProbe.cs', ('LUMENFX_PACKAGE_PROBE', 'LUMENFX_HLSL_TESTS', 'LUMENFX_NODE_PROBE'))
        subprocess.run([*cmd, listing, out, data, dependency_list, args.host.resolve() if args.host else '-',
                        args.target], env=env, cwd=out, check=True)
    check(out, names, args.extended or args.branches or args.surface, args.surface)
