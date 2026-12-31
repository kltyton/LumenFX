#version 330
#moj_import <lumenfx:native_highlight_map.glsl>

uniform sampler2D SceneSampler;
uniform sampler2D TranslucencySampler;
#if LFX_LOCAL_HL_HAS_MODULATION == 1
uniform sampler2D ModulationSampler;
#endif

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec4 scene = texture(SceneSampler, texCoord);
    vec4 layer = texture(TranslucencySampler, texCoord);
#if LFX_LOCAL_HL_HAS_MODULATION == 1
    vec3 modulation = texture(ModulationSampler, texCoord).rgb;
    float modDelta = max(max(abs(1.0 - modulation.r), abs(1.0 - modulation.g)), abs(1.0 - modulation.b));
#else
    vec3 modulation = vec3(1.0);
    float modDelta = 0.0;
#endif
    vec3 layerRgb = max(layer.rgb, vec3(0.0));
    float layerEnergy = max(max(layerRgb.r, max(layerRgb.g, layerRgb.b)), max(1.0 - layer.a, modDelta));
    if (layerEnergy <= 1.0e-6) {
        fragColor = scene;
        return;
    }
    vec3 baseRgb = max(scene.rgb, vec3(0.0));
    vec3 composed = layerRgb + baseRgb * modulation * layer.a;
#if defined(LFX_NATIVE_HIGHLIGHT_MAP) && LFX_NATIVE_HIGHLIGHT_MAP == 2
    vec3 survivingScene = min(baseRgb, baseRgb * modulation * layer.a);
    fragColor = vec4(max(survivingScene, lfxMapNativeHighlights(composed)), scene.a);
#else
    float composedPeak = max(composed.r, max(composed.g, composed.b));
    if (composedPeak <= 1.0) {
        fragColor = vec4(composed, scene.a);
        return;
    }
    vec3 mapped = lfxMapNativeHighlights(composed);
    float scenePeak = max(baseRgb.r, max(baseRgb.g, baseRgb.b));
    float sceneExcess = max(scenePeak - 1.0, 0.0);
    float weight = layerEnergy / max(layerEnergy + sceneExcess, 1.0e-6);
    fragColor = vec4(mix(composed, mapped, weight), scene.a);
#endif
}
