// Original LumenFX helical energy spire column shader for beacon sanctum showcase.
void main() {
    float dx = abs(vUv.x * 2.0 - 1.0);
    float helix = 0.82 + 0.18 * sin(vUv.y * 18.0 - uTime * 4.2 + vUv.x * 6.28318);
    float core = exp(-dx * dx * 48.0);
    float sheath = exp(-dx * 6.2) * 0.38 * helix;
    float verticalMask = smoothstep(0.0, 0.07, vUv.y) * smoothstep(1.0, 0.14, vUv.y);

    float energy = (core * 1.12 + sheath) * verticalMask;
    if (energy < 0.01) discard;

    vec3 amberAura = vec3(1.02, 0.72, 0.26);
    vec3 whiteCore = vec3(1.32, 1.24, 0.92);
    vec3 rgb = mix(amberAura, whiteCore, clamp(core, 0.0, 1.0));
    fragColor = vec4(rgb * vColor.rgb * energy, clamp(energy * vColor.a, 0.0, 1.0));
}
