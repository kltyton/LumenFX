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

// Depth-sorted parametric streamers on a twisting helix, folded in screen space.
void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    vec2 q = spin(0.14 * sin(0.5 * t)) * p;
    vec3 light = vec3(0.0);
    float roll = 0.48 + 0.12 * sin(t);
    float envelope = 1.0 - smoothstep(0.56, 1.02, abs(q.x));
    for (int i=0; i<9; ++i) {
        float f = float(i);
        float s = q.x * (5.0 + 0.19 * f) - t * 1.76 + f * 0.61;
        float z = 0.5 + 0.5 * cos(s);
        float path = roll * sin(s) + 0.052 * cos(s * 1.8 + t) + 0.20 * sin(q.x * 2.9 + 0.9 * t);
        float dist = q.y - path * envelope;
        float w = 0.006 + 0.035 * z * z;
        float peak = gleam(dist, w);
        float flare = gleam(dist, 0.005);
        float fold = gleam(dist + 0.028 * cos(s), 0.003);
        float beads = pow(max(0.0, cos(63.0 * q.x + f * 0.905 - 4.8 * t)), 8.0);
        vec3 c = 0.56 + 0.53 * cos(vec3(0.12, 2.36, 4.71) + f * 0.63 + t * 0.55 + q.x);
        light += (0.17 + 0.94 * z) * (c * (1.44 * peak + fold * 0.7 + 0.16 * gleam(dist, 0.109))
               + vec3(0.73, 0.87, 1.25) * (0.29 * flare + beads * peak));
    }
    illuminate(p, 1.43 * light * envelope);
}
