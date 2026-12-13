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

// Project three rotating hoops with distinct normals into the same three-dimensional frame.
vec3 hoop(vec2 p, float phase, float turn, vec3 tint, float radius, float t) {
    vec2 q = spin(turn) * p;
    float pitch = 0.44 + 0.34 * cos(phase);
    vec2 circle = vec2(q.x, q.y / pitch);
    float r = length(circle);
    float a = atan(circle.y, circle.x + 0.000001);
    float depthWeight = smoothstep(-radius, radius, circle.y);
    float wave = 0.034 * sin(7.0 * a + phase * 3.0);
    float err = (r - radius - wave) * pitch;
    float shine = 0.52 + 0.48 * sin(3.0 * a - 1.97 * t + phase);
    float filigree = pow(max(0.0, cos(42.0 * a + t * 3.7)), 2.0);
    vec3 orbit = tint * (1.3 * gleam(err, 0.011) + 0.35 * gleam(err, 0.041)
                     + filigree * gleam(err + 0.038, 0.011));
    float path = t * 1.53 + phase;
    float bodyRadius = radius + 0.034 * sin(7.0 * path + 3.0 * phase);
    vec2 v = q - bodyRadius * vec2(cos(path), pitch * sin(path));
    vec3 sun = tint * (1.24 * exp(-length(v) * 14.0) + 0.31 * exp(-abs(v.y) * 136.0 - 7.0 * abs(v.x)));
    sun += vec3(1.78, 1.4, 0.81) * (1.0 - smoothstep(0.017, 0.045, length(v)));
    return orbit * (0.32 + 1.17 * depthWeight) * (0.43 + shine) + sun;
}

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    float d = t * 0.74;
    float r = length(p);
    vec3 light = hoop(p, d, 0.54 * d, vec3(1.48, 0.25, 0.023), 0.77, t)
               + hoop(p, d + 2.1, 0.74 * d + 1.05, vec3(0.12, 0.71, 1.71), 0.694, t)
               + hoop(p, d + 4.2, 0.92 * d + 2.10, vec3(0.26, 1.00, 0.62), 0.65, t);
    float core = 0.106 + 0.019 * sin(2.3 * t);
    light += vec3(0.97, 0.74, 1.61) * (1.46 * exp(-r * 8.0) + gleam(r - core, 0.013));
    illuminate(p, 1.80 * light);
}
