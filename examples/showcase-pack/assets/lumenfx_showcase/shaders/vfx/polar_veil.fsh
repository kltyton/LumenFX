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

// Three folds drift at different speeds. Each filament shares its fold's moving foot.
void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x * 0.72;
    vec3 light = vec3(0.0);
    for (int i = 0; i < 3; ++i) {
        float k = float(i);
        float u = p.x + p.y * (0.12 + 0.04 * k);
        float s = 4.8 * u + 1.76 * k + t * (1.0 - 0.26 * k);
        float fold = sin(s + 0.94 * sin(s * 1.7 - t)) * 0.179;
        float y = p.y + fold + 0.06 * sin(s * 2.6) + 0.19 * k - 0.42;
        float rays = noise2(vec2(87.0 * u + 5.0 * fold + t * 1.8, k + 0.69 * t));
        float wind = noise2(vec2(9.4 * u + t, k * 7.5 - t * 0.44));
        float fan = exp(-abs(y) * (y > 0.0 ? 47.0 : (4.8 - 2.6 * wind)));
        float edge = exp(-abs(y) * 105.0);
        vec3 green = mix(vec3(0.008, 0.93, 0.53), vec3(0.04, 0.39, 1.27), 0.5 + 0.5 * sin(s));
        vec3 ice = mix(green, vec3(0.56, 0.028, 0.93), smoothstep(0.025, 0.52, -y));
        light += (ice * (0.39 + rays * 0.84) * fan + edge * vec3(0.46, 0.97, 0.92))
               * (0.40 + 1.21 * wind);
    }
    light *= (1.0 - smoothstep(0.60, 0.99, abs(p.x))) * (1.0 - smoothstep(0.67, 0.98, abs(p.y)));
    float a = clamp(dot(light, vec3(1.1, 2.2, 1.2)), 0.0, 1.0);
    if (a < 0.004) discard;
    fragColor = lfx_apply_material_fog(vec4(1.64 * light, a * effectColor.a));
}
