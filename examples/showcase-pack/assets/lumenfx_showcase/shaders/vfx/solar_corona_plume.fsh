// Original LumenFX rising thermal plasma plume with multi-octave trigonometric turbulence.
float plumeField(vec2 p, float t) {
    float sum = 0.0;
    float amp = 0.52;
    mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
    for (int i = 0; i < 4; i++) {
        vec2 q = p + vec2(sin(p.y * 1.7 - t), cos(p.x * 1.5 + t * 0.8)) * 0.45;
        sum += amp * (0.5 + 0.5 * sin(q.x * 2.1 + sin(q.y * 2.3 - t * 1.3)));
        p = rot * p * 1.95 + vec2(1.4, -t * 0.65);
        amp *= 0.52;
    }
    return sum;
}

void main() {
    vec2 centered = vUv * 2.0 - 1.0;
    vec2 shaped = vec2(centered.x * (1.15 + 0.35 * max(0.0, centered.y)), centered.y * 0.92 + 0.12);
    float t = uTime * 2.6;
    float turb = plumeField(shaped * 2.4, t);
    float dist = length(shaped + vec2((turb - 0.5) * 0.42, (turb - 0.5) * 0.28));

    float heat = clamp(1.12 - dist * 1.28 + (turb - 0.45) * 0.58, 0.0, 1.4);
    if (heat < 0.07) discard;

    vec3 crimson = vec3(0.82, 0.12, 0.02);
    vec3 amber = vec3(1.18, 0.54, 0.08);
    vec3 solarWhite = vec3(1.38, 1.28, 0.92);

    vec3 rgb = mix(crimson, amber, smoothstep(0.08, 0.52, heat));
    rgb = mix(rgb, solarWhite, smoothstep(0.60, 1.08, heat));
    float alpha = smoothstep(0.07, 0.34, heat) * vColor.a;
    fragColor = vec4(rgb * vColor.rgb, clamp(alpha, 0.0, 1.0));
}
