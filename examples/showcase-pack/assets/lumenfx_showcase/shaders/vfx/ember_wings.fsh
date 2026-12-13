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

// The leading edge and each row of flight feathers share the same wingbeat.
vec3 featherFan(vec2 p, float time, float spread) {
    vec3 sum = vec3(0.0);
    for (int i = 0; i < 14; ++i) {
        float f = float(i) / 13.0;
        float w = time - f * 1.35;
        float uplift = 0.35 * sin(w) + 0.105 * sin(w * 2.0 + 0.4);
        float span = (0.88 - 0.48 * f) * (0.94 + 0.06 * spread);
        float u = p.x / span;
        float curve = sin(u * 3.14159);
        float y = 0.061 + 0.18 * curve + u * (0.48 - 1.04 * f + uplift)
                - 0.132 * sin(5.4 * u) * u + 0.028 * sin(10.0 * u - time);
        float taper = smoothstep(0.0, 0.36, u) * (1.0 - smoothstep(0.68, 1.0, u));
        float d = abs(p.y - y);
        float barbs = 0.59 + 0.41 * cos(164.0 * u + 109.0 * d - 3.0 * time);
        vec3 fire = mix(vec3(1.8, 0.66, 0.055), vec3(1.03, 0.008, 0.042), f);
        float shaft = gleam(d, 0.008 + 0.005 * taper) * (0.5 + 0.5 * sin(u * 8.0 - time * 3.2));
        sum += taper * (fire * (0.77 * barbs * gleam(d, 0.032) + shaft)
                + vec3(1.0, 0.93, 0.54) * gleam(d, 0.004) * (1.18 - f));
    }
    return sum;
}

void main() {
    vec2 p = (effectUV * 2.0 - 1.0) * vec2(1.0, -1.0);
    float t = EffectClock.x;
    vec2 q = vec2(abs(p.x), p.y - 0.055 * sin(2.2 * t));
    float wing = 2.22 * t;
    vec3 light = featherFan(q, wing, cos(wing));
    float drop = clamp(-q.y, 0.0, 0.87);
    float train = abs(q.x - drop * (0.14 + 0.11 * sin(8.0 * drop - wing)));
    light += vec3(1.95, 0.38, 0.028) * gleam(train, 0.013 + 0.021 * drop)
             * (1.0 - smoothstep(0.0, 0.81, abs(q.y))) * (1.0 - smoothstep(0.08, 0.27, q.y));
    vec2 core = q * vec2(2.4, 0.74);
    light += vec3(2.2, 1.3, 0.59) * exp(-length(core) * 12.0);
    light += vec3(1.6, 0.32, 0.02) * gleam(q.y - 0.04, 0.009) * exp(-q.x * 5.0);
    illuminate(p, light * 1.74);
}
