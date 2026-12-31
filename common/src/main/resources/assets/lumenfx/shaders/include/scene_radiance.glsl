#ifdef LFX_RADIANCE
uniform sampler2D LfxSceneMeter;

// Ignore a cleared meter before its first valid sample. Alpha always remains coverage.
float lfxSceneRadiance() {
    float light = texelFetch(LfxSceneMeter, ivec2(0), 0).r;
    return light > 0.0 && !isinf(light) ? light * LFX_RADIANCE : 1.0;
}
#endif
