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

const float TAU = 6.28318530718;

mat2 spin(float t) {
    return mat2(cos(t), sin(t), -sin(t), cos(t));
}

float gleam(float d, float width) {
    return exp(-abs(d) / width);
}

void illuminate(vec2 p, vec3 light) {
    float cut = 1.0 - smoothstep(0.83, 0.994, max(abs(p.x), abs(p.y)));
    float strength = clamp(max(max(light.x, light.y), light.z) * 3.8, 0.0, 1.0);
    if (cut * strength < 0.001) discard;
    fragColor = lfx_apply_material_fog(vec4(light * cut, strength * effectColor.a));
}

// Build the corolla from curved glass petals with separately rotating tiers.
void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    float r = length(p);
    float a = atan(p.y, p.x + 0.00001);
    vec3 light = vec3(0.0);
    for (int j = 0; j < 5; ++j) {
        float f = float(j);
        float count = 8.0 + f * 2.0;
        float theta = a + 0.10 * t * (mod(f, 2.0) * 2.0 - 1.0) + 0.67 * f + 0.28 * r;
        float petal = TAU / count;
        float local = mod(theta + 0.5 * petal, petal) - 0.5 * petal;
        float bloom = 0.86 + 0.14 * sin(1.66 * t - 0.73 * f);
        float reach = (0.9 - 0.119 * f) * bloom;
        float u = r / reach;
        float halfLeaf = 0.48 * petal * pow(max(0.0, sin(3.14159 * min(u, 1.0))), 0.59);
        float rim = (abs(local) - halfLeaf) * r;
        float edge = gleam(rim, 0.006) + 0.29 * gleam(rim, 0.023);
        float vein = gleam(local * r, 0.004) * 0.66;
        float wave = 0.54 + 0.46 * cos(23.0 * r - 4.2 * t + f + 8.0 * local);
        vec3 hue = mix(vec3(0.55, 0.018, 1.21), vec3(1.29, 0.047, 0.30), f * 0.25);
        hue = mix(hue, vec3(1.53, 0.63, 0.11), wave * 0.43);
        float leaf = (1.0 - smoothstep(0.0, 0.005, rim)) * (0.12 + 0.23 * wave);
        float mask = smoothstep(0.25, 0.6, u) * (1.0 - smoothstep(0.98, 1.03, u));
        light += (hue * (edge + leaf) + vec3(1.19, 0.68, 0.28) * (vein + edge * wave * 0.34)) * mask;
    }
    float seeds = pow(max(0.0, cos(16.0 * a - 1.56 * t)), 6.0) * gleam(r - 0.145, 0.023);
    light += vec3(1.91, 0.84, 0.13) * (seeds + 1.95 * exp(-r * 13.2));
    illuminate(p, light * 1.28);
}
