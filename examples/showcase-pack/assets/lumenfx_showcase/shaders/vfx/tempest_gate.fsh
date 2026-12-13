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

float surge(vec2 p, float seed, float t) {
    vec2 domain = vec2(p.y * 3.1 + seed, t * 1.5);
    float trunk = noise2(domain) - 0.5;
    float bolt = noise2(domain * 3.9) * 0.29 + noise2(domain * 11.8) * 0.12;
    float dist = abs(p.x - (trunk + bolt - 0.205) * (0.61 + 0.36 * p.y));
    float core = 1.0 - smoothstep(0.001, max(0.005, 1.2 * fwidth(dist)), dist);
    return core * 2.1 + exp(-dist * 74.0) + 0.31 * exp(-dist * 14.5);
}

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    float r = length(p);
    vec2 d = p / max(r, 0.0001);
    float arc = noise2(5.0 * d + 0.74 * t);
    float z = r - 0.61 - (arc - 0.5) * 0.18 - (noise2(18.0 * d - t) - 0.5) * 0.05;
    float aura = exp(-abs(z) * 15.0);
    float rim = exp(-abs(z) * 84.0);
    float storm = surge(p, 4.3, t) + 0.63 * surge(p * vec2(-1.2, 0.91), 32.5, t * 0.81);
    float pulse = 0.64 + 0.55 * smoothstep(0.0, 0.89, sin(t * 3.6));
    float bolt = storm * pulse * (1.0 - smoothstep(0.58, 0.88, r));
    float spark = (0.75 + 0.53 * arc) * rim + bolt + 0.24 * aura;
    vec3 hue = mix(vec3(0.37, 0.044, 1.0), vec3(0.01, 0.69, 1.25), 0.5 + 0.5 * d.y);
    vec3 col = hue * spark + vec3(0.68, 0.86, 1.0) * spark * spark * 0.55;
    col *= 1.0 - smoothstep(0.8, 0.99, r);
    float a = min(1.0, 4.0 * spark) * effectColor.a;
    if (a < 0.005) discard;
    fragColor = lfx_apply_material_fog(vec4(col * 1.72, a));
}
