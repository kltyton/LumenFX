#version 330
layout(std140) uniform EffectFrame { vec4 EffectClock; vec4 MaterialParameters; };
in vec4 effectColor;
in vec2 effectUV;
out vec4 fragColor;

float lattice(vec2 p) {
    vec3 m = fract(vec3(p.xyx) * vec3(0.1031, 0.1077, 0.0973));
    m += dot(m, m.yzx + 19.41);
    return fract((m.x + m.z) * m.y);
}

float noise2(vec2 p) {
    vec2 i = floor(p), f = fract(p);
    vec2 t = f * f * (3.0 - 2.0 * f);
    return mix(mix(lattice(i), lattice(i + vec2(1.0, 0.0)), t.x),
               mix(lattice(i + vec2(0.0, 1.0)), lattice(i + vec2(1.0)), t.x), t.y);
}

void main() {
    vec2 q = effectUV * 2.0 - 1.0;
    vec2 drift = vec2(0.22, -0.47) * (EffectClock.x * MaterialParameters.x);
    float billow = noise2(q * 2.4 + drift) * 0.67 + noise2(q * 5.5 - drift) * 0.33;
    float r2 = dot(q, q) + MaterialParameters.y * (billow - 0.5);
    float coverage = (1.0 - smoothstep(0.03, 0.86, r2)) * (0.4 + 0.6 * billow);
    fragColor = vec4(effectColor.rgb, effectColor.a * coverage);
}
