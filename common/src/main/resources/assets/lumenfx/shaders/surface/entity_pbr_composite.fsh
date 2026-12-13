#version 330 core

#moj_import <lumenfx:surface/material_regions.glsl>
#moj_import <lumenfx:surface/rain_runoff.glsl>

/*
 * LumenFX Entity Dynamic PBR Surface Compositor (LabPBR 1.3 OpenGL Y-up MRT output)
 *
 * Synthesizes shaderpack-agnostic LabPBR 1.3 Albedo, Normal (_n, OpenGL +Y up),
 * and Specular (_s) textures on GPU:
 * - Preserves crisp native-resolution pixel-art Albedo while compositing razor-sharp
 *   high-resolution (512-1024px) 3D convex water beads & glossy rivulets on top
 * - True spherical-cap 3D water-lens geometry + Endfield-grade liquid glass optics:
 *   sharp meniscus silhouette, steep spherical rim normal, outer contact drop-shadow,
 *   internal focused refraction caustic crescent, pin-sharp overhead catchlight & Fresnel rim
 * - 4-channel material zone mask (surface_zones RGBA):
 *   R = porosity darkening (0 skin/metal, 1 porous cloth)
 *   G = droplet coverage (0 anime face/eyes, 0.3 hair, 0.78 bare skin, 1 cloth/stockings/metal)
 *   B = wet clearcoat sheen weight (high on bare skin, stockings, leather, metal)
 *   A = discrete surface material ID
 * - Dual droplet style (HIGH_RES_SMOOTH / PIXEL_ALIGNED), Vibrant MER conversion, optional frost
 */

in vec2 vUv;

layout(location = 0) out vec4 outAlbedo;
layout(location = 1) out vec4 outNormal;
layout(location = 2) out vec4 outSpecular;

uniform sampler2D uBaseAlbedo;
uniform sampler2D uBaseNormal;
uniform sampler2D uBaseSpecular;
uniform sampler2D uSurfaceZones;
uniform sampler2D uFlowMap;
uniform sampler2D uVibrantMer;

// x = wetness, y = rainExposure, z = submersion, w = dropletActivity
uniform vec4 uState0;
// x = sheenBoost, y = frostLevel, z = timeSeconds, w = entitySeed
uniform vec4 uState1;
// x = maxDarkening, y = saturationBoost, z = wetSmoothnessTarget, w = wetF0
uniform vec4 uWetParams;
// x = dropletScale, y = dropletStrength, z = dropletSpeed, w = microDropletScale
uniform vec4 uDropParams0;
// x = streakStrength, y = dropletRefractionDarken, z = stainContrast, w = normalCompensation
uniform vec4 uDropParams1;
// x = staticSheenScale, y = dropletStyle (0 = smooth, 1 = pixel), z = pixelGridSize, w = useVibrantMer (0/1)
uniform vec4 uModeParams;
// x = hasBaseNormal, y = hasBaseSpecular, z = hasZones, w = hasFlowMap
uniform vec4 uInputFlags;
// x = crispPixelAlbedo (0/1), y = baseAlbedoWidth, z = baseAlbedoHeight, w = outputResolution
uniform vec4 uSamplingParams;
// x = vibrantMetalness, y = vibrantEmissive, z = vibrantRoughness, w = vibrantSubsurface
uniform vec4 uVibrantUniforms;
// Stable SurfaceMaterialPreset IDs; applied only when no native/authored LabPBR map is bound.
uniform int uMaterialPreset;
uniform vec4 uMaterialPresetParams;
uniform vec4 uMaterialPresetAccentParams;
// UE base inputs for the view-independent LabPBR bake: x=base roughness, y=clear coat,
// z=anisotropy (not representable in scalar LabPBR), w=specular. -1 preserves source channels.
uniform vec4 uUe5Surface;
// UE clear coat roughness in x; -1 selects the default coat lobe.
uniform vec4 uUe5Coat;

const float LABPBR_METAL_THRESHOLD = 229.5 / 255.0;
const float LABPBR_POROSITY_MAX = 64.0 / 255.0;

struct WaterEval {
    vec2 flowSlope;      // Convex dome tangent slope in flow space (+x right, +y down)
    float beadMask;      // Sharp circular/teardrop liquid meniscus mask [0..1]
    float domeHeight;    // Spherical cap height [0..1] for POM height channel
    float contactShadow; // Outer lower drop-shadow + TIR lower meniscus rim
    float causticGlow;   // Focused internal refraction caustic crescent
    float specGlint;     // Pin-sharp overhead catchlight dot + upper Fresnel rim
    float trailMask;     // Narrow glassy sliding water rivulet mask
    float dampTrace;
    vec2 trailSlope;     // Cylindrical rivulet slope in flow space
};

WaterEval emptyWater() {
    WaterEval w;
    w.flowSlope = vec2(0.0);
    w.beadMask = 0.0;
    w.domeHeight = 0.0;
    w.contactShadow = 0.0;
    w.causticGlow = 0.0;
    w.specGlint = 0.0;
    w.trailMask = 0.0;
    w.dampTrace = 0.0;
    w.trailSlope = vec2(0.0);
    return w;
}

float hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 hash32(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yxz + 33.33);
    return fract((p3.xxy + p3.yzz) * p3.zyx);
}

float valueNoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = hash12(i);
    float b = hash12(i + vec2(1.0, 0.0));
    float c = hash12(i + vec2(0.0, 1.0));
    float d = hash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float fbmNoise(vec2 p) {
    float v = 0.0;
    float amp = 0.5;
    mat2 rot = mat2(0.8, 0.6, -0.6, 0.8);
    for (int i = 0; i < 4; i++) {
        v += amp * valueNoise(p);
        p = rot * p * 2.03 + vec2(13.7, 7.3);
        amp *= 0.5;
    }
    return v;
}

float sawCurve(float b, float t) {
    return smoothstep(0.0, b, t) * smoothstep(1.0, b, t);
}

// Reoriented Normal Mapping (OpenGL +Y up frame)
vec3 rnmBlend(vec3 baseN, vec3 detailN) {
    vec3 t = baseN + vec3(0.0, 0.0, 1.0);
    vec3 u = detailN * vec3(-1.0, -1.0, 1.0);
    float d = dot(t, u);
    vec3 r = t * d - u * t.z;
    return normalize(r);
}

vec3 decodeLabPbrNormal(vec2 rg) {
    vec2 xy = rg * 2.0 - 1.0;
    float z = sqrt(max(0.0001, 1.0 - clamp(dot(xy, xy), 0.0, 0.9999)));
    return normalize(vec3(xy, z));
}

// Evaluates exact 3D convex spherical-cap water-lens optics for a single droplet.
// delta = pixel offset from droplet center (+x right, +y gravity down).
void accumulateLensDrop(
        inout WaterEval acc,
        vec2 delta,
        float radius,
        float presence,
        float teardropStretch,
        float glintScale) {
    if (presence <= 0.002 || radius <= 0.0005) {
        return;
    }
    // Slight teardrop elongation on heavy sliding drops (pinched upper tail, bulbous lower belly)
    vec2 shaped = delta;
    if (teardropStretch > 0.01) {
        float yStretch = (shaped.y < 0.0) ? mix(1.0, 0.66, teardropStretch) : mix(1.0, 0.96, teardropStretch);
        shaped.y *= yStretch;
        // Subtle gravity pinch on the upper half so falling beads form classic tear silhouettes
        float upperPinch = (1.0 - smoothstep(-radius * 1.1, 0.0, delta.y)) * teardropStretch;
        shaped.x *= (1.0 + upperPinch * 0.28);
    }

    if (dot(shaped, shaped) > 1.88 * radius * radius) return;
    vec2 u = shaped / radius;
    float r = length(u);

    // Outer contact drop-shadow shifted slightly down-right along gravity (key 3D elevation cue!)
    vec2 shU = (shaped - vec2(0.05, 0.18) * radius) / radius;
    float shR = length(shU);

    // Razor-sharp liquid surface-tension meniscus silhouette (NO 80% blurry Gaussian feather!)
    float inside = (1.0 - smoothstep(0.84, 1.0, r)) * presence;
    float outerShadow = (1.0 - smoothstep(0.66, 1.18, shR)) * (1.0 - inside * 0.92) * presence;
    acc.contactShadow = max(acc.contactShadow, outerShadow * 0.78 * (1.0 - acc.beadMask));

    if (inside <= 0.001) {
        return;
    }

    // True steep hemisphere dome slope (steepest right inside the sharp circular rim!)
    vec2 domeFlowXY = clamp(u, -0.96, 0.96) * 0.94;
    float domeZ = sqrt(max(0.03, 1.0 - dot(domeFlowXY, domeFlowXY)));
    float heightCap = sqrt(max(0.0, 1.0 - min(r * r, 1.0)));

    // OpenGL Y-up dome normal for internal lens lighting calculations (+x right, +y UP = -u.y)
    vec3 domeN = vec3(domeFlowXY.x, -domeFlowXY.y, domeZ);

    // 1. Total-internal-reflection dark meniscus rim along lower-outer perimeter
    float lowerMeniscus = smoothstep(0.60, 0.96, r) * smoothstep(-0.22, 0.65, u.y) * inside;
    float upperEdgeRim = smoothstep(0.76, 0.98, r) * smoothstep(0.0, 0.85, -u.y) * inside;
    float interior = heightCap * inside;
    acc.contactShadow = max(acc.contactShadow * (1.0 - interior),
            (lowerMeniscus * 0.72 + upperEdgeRim * 0.22) * (1.0 - acc.domeHeight));

    // 2. Internal focused refraction caustic crescent (overhead sky focused at lower interior belly)
    vec2 causticOff = u - vec2(0.05, 0.44);
    float causticBell = exp(-dot(causticOff, causticOff) * 6.8) * (1.0 - smoothstep(0.72, 0.94, r));
    acc.causticGlow = max(acc.causticGlow, causticBell * inside);

    // 3. Pin-sharp overhead sky specular catchlight dot on upper-left crown + crisp upper Fresnel
    vec3 keyLight = normalize(vec3(-0.26, 0.58, 0.77));
    vec3 halfKey = normalize(keyLight + vec3(0.0, 0.0, 1.0));
    float specDot = pow(max(dot(domeN, halfKey), 0.0), 68.0);
    vec3 fillLight = normalize(vec3(0.24, 0.44, 0.86));
    vec3 halfFill = normalize(fillLight + vec3(0.0, 0.0, 1.0));
    float fillDot = pow(max(dot(domeN, halfFill), 0.0), 36.0) * 0.28;
    float upperFresnel = pow(1.0 - domeZ, 3.0) * smoothstep(-0.15, 0.72, -u.y) * 0.38;
    float totalGlint = (specDot * 1.25 + fillDot + upperFresnel) * inside * glintScale;
    acc.specGlint = max(acc.specGlint, totalGlint);

    float weight = lfxRainCapBlend(acc.domeHeight, interior, acc.beadMask, inside);
    acc.flowSlope = mix(acc.flowSlope, domeFlowXY, weight);
    acc.beadMask = max(acc.beadMask, inside);
    acc.domeHeight = max(acc.domeHeight, interior);
}

// Tier 1: Heavy gravity-sliding teardrops + narrow sinuous glassy water rivulet trails + pinned trail beads.
void evaluateRunoffLayer(inout WaterEval acc, vec2 uv, float density, float seconds, float seed,
                         float retained, float feed, float moisture, float beadScale, float streakWeight,
                         float pixelWidth, float slope) {
    if (pixelWidth * density >= 0.34 || max(retained, moisture) <= 0.025) return;
    LfxRainTrack track = lfxRainCatchment(uv, density, seconds, seed, retained, feed, moisture, beadScale,
                                        streakWeight, pixelWidth, slope);
    accumulateLensDrop(acc, track.sourceA, track.radius.x, track.presence, 0.06, 0.98);
    accumulateLensDrop(acc, track.sourceB, track.radius.y, track.presence, 0.09, 0.98);
    accumulateLensDrop(acc, track.head, track.radius.z, track.presence, track.slide, 1.12);
    if (track.settledRadius > 0.0005) {
        accumulateLensDrop(acc, track.settled, track.settledRadius, track.presence, 0.0, 1.12);
    }
    if (track.trail > acc.trailMask) {
        acc.trailMask = track.trail;
        acc.trailSlope = track.trailSlope;
    }
    // The deferred path carries the wet ridge in its normal and roughness maps.
    acc.dampTrace = max(acc.dampTrace, track.dampTrace);
}

// Tier 2: Clustered organic medium & small stationary 3D convex water beads clinging between trails.
void evaluateClusteredBeads(
        inout WaterEval acc,
        vec2 flowUv,
        float scale,
        float seed,
        float activity,
        float beadScale) {
    if (activity <= 0.01 || beadScale <= 0.05) {
        return;
    }
    vec2 gv = flowUv * scale;
    vec2 id = floor(gv);
    vec2 local = fract(gv) - 0.5;
    vec3 rnd = hash32(id + vec2(seed * 23.7, seed * 13.1));

    // Organic size distribution: some medium bold beads, mostly crisp small round beads
    float densityGate = lfxRainPinnedFill(clamp(activity * 0.84, 0.0, 0.90), rnd.z);
    float presence = densityGate * smoothstep(0.04, 0.28, activity);
    if (presence <= 0.002) {
        return;
    }

    vec2 center = (rnd.xy - 0.5) * 0.54;
    vec2 delta = local - center;
    float sizeRand = fract(rnd.x * 11.31 + rnd.y * 7.73);
    sizeRand *= sizeRand;
    float radius = mix(0.039, 0.109, sizeRand) * mix(0.21, 1.0, smoothstep(0.02, 0.95, activity)) * sqrt(densityGate) * mix(0.44, 1.00, beadScale);
    accumulateLensDrop(acc, delta, radius, presence, 0.22, 1.02);
}

// Tier 3: Ultra-fine pinpoint sparkling dew / bare-skin sweat micro-beads.
void evaluatePinpointMicroBeads(
        inout WaterEval acc,
        vec2 flowUv,
        float scale,
        float seed,
        float activity,
        float beadScale) {
    if (activity <= 0.01) {
        return;
    }
    vec2 gv = flowUv * scale;
    vec2 id = floor(gv);
    vec2 local = fract(gv) - 0.5;
    vec3 rnd = hash32(id + vec2(seed * 41.3, seed * 19.7));

    float densityGate = lfxRainPinnedFill(clamp(activity * 0.82, 0.0, 0.88), rnd.z);
    float presence = densityGate * smoothstep(0.04, 0.30, activity);
    if (presence <= 0.002) {
        return;
    }

    vec2 center = (rnd.xy - 0.5) * 0.56;
    vec2 delta = local - center;
    float radius = mix(0.041, 0.094, rnd.x * rnd.x) * mix(0.68, 1.0, beadScale) * sqrt(densityGate);
    accumulateLensDrop(acc, delta, radius, presence * 0.92, 0.08, 1.10);
}

void main() {
    // 1. Sample base Albedo strictly at native pixel resolution when crispPixelAlbedo is enabled
    vec2 albedoUv = vUv;
    if (uSamplingParams.x > 0.5 && uSamplingParams.y > 0.5 && uSamplingParams.z > 0.5) {
        vec2 srcSize = uSamplingParams.yz;
        albedoUv = (floor(vUv * srcSize) + 0.5) / srcSize;
    }
    vec4 baseAlbedo = texture(uBaseAlbedo, albedoUv);

    // 2. Sample base Normal (_n, OpenGL +Y up) & Specular (_s) or Vibrant MER/MERS
    vec4 baseNormSample = (uInputFlags.x > 0.5)
            ? texture(uBaseNormal, vUv)
            : vec4(0.5, 0.5, 1.0, 1.0);
    vec3 baseN = decodeLabPbrNormal(baseNormSample.rg);
    float baseAO = baseNormSample.b;
    float baseHeight = baseNormSample.a;

    vec4 baseSpecSample;
    if (uModeParams.w > 0.5) {
        vec4 mer = (uInputFlags.y > 0.5) ? texture(uVibrantMer, vUv) : uVibrantUniforms;
        float vMetal = mer.r;
        float vEmissive = mer.g;
        float vRough = mer.b;
        float vSss = mer.a;
        float smoothness = clamp(1.0 - sqrt(clamp(vRough, 0.0, 1.0)), 0.0, 1.0);
        float f0 = (vMetal > 0.5) ? 1.0 : mix(10.0 / 255.0, 229.0 / 255.0, vMetal * 2.0);
        float bChan = (vSss > 0.01) ? mix(65.0 / 255.0, 1.0, vSss) : (0.5 * LABPBR_POROSITY_MAX);
        float aChan = (vEmissive > 0.005) ? clamp(vEmissive * (254.0 / 255.0), 0.0, 254.0 / 255.0) : 1.0;
        baseSpecSample = vec4(smoothness, f0, bChan, aChan);
    } else {
        baseSpecSample = (uInputFlags.y > 0.5)
                ? texture(uBaseSpecular, vUv)
                : vec4(0.0, 10.0 / 255.0, 0.0, 1.0);
    }
    // Explicit/native LabPBR and Vibrant MER textures take precedence; presets fill only absent data.
    bool usePresetFallback = uInputFlags.y <= 0.5 && uModeParams.w <= 0.5 && uMaterialPreset != 0;
    if (usePresetFallback) {
        baseSpecSample = lfxSurf_regionSpec(uMaterialPreset, baseAlbedo.rgb, uMaterialPresetParams, uMaterialPresetAccentParams);
    }

    float baseSmoothness = clamp(baseSpecSample.r * uModeParams.x, 0.0, 0.99);
    float baseF0 = baseSpecSample.g;
    float baseSpecB = baseSpecSample.b;
    if (usePresetFallback && uMaterialPreset == 21) {
        // Velvet: low-smoothness dielectric pile with fine, non-uniform fibre response.
        float pile = fbmNoise(vUv * vec2(72.0, 104.0));
        baseSmoothness = clamp(baseSmoothness + (pile - 0.5) * 0.075, 0.0, 0.15);
        baseSpecB = max(baseSpecB, 42.0 / 255.0);
    } else if (usePresetFallback && uMaterialPreset == 22) {
        // Waxed canvas: visible warp/weft breakup between smooth wax-coated patches.
        float warp = sin(vUv.x * uSamplingParams.w * 0.48);
        float weft = sin(vUv.y * uSamplingParams.w * 0.48 + warp * 0.42);
        float weave = abs(warp * weft);
        float waxMask = smoothstep(0.28, 0.74,
                fbmNoise(vUv * vec2(36.0, 28.0)) + (weave - 0.32) * 0.18);
        baseSmoothness = mix(0.16, 0.78, waxMask);
        baseF0 = mix(baseF0, max(baseF0, 0.04), waxMask);
        baseSpecB = mix(24.0 / 255.0, 6.0 / 255.0, waxMask);
    } else if (usePresetFallback && uMaterialPreset == 23) {
        // Glazed ceramic: smooth dielectric body with a tighter topcoat represented in LabPBR.
        float glazeRoughness = uUe5Coat.x >= 0.0 ? clamp(uUe5Coat.x, 0.03, 1.0) : 0.075;
        baseSmoothness = max(baseSmoothness, max(0.86, 1.0 - glazeRoughness));
        baseF0 = max(baseF0, 0.04);
        baseSpecB = min(baseSpecB, 2.0 / 255.0);
    }
    if (uUe5Surface.x >= 0.0) {
        baseSmoothness = clamp(1.0 - uUe5Surface.x, 0.0, 0.99);
    }
    float ueCoat = clamp(uUe5Surface.y, 0.0, 1.0);
    if (ueCoat > 0.001) {
        float coatRoughness = uUe5Coat.x >= 0.0 ? clamp(uUe5Coat.x, 0.03, 1.0) : 0.10;
        float coatSmoothness = 1.0 - coatRoughness;
        baseSmoothness = mix(baseSmoothness, max(baseSmoothness, coatSmoothness), ueCoat);
    }
    if (uUe5Surface.w >= 0.0 && baseF0 < LABPBR_METAL_THRESHOLD) {
        baseF0 = clamp(uUe5Surface.w * 0.08, 0.0, LABPBR_METAL_THRESHOLD - 1.0 / 255.0);
    }
    if (ueCoat > 0.001 && baseF0 < LABPBR_METAL_THRESHOLD) {
        baseF0 = max(baseF0, 0.04 * ueCoat);
    }
    float baseEmission = baseSpecSample.a;
    float isMetal = step(LABPBR_METAL_THRESHOLD, baseF0);
    float basePorosity = (baseSpecB <= LABPBR_POROSITY_MAX + 0.002)
            ? clamp(baseSpecB / LABPBR_POROSITY_MAX, 0.0, 1.0)
            : 0.0;

    // 3. Sample 4-channel semantic material zones & UV gravity flow map
    // R = porosity/absorption weight (0 skin/metal, 1 porous cloth)
    // G = droplet coverage weight (0 face/eyes, 0.3 hair, 0.78 bare skin, 1 cloth/stockings/metal)
    // B = wet-film sheen weight (0.15 face, 0.75 cloth, 0.96+ bare skin/stockings/leather/metal)
    // A = discrete material ID. Filtering IDs across UV seams invents unrelated materials.
    vec4 zones = vec4(0.65, 1.0, 0.85, 0.90);
    if (uInputFlags.z > 0.5) {
        ivec2 zSize = textureSize(uSurfaceZones, 0);
        zones = texelFetch(uSurfaceZones, clamp(ivec2(vUv * vec2(zSize)), ivec2(0), zSize - 1), 0);
    }
    vec3 wetResponse = lfxRainResponse(255.0 * zones.a, uInputFlags.z > 0.5);

    vec4 flowTex = (uInputFlags.w > 0.5)
            ? lfxRainChart(uFlowMap, vUv)
            : vec4(0.5, 1.0, 0.6, 1.0);
    vec2 gravityDir = flowTex.rg * 2.0 - 1.0;
    float gLen = length(gravityDir);
    gravityDir = (gLen > 0.01) ? (gravityDir / gLen) : vec2(0.0, 1.0);
    vec2 tangentDir = vec2(gravityDir.y, -gravityDir.x);
    float upwardExposure = flowTex.b;

    // 4. Unpack dynamic entity state
    float wetness = uState0.x;
    float rainExposure = uState0.y;
    float submersion = uState0.z;
    float dropletActivity = uState0.w;
    float sheenBoost = uState1.x;
    float frostLevel = uState1.y;
    float timeSec = uState1.z;
    float seed = uState1.w;
    float pixelWidth = max(length(dFdx(vUv)), length(dFdy(vUv)));

    // Early-out clean static PBR pass when entity is dry and has no active dynamic overlay layers
    if (wetness <= 0.002 && dropletActivity <= 0.002 && sheenBoost <= 0.002 && frostLevel <= 0.002) {
        outAlbedo = baseAlbedo;
        outNormal = vec4(baseN.xy * 0.5 + 0.5, baseAO, baseHeight);
        outSpecular = vec4(baseSmoothness, baseF0, baseSpecB, baseEmission);
        return;
    }

    // 5. Dappled wetness stain mask & Lagarde porosity darkening
    // Bare skin & hydrophobic leather have zones.r near 0 -> ZERO muddy stains on skin!
    float opaqueMask = smoothstep(0.45, 0.75, baseAlbedo.a);
    vec2 evalUv = vUv;
    if (uModeParams.y > 0.5) {
        float grid = max(16.0, uModeParams.z);
        evalUv = (floor(vUv * grid) + 0.5) / grid;
    }
    vec2 flowUv = vec2(dot(evalUv, tangentDir), dot(evalUv, gravityDir));
    float dropMaskZone = zones.g * opaqueMask * min(1.0, sqrt(max(uDropParams0.y, 0.0)));
    float runoffSlope = clamp(1.18 - abs(upwardExposure * 2.0 - 1.0), 0.18, 1.0);
    float stainNoise = fbmNoise(evalUv * 48.0 + seed * 3.1);
    float poreDetail = fbmNoise(flowUv * vec2(185.0, 119.0) + seed);
    vec3 panel = lfxRainPanel(flowUv, pixelWidth, seed, wetness, upwardExposure, stainNoise,
            poreDetail, uDropParams1.z, uDropParams1.x * runoffSlope * dropMaskZone, submersion);
    float effectiveWet = wetness * max(submersion, mix(0.19, 1.0, panel.x));

    vec2 absorption = lfxRainAbsorption(255.0 * zones.a, uInputFlags.z > 0.5, basePorosity, isMetal, zones.r);
    float absorb = clamp(effectiveWet * absorption.x, 0.0, 1.0);

    vec3 linearRgb = pow(max(baseAlbedo.rgb, vec3(0.0001)), vec3(2.2));
    float luma = dot(linearRgb, vec3(0.2126, 0.7152, 0.0722));
    vec3 saturated = mix(vec3(luma), linearRgb, 1.0 + uWetParams.y * absorb);
    float darkenMul = 1.0 - uWetParams.x * absorb;
    vec3 wetLinearRgb = max(saturated * darkenMul, vec3(0.0));

    // 6. 3-Tier Endfield-Grade 3D Convex Water Beads + Glassy Rivulet Trails
    float beadScale = wetResponse.x;
    float localDropActivity = dropMaskZone > 0.001 && beadScale > 0.0 ? dropletActivity : 0.0;
    float runoffTime = timeSec * uDropParams0.z;

    WaterEval water = emptyWater();
    if (max(localDropActivity, wetness) > 0.004 && dropMaskZone > 0.001 && beadScale > 0.01) {
        evaluateRunoffLayer(water, flowUv, uDropParams0.x, runoffTime, seed, localDropActivity,
                            rainExposure, wetness, beadScale, uDropParams1.x, pixelWidth, runoffSlope);
        evaluateRunoffLayer(water, flowUv + vec2(0.37, 0.19), uDropParams0.x * 1.42, runoffTime * 0.76,
                            seed + 13.7, localDropActivity * 0.88, rainExposure, wetness, beadScale * 0.86,
                            uDropParams1.x * 0.68, pixelWidth, runoffSlope);
    }
    if (localDropActivity > 0.004) {
        evaluateClusteredBeads(water, flowUv + vec2(0.17, 0.53), uDropParams0.x * 1.95,
                               seed + 29.3, localDropActivity * 0.61, beadScale);
        // Tier 3: Fine sparkling pinpoint dew / bare-skin micro-beads
        evaluatePinpointMicroBeads(water, flowUv + vec2(0.61, 0.29), uDropParams0.w, seed + 47.1, localDropActivity * (0.72 + 0.28 * rainExposure), beadScale);
    }

    // Apply zone gating cleanly so zero droplets ever bleed onto protected anime face / eyes
    float beadMask = clamp(water.beadMask * dropMaskZone, 0.0, 1.0);
    float trailMask = clamp(water.trailMask * dropMaskZone, 0.0, 1.0);
    float contactShadow = clamp(water.contactShadow * dropMaskZone, 0.0, 1.0);
    float causticGlow = clamp(water.causticGlow * dropMaskZone, 0.0, 1.0);
    float specGlint = clamp(water.specGlint * dropMaskZone, 0.0, 1.35);

    // 7. Physical 3D Liquid-Glass Lens Optics on Albedo (works in BOTH sunlight & overcast/rain!)
    float lensPower = clamp(uDropParams1.y * 3.5, 0.42, 1.15);
    // Crisp dark contact drop-shadow & lower total-internal-reflection meniscus rim
    wetLinearRgb *= (1.0 - clamp(contactShadow * 0.42 * lensPower, 0.0, 0.52));
    // Internal focused refraction caustic crescent inside lower half of convex bead
    wetLinearRgb *= (1.0 + causticGlow * 0.38 * lensPower);
    wetLinearRgb += vec3(0.050, 0.064, 0.082) * causticGlow * lensPower * (1.0 - isMetal * 0.35);
    // Pin-sharp overhead sky specular catchlight dot & cool upper Fresnel rim
    // Gently damped on extreme-bright whites so highlights never blow out into harsh blocks
    float highlightRoom = mix(1.0, 0.55, smoothstep(0.60, 0.95, luma));
    wetLinearRgb += vec3(0.54, 0.61, 0.72) * specGlint * 0.50 * lensPower * highlightRoom;
    // Wet sliding rivulet trail subtly darkens porous fabric beneath the water thread
    float dampTrace = clamp(water.dampTrace * dropMaskZone * (1.0 - submersion), 0.0, 1.0);
    wetLinearRgb *= lfxRainTransmission(trailMask, dampTrace, absorption.y, beadMask);

    // 8. Combine base normal + water film + true 3D convex bead & rivulet normals
    // Note: MC/Iris entity TBN bitangent B = cross(T, N) points along +v (downward in UV space),
    // so convex top edge (uvSlope.y < 0) maps to -B (G < 0.5 -> tilts UP toward sky!)
    // and convex bottom edge (uvSlope.y > 0) maps to +B (G > 0.5 -> tilts DOWN toward ground!).
    float filmLoad = lfxRainFilm(effectiveWet, max(rainExposure, submersion), panel.y, zones.r);
    float waterFilm = clamp((filmLoad * (0.36 + 0.56 * panel.y)
            + dampTrace * mix(0.40, 0.15, zones.r) + sheenBoost) * zones.b, 0.0, 1.0) * opaqueMask;
    vec3 dampedBaseN = normalize(mix(baseN, vec3(0.0, 0.0, 1.0), waterFilm * 0.18 * (1.0 - isMetal)));

    vec2 uvBeadSlope = tangentDir * water.flowSlope.x + gravityDir * water.flowSlope.y;
    vec2 glBeadXY = vec2(uvBeadSlope.x, uvBeadSlope.y) * clamp(uDropParams0.y * uDropParams1.w * 0.68, 0.72, 1.08) * mix(0.67, 1.0, wetResponse.y);
    float bLen = length(glBeadXY);
    if (bLen > 0.95) {
        glBeadXY *= (0.95 / bLen);
    }
    vec3 beadN = vec3(glBeadXY, sqrt(max(0.05, 1.0 - dot(glBeadXY, glBeadXY))));

    vec2 uvTrailSlope = tangentDir * water.trailSlope.x + gravityDir * water.trailSlope.y;
    vec2 glTrailXY = vec2(uvTrailSlope.x, uvTrailSlope.y) * clamp(uDropParams0.y * 0.55, 0.45, 0.85);
    vec3 trailN = normalize(vec3(glTrailXY, 1.0));

    // Smoothly apply rivulet RNM first, then let convex liquid glass dome replace underlying rough bump
    vec3 normalWithTrail = (trailMask > 0.005) ? rnmBlend(dampedBaseN, trailN) : dampedBaseN;
    vec3 finalN = (beadMask > 0.005)
            ? normalize(mix(normalWithTrail, beadN, beadMask))
            : normalWithTrail;
    float finalHeight = clamp(baseHeight + water.domeHeight * dropMaskZone * 0.35 + trailMask * 0.06, 0.0, 1.0);

    // 9. Modulate LabPBR 1.3 Specular (_s): silky wet clearcoat + mirror-gloss 3D droplets & rivulets
    float filmSmoothTarget = max(baseSmoothness, min(uWetParams.z, wetResponse.z));
    float wetSmoothness = mix(baseSmoothness, filmSmoothTarget, waterFilm * (1.0 - isMetal * 0.45));
    float dropGloss = max(beadMask, trailMask * 0.85);
    wetSmoothness = mix(wetSmoothness, max(wetSmoothness, 0.992), dropGloss);

    float finalF0 = baseF0;
    if (isMetal < 0.5) {
        float filmF0 = max(baseF0, uWetParams.w);
        // Elevate convex bead & rivulet dielectric F0 slightly so shaderpack SSR/GGX sparkles cleanly
        float beadF0 = max(filmF0, min(0.18, uWetParams.w * 1.65));
        finalF0 = mix(baseF0, filmF0, waterFilm);
        finalF0 = mix(finalF0, beadF0, dropGloss);
        finalF0 = min(finalF0, LABPBR_METAL_THRESHOLD - (1.0 / 255.0));
    }

    // 10. Optional extensible frost layer (active only when frostLevel > 0 via MaterialSlotParameters / API)
    if (frostLevel > 0.002) {
        float frostNoise = fbmNoise(vUv * 24.0 + vec2(seed * 11.3, 4.1));
        float frostMask = smoothstep(1.0 - frostLevel * 1.15, 1.05 - frostLevel * 0.4, frostNoise);
        wetLinearRgb = mix(wetLinearRgb, vec3(0.76, 0.88, 0.98), frostMask * 0.55);
        wetSmoothness = mix(wetSmoothness, 0.86, frostMask * 0.7);
        vec2 crystalSlope = vec2(fbmNoise(vUv * 48.0) - 0.5, fbmNoise(vUv * 48.0 + vec2(9.2, 3.7)) - 0.5) * 0.6 * frostMask;
        finalN = rnmBlend(finalN, normalize(vec3(crystalSlope, 1.0)));
    }

    // 11. Re-encode Albedo to sRGB and emit LabPBR 1.3 OpenGL Y-up MRT outputs
    vec3 finalSrgb = pow(max(wetLinearRgb, vec3(0.0)), vec3(1.0 / 2.2));
    outAlbedo = vec4(finalSrgb, baseAlbedo.a);
    outNormal = vec4(finalN.xy * 0.5 + 0.5, baseAO, finalHeight);
    float outputF0 = uUe5Surface.w >= 0.0
            ? finalF0
            : ((uInputFlags.y > 0.5 || uModeParams.w > 0.5) ? baseF0 : finalF0);
    outSpecular = vec4(clamp(wetSmoothness, 0.0, 1.0), outputF0, baseSpecB, baseEmission);
}
