// Original LumenFX hexagonal crystalline fracture and chromatic plasma seam shader.
float hexEdgeDist(vec2 p) {
    const vec2 k = vec2(1.0, 1.7320508);
    vec2 h = k * 0.5;
    vec2 a = mod(p, k) - h;
    vec2 b = mod(p - h, k) - h;
    vec2 gv = dot(a, a) < dot(b, b) ? a : b;
    vec2 av = abs(gv);
    float d = max(dot(av, normalize(vec2(1.0, 1.7320508))), av.x);
    return 0.5 - d;
}

void main() {
    vec2 centered = vUv * 2.0 - 1.0;
    float radius = length(centered);
    if (radius > 0.99) discard;

    float spin = uTime * 0.45;
    float cs = cos(spin), sn = sin(spin);
    vec2 rotUv = mat2(cs, -sn, sn, cs) * centered;

    float seam = hexEdgeDist(rotUv * 5.2 + vec2(sin(uTime * 0.7) * 0.25, cos(uTime * 0.6) * 0.25));
    float fracture = smoothstep(0.11, 0.018, seam);
    float facet = smoothstep(0.015, 0.22, seam);
    float radialFade = smoothstep(0.99, 0.42, radius);
    float pulse = 0.75 + 0.25 * sin(radius * 9.0 - uTime * 3.8);
    float nucleus = exp(-radius * radius * 11.0) * 1.15;

    float emission = (nucleus + fracture * 0.95 * pulse + facet * 0.22) * radialFade;
    if (emission < 0.02) discard;

    vec3 crystalBody = vec3(0.10, 0.72, 0.62);
    vec3 seamPlasma = vec3(0.68, 1.28, 0.95);
    vec3 coreWhite = vec3(1.22, 1.32, 1.25);

    vec3 rgb = mix(crystalBody, seamPlasma, clamp(fracture * 1.15, 0.0, 1.0));
    rgb = mix(rgb, coreWhite, clamp(nucleus * 0.85, 0.0, 1.0));
    fragColor = vec4(rgb * vColor.rgb * emission, clamp(emission * vColor.a, 0.0, 1.0));
}
