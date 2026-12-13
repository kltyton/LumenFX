#ifndef LFX_SURFACE_MATERIAL_REGIONS
#define LFX_SURFACE_MATERIAL_REGIONS

// A LabPBR green byte of 230 or more is an ID. Interpolating it into a
// dielectric F0 creates mirror-bright outlines on vines and weathered copper.
vec4 lfxSurf_regionSpec(int preset, vec3 albedo, vec4 base, vec4 accent) {
    float weight;
    if (preset == 11) {
        weight = smoothstep(0.045, 0.19, albedo.g - max(albedo.r, albedo.b))
               * smoothstep(0.08, 0.30, albedo.g);
    } else if (preset == 12) {
        weight = smoothstep(0.035, 0.16, albedo.g - albedo.r)
               * smoothstep(0.0, 0.13, albedo.b - albedo.r)
               * smoothstep(0.10, 0.32, albedo.g);
    } else {
        return base;
    }
    vec4 sampleSpec = mix(base, accent, weight);
    sampleSpec.g = weight >= 0.5 ? accent.g : base.g;
    return sampleSpec;
}

#endif
