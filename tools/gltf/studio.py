"""Optional mesh-only directional lighting preview. No user-provided GLSL."""
import math
from pathlib import Path

from .channels import sampler
from .document import check, item, integer
from .motion import vector

EXTENSIONS = {'KHR_materials_clearcoat', 'KHR_materials_sheen', 'KHR_materials_specular',
              'KHR_materials_anisotropy', 'KHR_materials_ior', 'KHR_materials_iridescence',
              'KHR_materials_transmission', 'KHR_materials_volume', 'KHR_materials_dispersion'}
_TEMPLATE = Path(__file__).with_name('studio.frag').read_text(encoding='utf-8')


def number(value):
    n = float(value)
    check(math.isfinite(n) and abs(n) < 1e20, 'Material constant out of range')
    return repr(n)


def vec(values, n=3):
    return f'vec{n}(' + ','.join(map(number, vector(values, n))) + ')'


def _anisotropy(layer, sample, material, uv_basis, fresnel):
    strength = layer.get('anisotropyStrength', 0)
    angle = layer.get('anisotropyRotation', 0)
    check(type(strength) in (int, float) and 0 <= strength <= 1, 'Invalid anisotropy strength')
    check(type(angle) in (int, float) and math.isfinite(angle), 'Invalid anisotropy rotation')
    c, s = math.cos(angle), math.sin(angle)
    data, _ = sample(layer.get('anisotropyTexture'), 'vec4(1.0,0.5,1.0,1.0)')
    if uv_basis:
        _, uv = sample(material['normalTexture'])
        frame = f'uvFrame(N,{uv})'
    else:
        frame = 'meshFrame(N)'
    setup = f"""
    mat3 frame = {frame};
    vec3 grain = {data}.rgb;
    vec2 axis = mat2({number(c)},{number(s)},{number(-s)},{number(c)})*(grain.rg*2.0-1.0);
    vec3 strand = frame * vec3(dot(axis,axis)>1e-10 ? normalize(axis) : vec2(1.0,0.0),0.0);
    """
    return setup, f'oriented(Ns,V,L,H,mr.x,{fresnel},f,strand,grain.b*{number(strength)})'


def _film(layer, tex):
    def scalar(key, default, lo, hi):
        value = layer.get(key, default)
        check(type(value) in (int, float) and lo <= value <= hi, 'Invalid ' + key)
        return number(value)
    factor = scalar('iridescenceFactor', 0, 0, 1)
    index = scalar('iridescenceIor', 1.3, 1, 1e6)
    # Both orderings of the two endpoints are valid in glTF.
    low = scalar('iridescenceThicknessMinimum', 100, 0, 1e12)
    high = scalar('iridescenceThicknessMaximum', 400, 0, 1e12)
    return f"""
    float strength = {factor} * {tex(layer,'iridescence')}.r;
    float nm = mix({low}, {high}, {tex(layer,'iridescenceThickness')}.g);
    float cosine = sat(dot(V,H));
    vec3 plainF = f0 + (1.0-f0)*pow(1.0-cosine,5.0);
    vec3 filmF = filmReflectance(f0, cosine, {index}, nm);
    float coverage = nm > 0.0 ? strength : 0.0;
    f = mix(plainF,filmF,coverage);
    highlight *= f;
    vec3 diffuseShare = mix(1.0-plainF, vec3(1.0-max(filmF.r,max(filmF.g,filmF.b))), coverage);
    """


def _indices(ext, scene_transmission):
    if 'KHR_materials_dispersion' in ext:
        check('KHR_materials_volume' in ext and 'KHR_materials_transmission' in ext,
              'Dispersion requires volume and transmission')
    elif not scene_transmission or 'KHR_materials_transmission' not in ext:
        return None
    check(not {'KHR_materials_unlit', 'KHR_materials_pbrSpecularGlossiness'} & ext.keys(),
          'Scene transmission conflicts with unlit and specular-glossiness materials')
    amount = ext.get('KHR_materials_dispersion', {}).get('dispersion', 0)
    thickness = ext.get('KHR_materials_volume', {}).get('thicknessFactor', 0)
    through = ext['KHR_materials_transmission'].get('transmissionFactor', 0)
    index = ext.get('KHR_materials_ior', {}).get('ior', 1.5)
    for name, value in [('dispersion', amount), ('thicknessFactor', thickness),
                        ('transmissionFactor', through), ('ior', index)]:
        check(type(value) in (int, float) and 0 <= value < 1e20, 'Invalid ' + name)
    check(through <= 1, 'Invalid transmissionFactor')
    # A zero IOR represents a perfect reflector. No light enters the medium.
    if not through or index == 0:
        return None
    if not amount or not thickness or index == 1:
        return (f'vec3({number(index)})', False) if scene_transmission else None
    # Linearized Abbe spread around the material's central index. Compute
    # these once per material sample rather than once per fragment.
    gap = (index - 1) * amount / 40
    return vec([max(1., index - gap), index, index + gap]), True


def shade(owner, material, definition, *, uv_basis=False):
    ext = material.get('extensions', {})
    pbr = material.get('pbrMetallicRoughness', {})
    oriented = 'KHR_materials_anisotropy' in ext
    film = 'KHR_materials_iridescence' in ext
    glass = _indices(ext, owner.scene_transmission)
    check(not oriented or not {'KHR_materials_unlit', 'KHR_materials_pbrSpecularGlossiness'} & ext.keys(),
          'Anisotropy conflicts with unlit and specular-glossiness materials')
    check(not film or not {'KHR_materials_unlit', 'KHR_materials_pbrSpecularGlossiness'} & ext.keys(),
          'Iridescence conflicts with unlit and specular-glossiness materials')
    emit, samplers = [], {}
    texture_ids, states = {}, {}

    def sample(info, default='vec4(1.0)'):
        if info is None:
            return default, 'effectMeshUV01.xy'
        idx = info['index']
        texture = item(owner.doc.root['textures'], idx, 'texture')
        if idx not in samplers:
            check(len(samplers) < 12, 'Studio material exceeds twelve texture slots')
            slot = f'Sampler{len(samplers)}'
            texture_ids[slot] = owner.prefix + owner.image(info, False)
            states[slot] = sampler(owner.doc, texture, owner.warnings)
            samplers[idx] = slot
        tr = info.get('extensions', {}).get('KHR_texture_transform', {})
        i = integer(tr.get('texCoord', info.get('texCoord', 0)), 'studio UV', 0, 7)
        uv = 'effectMeshUV' + ('01', '23', '45', '67')[i // 2] + ('.zw' if i % 2 else '.xy')
        owner.required_uvs.add(i)
        if tr:
            a = tr.get('rotation', 0)
            c, s = number(math.cos(a)), number(math.sin(a))
            scale = vec(tr.get('scale', [1, 1]), 2)
            offset = vec(tr.get('offset', [0, 0]), 2)
            uv = f'(mat2({c},{s},{number(-math.sin(a))},{c})*({uv}*{scale})+{offset})'
        return f'texture({samplers[idx]}, {uv})', uv

    def tex(group, name):
        return sample(group.get(name+'Texture'))[0]

    def normal(group, name):
        info = group.get(name+'Texture')
        if not info:
            return 'N'
        data, uv = sample(info)
        scale = number(info.get('scale', 1))
        mapped = f'({data}.rgb*2.0-1.0)*vec3({scale},{scale},1.0)'
        if oriented and group is material:
            return f'safeUnit(frame*({mapped}),N)'
        return f'surfaceNormal(N,{mapped},{uv})'

    roughness = float(pbr.get('roughnessFactor', 1))
    metalness = float(pbr.get('metallicFactor', 1))
    check(0 <= roughness <= 1 and 0 <= metalness <= 1, 'Invalid material factors')
    definition['parameters'] = [0, owner.exposure, roughness, metalness]
    base = tex(pbr, 'baseColor')
    emit.append(f'vec4 albedo = {base}; base *= vec4(decodeColor(albedo.rgb),albedo.a);')
    if 'KHR_materials_unlit' in ext:
        emit.append('radiance = base.rgb;')
    else:
        mr = tex(pbr, 'metallicRoughness')
        ior = float(ext.get('KHR_materials_ior', {}).get('ior', 1.5))
        check(ior >= 1 or ior == 0, 'Invalid index of refraction')
        f0 = number(((ior - 1)/(ior + 1))**2)
        spec = ext.get('KHR_materials_specular', {})
        spec_factor = number(spec.get('specularFactor', 1))
        spec_color = vec(spec.get('specularColorFactor', [1]*3))
        ao = number(material.get('occlusionTexture', {}).get('strength', 1))
        strength = number(ext.get('KHR_materials_emissive_strength', {}).get('emissiveStrength', 1))
        emission = vec(material.get('emissiveFactor', [0]*3))
        # For a film use the unit Fresnel lobe, then apply the two-interface
        # response. This also works at zero base reflectance without division.
        fresnel = 'vec3(1.0)' if film else 'f0'
        highlight = f'lighting(Ns,V,L,H,mr.x,{fresnel},f)'
        if oriented:
            setup, highlight = _anisotropy(ext['KHR_materials_anisotropy'], sample, material, uv_basis, fresnel)
            emit.append(setup)
        if film:
            owner.warnings.add('Studio approximates thin-film Fresnel with three wavelength bands and real indices.')
        sun = vec(owner.sun_rgb) if owner.sun_rgb is not None else 'vec3(1.0)'
        emit.append(f"""
    vec3 directRGB = {sun};
    vec3 L = {vec(owner.light_direction)};
    vec3 H = safeUnit(L+V,N);
    vec3 Ns = {normal(material,'normal')};
    vec3 f;
    vec2 mr = {mr}.gb * MaterialParameters.zw;
    vec3 reflectance = {spec_color} * decodeColor({tex(spec,'specularColor')}.rgb);
    float spec = {spec_factor} * {tex(spec,'specular')}.a;
    vec3 f0 = mix(min(vec3(1.0),reflectance*{f0})*spec,base.rgb,mr.y);
    vec3 highlight = {highlight};
    {_film(ext['KHR_materials_iridescence'], tex) if film else 'vec3 diffuseShare = 1.0-f;'}
    float ao = mix(1.0,{tex(material,'occlusion')}.r,{ao});
    vec3 diffuse = directRGB*diffuseShare*(1.0-mr.y)*base.rgb*sat(dot(Ns,L))/PI;
    radiance = diffuse + directRGB*highlight + ao*{number(owner.ambient)}*mix(base.rgb,f0,mr.y);
    radiance += {strength} * {emission} * decodeColor({tex(material,'emissive')}.rgb);
""")
        if glass:
            layer = ext['KHR_materials_transmission']
            emit.append(f"""
    float through = {number(layer['transmissionFactor'])} * {tex(layer,'transmission')}.r * (1.0-mr.y);
    #if LFX_SCENE_COLOR
    radiance -= through*(diffuse + ao*{number(owner.ambient)}*mix(base.rgb,f0,mr.y));
    #endif
""")
        if 'KHR_materials_sheen' in ext:
            layer = ext['KHR_materials_sheen']
            emit.append(f"""
    vec3 sheen = {vec(layer.get('sheenColorFactor',[0]*3))} * decodeColor({tex(layer,'sheenColor')}.rgb);
    float fuzz = {number(layer.get('sheenRoughnessFactor',0))} * {tex(layer,'sheenRoughness')}.a;
    radiance += directRGB*sheen*pow(1.0-sat(dot(Ns,V)),mix(6.0,1.0,fuzz))*sat(dot(Ns,L));
""")
        if 'KHR_materials_clearcoat' in ext:
            layer = ext['KHR_materials_clearcoat']
            emit.append(f"""
    float coat = {number(layer.get('clearcoatFactor',0))} * {tex(layer,'clearcoat')}.r;
    float polish = {number(layer.get('clearcoatRoughnessFactor',0))} * {tex(layer,'clearcoatRoughness')}.g;
    vec3 coatF;
    vec3 Nc = {normal(layer,'clearcoatNormal')};
    vec3 coatSpec = lighting(Nc,V,L,H,polish,vec3(0.04),coatF);
    // Attenuate the base with view Fresnel. Rotating the source must not dim its emission.
    float coatView = 0.04+0.96*pow(1.0-sat(dot(Nc,V)),5.0);
    radiance = radiance*(1.0-coat*coatView)+directRGB*coat*coatSpec;
""")
        if 'KHR_materials_transmission' in ext:
            layer = ext['KHR_materials_transmission']
            if not glass:
                emit.append(f"float through = {number(layer.get('transmissionFactor',0))} * {tex(layer,'transmission')}.r * (1.0-mr.y);")
            emit.append('vec3 absorption = vec3(1.0);')
            if 'KHR_materials_volume' in ext:
                layer = ext['KHR_materials_volume']
                if glass or 'attenuationDistance' in layer:
                    emit.append(f"float thickness = {number(layer.get('thicknessFactor',0))} * {tex(layer,'thickness')}.g;")
                if 'attenuationDistance' in layer:
                    distance = number(layer['attenuationDistance'])
                    check(float(distance) > 0, 'Volume attenuation distance must be positive')
                    emit.append(f"""
    vec3 tint = {vec(layer.get('attenuationColor',[1]*3))};
    absorption = pow(max(tint,vec3(0.0001)),vec3(thickness/{distance}));
""")
            elif glass:
                emit.append('float thickness = 0.0;')
            definition.update(blend='alpha', depth_write=False)
            # A turning light must not change the amount of transmitted background.
            emit.append('float nvGlass = sat(dot(Ns,V));')
            emit.append('vec3 viewF = f0+(1.0-f0)*pow(1.0-nvGlass,5.0);')
            if film:
                film_ior = number(ext['KHR_materials_iridescence'].get('iridescenceIor', 1.3))
                emit.append(f'viewF = mix(viewF, filmReflectance(f0,nvGlass,{film_ior},nm),coverage);')
            emit.append('float transmitted = through*(1.0-max(max(viewF.r,viewF.g),viewF.b));')
            if 'KHR_materials_clearcoat' in ext:
                emit.append('transmitted *= 1.0-coat*coatView;')
            if glass:
                definition['scene_color'] = True
                emit.append(f"""
    #if LFX_SCENE_COLOR
    vec3 scene = studioGlass(V,Ns,{glass[0]},thickness);
    scene *= base.rgb*absorption*sat(transmitted);
    #else
    radiance *= mix(vec3(1.0), absorption, through);
    #endif
""")
                owner.warnings.add('Dispersion uses three screen-space scene samples. No off-screen or internal bounces.'
                                   if glass[1] else 'Clear transmission uses one scene sample. No off-screen or internal bounces.')
            else:
                emit.append('radiance *= mix(vec3(1.0), absorption, through);')
                owner.warnings.add('Transmission uses alpha and view reflectance. No scene refraction.')
        owner.warnings.add('Studio preview uses directional GGX shading, approximate sheen and ambient lighting.')
    if material.get('alphaMode') == 'MASK':
        emit.append(f"if (base.a < {number(material.get('alphaCutoff',.5))}) discard;")
    if material.get('alphaMode') != 'BLEND':
        emit.append('base.a = 1.0;')
    if 'KHR_materials_transmission' in ext and 'KHR_materials_unlit' not in ext:
        alpha = 'base.a *= 1.0-sat(transmitted);'
        emit.append(f'#if !LFX_SCENE_COLOR\n    {alpha}\n    #endif' if glass else alpha)
    definition.update(textures=texture_ids, texture_samplers=states, hdr=True)
    uniforms = '\n'.join(f'uniform sampler2D {slot};' for slot in texture_ids)
    template = _TEMPLATE
    if oriented:
        helper = Path(__file__).with_name('anisotropy.glsl').read_text(encoding='utf-8')
        template = template.replace('void main()', helper + '\nvoid main()')
    if film:
        helper = Path(__file__).with_name('iridescence.glsl').read_text(encoding='utf-8')
        template = template.replace('void main()', helper + '\nvoid main()')
    if glass:
        helper = Path(__file__).with_name('dispersion.glsl').read_text(encoding='utf-8')
        helper = f'#define LFX_GLTF_DISPERSION {int(glass[1])}\n' + helper
        template = template.replace('void main()', helper + '\nvoid main()')
        template = template.replace('/*AFTER_EXPOSURE*/', '#if LFX_SCENE_COLOR\n    fragColor.rgb += scene;\n    #endif')
    definition['custom_glsl'] = template.replace('/*SAMPLERS*/', uniforms).replace('/*EVALUATE*/', '\n    '.join(emit))
