// Original LumenFX depth-soft atmospheric sunwell light shaft shader.
void main() {
    float axialFade = pow(clamp(1.0 - vUv.y, 0.0, 1.0), 1.45) * smoothstep(0.0, 0.07, vUv.y);
    float lateralFade = smoothstep(0.0, 0.28, vUv.x) * smoothstep(1.0, 0.72, vUv.x);

    float flutes = 0.58 + 0.42 * cos(vUv.x * 19.0 + 0.5) * cos(vUv.x * 9.5 - 0.25);
    float drift = 0.84 + 0.16 * sin(vUv.y * 12.0 - uTime * 0.9 + sin(vUv.x * 8.0 + uTime * 0.35));
    float softDepth = lfx_soft_particle_alpha();

    float radiance = axialFade * lateralFade * flutes * drift * softDepth * 0.56;
    if (radiance < 0.006) discard;

    vec3 warmGold = vec3(1.08, 0.82, 0.44);
    vec3 zenithWhite = vec3(1.28, 1.18, 0.88);
    vec3 rgb = mix(warmGold, zenithWhite, pow(clamp(1.0 - vUv.y, 0.0, 1.0), 1.8));
    fragColor = vec4(rgb * vColor.rgb * radiance, clamp(radiance * vColor.a, 0.0, 1.0));
}
