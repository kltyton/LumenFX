// Original LumenFX dual-harmonic concentric shockwave annulus shader.
void main() {
    vec2 centered = vUv * 2.0 - 1.0;
    float radius = length(centered);
    if (radius > 0.99) discard;

    float primaryDist = abs(radius - 0.66);
    float secondaryDist = abs(radius - 0.48);
    float theta = atan(centered.y, centered.x);
    float shimmer = 0.86 + 0.14 * sin(theta * 8.0 + uTime * 3.2);

    float primary = (smoothstep(0.10, 0.025, primaryDist) * 1.05 + exp(-primaryDist * 13.0) * 0.42) * shimmer;
    float innerEcho = exp(-secondaryDist * 22.0) * 0.36;
    float intensity = (primary + innerEcho) * smoothstep(0.99, 0.86, radius);
    if (intensity < 0.015) discard;

    vec3 outerCyan = vec3(0.58, 0.86, 1.08);
    vec3 peakWhite = vec3(1.26, 1.30, 1.35);
    vec3 rgb = mix(outerCyan, peakWhite, clamp(primary * 0.85, 0.0, 1.0));
    fragColor = vec4(rgb * vColor.rgb * intensity, clamp(intensity * vColor.a, 0.0, 1.0));
}
