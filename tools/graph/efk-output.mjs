// Stage-specific adapters for the existing LumenFX sprite shaders.
import {generate} from './material.mjs';

export function shadeBillboard(body,light,base,roughness,metallic,occlusion) {
    const albedo='vec4('+base+',1.0)';
    const shaded=generate('surface_light',{albedo,normal:'lfxNormal',view:'-effectPosition',
        light:light.Direction,radiance:light.Color,ambient:'('+light.AmbientColor+' * clamp('+occlusion+',0.0,1.0))',
        roughness,metallic},'lfxLit',body);
    return '('+shaded+').rgb';
}

export function refractBillboard(body,ior,depth) {
    const offset=generate('refraction_offset',{normal:'lfxNormal',view:'-effectPosition',ior,depth},'lfxBend',body);
    body.push('vec2 lfxRefracted = '+offset+';');
    return '('+generate('scene_color',{offset:'lfxRefracted'},'lfxScreen',body)+').rgb';
}

export function depthFade(body,name,distance) {
    const scene=name+'Z';
    body.push('float '+scene+' = texelFetch(SceneDepthSampler,ivec2(gl_FragCoord.xy),0).r;');
    const linear=z=>'('+z+'*DepthTransform.x + DepthTransform.y + 1.0/('+z+'*DepthTransform.z - DepthTransform.w))';
    return 'clamp(('+linear(scene)+' - '+linear('gl_FragCoord.z')+') * 0.01/max(1e-6,'+distance+'),0.0,1.0)';
}

// Opt-in native procedural patterns. The lattice hash is deterministic in
// GLSL 330. These patterns do not assume another renderer's random sequence.
export const noiseSource=[
    'float lfxHash(ivec2 cell) {',
    '    uint k = uint(cell.x)*0x9e3779b9u + uint(cell.y)*0x85ebca6bu;',
    '    k = (k ^ (k >> 16u))*0x7feb352du;',
    '    k = (k ^ (k >> 15u))*0x846ca68bu;',
    '    return float((k ^ (k >> 16u)) >> 8u) / 16777216.0;',
    '}',
    'float lfxNoise(vec2 p) {',
    '    ivec2 i = ivec2(floor(p));',
    '    vec2 a = smoothstep(vec2(0.0), vec2(1.0), fract(p));',
    '    return mix(mix(lfxHash(i), lfxHash(i+ivec2(1,0)), a.x),',
    '               mix(lfxHash(i+ivec2(0,1)), lfxHash(i+ivec2(1,1)), a.x), a.y);',
    '}',
    'float lfxCells(vec2 p) {',
    '    float best = 1.0;',
    '    for (int j=-1; j<=1; ++j) for (int i=-1; i<=1; ++i) {',
    '        ivec2 cell = ivec2(floor(p)) + ivec2(i,j);',
    '        vec2 delta = vec2(cell) + vec2(lfxHash(cell),lfxHash(cell+ivec2(47,83))) - p;',
    '        best = min(best,dot(delta,delta));',
    '    }',
    '    return sqrt(best);',
    '}'
];

export function vertexSource(lines,samplers,offset) {
    return ['#version 330',
        ...Object.keys(samplers).map(name=>'uniform sampler2D '+name+';'),
        'layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };',
        'vec3 lfxVertexMaterialNormal, lfxVertexMaterialTangent, lfxVertexMaterialBinormal;',
        'float lfxVertexMaterialBasisDeterminant;',
        'vec3 lfx_material_vertex_current(vec3 position, vec3 particleCenter) {',
        '    vec3 lfxVertexNormal = lfxVertexMaterialNormal.xzy;',
        ...lines.map(x=>'    '+x.replace(/\buTex\b/g,'Sampler0').replace(/\buTime\b/g,'EffectClock.x').replace(/\bvColor\b/g,'effectColor')),
        '    return '+offset+';',
        '}',
        '#if LFX_PARTICLE_MOTION',
        'vec3 lfx_material_vertex_previous(vec3 position, vec3 particleCenter) {',
        '    return lfx_material_vertex_current(position,particleCenter);',
        '}',
        '#endif',''].join('\n');
}
