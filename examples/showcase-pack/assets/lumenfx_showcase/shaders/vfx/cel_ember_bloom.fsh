// Original LumenFX stylized cel-shaded ember bloom shader with stepped contour bands.
void main() {
    vec2 centered = vUv * 2.0 - 1.0;
    float t = uTime * 2.3;
    float wobble = 0.14 * sin(centered.y * 5.2 - t * 2.0) * cos(centered.x * 4.4 + t * 1.1)
                 + 0.08 * sin((centered.x + centered.y) * 7.5 - t * 2.7);
    vec2 teardrop = vec2(centered.x * (1.05 + 0.35 * max(0.0, centered.y)), centered.y * 0.94 + 0.08);
    float contour = 1.0 - length(teardrop) + wobble;
    if (contour < 0.12) discard;

    vec3 bandColor;
    if (contour > 0.72) {
        bandColor = vec3(1.22, 1.14, 0.78);
    } else if (contour > 0.46) {
        bandColor = vec3(1.10, 0.56, 0.10);
    } else if (contour > 0.25) {
        bandColor = vec3(0.84, 0.18, 0.05);
    } else {
        bandColor = vec3(0.24, 0.04, 0.03);
    }

    float rim = smoothstep(0.12, 0.20, contour) * (1.0 - smoothstep(0.20, 0.28, contour));
    bandColor += vec3(0.32, 0.08, 0.02) * rim;
    float alpha = smoothstep(0.12, 0.17, contour) * vColor.a;
    fragColor = vec4(bandColor * vColor.rgb, clamp(alpha, 0.0, 1.0));
}
