#version 330
#moj_import <lumenfx:srgb.glsl>
#moj_import <lumenfx:native_highlight_map.glsl>

layout(std140) uniform PostProcessVolumeParams {
    vec4 ColorGamma;   // (r, g, b, a), identity = (1, 1, 1, 1)
    vec4 PostEffects;  // (sceneFringeIntensity, vignetteIntensity, filmGrainIntensity, filmGrainTexelSize)
    vec4 FrameControl; // (frameSeed, 0, 0, 0)
};

uniform sampler2D WorldSampler;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec4 center = texture(WorldSampler, texCoord);
    vec3 color = max(center.rgb, vec3(0.0));

    // UE5 SceneFringeIntensity: radial chromatic aberration (R outward, B inward from screen center).
    float fringe = PostEffects.x;
    if (fringe > 1.0e-4) {
        vec2 centered = texCoord - vec2(0.5);
        float radialDist = length(centered);
        vec2 offset = centered * (fringe * 0.0012 * radialDist);
        vec2 uvR = clamp(texCoord + offset, vec2(0.0), vec2(1.0));
        vec2 uvB = clamp(texCoord - offset, vec2(0.0), vec2(1.0));
        color.r = max(texture(WorldSampler, uvR).r, 0.0);
        color.b = max(texture(WorldSampler, uvB).b, 0.0);
    }

    // UE5 ColorGamma in linear working color space.
    vec3 gamma = max(ColorGamma.rgb * ColorGamma.a, vec3(0.01));
    if (any(greaterThan(abs(gamma - vec3(1.0)), vec3(1.0e-4)))) {
        vec3 safeColor = max(color, vec3(1.0e-7));
        color = mix(vec3(0.0), pow(safeColor, vec3(1.0) / gamma), step(vec3(1.0e-7), color));
    }

    // UE5 PostProcessTonemap ComputeVignetteMask: smooth radial edge darkening.
    float vignette = PostEffects.y;
    if (vignette > 1.0e-4) {
        vec2 d = (texCoord - vec2(0.5)) * 2.0;
        float base = clamp(1.0 - dot(d, d) * vignette * 0.25, 0.0, 1.0);
        float vig = base * sqrt(base);
        color *= vig;
    }

    // Optional UE5 FilmGrain modulation when FilmGrainIntensity > 0.
    float grainIntensity = PostEffects.z;
    if (grainIntensity > 1.0e-4) {
        float texelSize = max(PostEffects.w, 1.0);
        vec2 grainCell = floor(gl_FragCoord.xy / texelSize);
        float seed = FrameControl.x;
        float hash = fract(sin(dot(grainCell + vec2(seed * 17.0, seed * 31.0), vec2(12.9898, 78.233))) * 43758.5453);
        float grain = (hash - 0.5) * 2.0 * grainIntensity * 0.08;
        color = max(color + color * grain, vec3(0.0));
    }

#if LFX_WORLD_ENCODING == 3
    fragColor = vec4(sqrt(max(color, vec3(0.0))), center.a);
#elif LFX_WORLD_ENCODING == 2
    vec3 mapped = lfxMapNativeHighlights(color);
    fragColor = vec4(pow(max(mapped, vec3(0.0)), vec3(1.0 / 2.2)), center.a);
#elif LFX_WORLD_ENCODING == 1
    vec3 mapped = lfxMapNativeHighlights(color);
    fragColor = vec4(linearToSrgb(mapped), center.a);
#else
    fragColor = vec4(color, center.a);
#endif
}
