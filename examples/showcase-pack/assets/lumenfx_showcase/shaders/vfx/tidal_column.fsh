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

// Refracted threads cross the horizon as the descending wave strikes a pool of light.
void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    float strike = 0.5 + 0.5 * sin(2.52 * t);
    float cx = 0.048 * sin(2.9 * t + 4.2 * p.y);
    float y = p.y - 0.43;
    float x = p.x - cx * smoothstep(0.0, 1.0, -y);
    float field = noise2(vec2(7.4 * x, 3.5 * y - t * 3.9));
    float warp = 0.084 * (field - 0.5);
    float width = 0.125 + 0.056 * strike + 0.1 * abs(y);
    float u = (x + warp) / width;
    float micro = noise2(vec2(18.6 * u, 8.0 * y - 7.8 * t));
    float dense = noise2(vec2(9.3 * u, 2.0 * y - 3.2 * t));
    float rays = gleam(u, 0.57) * (0.11 + dense * (0.29 + 1.21 * micro));
    rays += gleam(u + 0.47, 0.047) * (0.4 + field) + gleam(u - 0.56, 0.082) * micro;
    vec3 tint = mix(vec3(0.09, 0.25, 1.48), vec3(0.018, 1.04, 1.42), dense);
    vec3 col = (tint * rays + vec3(1.42, 1.71, 1.96) * gleam(u, 0.07))
             * (1.0 - smoothstep(-0.063, 0.043, y)) * (0.88 + strike);
    float r = length(vec2(p.x, y * 3.6));
    for (int i = 0; i < 3; ++i) {
        float age = fract(t * 0.54 + float(i) / 3.0);
        float arc = r - age * 0.98;
        col += vec3(0.076, 1.35, 1.74) * (gleam(arc, 0.022) + gleam(arc + 0.047, 0.009)) * (1.0 - age);
    }
    col += vec3(0.25, 0.65, 1.34) * (1.7 * gleam(y, 0.016) * exp(-abs(p.x) * 4.0)
            + 1.23 * exp(-r * 5.0));
    illuminate(p, 1.59 * col);
}
