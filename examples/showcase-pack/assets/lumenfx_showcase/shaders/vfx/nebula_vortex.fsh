// Original LumenFX logarithmic polar vortex shader with dual-layer harmonic shear.
float hashPolar(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

float valueNoise2(vec2 p) {
    vec2 cell = floor(p);
    vec2 frac = fract(p);
    vec2 u = frac * frac * (3.0 - 2.0 * frac);
    float a = hashPolar(cell);
    float b = hashPolar(cell + vec2(1.0, 0.0));
    float c = hashPolar(cell + vec2(0.0, 1.0));
    float d = hashPolar(cell + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

void main() {
    vec2 centered = vUv * 2.0 - 1.0;
    float radius = length(centered);
    if (radius > 0.99) discard;

    float theta = atan(centered.y, centered.x);
    float logRadius = log(max(radius, 0.04));
    float spiralPhaseA = theta * 3.0 - logRadius * 4.6 - uTime * 2.4;
    float spiralPhaseB = theta * 5.0 + logRadius * 2.8 + uTime * 1.3;

    float ribbons = pow(0.5 + 0.5 * sin(spiralPhaseA), 2.2) * 0.72
                  + pow(0.5 + 0.5 * cos(spiralPhaseB), 3.0) * 0.38;
    float dust = valueNoise2(vec2(cos(spiralPhaseA) * 2.4 + radius * 3.6, sin(spiralPhaseA) * 2.4 - uTime * 0.55));
    float horizonCore = exp(-radius * radius * 9.5) * 1.25;
    float envelope = smoothstep(0.99, 0.58, radius);

    float energy = (ribbons * (0.55 + 0.65 * dust) + horizonCore) * envelope;
    if (energy < 0.015) discard;

    vec3 outerIndigo = vec3(0.16, 0.12, 0.68);
    vec3 midTeal = vec3(0.28, 0.78, 0.98);
    vec3 starCore = vec3(1.22, 1.18, 1.35);

    vec3 rgb = mix(outerIndigo, midTeal, clamp(ribbons * 0.9 + dust * 0.3, 0.0, 1.0));
    rgb = mix(rgb, starCore, clamp(horizonCore * 0.85, 0.0, 1.0));
    fragColor = vec4(rgb * vColor.rgb * energy, clamp(energy * vColor.a, 0.0, 1.0));
}
