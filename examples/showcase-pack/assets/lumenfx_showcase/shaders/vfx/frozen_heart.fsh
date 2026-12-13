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

// Convex octahedron in local space. Intersect all eight half-spaces analytically.
vec3 rotateCrystal(vec3 p, float t) {
    p.xy = spin(0.34 * sin(t * 0.91)) * p.xy;
    p.yz = spin(0.28 * cos(0.84 * t)) * p.yz;
    p.xz = spin(t * 0.84) * p.xz;
    return p * vec3(1.33, 0.71, 1.33);
}

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    vec2 q = p - vec2(0.0, sin(t * 1.6) * 0.064);
    vec3 ro = rotateCrystal(vec3(q, -2.0), t);
    vec3 rd = rotateCrystal(vec3(0, 0, 1), t);
    float start = -4.0, finish = 5.0;
    vec3 face = vec3(0.0);
    for (int j = 0; j < 8; ++j) {
        vec3 normal = vec3((j & 1) == 0 ? -1 : 1, (j & 2) == 0 ? -1 : 1, (j & 4) == 0 ? -1 : 1);
        float den = dot(normal, rd);
        float dist = (0.475 - dot(ro, normal)) / (abs(den) < 0.00001 ? 0.00001 : den);
        if (den < 0.0 && dist > start) { start = dist; face = normal; }
        if (den > 0.0) finish = min(finish, dist);
    }
    float r = length(q);
    float a = atan(q.y, q.x + 0.00001);
    float flare = gleam(q.y, 0.005) * exp(-2.5 * abs(q.x));
    float halo = r - 0.67 - 0.032 * cos(a * 8.0 + 1.5 * t);
    vec3 light = vec3(0.038, 0.42, 1.2) * (0.67 * gleam(halo, 0.008) + 0.29 * gleam(halo, 0.047));
    light += vec3(0.17, 1.08, 1.3) * flare;
    if (finish > start) {
        vec3 entry = ro + start * rd;
        vec3 exitPoint = ro + finish * rd;
        float thickness = finish - start;
        vec3 n = normalize(face);
        float fresnel = 1.0 - abs(dot(n, normalize(rd)));
        vec3 u = min(abs(entry), abs(exitPoint));
        float edge = min(min(u.x, u.z), u.y);
        float caustic = sin(31.0 * exitPoint.x + 8.0 * sin(12.0 * entry.z + t * 1.7) + 3.0 * t);
        float fracture = gleam(caustic, 0.17) * 0.9;
        vec3 glass = mix(vec3(0.026, 0.105, 0.91), vec3(0.026, 1.18, 1.25), 0.58 + 0.32 * n.y + 0.17 * n.x);
        light += glass * (0.42 + 0.58 * sin(entry.y * 8.4 - 2.6 * t) + fracture + fresnel);
        light += vec3(1.13, 1.52, 2.10) * (gleam(edge, 0.006) + exp(-thickness * 12.0) + 0.56 * exp(-r * 6.0));
    }
    illuminate(p, max(light, vec3(0.0)) * 1.58);
}
