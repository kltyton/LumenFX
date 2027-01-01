// Inline custom_glsl is a complete shader when it begins with #version.
// Only request blocks provided by the standard sprite/ribbon pipelines. No
// private imports or user-provided shader source are needed in a resource pack.
export function beginFragment(lines,info) {
    lines.push('#version 330',
        ...Object.keys(info.samplers).map(name=>'uniform sampler2D '+name+';'),
        'layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };');
    if(info.sceneDepth)lines.push('uniform sampler2D SceneDepthSampler;');
    if(info.camera||info.sceneColor||info.sceneDepth)lines.push(
        'layout(std140) uniform EffectView {',
        '    vec4 CameraRight;',
        '    vec4 CameraUp;',
        '    vec4 Geometry;',
        '#if LFX_MACRO_UV',
        '    vec4 MacroUV;',
        '#endif',
        '#if LFX_DEPTH_PROJECTION',
        '    vec4 DepthTransform;',
        '#endif',
        '};');
    // MaterialView input bit 2 supplies the second std140 vec4. Other fields
    // following this prefix are unused by native graph materials.
    if(info.sceneColor)lines.push('uniform sampler2D LfxSceneColor;',
        'layout(std140) uniform MaterialView { vec4 MaterialTemporalAA; vec4 MaterialCamera; };');
    if(info.helpers)lines.push(...info.helpers);
    lines.push('in vec2 effectUV;', 'in vec2 effectUV1;', 'in vec4 effectColor;',
        'in vec4 effectParticle;', 'in vec4 effectCustom;', 'in vec3 effectPosition;',
        '#if LFX_APPLY_FOG && !LFX_PIXEL_FOG', 'in vec4 effectFog;', '#endif',
        'out vec4 fragColor;', '#define vUv effectUV', '#define vColor effectColor',
        '#define uTime EffectClock.x', '#define vWorldPos effectPosition', '#define uTex Sampler0',
        'void main() {');
}

export function endFragment(lines) {
    lines.push('if (MaterialParameters.y > 0.0001) fragColor.rgb *= MaterialParameters.y;',
        '#if LFX_APPLY_FOG && !LFX_PIXEL_FOG',
        '#if LFX_FOG_BLEND == 1',
        'fragColor.rgb *= effectFog.a;',
        '#elif LFX_FOG_BLEND == 2',
        'fragColor.rgb = fragColor.rgb * effectFog.a + effectFog.rgb * fragColor.a;',
        '#else',
        'fragColor.rgb = fragColor.rgb * effectFog.a + effectFog.rgb;',
        '#endif','#endif','}');
}
