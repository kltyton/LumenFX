#version 330
#moj_import <lumenfx:material_fog.glsl>

layout(std140) uniform EffectFrame {
    vec4 EffectClock;
    vec4 MaterialParameters;
};

in vec2 effectUV;
in vec2 effectUV1;
in vec4 effectColor;
in vec4 effectParticle;
in vec4 effectCustom;
out vec4 fragColor;

float hash2(vec2 p) {
    vec3 h = fract(p.xyx * vec3(0.1031, 0.11369, 0.13787));
    h += dot(h, h.yzx + 19.19);
    return fract((h.x + h.y) * h.z);
}

float noise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash2(i), hash2(i + vec2(1, 0)), f.x),
               mix(hash2(i + vec2(0, 1)), hash2(i + vec2(1)), f.x), f.y);
}

// Sample in the rotating unit circle to avoid a polar seam at the left limb.
void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float r = length(p);
    if (r > 0.995) discard;
    float t = EffectClock.x;
    vec2 q = p / max(r, 0.0001);
    float x = r - 0.416;
    float turn = 0.23 * t + 1.9 * x;
    vec2 d = mat2(cos(turn), sin(turn), -sin(turn), cos(turn)) * q;
    float n = noise2(5.0 * d + vec2(1.7 * x, -0.6 * t + 4.0 * x));
    float flare = noise2(14.0 * d + vec2(n * 2.4, 8.0 * x - t));
    float strands = noise2(42.0 * d + vec2(3.0 * flare, t - 8.0 * x));
    float curl = n * 0.57 + flare * 0.28 + strands * 0.15;
    float corona = exp(-max(x, 0.0) * (18.0 - 14.5 * curl));
    float lace = smoothstep(0.34, 0.92, curl - 0.65 * x) * (0.44 + strands);
    float edge = exp(-abs(x) * 116.0);
    float arc = max(0.0, dot(q, vec2(cos(t * 0.7), sin(t * 0.7))));
    float sun = smoothstep(-0.006, 0.002, x);
    float energy = corona * (0.29 + 2.4 * lace) + edge * (0.86 + arc * arc);
    vec3 fire = mix(vec3(0.98, 0.072, 0.009), vec3(1.6, 0.72, 0.16), clamp(energy, 0.0, 1.0));
    vec3 core = vec3(0.011, 0.004, 0.014) + vec3(0.55, 0.17, 0.025) * exp(min(x, 0.0) * 41.0);
    vec3 rgb = mix(core, fire * energy + vec3(1.0, 0.87, 0.58) * edge, sun);
    float a = mix(1.0, min(1.0, 3.2 * energy), sun) * (1.0 - smoothstep(0.78, 0.99, r));
    fragColor = lfx_apply_material_fog(vec4(rgb, a * effectColor.a));
}
