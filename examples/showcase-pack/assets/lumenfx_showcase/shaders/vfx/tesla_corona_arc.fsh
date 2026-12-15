// Original LumenFX radial multi-branch plasma discharge shader.
float arcFilament(vec2 p, float angleOffset, float phase) {
    float c = cos(angleOffset), s = sin(angleOffset);
    vec2 q = mat2(c, -s, s, c) * p;
    float jitter = 0.13 * sin(q.x * 11.0 + phase) + 0.065 * sin(q.x * 23.0 - phase * 1.7)
                 + 0.03 * cos(q.x * 41.0 + phase * 2.3);
    float d = abs(q.y - jitter);
    return exp(-d * 24.0) * smoothstep(0.96, 0.12, abs(q.x));
}

void main() {
    vec2 centered = vUv * 2.0 - 1.0;
    float radius = length(centered);
    if (radius > 0.98) discard;

    float stepTime = floor(uTime * 11.0) * 1.93 + uTime * 1.4;
    float b1 = arcFilament(centered, 0.35 + sin(stepTime) * 0.4, stepTime * 1.3);
    float b2 = arcFilament(centered, 1.92 - cos(stepTime * 0.8) * 0.5, -stepTime * 1.6 + 2.1);
    float b3 = arcFilament(centered, -1.15 + sin(stepTime * 1.2) * 0.45, stepTime * 2.1 + 4.7);

    float discharge = (b1 + b2 * 0.88 + b3 * 0.72) * smoothstep(0.98, 0.25, radius);
    float coreGlow = exp(-radius * radius * 10.0) * 0.65;
    float total = discharge * 1.22 + coreGlow;
    if (total < 0.015) discard;

    vec3 electricBlue = vec3(0.16, 0.52, 1.05);
    vec3 arcWhite = vec3(0.92, 0.98, 1.38);
    vec3 rgb = mix(electricBlue, arcWhite, clamp(discharge * 1.15, 0.0, 1.0));
    fragColor = vec4(rgb * vColor.rgb * total, clamp(total * vColor.a, 0.0, 1.0));
}
