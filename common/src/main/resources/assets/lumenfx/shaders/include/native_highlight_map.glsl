vec3 lfxMapNativeHighlights(vec3 linearColor) {
#if defined(LFX_NATIVE_HIGHLIGHT_MAP) && LFX_NATIVE_HIGHLIGHT_MAP == 1
    vec3 c = max(linearColor, vec3(0.0));
    float peak = max(c.r, max(c.g, c.b));
    if (peak <= 1.0) {
        return c;
    }
    vec3 unit = c / peak;
    float excess = peak - 1.0;
    float desat = float(LFX_NATIVE_HIGHLIGHT_MAX_DESAT) * (excess / (excess + float(LFX_NATIVE_HIGHLIGHT_SOFTNESS)));
    return mix(unit, vec3(1.0), desat);
#elif defined(LFX_NATIVE_HIGHLIGHT_MAP) && LFX_NATIVE_HIGHLIGHT_MAP == 2
    vec3 c = max(linearColor, vec3(0.0));
    float peak = max(c.r, max(c.g, c.b));
    float softness = float(LFX_NATIVE_HIGHLIGHT_SOFTNESS);
    float width = softness / (1.0 + softness);
    float knee = 1.0 - width;
    if (peak <= knee) return c;
    vec3 tail = 1.0 - width * inversesqrt(1.0 + (2.0 / width) * max(c - knee, vec3(0.0)));
    vec3 channel = min(c, tail);
    float scale = max(channel.r, max(channel.g, channel.b)) / peak;
    return mix(c * scale, channel, float(LFX_NATIVE_HIGHLIGHT_MAX_DESAT));
#else
    return linearColor;
#endif
}
