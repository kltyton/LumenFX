#version 330
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
in vec4 effectColor;
in vec2 effectUV;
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
#if LFX_SCENE_COLOR
    vec2 p = 2.0 * effectUV - 1.0;
    float envelope = 1.0 - smoothstep(0.12, 0.94, dot(p, p));
    if (envelope <= 0.0 || MaterialParameters.x <= 0.0) discard;
    float t = EffectClock.x * MaterialParameters.y;
    vec2 q = p * MaterialParameters.z;
    vec2 flow = vec2(sin(q.y + t + 0.7 * cos(q.x - t)),
                     cos(q.x - 1.32 * t + 0.8 * sin(q.y + t)));
    vec2 texel = vec2(Geometry.w, CameraUp.w);
    vec2 offset = flow * (MaterialParameters.x * envelope) * texel;
    vec2 sampleUV = lfx_scene_color_offset_uv(offset);
    vec3 scene = lfx_material_scene_color(sampleUV).rgb;
#if LFX_PARTICLE_GAMMA_TARGET
    scene = linearToSrgb(scene);
#endif
    fragColor = vec4(scene, clamp(effectColor.a * envelope * MaterialParameters.w, 0.0, 1.0));
#else
    discard;
#endif
}
