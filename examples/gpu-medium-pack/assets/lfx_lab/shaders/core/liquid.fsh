#version 330
in vec4 effectColor;
in vec4 effectParticle;
in vec4 effectCustom;
in vec3 effectPosition;
out vec4 fragColor;

#if LFX_SCENE_COLOR
layout(std140) uniform EffectView {
    vec4 CameraRight;
    vec4 CameraUp;
    vec4 Geometry;
};
#moj_import <lumenfx:srgb.glsl>
#moj_import <lumenfx:material_view.glsl>
#moj_import <lumenfx:material_scene_color.glsl>
#endif

void main() {
    vec3 v = -effectPosition / max(0.00001, length(effectPosition));
    vec3 n = effectCustom.xyz / max(0.00001, length(effectCustom.xyz));
    if (dot(n, v) < 0.0) n = -n;
    float cosine = clamp(dot(n, v), 0.0, 1.0);
    float fresnel = 0.0204 + 0.9796 * pow(1.0 - cosine, 5.0);
    float thickness = max(0.0, effectParticle.x);
    vec3 pigment = clamp(effectColor.rgb, 0.0, 1.0);
    vec3 transmittance = exp(-(vec3(0.65) + (1.0 - pigment) * 2.7) * thickness);
    vec3 behind = pigment;
    vec3 reflected = reflect(-v, n);
    vec3 sky = mix(vec3(0.08,0.12,0.16), vec3(0.7,0.87,1.0), smoothstep(-0.42,0.6,reflected.y));
#if LFX_SCENE_COLOR
    // Project the bend, not the full view direction, into the immutable scene snapshot.
    vec3 bend = refract(-v, n, 1.0 / 1.333) + v;
    vec2 offset = vec2(dot(bend, CameraRight.xyz), dot(bend, CameraUp.xyz));
    offset *= min(0.18, thickness / max(0.35, length(effectPosition)));
    behind = lfx_material_scene_color(lfx_scene_color_offset_uv(offset)).rgb;
#endif
    vec3 key = normalize(vec3(-0.45,1.0,0.25));
    float gloss = pow(max(0.0,dot(reflected,key)), 96.0);
    vec3 scatter = pigment * (0.40 + 0.60 * max(0.0,dot(n,key)));
    vec3 result = mix(mix(scatter, behind, transmittance), sky, fresnel) + vec3(1.3 * gloss);
#if LFX_SCENE_COLOR && LFX_PARTICLE_GAMMA_TARGET
    result = linearToSrgb(result);
#endif
    fragColor = vec4(result, effectColor.a);
}
