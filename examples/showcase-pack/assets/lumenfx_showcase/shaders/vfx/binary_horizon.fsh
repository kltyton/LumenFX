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

// Lens the back facing half of the disc above and below the photon ring.
vec3 accrete(vec2 p, float t, float boost) {
    float rad = max(0.096, length(p));
    vec2 q = spin(t * (0.18 + 0.123 / rad)) * p / rad;
    float g = noise2(10.0 * q + rad * 32.0);
    float bands = 0.5 + 0.5 * sin(250.0 * rad + 9.0 * g);
    float grit = noise2(q * 37.0 + 41.0 * rad);
    float gas = (0.41 + 0.56 * grit) * (0.51 + 0.81 * bands);
    vec3 tint = mix(vec3(1.56, 0.17, 0.017), vec3(0.064, 0.52, 1.62), smoothstep(-0.42, 0.38, p.x));
    float v = gleam(rad - 0.418, 0.196) * gas;
    return boost * (tint + vec3(0.91, 0.70, 0.45) * v * 1.53)
                 * v * smoothstep(0.27, 0.345, rad);
}

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    vec2 q = spin(0.24 + 0.19 * sin(t * 0.67)) * p;
    float r = length(q);
    float radius = 0.292 + 0.007 * sin(t * 1.93);
    float arc = sqrt(max(0.0, radius * radius * 1.59 - q.x * q.x));
    float front = q.y + 0.067 * exp(-q.x * q.x * 3.9);
    float horizon = r - radius;
    vec3 light = accrete(vec2(q.x, front * 5.0), t, 2.7);
    float fold = (abs(front) - arc) * (front < 0.0 ? 3.9 : 6.5);
    light += accrete(vec2(q.x, fold + 0.31), t, 2.22) * (1.0 - smoothstep(0.29, 0.414, abs(q.x)));
    light += vec3(1.28, 0.75, 0.31) * (gleam(horizon, 0.009) + gleam(horizon, 0.044) * 0.29);
    light *= 1.0 - smoothstep(0.74, 0.99, r);
    float lens = smoothstep(-0.01, 0.003, horizon);
    // The occluding core absorbs the background without emitting light into HDR exposure.
    vec3 c = light * lens;
    float a = mix(1.0, min(1.0, 5.6 * length(c)), lens);
    fragColor = lfx_apply_material_fog(vec4(c * 1.65, a * effectColor.a));
}
