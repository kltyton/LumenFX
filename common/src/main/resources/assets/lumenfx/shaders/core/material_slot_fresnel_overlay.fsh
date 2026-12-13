#version 330

#moj_import <minecraft:dynamictransforms.glsl>

layout(std140) uniform LumenMaterialOverlay {
    vec4 OverlayStrengthAndFresnel; // x=strength, y=normalStrength, z=normalFresnelPower, w=vertexFresnelPower
    vec4 OverlayEmissiveColor;      // rgb=emissiveColor*scale, a=lightmapMix
    vec4 OverlayDetailUv;           // xy=detailScale, zw=detailScroll
    vec4 OverlayDissolveAndFlags;   // x=dissolveMin, y=dissolveMax, z=lightmapFloor, w=timeSeconds
    vec4 OverlayDetailChannel;      // rgba channel weights for Sampler1
    vec4 OverlayAreaMaskChannel;    // rgba channel weights for Sampler3
    vec4 OverlayFlags;              // x=invertAreaMask, y=translucentAlpha, z=0, w=0
};

uniform sampler2D Sampler0; // Tangent-space normal map (or flat normal fallback)
uniform sampler2D Sampler1; // Scrolling detail/dissolve noise map (or white fallback)
uniform sampler2D Sampler3; // Static area mask map (or white fallback)

in vec3 vViewPos;
in vec3 vViewNormal;
in vec2 vTexCoord0;
in vec4 vVertexColor;
in vec4 vLightMapColor;

out vec4 fragColor;

void main() {
    float strength = max(0.0, OverlayStrengthAndFresnel.x);
    if (strength <= 0.0) {
        discard;
    }

    float nLen = length(vViewNormal);
    vec3 N = nLen > 1e-5 ? (vViewNormal / nLen) : vec3(0.0, 0.0, 1.0);
    if (!gl_FrontFacing) {
        N = -N;
    }
    float vLen = length(vViewPos);
    vec3 V = vLen > 1e-5 ? (-vViewPos / vLen) : vec3(0.0, 0.0, 1.0);

    // Reconstruct view-space cotangent frame (T, B, N) from screen-space derivatives
    vec3 dp1 = dFdx(vViewPos);
    vec3 dp2 = dFdy(vViewPos);
    vec2 duv1 = dFdx(vTexCoord0);
    vec2 duv2 = dFdy(vTexCoord0);
    vec3 dp2perp = cross(dp2, N);
    vec3 dp1perp = cross(N, dp1);
    vec3 T = dp2perp * duv1.x + dp1perp * duv2.x;
    vec3 B = dp2perp * duv1.y + dp1perp * duv2.y;
    float invMax = max(dot(T, T), dot(B, B));

    vec3 mapN = texture(Sampler0, vTexCoord0).xyz * 2.0 - 1.0;
    float xyLenSq = dot(mapN.xy, mapN.xy);
    float mapZ = max(mapN.z, 0.0);
    if (mapZ < 0.01 && xyLenSq < 0.999) {
        mapZ = sqrt(max(0.0, 1.0 - min(1.0, xyLenSq)));
    }

    vec3 perturbedN = N;
    if (invMax > 1e-10) {
        float scale = inversesqrt(invMax);
        vec3 tDir = T * scale;
        vec3 bDir = B * scale;
        float normalStrength = OverlayStrengthAndFresnel.y;
        vec3 rawN = tDir * (mapN.x * normalStrength) + bDir * (mapN.y * normalStrength) + N * mapZ;
        float rnLen = length(rawN);
        if (rnLen > 1e-5) {
            perturbedN = rawN / rnLen;
        }
    }

    float ndvNormal = clamp(abs(dot(V, perturbedN)), 0.0, 1.0);
    float ndvVertex = clamp(abs(dot(V, N)), 0.0, 1.0);
    float normalFresnel = pow(max(1e-5, 1.0 - ndvNormal), max(0.01, OverlayStrengthAndFresnel.z));
    float vertexFresnel = pow(max(1e-5, 1.0 - ndvVertex), max(0.01, OverlayStrengthAndFresnel.w));

    vec2 detailUv = vTexCoord0 * OverlayDetailUv.xy + OverlayDetailUv.zw * OverlayDissolveAndFlags.w;
    float detailSample = dot(texture(Sampler1, detailUv), OverlayDetailChannel);
    float dissolveHi = max(OverlayDissolveAndFlags.x + 1e-5, OverlayDissolveAndFlags.y);
    float dissolveMask = smoothstep(OverlayDissolveAndFlags.x, dissolveHi, detailSample);

    float areaSample = dot(texture(Sampler3, vTexCoord0), OverlayAreaMaskChannel);
    float areaMask = OverlayFlags.x > 0.5 ? (1.0 - areaSample) : areaSample;
    areaMask = clamp(areaMask, 0.0, 1.0);

    float mask = strength * normalFresnel * vertexFresnel * dissolveMask * areaMask;
    vec3 emissive = OverlayEmissiveColor.rgb * mask * vVertexColor.rgb * ColorModulator.rgb;
    if (OverlayEmissiveColor.a > 0.0) {
        vec3 lightFactor = max(vLightMapColor.rgb, vec3(OverlayDissolveAndFlags.z));
        emissive *= mix(vec3(1.0), lightFactor, clamp(OverlayEmissiveColor.a, 0.0, 1.0));
    }

    float outAlpha = OverlayFlags.y > 0.5 ? clamp(mask, 0.0, 1.0) : 1.0;
    fragColor = vec4(emissive, outAlpha);
}
