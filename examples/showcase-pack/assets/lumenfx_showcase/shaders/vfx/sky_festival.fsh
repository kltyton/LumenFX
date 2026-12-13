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

// Each polar sector has an independent launch delay, ballistic arc and fading tail.
float random1(float id) {
    return fract(sin(id * 71.376) * 4167.807);
}

vec3 explosion(vec2 q, float time, float speed, vec3 tint, float seed) {
    float age = fract(time);
    float s = age * 0.76 + age * age * 0.24;
    q.y -= 0.30 * s * s;
    float a = atan(q.y, q.x + 0.00001);
    float r = length(q);
    float id = floor(0.5 + a * 70.0 / TAU);
    float noise = random1(id + 71.0 * seed);
    float dir = id * TAU / 70.0 + (noise - 0.5) * 0.063;
    vec2 d = vec2(cos(dir), sin(dir));
    float fire = clamp((age - 0.09 * noise) * 1.17, 0.0, 1.0);
    float edge = (1.0 - exp(-fire * 3.2)) * speed * (0.52 + 0.48 * noise);
    float width = abs(dot(q, vec2(-d.y, d.x)));
    float spread = 0.0034 + 0.0026 * sin(TAU * age * 0.5);
    float tip = gleam(width, spread) * gleam(r - edge, 0.013);
    float tail = gleam(width, 0.0021) * gleam(r - edge, 0.123) * (1.0 - smoothstep(edge, edge + 0.004, r));
    float flicker = 0.5 + 0.5 * sin(34.0 * age + id * 2.4);
    float falloff = smoothstep(0.0, 0.055, age) * (1.0 - smoothstep(0.48 + 0.26 * noise, 1.0, age));
    vec3 c = vec3(1.66, 1.26, 0.83) * tip * 1.6 + tint * (tail * (0.91 + flicker) + tip * 1.93);
    c += tint * exp(-r * 12.0) * (1.0 - smoothstep(0.05, 0.51, age));
    return c * falloff;
}

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    vec3 c = explosion(p - vec2(0.0, -0.16), t * 0.39, 0.88, vec3(1.63, 0.37, 0.055), 2.0);
    c += explosion(p - vec2(-0.43, 0.08), 0.47 * t + 0.32, 0.53, vec3(0.018, 0.92, 1.40), 5.0);
    c += explosion(p - vec2(0.37, 0.0), 0.42 * t + 0.72, 0.57, vec3(1.49, 0.054, 0.51), 8.0);
    illuminate(p, c * 2.64);
}
