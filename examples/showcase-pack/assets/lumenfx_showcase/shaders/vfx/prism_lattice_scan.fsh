// Original LumenFX crystalline facet scan & interference band shader for 3D .lfmesh sentinels.
void main() {
    float waveA = 0.5 + 0.5 * sin(vWorldPos.y * 34.0 - uTime * 3.6);
    float waveB = 0.5 + 0.5 * sin((vWorldPos.x + vWorldPos.z) * 14.0 + uTime * 2.1);
    float scanBand = smoothstep(0.28, 0.78, waveA) * 0.68 + waveB * 0.22;

    vec2 uvEdge = min(vUv, 1.0 - vUv);
    float facetRim = smoothstep(0.11, 0.0, min(uvEdge.x, uvEdge.y));
    float body = 0.30 + scanBand * 0.55 + facetRim * 0.72;

    vec3 azureDeep = vec3(0.10, 0.46, 0.92);
    vec3 prismAqua = vec3(0.52, 0.98, 1.24);
    vec3 rgb = mix(azureDeep, prismAqua, clamp(facetRim * 0.85 + scanBand * 0.50, 0.0, 1.0));
    float alpha = clamp((0.32 + scanBand * 0.38 + facetRim * 0.32) * vColor.a, 0.0, 0.94);
    fragColor = vec4(rgb * vColor.rgb * body, alpha);
}
