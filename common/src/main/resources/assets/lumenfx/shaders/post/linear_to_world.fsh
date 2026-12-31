#version 330
#moj_import <lumenfx:srgb.glsl>
#moj_import <lumenfx:native_highlight_map.glsl>
#moj_import <lumenfx:scene_radiance.glsl>
uniform sampler2D WorldSampler;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec4 scene = texture(WorldSampler, texCoord);
#ifdef LFX_RADIANCE
    scene.rgb *= lfxSceneRadiance();
#endif
#if LFX_WORLD_ENCODING == 3
    fragColor = vec4(sqrt(max(scene.rgb, vec3(0.0))), scene.a);
#elif LFX_WORLD_ENCODING == 2
    vec3 mapped = lfxMapNativeHighlights(scene.rgb);
    fragColor = vec4(pow(max(mapped, vec3(0.0)), vec3(1.0 / 2.2)), scene.a);
#elif LFX_WORLD_ENCODING == 1
    vec3 mapped = lfxMapNativeHighlights(scene.rgb);
    fragColor = vec4(linearToSrgb(mapped), scene.a);
#else
    fragColor = scene;
#endif
}
