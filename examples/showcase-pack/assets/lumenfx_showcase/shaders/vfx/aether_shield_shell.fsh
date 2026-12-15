// Original LumenFX analytic geodesic shield shell with Fresnel rim and caustic energy lattice.
float triLattice(vec2 p) {
    vec2 q = vec2(p.x * 1.1547, p.y + p.x * 0.57735);
    vec2 f = abs(fract(q) - 0.5);
    float edge = min(min(f.x, f.y), abs(f.x + f.y - 0.5));
    return smoothstep(0.075, 0.015, edge);
}

void main() {
    vec2 centered = vUv * 2.0 - 1.0;
    float radius = length(centered);
    if (radius > 0.985) discard;

    float nz = sqrt(max(0.0, 1.0 - radius * radius));
    float fresnel = pow(1.0 - nz, 2.8);
    float caustic = 0.5 + 0.5 * sin(centered.x * 7.5 + sin(centered.y * 6.0 - uTime * 1.8) + uTime * 1.2);
    vec2 sphereUv = centered / max(0.35 + nz, 0.35);
    float grid = triLattice(sphereUv * 3.4 + vec2(uTime * 0.18, -uTime * 0.14));

    float rimRing = smoothstep(0.84, 0.95, radius) * smoothstep(0.99, 0.94, radius);
    float strength = 0.20 + caustic * 0.18 + grid * (0.28 + fresnel * 0.65) + fresnel * 0.98 + rimRing * 0.85;

    vec3 sapphire = vec3(0.08, 0.44, 0.96);
    vec3 skyCyan = vec3(0.46, 0.96, 1.28);
    vec3 rgb = mix(sapphire, skyCyan, clamp(fresnel * 1.05 + grid * 0.45 + rimRing, 0.0, 1.0));
    float alpha = clamp((0.32 + fresnel * 0.58 + grid * 0.18) * smoothstep(0.985, 0.91, radius), 0.0, 0.96) * vColor.a;
    fragColor = vec4(rgb * vColor.rgb * strength, alpha);
}
