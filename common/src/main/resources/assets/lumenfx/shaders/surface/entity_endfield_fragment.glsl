#moj_import <lumenfx:surface/material_regions.glsl>
#moj_import <lumenfx:surface/rain_runoff.glsl>
#moj_import <lumenfx:surface/rain_water_lens.glsl>

// ============================================================================
// LumenFX Infinite-Resolution Per-Fragment Endfield Entity Surface Library
//
// Injected strictly into non-shadow entity & hand fragment shaders by
// IrisEntitySurfaceProgram. Completely dormant (zero cost) when lfxSurf_Active == 0.
//
// Art Direction — Faithful to Arknights: Endfield (PBR + NPR Stylized Realism):
//   1. Per-Fragment Tangent-Space Curved Normal (`shadedN` / `shadedNdotV`):
//        Constructs full orthogonal screen-derivative TBN so cylindrical leg normals,
//        pleated PVC skirt ridges, smooth sleeves, and curved hair locks drive true
//        Fresnel thickness gradients, flowing clearcoat ribbons, and anisotropic silk bands
//        even on cuboid Minecraft / YSM / Bedrock meshes.
//   2. 10-Class Physically Grounded Tactile Materials (MatID in surface_zones.a):
//        10: Clean Anime Face & Glossy Eyes (strictly 0 droplets, soft facial SSS)
//        36: Bare Human Skin (warm peach SSS rim, silky dewy sheen, pinpoint micro-sweat)
//        62: Silky Anime Hair (Dual-Lobe Kajiya-Kay + Marschner R/TRT Angel Ring + rim glow)
//        88: Cotton / Knit Cloth (fine weave micro-normal, Charlie rim, rich porous soaking)
//       114: Waterproof Ripstop Nylon / Satin (silky fine micro-weave, crisp sheen, beading)
//       140: Sheer hosiery (authored skin-through colour, fine knit, directional filament sheen)
//       166: Thin-Film Iridescent Accents (physical spectral Fresnel interference)
//       182: Glossy PVC / Vinyl / Patent Latex (pure smooth polymer, ZERO rough grain,
//            source-coloured substrate, dual-lobe clearcoat GGX ribbons and rim)
//       200: Supple Genuine Leather (soft broad crease undulation + ultra-fine macro pores,
//            warm-neutral oily semi-gloss sheen — distinct from glossy PVC)
//       222: Forged Brushed Metal (directional satin brushed roughness, 0% metal darkening)
//   3. Crystal-Clear Capillary Raindrops & Glistening Rivulets:
//        Progressive rain accumulation (sparse drizzle -> coalesced storm clusters + sliders),
//        safe sub-texel optical lens refraction, transparent droplet belly, crisp dark contact
//        meniscus, focused bottom caustic glow, and uncrushed bright sky-dome catchlights.
// ============================================================================

uniform int lfxSurf_Active;
// x = wetness, y = rainExposure, z = submersion, w = dropletActivity
uniform vec4 lfxSurf_State0;
// Pairs of body-space (impact, remaining film) and (outlet, travelled fraction).
// A negative first weight selects the explicit material / water provider.
uniform vec4 lfxSurf_Contacts[16];
// x = sheenBoost, y = frostLevel, z = timeSeconds, w = entitySeed
uniform vec4 lfxSurf_State1;
// x = maxDarkening, y = saturationBoost, z = wetSmoothnessTarget, w = wetF0
uniform vec4 lfxSurf_WetParams;
// x = dropletScale, y = dropletStrength, z = dropletSpeed, w = microDropletScale
uniform vec4 lfxSurf_DropParams0;
// x = streakStrength, y = dropletRefractionDarken, z = stainContrast, w = normalCompensation
uniform vec4 lfxSurf_DropParams1;
// x = staticSheenScale, y = dropletStyle (0=smooth, 1=pixel), z = pixelGridSize, w = flagsBitmask (bit0=hasZones, bit1=hasSpec, bit2=hasNorm, bit3=hasFlow, bit4=shapeNormalLighting, bit5=nativeDryPassthrough, bit6=entity pattern, bit7=rigid water, bit8=combined relief)
uniform vec4 lfxSurf_ModeParams;
uniform int lfxSurf_MaterialPreset;
uniform vec4 lfxSurf_MaterialPresetParams;
uniform vec4 lfxSurf_MaterialPresetAccentParams;
// x: chart density, y: normalized LabPBR parallax depth (1 preserves authored alpha).
uniform vec2 lfxSurf_AtlasParams;
// UE 5.9 Material/Substrate tuning: x = hairAngelRingScale, y = faceSssScale, z = stockingSheerScale, w = satinReflectScale
uniform vec4 lfxSurf_Ue5Params;
// UE 5.9 Material tint: xyz = subsurface porcelain skin tint, w = cloth fuzzScale
uniform vec4 lfxSurf_Ue5Tint;
// UE Material inputs: x = base roughness (-1 preserves authored/preset base), y = clear coat,
// z = anisotropy, w = specular (-1 preserves preset F0; UE scalar 0.5 maps to dielectric 0.04).
uniform vec4 lfxSurf_Ue5Surface;
// UE clear-coat roughness (x); -1 selects the stable default coat lobe.
uniform vec4 lfxSurf_Ue5Coat;
// xy = viewportSize (width, height), z = invWidth, w = invHeight
uniform vec4 lfxSurf_ViewParams;
// xyz = view-space world UP vector, w = unused
uniform vec4 lfxSurf_ViewUp;
// xyz = view-space sun/key light direction, w = sunIntensity
uniform vec4 lfxSurf_ViewSun;
// Inverse projection matrix for fragment-only viewPos reconstruction (no VS/GS changes)
uniform mat4 lfxSurf_ProjInv;
// Inverse view rotation (transpose of mat3(gbufferModelView)) for seamless 3D model-space soaking across block seams
uniform mat3 lfxSurf_ViewToWorld;
// Per-entity 3D vertical bounds: xyz = view-space feet pos, w = invHeight (0 = crowd bucket)
uniform vec4 lfxSurf_EntityBounds;
// Soaking state: x = soakedHeight (0..1), y = retained whole-body rain moisture (0..1), z = hasPerEntityBounds (0/1), w = entityBodyYawRad
uniform vec4 lfxSurf_SoakState;
// Opt-in Connected-Block Visual Surface Merging (default OFF: x = 0):
// x = mergeEnabled (0/1), y = continuousDropletsAndWeave (0/1), z = smoothConnectedNormals (0/1), w = worldSurfaceScale
uniform vec4 lfxSurf_MergeParams;
// Origin and extent of the submitted atlas sprite. Direct entity textures have zero extent.
uniform vec4 lfxSurf_SpriteRect;

uniform sampler2D lfxSurf_ZonesTex;
uniform sampler2D lfxSurf_SpecTex;
uniform sampler2D lfxSurf_NormalTex;
uniform sampler2D lfxSurf_FlowTex;

const float LFXS_METAL_THRESHOLD = 229.5 / 255.0;
const float LFXS_POROSITY_MAX = 64.0 / 255.0;

vec4 lfxSurf_materialPresetSpecular(int preset, vec3 albedo, bool hasAlbedo) {
    if (!hasAlbedo) return lfxSurf_MaterialPresetParams;
    return lfxSurf_regionSpec(preset, albedo, lfxSurf_MaterialPresetParams, lfxSurf_MaterialPresetAccentParams);
}

struct LfxSurfResult {
    vec3 albedoMul;
    vec3 albedoAdd;
    vec3 waterSpecAdd;
    vec2 refractUvOffset;
    float hairWetTint;
    vec2 normalXY;
    float normalHeight;
    float normalAO;
    vec4 specOut;
    bool applied;
};

bool lfxSurf_cacheValid = false;
vec2 lfxSurf_cacheUv;
LfxSurfResult lfxSurf_cache;
const vec4 LFXS_NEUTRAL_SPEC = vec4(0.0, 10.0 / 255.0, 0.0, 1.0);

bool lfxSurf_cachedAt(vec2 uv) {
    if (!lfxSurf_cacheValid) return false;
    vec2 delta = uv - lfxSurf_cacheUv;
    return dot(delta, delta) < 1e-10;
}

float lfxSurf_hash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 lfxSurf_hash32(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yxz + 33.33);
    return fract((p3.xxy + p3.yzz) * p3.zyx);
}

float lfxSurf_valueNoise(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    float a = lfxSurf_hash12(i);
    float b = lfxSurf_hash12(i + vec2(1.0, 0.0));
    float c = lfxSurf_hash12(i + vec2(0.0, 1.0));
    float d = lfxSurf_hash12(i + vec2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

// Fast 2-octave organic value noise (half the ALU cost of 4-octave FBM, identical smooth wet blotches)
float lfxSurf_fbm2(vec2 p) {
    float v = 0.6667 * lfxSurf_valueNoise(p);
    p = mat2(0.8, 0.6, -0.6, 0.8) * p * 2.07 + vec2(13.7, 7.3);
    v += 0.3333 * lfxSurf_valueNoise(p);
    return v;
}

// Interpolate between solid-noise slices. Face normals never enter the stain phase.
float lfxSurf_volumeNoise(vec3 p) {
    float slice = floor(p.z);
    vec2 a = p.xy + vec2(13.0, 37.0) * slice;
    float blend = smoothstep(0.0, 1.0, fract(p.z));
    return mix(lfxSurf_valueNoise(a), lfxSurf_valueNoise(a + vec2(13.0, 37.0)), blend);
}

float lfxSurf_saw(float b, float t) {
    return smoothstep(0.0, b, t) * (1.0 - smoothstep(b, 1.0, t));
}

vec3 lfxSurf_rnm(vec3 baseN, vec3 detailN) {
    vec3 t = baseN + vec3(0.0, 0.0, 1.0);
    vec3 u = detailN * vec3(-1.0, -1.0, 1.0);
    float d = dot(t, u);
    vec3 r = t * d - u * t.z;
    return normalize(r);
}

vec3 lfxSurf_decodeNormal(vec2 rg) {
    vec2 xy = rg * 2.0 - 1.0;
    float z = sqrt(max(0.0001, 1.0 - clamp(dot(xy, xy), 0.0, 0.9999)));
    return normalize(vec3(xy, z));
}

// GGX Microfacet NDF (normalized highlight lobe for PVC clearcoat, leather, silk)
float lfxSurf_ggx(float NdotH, float roughness) {
    float a = max(roughness * roughness, 0.0025);
    float a2 = a * a;
    float d = NdotH * NdotH * (a2 - 1.0) + 1.0;
    return a2 / max(3.14159265 * d * d, 1e-5);
}

// UE 5.9 BRDF.ush (Burley 2012) — soft diffuse wrap for porcelain anime skin & matte fabric
float lfxSurf_diffuseBurley(float roughness, float NoV, float NoL, float VoH) {
    float fd90 = 0.5 + 2.0 * VoH * VoH * roughness;
    float fdV = 1.0 + (fd90 - 1.0) * pow(clamp(1.0 - NoV, 0.0, 1.0), 5.0);
    float fdL = 1.0 + (fd90 - 1.0) * pow(clamp(1.0 - NoL, 0.0, 1.0), 5.0);
    return clamp(fdV * fdL, 0.74, 1.22);
}

// UE 5.9 BRDF.ush — Anisotropic GGX NDF (metallic-satin blouse threads & vertical silk stockings)
float lfxSurf_dGgxAniso(float ax, float ay, float NoH, float XoH, float YoH) {
    float a2 = max(ax * ay, 1e-4);
    vec3 v = vec3(ay * XoH, ax * YoH, a2 * NoH);
    float v2 = max(dot(v, v), 1e-6);
    float w2 = a2 / v2;
    return a2 * w2 * w2 * (1.0 / 3.14159265);
}

// UE 5.9 BRDF.ush — ClothBxDF Inverse-GGX Asperity Scattering & Vis_Cloth
float lfxSurf_dInvGgx(float a2, float NoH) {
    float d = (NoH - a2 * NoH) * NoH + a2;
    return (1.0 / max(3.14159265 * (1.0 + 4.0 * a2), 1e-5)) * (1.0 + 4.0 * a2 * a2 / max(d * d, 1e-5));
}

float lfxSurf_visCloth(float NoV, float NoL) {
    return 1.0 / max(4.0 * (NoL + NoV - NoL * NoV), 0.14);
}

// UE 5.9 HairBsdf.ush — Marschner Gaussian longitudinal scattering & n=1.55 cuticle Fresnel
float lfxSurf_hairG(float B, float x) {
    float bSafe = max(B, 0.008);
    return exp(-0.5 * x * x / bSafe) / sqrt(6.2831853 * bSafe);
}

float lfxSurf_hairF(float cosTheta) {
    float f0 = 0.0465; // ((1.55 - 1) / (1.55 + 1))^2
    return f0 + (1.0 - f0) * pow(clamp(1.0 - cosTheta, 0.0, 1.0), 5.0);
}

// Tier 2: Progressive organic power-law clinging droplets (sparse in light rain -> rich clusters in storm)
void lfxSurf_clusteredBeads(
        inout LfxSurfWater acc,
        vec2 flowUv,
        float scale,
        float seed,
        float activity,
        float beadScale,
        float contactSteepness,
        float fwBase) {
    if (activity <= 0.015 || beadScale <= 0.04) return;
    float pxPerCell = 1.0 / max(fwBase * scale, 1e-5);
    float distFade = smoothstep(1.0, 3.2, pxPerCell);
    if (distFade <= 0.01) return;

    vec2 gv = flowUv * scale;
    vec2 id = floor(gv);
    vec2 local = fract(gv) - 0.5;
    vec3 rnd = lfxSurf_hash32(id + vec2(seed * 23.7, seed * 13.1));

    float presence = smoothstep(0.02, 0.18, activity) * distFade;
    if (presence <= 0.002) return;

    float densityScale = smoothstep(0.02, 0.95, activity);
    // The clump noise is in [0, 1]. Reject cells outside even its densest band first.
    float maximumGate = min(densityScale * (0.30 + 0.62), 0.85);
    if (rnd.z < 1.0 - maximumGate) return;
    float clump = lfxSurf_valueNoise(flowUv * (scale * 0.20) + vec2(seed * 3.7, 1.9));
    float gateProb = clamp(densityScale * (0.30 + clump * 0.62), 0.0, 0.85);
    presence *= smoothstep(1.0 - gateProb, 1.08 - gateProb, rnd.z);

    vec2 center = (rnd.xy - 0.5) * 0.64;
    vec2 delta = local - center;
    // Coverage and size must be independent. Otherwise the first drops in drizzle
    // always select the largest radii and leave a dark ring as they evaporate.
    float sizeRand = fract(rnd.x * 11.31 + rnd.y * 7.73);
    sizeRand *= sizeRand;
    float growth = mix(0.21, 1.0, densityScale) * sqrt(max(0.0, presence));
    float radius = mix(0.039, 0.109, sizeRand) * growth * mix(0.45, 1.00, beadScale);
    lfxSurf_addLensDrop(acc, delta, radius, presence, 0.18, 1.12, rnd.x * 3.1 + rnd.y, contactSteepness, fwBase * scale * 1.10);
}

// Tier 3: Close-up condensation / pinpoint micro-dew
void lfxSurf_pinpointDew(
        inout LfxSurfWater acc,
        vec2 flowUv,
        float scale,
        float seed,
        float activity,
        float beadScale,
        float contactSteepness,
        float fwBase) {
    if (activity <= 0.02) return;
    float pxPerCell = 1.0 / max(fwBase * scale, 1e-5);
    float distFade = smoothstep(1.4, 4.4, pxPerCell);
    if (distFade <= 0.01) return;

    vec2 gv = flowUv * scale;
    vec2 id = floor(gv);
    vec2 local = fract(gv) - 0.5;
    vec3 rnd = lfxSurf_hash32(id + vec2(seed * 41.3, seed * 19.7));

    float densityGate = lfxRainPinnedFill(clamp(activity * 0.74, 0.0, 0.80), rnd.z);
    float presence = densityGate * smoothstep(0.03, 0.24, activity) * distFade;
    if (presence <= 0.002) return;

    vec2 center = (rnd.xy - 0.5) * 0.66;
    vec2 delta = local - center;
    float radius = mix(0.041, 0.094, rnd.x * rnd.x) * mix(0.62, 1.0, beadScale) * sqrt(densityGate);
    lfxSurf_addLensDrop(acc, delta, radius, presence * 0.92, 0.06, 1.16, rnd.y * 5.3, contactSteepness * 0.90, fwBase * scale * 1.10);
}

// Physical thin-film rainbow interference (Endfield 01:15-01:33, 01:48-01:55)
vec3 lfxSurf_thinFilmIridescence(float NdotV, float thicknessUm, float ior) {
    float sin2 = max(0.0, 1.0 - NdotV * NdotV);
    float cosT = sqrt(max(0.04, 1.0 - sin2 / (ior * ior)));
    float opd = 2.0 * ior * thicknessUm * cosT;
    vec3 phase = 6.2831853 * (opd / vec3(0.65, 0.53, 0.44));
    return 0.5 + 0.5 * cos(phase + vec3(0.0, 1.05, 2.15));
}

// Smooth organic cellular Voronoi leather pore micro-structure (used strictly for Supple Leather MatID 200)
vec3 lfxSurf_voronoiLeather(vec2 p) {
    vec2 n = floor(p);
    vec2 f = fract(p);
    float md = 8.0;
    vec2 mr = vec2(0.0);
    for (int j = -1; j <= 1; j++) {
        for (int i = -1; i <= 1; i++) {
            vec2 g = vec2(float(i), float(j));
            vec2 o = lfxSurf_hash32(n + g).xy;
            vec2 r = g + o - f;
            float d = dot(r, r);
            if (d < md) {
                md = d;
                mr = r;
            }
        }
    }
    float dist = sqrt(max(md, 1e-5));
    float pebbleHeight = 1.0 - smoothstep(0.10, 0.56, dist);
    vec2 slope = -mr / max(dist, 0.12) * smoothstep(0.12, 0.50, dist);
    return vec3(slope, pebbleHeight);
}

// A baked garment shape is the support for light and shadows. Keep yarn and droplets on the
// detailed normal. The unprofiled path returns the pack's own face, including its handedness.
bool lfxSurf_hasSupport = false;
vec3 lfxSurf_shapeTangent;
vec2 lfxSurf_shapeUv;
vec2 lfxSurf_localUv(vec2 sourceUv) {
    return lfxSurf_SpriteRect.z > 0.0 ? (sourceUv - lfxSurf_SpriteRect.xy) / lfxSurf_SpriteRect.zw : sourceUv;
}

vec3 lfxSurf_localSupportNormal(mat3 packBasis, vec2 uv) {
    if (lfxSurf_Active == 0 || (int(lfxSurf_ModeParams.w + 0.5) & 16) == 0) return packBasis[2];
    if (!lfxSurf_hasSupport || any(notEqual(uv, lfxSurf_shapeUv))) {
        lfxSurf_shapeTangent = lfxSurf_decodeNormal(texture(lfxSurf_NormalTex, uv).rg);
        lfxSurf_shapeUv = uv;
        lfxSurf_hasSupport = true;
    }
    // The shader pack and the droplet pass may supply different tangent frames for the same UV.
    return normalize(packBasis * lfxSurf_shapeTangent);
}

vec3 lfxSurf_supportNormal(mat3 packBasis, vec2 sourceUv) {
    return lfxSurf_localSupportNormal(packBasis, lfxSurf_localUv(sourceUv));
}

bool lfxSurf_noWetOverlay() {
    return lfxSurf_State0.x <= 0.002
            && lfxSurf_State0.z <= 0.002
            && lfxSurf_State0.w <= 0.002
            && lfxSurf_State1.x <= 0.002
            && lfxSurf_State1.y <= 0.002
            && lfxSurf_SoakState.x <= 0.004;
}

float lfxSurf_substrateHeight(float alpha) {
    // Preserve the full-scale sample exactly, including alpha values near the POM cutoff.
    return lfxSurf_AtlasParams.y >= 1.0 ? alpha : mix(1.0, alpha, lfxSurf_AtlasParams.y);
}

// Keep speculative normal/height taps free of writes so a shaderpack can inline
// just the channels it uses in its parallax loop. The albedo path owns the cache.
LfxSurfResult lfxSurf_evaluate(vec2 uv, vec4 origAlbedo, vec4 origSpec, bool realAlbedo) {
    LfxSurfResult result;
    result.albedoMul = vec3(1.0);
    result.albedoAdd = vec3(0.0);
    result.waterSpecAdd = vec3(0.0);
    result.refractUvOffset = vec2(0.0);
    result.hairWetTint = 0.0;
    result.normalXY = vec2(0.5, 0.5);
    result.normalHeight = 1.0;
    result.normalAO = 1.0;
    result.specOut = origSpec;
    result.applied = false;

    int initialFlags = int(lfxSurf_ModeParams.w + 0.5);
    bool nativeDryPassthrough = (initialFlags & 32) != 0;
    if (nativeDryPassthrough && lfxSurf_noWetOverlay()) return result;

    // The linked vertex path supplies metres before clip-space jitter or render scaling.
#ifdef LFX_SURFACE_VIEW_POSITION
    vec3 viewPos = lfxSurf_ViewPosition;
#else
    // Intermediate shader stages can replace positions. Perspective clip W still carries
    // view depth; Iris exposes a conventional projection over Minecraft's reverse-Z buffer.
    vec2 ndcXY = gl_FragCoord.xy * lfxSurf_ViewParams.zw * 2.0 - 1.0;
    vec4 viewH = lfxSurf_ProjInv * vec4(ndcXY, 1.0 - 2.0 * gl_FragCoord.z, 1.0);
    vec3 viewPos = viewH.xyz / viewH.w;
    if (abs(lfxSurf_ProjInv[2].w) > 1e-6) {
        viewPos *= (1.0 / gl_FragCoord.w) / max(-viewPos.z, 1e-6);
    }
#endif
    vec3 viewDir = normalize(-viewPos);
    vec3 dp1 = dFdx(viewPos), dp2 = dFdy(viewPos);
    vec3 rawN = cross(dp1, dp2);
    float n2 = dot(rawN, rawN);
    vec3 geoN = n2 > max(1e-30, 1e-10 * dot(dp1, dp1) * dot(dp2, dp2))
            ? rawN * inversesqrt(n2) : viewDir;
    if (dot(geoN, viewDir) < 0.0) geoN = -geoN;

    vec2 duv1 = dFdx(uv), duv2 = dFdy(uv);
    float fwUv = max(max(length(duv1), length(duv2)), 1e-7);
    float handedness = sign(duv1.x * duv2.y - duv1.y * duv2.x);
    vec3 rawT = (dp1 * duv2.y - dp2 * duv1.y) * handedness;
    vec3 rawB = (dp2 * duv1.x - dp1 * duv2.x) * handedness;
    vec3 down = -lfxSurf_ViewUp.xyz;
    vec3 axisRef = abs(dot(down, geoN)) < 0.98 ? down : vec3(1.0, 0.0, 0.0);
    vec3 fallbackT = normalize(cross(axisRef, geoN));
    vec3 viewT = dot(rawT, rawT) > 1e-26 ? normalize(rawT) : fallbackT;
    vec3 viewB = cross(geoN, viewT);
    if (dot(viewB, rawB) < 0.0) viewB = -viewB;

    // 2. Decode optional input masks & flags
    int flags = int(lfxSurf_ModeParams.w + 0.5);
    bool hasZones = (flags & 1) != 0;
    bool hasSpec = (flags & 2) != 0;
    bool hasNorm = (flags & 4) != 0;
    bool hasFlow = (flags & 8) != 0;

    // Hardware-exact texelFetch for discrete MatID zones & crisp specular masks (100% immune to GL_LINEAR ring bleeding!)
    vec4 zones = vec4(0.60, 1.0, 0.80, 0.98);
    if (hasZones) {
        ivec2 zSize = max(textureSize(lfxSurf_ZonesTex, 0), ivec2(1));
        ivec2 zCoord = clamp(ivec2(floor(uv * vec2(zSize))), ivec2(0), zSize - ivec2(1));
        zones = texelFetch(lfxSurf_ZonesTex, zCoord, 0);
    }
    vec4 baseSpec = origSpec;
    if (hasSpec) {
        ivec2 sSize = max(textureSize(lfxSurf_SpecTex, 0), ivec2(1));
        ivec2 sCoord = clamp(ivec2(floor(uv * vec2(sSize))), ivec2(0), sSize - ivec2(1));
        baseSpec = texelFetch(lfxSurf_SpecTex, sCoord, 0);
    } else if (lfxSurf_MaterialPreset != 0) {
        baseSpec = lfxSurf_materialPresetSpecular(lfxSurf_MaterialPreset, origAlbedo.rgb, realAlbedo);
    }
    vec4 baseNormTex = hasNorm ? texture(lfxSurf_NormalTex, uv) : vec4(0.5, 0.5, 1.0, 1.0);
    vec4 flowTex = hasFlow ? texture(lfxSurf_FlowTex, uv) : vec4(0.5, 1.0, 0.65, 1.0);

    // 10-Class Endfield Material Classifier (zones.a)
    float matId = zones.a * 255.0;
    bool isFaceOrEye    = hasZones && (matId < 24.5);
    bool isBareSkin     = hasZones && (matId >= 24.5 && matId < 49.5);
    bool isHair         = hasZones && (matId >= 49.5 && matId < 74.5);
    bool isCottonKnit   = hasZones && (matId >= 74.5 && matId < 99.5);
    bool isNylonRipstop = hasZones && (matId >= 99.5 && matId < 124.5);
    bool isStockings    = hasZones && (matId >= 124.5 && matId < 149.5);
    bool isIridescent   = hasZones && (matId >= 149.5 && matId < 174.5);
    bool isPvcVinyl     = hasZones && (matId >= 174.5 && matId < 191.5);
    bool isLeather      = hasZones && (matId >= 191.5 && matId < 209.5);
    bool isMetalZone    = hasZones && (matId >= 209.5 && matId < 239.5);

    vec3 wetResponse = lfxRainResponse(matId, hasZones);
    float beadScale = wetResponse.x;
    float contactSteepness = wetResponse.y;

    vec3 baseN = lfxSurf_decodeNormal(baseNormTex.rg);
    float baseAO = baseNormTex.b;
    float baseHeight = lfxSurf_substrateHeight(baseNormTex.a);

    // The authored normal map carries the baked garment silhouette. Keep that support
    // normal as the lighting frame when requested, while detail layers remain in baseN.
    bool useShapeLighting = (flags & 16) != 0;
    mat3 packBasis = mat3(viewT, viewB, geoN);
    vec3 shadedN = useShapeLighting
            ? lfxSurf_localSupportNormal(packBasis, uv)
            : normalize(packBasis * baseN);
    if (dot(shadedN, viewDir) < 0.02) {
        shadedN = normalize(mix(shadedN, geoN, 0.35));
    }
    float shadedNdotV = clamp(dot(shadedN, viewDir), 0.02, 1.0);
    float geoNdotV = clamp(dot(geoN, viewDir), 0.02, 1.0);
    float fresnel = pow(1.0 - shadedNdotV, 3.0);

    vec2 gravityDir = flowTex.rg * 2.0 - 1.0;
    float gLen = length(gravityDir);
    gravityDir = (gLen > 0.01) ? (gravityDir / gLen) : vec2(0.0, 1.0);
    vec2 tangentDir = vec2(gravityDir.y, -gravityDir.x);
    float upwardExposure = flowTex.b;

    float baseSmoothness = clamp(baseSpec.r * lfxSurf_ModeParams.x, 0.0, 0.99);
    if (lfxSurf_Ue5Surface.x >= 0.0) {
        baseSmoothness = clamp(1.0 - lfxSurf_Ue5Surface.x, 0.0, 0.99);
    }
    float wetCoatSmoothness = mix(0.84, 0.90, smoothstep(0.76, 0.90, baseSmoothness));
    float baseF0 = baseSpec.g;
    if (lfxSurf_Ue5Surface.w >= 0.0 && baseF0 < LFXS_METAL_THRESHOLD) {
        baseF0 = clamp(lfxSurf_Ue5Surface.w * 0.08, 0.0, LFXS_METAL_THRESHOLD - 1.0 / 255.0);
    }
    float baseSpecB = baseSpec.b;
    float baseEmission = baseSpec.a;
    float isMetal = step(LFXS_METAL_THRESHOLD, baseF0);
    float basePorosity = (baseSpecB <= LFXS_POROSITY_MAX + 0.002)
            ? clamp(baseSpecB / LFXS_POROSITY_MAX, 0.0, 1.0)
            : 0.0;

    // 3. Unpack live entity environmental state + 3D wading waterline capillary height
    float rawWetness = lfxSurf_State0.x;
    float rainExposure = lfxSurf_State0.y;
    float rawSubmersion = lfxSurf_State0.z;
    float rawDropletActivity = lfxSurf_State0.w;
    float sheenBoost = lfxSurf_State1.x;
    float frostLevel = lfxSurf_State1.y;
    float timeSec = lfxSurf_State1.z;
    float seed = lfxSurf_State1.w;

    // This frame knows the entity root but not individual animated bones. Use it for
    // gravity, the waterline and broad collision footprints, never as a skinning matrix.
    bool hasEntityBounds = (lfxSurf_SoakState.z > 0.5) && (lfxSurf_EntityBounds.w > 0.001);
    float soakedHeight = lfxSurf_SoakState.x;
    bool hasWaterline = (soakedHeight > 0.004) && hasEntityBounds;
    vec3 relViewPos = hasEntityBounds ? (viewPos - lfxSurf_EntityBounds.xyz) : viewPos;
    vec3 bodyPosWorld = lfxSurf_ViewToWorld * relViewPos;
    float bodyYaw = hasEntityBounds ? lfxSurf_SoakState.w : 0.0;
    float cYaw = cos(bodyYaw);
    float sYaw = sin(bodyYaw);
    mat3 toBody = mat3(cYaw, 0.0, -sYaw, 0.0, 1.0, 0.0, sYaw, 0.0, cYaw);
    vec3 bodyPos3d = toBody * bodyPosWorld;
    float bodyHeight01 = hasEntityBounds ? bodyPos3d.y * lfxSurf_EntityBounds.w : 0.0;

    bool use3dMergeCoords = hasEntityBounds && ((flags & 64) != 0
            || (lfxSurf_MergeParams.x > 0.5 && lfxSurf_MergeParams.y > 0.5));
    // UVs interpolate with the actually drawn, possibly skinned triangle. Independent
    // normal smoothing and weave grouping must not turn a surface anchor into a projector.
    bool projectWater = hasEntityBounds && (flags & 128) != 0;
    bool useMergeSmoothBasis = lfxSurf_MergeParams.x > 0.5 && lfxSurf_MergeParams.z > 0.5;
    vec3 grain = down - shadedN * dot(down, shadedN);
    vec3 grainB = dot(grain, grain) > 1e-6 ? normalize(grain) : viewB;
    vec3 grainT = normalize(cross(grainB, shadedN));
    vec3 anisoT = useMergeSmoothBasis ? grainT : viewT;
    vec3 anisoB = useMergeSmoothBasis ? grainB : viewB;

    // Two fixed body-space projections carry independent rain populations. Both agree with
    // gravity. They keep their phase when a chamfer changes the dominant face or its UV island.
    const vec3 chartU = vec3(1.0, 0.0, 0.72), chartV = vec3(0.0, -1.0, 0.48);
    const vec3 crossU = vec3(-0.72, 0.0, 1.0), crossV = vec3(0.48, -1.0, 0.0);
    // On a model with 22-24 authored texels per metre, one chart unit spans 8 m.
    // This keeps millimetre-scale beads resolvable in the same close-up as the UV mode.
    float uvPerMeter = 0.125 * lfxSurf_MergeParams.w;
    vec2 primaryChart = vec2(dot(bodyPos3d, chartU), dot(bodyPos3d, chartV)) * uvPerMeter;
    vec2 surfUv = use3dMergeCoords ? primaryChart : uv;
    vec2 crossUv = projectWater ? vec2(dot(bodyPos3d, crossU), dot(bodyPos3d, crossV)) * uvPerMeter : uv;
    float surfFw = max(length(dFdx(surfUv)), length(dFdy(surfUv)));
    // Derivatives must be evaluated before the per-pixel dry and material branches.
    float projectedFw = max(length(dFdx(primaryChart)), length(dFdy(primaryChart)));
    float crossFw = max(length(dFdx(crossUv)), length(dFdy(crossUv)));

    bool anyDynamicWet = rawWetness > 0.002 || rawDropletActivity > 0.002 || soakedHeight > 0.004 || sheenBoost > 0.002 || frostLevel > 0.002;
    vec3 stainPos = bodyPos3d * vec3(7.2, 3.6, 7.2) + vec3(seed * 3.1, 0.0, seed * 7.7);
    float stainNoise = anyDynamicWet ? (projectWater ? lfxSurf_volumeNoise(stainPos)
            : lfxSurf_fbm2(uv * 48.0 + seed * 3.1)) : 0.5;

    if (anyDynamicWet && (isCottonKnit || isNylonRipstop)) {
        // A second, elongated footprint carries absorbed water down the yarn.
        vec2 fabricFlow = vec2(dot(uv, tangentDir), dot(uv, gravityDir));
        float wickChannels = projectWater
                ? lfxSurf_volumeNoise(bodyPos3d * vec3(27.0, 4.8, 27.0) + vec3(9.1, seed, 17.6))
                : lfxSurf_fbm2(fabricFlow * vec2(124.0, 26.0) + seed);
        stainNoise = 0.68 * stainNoise + 0.32 * wickChannels;
    }

    // Wading capillary wicking mask: irregular organic soak line climbing above physical water surface!
    float wadingSoakMask = 0.0;
    float wadingTideFront = 0.0;
    float submersion = rawSubmersion;
    float wetness = rawWetness;
    float dropletActivity = rawDropletActivity;
    if (hasWaterline) {
        float rainWet = min(lfxSurf_SoakState.y, rawWetness);
        wetness = rainWet;
        dropletActivity *= rawWetness > 0.001 ? clamp(rainWet / rawWetness, 0.0, 1.0) : 1.0;
        // Absorbent fabric wicks above the water. A coated sleeve carries a much
        // narrower film. The tide mark and residual moisture recede continuously.
        float wick = isStockings ? max(0.46, zones.r) : mix(0.12, 1.0, zones.r * (isPvcVinyl || isMetalZone ? 0.0 : 1.0));
        float retainedLine = max(rawSubmersion, soakedHeight - min(0.14, soakedHeight) * (1.0 - wick));
        float edge = retainedLine + (stainNoise - 0.5) * (0.012 + 0.055 * wick);
        float feather = 0.012 + 0.030 * wick;
        wadingSoakMask = (1.0 - smoothstep(edge - feather, edge + feather, bodyHeight01))
                * smoothstep(0.0, 0.045, soakedHeight);
        wadingTideFront = 4.0 * wadingSoakMask * (1.0 - wadingSoakMask);
        submersion = rawSubmersion > 0.001 ? 1.0 - smoothstep(rawSubmersion - 0.012,
                rawSubmersion + 0.012, bodyHeight01) : 0.0;
        wetness = max(rainWet, wadingSoakMask * rawWetness);
        dropletActivity = max(dropletActivity, wadingSoakMask * rawDropletActivity) * (1.0 - submersion);
    }

    // The finite contact buffer describes new impacts. The separate rain store
    // integrates earlier impacts, including those whose paths have expired.
    float movingWeight = 0.0;
    vec3 movingDelta = vec3(0.0);
    if (hasEntityBounds && lfxSurf_Contacts[0].w >= 0.0 && anyDynamicWet) {
        float reached = 0.0;
        float scale = clamp(0.56 / lfxSurf_EntityBounds.w, 0.35, 2.0);
        for (int i = 0; i < 8; ++i) {
            vec4 head = lfxSurf_Contacts[2 * i];
            if (head.w <= 0.0) break;
            vec4 dst = lfxSurf_Contacts[2 * i + 1];
            vec3 arm = (dst.xyz - head.xyz) * dst.w;
            vec3 rel = bodyPos3d - head.xyz;
            float reach = clamp(dot(rel, arm) / max(0.00001, dot(arm, arm)), 0.0, 1.0);
            vec3 gap = rel - arm * reach;
            float width = (0.081 + 0.104 * head.w) * scale * (0.81 + 0.36 * stainNoise);
            float coverage = 1.0 - smoothstep(0.045, 1.0, dot(gap, gap) / (width * width));
            reached = max(reached, coverage * head.w);
            vec3 front = rel - arm;
            float w = head.w * (1.0 - smoothstep(0.80, 1.0, dst.w))
                    * (1.0 - smoothstep(0.0, width * width, dot(front, front)));
            if (projectWater && w > movingWeight) {
                movingWeight = w;
                movingDelta = front;
            }
        }
        // Surface tension pins the first impacts. After repeated hits the cloth
        // wicks, then sheds water into the flow map. Retention comes exclusively
        // from rain mass, never sky exposure or a partial immersion. Its texture
        // follows the animated UVs even when the contact buffer recycles a lane.
        float retained = min(rawWetness, lfxSurf_SoakState.y);
        float uptake = smoothstep(0.09, 0.68, retained + (stainNoise - 0.5) * 0.14);
        float drainage = uptake * smoothstep(0.24, 0.78, retained);
        float contact = max(wadingSoakMask, reached);
        wetness = max(wetness * contact, retained * uptake);
        dropletActivity *= max(contact, drainage);
        rainExposure *= max(reached, drainage);
    }

    vec3 origLin = pow(max(origAlbedo.rgb, vec3(0.0001)), vec3(2.2));
    float origLuma = dot(origLin, vec3(0.2126, 0.7152, 0.0722));

    vec3 albedoMul = vec3(1.0);
    vec3 albedoAdd = vec3(0.0);
    vec3 waterSpecAdd = vec3(0.0);
    float extraSmooth = baseSmoothness;
    float finalF0 = baseF0;
    vec3 microDetailN = vec3(0.0, 0.0, 1.0);

    // Key sun direction + overhead sky fill direction in view space
    vec3 keyLightDir = normalize(mix(lfxSurf_ViewUp.xyz, lfxSurf_ViewSun.xyz, clamp(lfxSurf_ViewSun.w, 0.30, 0.88)));
    vec3 skyFillDir = normalize(lfxSurf_ViewUp.xyz * 0.80 + viewDir * 0.60);
    vec3 halfViewKey = normalize(viewDir + keyLightDir);
    vec3 halfViewSky = normalize(viewDir + skyFillDir);
    float NdotL = clamp(dot(shadedN, keyLightDir), 0.0, 1.0);
    float NdotH = clamp(dot(shadedN, halfViewKey), 0.0, 1.0);
    float NdotHSky = clamp(dot(shadedN, halfViewSky), 0.0, 1.0);

    // Evaluate material lobes in the connected support frame. The detail
    // normals still reach the pack separately for its direct lighting.
    vec4 ue5P = lfxSurf_Ue5Params;
    vec4 ue5T = lfxSurf_Ue5Tint;
    float uvDensityScale = clamp(lfxSurf_ModeParams.z / 64.0, 1.0, 4.0);
    float mesoFade = (1.0 - smoothstep(0.0018, 0.018, surfFw * sqrt(uvDensityScale)));
    // Derivatives must be taken before material-dependent branches on UV boundaries.
    vec2 chartDx = dFdx(surfUv);
    vec2 chartDy = dFdy(surfUv);
    float fineFade = (1.0 - smoothstep(0.0012, 0.012, surfFw * sqrt(uvDensityScale)));
    float VdotH = clamp(dot(viewDir, halfViewKey), 0.0, 1.0);
    float dampFibre = wetness * mix(0.42, 1.0, smoothstep(0.18, 0.78, stainNoise + 0.28 * wetness));

    if (isFaceOrEye) {
        // === CLEAN ANIME FACE (UE 5.9 SubsurfaceProfileBxDF) & CORNEA EYES (UE 5.9 EyeBxDF) — ZERO DROPLETS ===
        bool isEyeCornea = (baseSpec.r >= 0.55);
        if (isEyeCornea) {
            // UE 5.9 EyeBxDF: Concave iris caustic luminescence + crisp un-bloomed glass cornea catchlight
            vec3 causticN = normalize(mix(shadedN, -geoN, 0.28));
            float irisNoL = clamp(dot(shadedN, keyLightDir), 0.0, 1.0);
            float causticPwr = mix(10.0, 1.5, irisNoL);
            float irisCaustic = pow(clamp(dot(causticN, keyLightDir), 0.0, 1.0), min(causticPwr, 5.0));
            float corneaKey = clamp(lfxSurf_ggx(NdotH, 0.075) * 0.012, 0.0, 0.14) * (0.45 + 0.55 * NdotL);
            float corneaSky = clamp(lfxSurf_ggx(NdotHSky, 0.12) * 0.010, 0.0, 0.09);
            albedoAdd += origLin * (0.08 + irisCaustic * 0.16) * ue5P.y;
            waterSpecAdd += vec3(corneaKey + corneaSky);
            extraSmooth = 0.92;
            finalF0 = max(finalF0, 0.056);
        } else {
            // UE 5.9 SubsurfaceProfileBxDF: Burley wrap + porcelain warm-peach SSS terminator & DualSpecularGGX
            float burley = lfxSurf_diffuseBurley(0.58, shadedNdotV, NdotL, VdotH);
            float termBand = (1.0 - smoothstep(0.02, 0.72, NdotL)) * smoothstep(-0.40, 0.26, NdotL);
            float cheekRim = pow(1.0 - shadedNdotV, 2.15) * (0.48 + 0.52 * NdotL);
            vec3 faceSss = ue5T.rgb * sqrt(origLin) * 0.13 * (termBand * 0.72 + cheekRim * 0.68) * ue5P.y;
            // Dual-lobe porcelain skin micro-sheen (soft broad velvet + whisper-fine nose/cheek bridge highlight)
            float skinBroad = clamp(lfxSurf_ggx(NdotH, 0.56) * 0.052, 0.0, 0.060) * (0.35 + 0.65 * NdotL);
            float skinTight = clamp(lfxSurf_ggx(NdotH, 0.25) * 0.022, 0.0, 0.085) * (0.45 + 0.55 * NdotL);
            float skinDual = mix(skinBroad, skinTight, 0.26) * ue5P.y;
            albedoMul *= mix(1.0, burley, 0.36);
            albedoAdd += faceSss + vec3(skinDual);
            extraSmooth = 0.28;
            finalF0 = max(finalF0, 0.035);
        }
    } else if (isCottonKnit) {
        // === COTTON / KNIT FABRIC (UE 5.9 ClothBxDF Charlie/InvGGX velvet rim + fine weave + rich damp soak) ===
        float wf = use3dMergeCoords ? 1280.0 : 290.0 * sqrt(uvDensityScale);
        vec2 cottonLimit = 1.0 - smoothstep(vec2(0.29), vec2(0.50), max(abs(chartDx), abs(chartDy)) * wf);
        vec2 wp = surfUv * wf * 6.2831853;
        float warp = sin(wp.x) * cottonLimit.x;
        float weft = sin(wp.y + 0.45 * warp) * cottonLimit.y;
        vec2 weaveSlope = vec2(cos(wp.x) * weft, cos(wp.y + 0.45 * warp)) * cottonLimit * 0.085 * (1.0 - dampFibre * 0.52);
        albedoMul *= 1.0 + 0.024 * warp * weft * (1.0 - dampFibre * 0.44);
        microDetailN = normalize(vec3(weaveSlope, 1.0));
        float cottonFuzz = clamp(lfxSurf_dInvGgx(pow(0.68, 4.0), NdotH) * lfxSurf_visCloth(shadedNdotV, max(NdotL, 0.12)) * 0.06, 0.0, 0.08) * ue5T.w;
        float charlieSheen = pow(1.0 - shadedNdotV, 2.3) * (0.10 - dampFibre * 0.05) * ue5T.w;
        vec3 fibreTint = vec3(0.12) + 0.72 * mix(vec3(sqrt(origLuma)), sqrt(origLin), 0.55);
        albedoAdd += fibreTint * (charlieSheen + cottonFuzz * (1.0 - dampFibre * 0.55));
        extraSmooth = min(extraSmooth, 0.10);
    } else if (isNylonRipstop) {
        // === METALLIC-SATIN / PEARLESCENT SILK-NYLON BLOUSE (初音微反光珠光缎面上衣 — UE 5.9 ClearCoat + D_GGXaniso + Cloth) ===
        float nf = 480.0 * uvDensityScale;
        mat2 twill = mat2(1.0, -0.35, 0.5, 1.0) * nf;
        vec2 twillLimit = 1.0 - smoothstep(vec2(0.30), vec2(0.50), max(abs(twill * chartDx), abs(twill * chartDy)));
        vec2 twillPhase = twill * surfUv * 6.2831853;
        vec2 twillSlope = vec2(sin(twillPhase.x), cos(twillPhase.y)) * 0.052 * twillLimit;
        microDetailN = normalize(vec3(twillSlope, 1.0));

        float HdotT = dot(halfViewKey, anisoT);
        float HdotB = dot(halfViewKey, anisoB);
        float HdotTS = dot(halfViewSky, anisoT);
        float HdotBS = dot(halfViewSky, anisoB);
        // Horizontal-thread anisotropic satin reflection sweeping gracefully across curved bodice & shoulders
        float satinKey = clamp(lfxSurf_dGgxAniso(0.36, 0.135, NdotH, HdotT, HdotB) * 0.036, 0.0, 0.25) * (0.38 + 0.62 * NdotL);
        float satinSky = clamp(lfxSurf_dGgxAniso(0.42, 0.18, NdotHSky, HdotTS, HdotBS) * 0.026, 0.0, 0.15);
        // UE 5.9 soft pearlescent clearcoat second lobe (restrained satin luster — NOT glossy PVC!)
        float satinCoat = clamp(lfxSurf_ggx(NdotH, mix(0.23, 0.14, wetness)) * 0.020, 0.0, 0.23) * (0.42 + 0.58 * NdotL);
        float satinRim = pow(1.0 - shadedNdotV, 2.40) * (0.16 + wetness * 0.09);
        float satinFuzz = clamp(lfxSurf_dInvGgx(pow(0.38, 4.0), NdotH) * lfxSurf_visCloth(shadedNdotV, max(NdotL, 0.15)) * 0.048, 0.0, 0.095) * ue5T.w;

        // Smooth synthetic yarn absorbs less than the porous cloth around it.
        float satinSoak = wetness * (0.45 + 0.55 * smoothstep(0.22, 0.78, stainNoise));
        albedoMul *= 1.0 - satinSoak * lfxSurf_WetParams.x * 0.35;

        albedoAdd += (vec3(0.16) + 0.68 * sqrt(origLin)) * (satinRim + satinFuzz) * ue5P.w;
        waterSpecAdd += vec3((satinKey + satinSky + satinCoat * (1.0 + wetness * 0.34)) * 0.80 * ue5P.w);
        extraSmooth = mix(0.75, 0.92, wetness * 0.78);
        finalF0 = max(finalF0, 0.078);
    } else if (isBareSkin) {
        // === BARE HUMAN SKIN (UE 5.9 SubsurfaceProfileBxDF + DualSpecularGGX) ===
        float burley = lfxSurf_diffuseBurley(0.50, shadedNdotV, NdotL, VdotH);
        vec3 warmSkinRim = ue5T.rgb * sqrt(origLin) * 0.15 * pow(1.0 - shadedNdotV, 2.15) * (0.58 + wetness * 0.65) * ue5P.y;
        float dewyBroad = clamp(lfxSurf_ggx(NdotH, 0.46) * 0.045, 0.0, 0.12) * (0.35 + 0.65 * NdotL) * (0.5 + wetness * 0.9);
        float dewyTight = clamp(lfxSurf_ggx(NdotH, 0.18) * 0.025, 0.0, 0.22) * wetness * (0.45 + 0.55 * NdotL);
        albedoMul *= mix(1.0, burley, 0.24);
        albedoAdd += warmSkinRim + vec3(dewyBroad + dewyTight);
        float pore = (lfxSurf_valueNoise(surfUv * 380.0 * sqrt(uvDensityScale)) - 0.5) * 0.025 * fineFade;
        microDetailN = normalize(vec3(pore, -pore * 0.8, 1.0));
        extraSmooth = mix(min(extraSmooth, 0.36), 0.84, wetness * 0.85);
        finalF0 = max(finalF0, 0.042);
    } else if (isHair) {
        // === SILKY ANIME HAIR (UE 5.9 HairBsdf.ush Marschner R + TT + TRT + Sculpted Angel Ring!) ===
        vec3 hairStrandT = useMergeSmoothBasis
                ? grainB
                : normalize(viewT * gravityDir.x + viewB * gravityDir.y);
        hairStrandT = normalize(hairStrandT - shadedN * dot(hairStrandT, shadedN) + vec3(0.0, -1e-4, 0.0));
        vec2 hairUv = use3dMergeCoords ? surfUv : vec2(dot(uv, tangentDir), dot(uv, gravityDir));
        float strandBreak = (lfxSurf_valueNoise(vec2(hairUv.x * 165.0 * sqrt(uvDensityScale), hairUv.y * 12.0)) - 0.5) * 0.17 * mesoFade;
        float fineSilk = (lfxSurf_valueNoise(vec2(hairUv.x * 360.0 * sqrt(uvDensityScale), hairUv.y * 24.0)) - 0.5) * 0.09 * fineFade;

        float sinThetaL = clamp(dot(hairStrandT, keyLightDir), -0.98, 0.98);
        float sinThetaV = clamp(dot(hairStrandT, viewDir), -0.98, 0.98);
        float sinThetaSky = clamp(dot(hairStrandT, skyFillDir), -0.98, 0.98);
        float VoL = dot(viewDir, keyLightDir);
        float dirAtten = smoothstep(-0.20, 0.34, dot(shadedN, keyLightDir));
        float hairF = lfxSurf_hairF(sqrt(clamp(0.5 + 0.5 * VoL, 0.0, 1.0)));

        // UE 5.9 HairBsdf R-Lobe (AlphaR = -0.070): Feathered silky luminous cool-white Angel Ring!
        float rKey = clamp(lfxSurf_hairG(0.032, sinThetaL + sinThetaV + 0.070 + strandBreak) * 0.175, 0.0, 0.85) * dirAtten;
        float rSky = clamp(lfxSurf_hairG(0.042, sinThetaSky + sinThetaV + 0.058 + strandBreak * 0.85) * 0.165, 0.0, 0.78);
        float angelRing = (rKey * (0.62 + hairF * 1.55) + rSky * 0.52) * (0.86 + fineSilk * 1.65) * ue5P.x;

        // Internal reflection carries the fibre pigment.
        float trtKey = clamp(lfxSurf_hairG(0.078, sinThetaL + sinThetaV - 0.140 + strandBreak * 0.70) * 0.26, 0.0, 1.0) * (0.38 + 0.62 * dirAtten);
        float trtSky = clamp(lfxSurf_hairG(0.095, sinThetaSky + sinThetaV - 0.115 + strandBreak * 0.65) * 0.22, 0.0, 1.0);

        // UE 5.9 HairBsdf TT-Lobe (Backlit): Translucent inner rim glow along bangs & twin-tail tips!
        float backlitFactor = 0.55 + 0.45 * pow(clamp(-VoL * 0.5 + 0.5, 0.0, 1.0), 2.2);
        float hairRimTT = pow(1.0 - shadedNdotV, 2.40) * (0.22 + wetness * 0.12) * backlitFactor * ue5P.x;

        // Sculpted lock valley depth so curved locks pop with authentic UE5 anime volume!
        float lockCrest = smoothstep(0.68, 0.99, clamp(baseN.z, 0.60, 1.0));
        albedoMul *= mix(0.84, 1.04, lockCrest);

        float wetLock = dampFibre * (0.87 + 0.13 * smoothstep(-0.048, 0.048, strandBreak));
        float wetGloss = 1.0 + wetLock * 0.36;
        vec3 hairTint = sqrt(origLin) * (0.30 + 0.32 * sqrt(origLuma));
        // The surface reflection is dielectric, including on white or dyed hair.
        waterSpecAdd += vec3(0.50 * angelRing * wetGloss);
        albedoAdd += hairTint * ((trtKey * 0.52 + trtSky * 0.34) + hairRimTT * 0.98) * wetGloss;

        // Smooth silky longitudinal micro-strand normal (ZERO barcode stripes on Albedo!)
        float strandSlope = (fineFade > 0.01)
                ? (cos(hairUv.x * 290.0 * sqrt(uvDensityScale) * 6.2831853 + strandBreak * 7.5) * 0.11 * fineFade)
                : 0.0;
        microDetailN = normalize(vec3(strandSlope, 0.0, 1.0));
        extraSmooth = mix(0.68, 0.90, wetLock * 0.78);
        finalF0 = max(finalF0, 0.054);
        result.hairWetTint = wetLock * 0.14;
    } else if (isStockings) {
        // Skin showing through the yarn is already present in the artist's colour or alpha.
        // Only the extra yarn coverage at grazing angles attenuates that colour.
        float fibreCoverage = 1.0 / (1.0 + ue5P.z);
        float grazing = 1.0 - smoothstep(0.0, 0.85, shadedNdotV);
        albedoMul *= 1.0 - 0.14 * fibreCoverage * grazing;

        // Weave is filtered on each screen axis. Summing the two derivatives erased
        // diagonal yarns that were individually inside the horizontal and vertical Nyquist limits.
        // The reference atlases carry about 22 source texels/m. One visible yarn bundle is
        // about 3.6 mm at this scale. Individual filaments integrate out below one pixel.
        float threadFrequency = use3dMergeCoords ? 2240.0 : 12.5 * max(lfxSurf_ModeParams.z, 16.0);
        mat2 knit = mat2(1.0, 0.82, 0.18, -0.91) * threadFrequency;
        vec2 phase = knit * surfUv;
        vec2 bandwidth = max(abs(knit * chartDx), abs(knit * chartDy));
        vec2 thread = cos(phase * 6.2831853) * (1.0 - smoothstep(vec2(0.32), vec2(0.53), bandwidth));
        float weave = thread.x * (0.58 + 0.22 * thread.y) + 0.20 * thread.y;
        albedoMul *= 1.0 + 0.030 * fibreCoverage * weave;

        // A soft transverse band follows the yarn. At grazing angles the reflected
        // light carries some of the substrate colour. No opaque backing is inserted.
        float silkWidth = mix(0.26, 0.20, dampFibre);
        float silkKey = lfxSurf_dGgxAniso(silkWidth, 0.61, NdotH, dot(halfViewKey, grainT), dot(halfViewKey, grainB));
        float silkSky = lfxSurf_dGgxAniso(0.32, 0.67, NdotHSky, dot(halfViewSky, grainT), dot(halfViewSky, grainB));
        // Preserve a soft, view-dependent bundle reflection after individual
        // threads fall below one pixel. Its tint comes from the original yarn.
        float bundle = 1.0 - smoothstep(0.06, 0.49, abs(dot(halfViewSky, grainT)));
        float filament = 0.012 * silkKey * NdotL + 0.007 * silkSky + 0.009 * grazing
                + bundle * NdotHSky * (0.005 + 0.007 * dampFibre);
        filament = filament / (1.0 + 22.0 * filament);
        vec3 yarnTint = mix(vec3(1.0), sqrt(origLin / max(origLuma, 0.025)), 0.26);
        waterSpecAdd += yarnTint * (filament * fibreCoverage * clamp(lfxSurf_ModeParams.x, 0.0, 2.0)
                * (1.0 + 0.21 * weave));
        vec3 fiberSlope = grainT * (0.030 * thread.x) + grainB * (0.013 * thread.y);
        microDetailN = normalize(vec3(dot(fiberSlope, viewT), dot(fiberSlope, viewB), 1.0));
        extraSmooth = mix(0.38, 0.52, dampFibre);
        finalF0 = max(finalF0, 0.032);
    } else if (isIridescent) {
        // === HOLOGRAPHIC / PEARLESCENT THIN-FILM IRIDESCENCE (终末地 01:15-01:33, 01:48-01:55) ===
        float thickness = 0.54 + 0.14 * sin(uv.x * 20.0 + uv.y * 16.0 + lfxSurf_valueNoise(uv * 24.0) * 2.2);
        vec3 rainbow = lfxSurf_thinFilmIridescence(shadedNdotV, thickness, 1.48);
        float iridMask = mix(0.24, 0.88, pow(1.0 - shadedNdotV, 1.55)) * (0.82 + wetness * 0.35);
        float holoSpec = pow(NdotH, 42.0) * 0.44;
        albedoAdd += rainbow * (iridMask * 0.22 + holoSpec * 0.34);
        extraSmooth = max(extraSmooth, 0.88);
        finalF0 = max(finalF0, 0.14);
    } else if (isPvcVinyl) {
        // Glossy polymer over the painted substrate.
        float coatFresnel = 0.05 + 0.95 * pow(1.0 - shadedNdotV, 3.6);
        albedoMul *= 1.0 - coatFresnel * 0.35;

        // Elongate both lobes along the garment, independent of the atlas orientation.
        // The broad shoulder survives on shader packs without an environment reflection.
        float across = dot(halfViewKey, grainT);
        float along = dot(halfViewKey, grainB);
        float shoulder = lfxSurf_dGgxAniso(0.29, 0.47, NdotH, across, along);
        float skyLobe = lfxSurf_dGgxAniso(0.22, 0.50, NdotHSky, dot(halfViewSky, grainT), dot(halfViewSky, grainB));
        float core = lfxSurf_dGgxAniso(mix(0.110, 0.082, wetness), 0.28, NdotH, across, along);
        float bodyGloss = 0.021 * shoulder * (0.35 + 0.65 * NdotL) + 0.008 * skyLobe;
        // A narrow sky strip follows the projected garment, independent of
        // sun alignment. Widen unresolved highlights instead of letting them flash.
        float acrossSky = abs(dot(halfViewSky, grainT));
        float stripWidth = mix(0.110, 0.074, wetness);
        float footprint = min(0.13, surfFw * 18.0);
        float strip = 1.0 - smoothstep(0.0, stripWidth + footprint, acrossSky);
        strip *= stripWidth / (stripWidth + footprint) * NdotHSky * NdotHSky;
        float highlight = core * mix(0.014, 0.020, wetness) * NdotL
                + strip * mix(0.040, 0.064, wetness);
        float sheenWeight = clamp(lfxSurf_ModeParams.x, 0.0, 2.0);
        albedoAdd += vec3(bodyGloss * sheenWeight / (1.0 + 6.0 * bodyGloss));
        waterSpecAdd += vec3(highlight / (1.0 + 5.5 * highlight)) * sheenWeight * (0.76 + 0.24 * coatFresnel);
        microDetailN = vec3(0.0, 0.0, 1.0);
        extraSmooth = mix(clamp(baseSmoothness, 0.65, 0.90), max(baseSmoothness, wetCoatSmoothness), wetness);
        finalF0 = mix(0.042, finalF0, 0.50);
    } else if (isLeather) {
        // === SUPPLE GENUINE LEATHER (细腻真皮/机能皮革: 终末地 00:28, 02:30-02:42, 03:54) ===
        // Soft macro leather crease undulation + ultra-fine natural pores (skipped cleanly when distant!)
        vec2 creaseGrad = (mesoFade > 0.01) ? vec2(
                lfxSurf_fbm2(surfUv * 28.0 * sqrt(uvDensityScale)) - 0.5,
                lfxSurf_fbm2(surfUv * 28.0 * sqrt(uvDensityScale) + vec2(7.3, 4.1)) - 0.5
        ) * 0.075 * mesoFade : vec2(0.0);
        vec3 vCell = (fineFade > 0.01) ? lfxSurf_voronoiLeather(surfUv * 920.0 * uvDensityScale) : vec3(0.0, 0.0, 0.65);
        microDetailN = normalize(vec3(creaseGrad + vCell.xy * 0.048 * fineFade, 1.0));

        // Warm-neutral oily semi-gloss leather sheen (softer & warmer than glassy cool PVC!)
        float leatherBroad = pow(NdotH, 24.0) * (0.09 + wetness * 0.08) * (0.40 + 0.60 * NdotL);
        float leatherOil = pow(NdotH, 72.0) * (0.11 + dampFibre * 0.14) * (0.45 + 0.55 * NdotL);
        float leatherRim = pow(1.0 - shadedNdotV, 2.7) * (0.11 + wetness * 0.09);
        albedoAdd += vec3(leatherBroad + leatherOil + leatherRim);

        float poreSmooth = mix(0.62, 0.78, vCell.z * fineFade + (1.0 - fineFade) * 0.65);
        extraSmooth = mix(poreSmooth, 0.91, dampFibre * 0.75);
        finalF0 = max(finalF0, 0.056);
    } else if (!nativeDryPassthrough && (isMetalZone || (isMetal > 0.5 && !hasSpec))) {
        // Keep authored smoothness and the LabPBR metal ID. Only supply grain
        // where the author selected a metal zone or requested a fallback.
        float brush = (lfxSurf_valueNoise(surfUv * vec2(160.0, 540.0)) - 0.5) * mesoFade;
        float scratch = (lfxSurf_valueNoise(vec2(surfUv.x * 380.0 + surfUv.y * 140.0, surfUv.y * 75.0)) - 0.5) * fineFade;
        microDetailN = normalize(vec3(scratch * 0.09, brush * 0.11, 1.0));
        if (!hasSpec && lfxSurf_Ue5Surface.x < 0.0) {
            extraSmooth = clamp(extraSmooth + brush * 0.082, 0.0, 0.99);
        }
        float rolled = lfxSurf_dGgxAniso(0.42, 0.20, NdotHSky, dot(halfViewSky, grainT), dot(halfViewSky, grainB));
        vec3 conductor = mix(vec3(1.0), sqrt(origLin), 0.68);
        waterSpecAdd += conductor * (0.021 * rolled / (1.0 + 0.35 * rolled) + 0.028 * fresnel);
    } else if (!nativeDryPassthrough && !hasZones && lfxSurf_MaterialPreset == 3) {
        // A soft inner rim below the glossy skin of a gel. Preserve both the
        // authored transparency and the separation between shell and core.
        float inside = (1.0 - shadedNdotV) * shadedNdotV;
        albedoAdd += sqrt(origLin) * inside * (0.11 + 0.08 * NdotL);
        waterSpecAdd += vec3(0.86, 0.97, 1.0) * (0.040 * fresnel + 0.028 * pow(NdotHSky, 32.0));
    }

    // Opt-in presets supply their own visible material response even without a zones texture.
    // An authored LabPBR specular map wins and bypasses these fallback lobes.
    if (!isStockings && !hasSpec && lfxSurf_MaterialPreset == 21) {
        float pileNoise = lfxSurf_fbm2(surfUv * vec2(74.0, 102.0));
        float pileFuzz = clamp(lfxSurf_dInvGgx(pow(0.78, 4.0), NdotH)
                * lfxSurf_visCloth(shadedNdotV, max(NdotL, 0.12)) * 0.12, 0.0, 0.12);
        float velvetRim = pow(1.0 - shadedNdotV, 2.15) * (0.075 + pileNoise * 0.025);
        waterSpecAdd += vec3(0.94, 0.91, 0.88) * (pileFuzz * ue5T.w + velvetRim) * (1.0 - wetness * 0.34);
        microDetailN = normalize(vec3((pileNoise - 0.5) * 0.045, (lfxSurf_fbm2(surfUv * 94.0 + 7.1) - 0.5) * 0.045, 1.0));
        extraSmooth = min(extraSmooth, 0.10);
    } else if (!isStockings && !hasSpec && lfxSurf_MaterialPreset == 22) {
        float warp = sin(surfUv.x * 310.0 * uvDensityScale);
        float weft = sin(surfUv.y * 310.0 * uvDensityScale + 0.42 * warp);
        vec2 canvasSlope = vec2(cos(surfUv.x * 310.0 * uvDensityScale) * weft,
                cos(surfUv.y * 310.0 * uvDensityScale + 0.42 * warp)) * 0.12 * fineFade;
        microDetailN = normalize(vec3(canvasSlope, 1.0));
        float waxBreakup = lfxSurf_fbm2(surfUv * vec2(38.0, 29.0));
        float waxMask = smoothstep(0.27, 0.73, waxBreakup);
        float coatRoughness = lfxSurf_Ue5Coat.x >= 0.0 ? lfxSurf_Ue5Coat.x : 0.13;
        float waxCoat = clamp(lfxSurf_ggx(NdotH, coatRoughness) * 0.012, 0.0, 0.12)
                * (0.035 + 0.045 * pow(1.0 - shadedNdotV, 3.0)) * waxMask;
        waterSpecAdd += vec3(0.96, 0.95, 0.91) * waxCoat;
        extraSmooth = mix(0.16, 0.63, waxMask);
    } else if (!isStockings && !hasSpec && lfxSurf_MaterialPreset == 23) {
        float ceramicBase = clamp(lfxSurf_ggx(NdotH, 0.34) * 0.014, 0.0, 0.16);
        float coatRoughness = lfxSurf_Ue5Coat.x >= 0.0 ? lfxSurf_Ue5Coat.x : 0.075;
        float ceramicCoat = clamp(lfxSurf_ggx(NdotH, coatRoughness) * 0.014, 0.0, 0.20);
        float coatFresnel = 0.04 + 0.96 * pow(1.0 - VdotH, 5.0);
        waterSpecAdd += vec3(0.98, 0.99, 1.0) * (ceramicBase + ceramicCoat * coatFresnel);
        extraSmooth = max(extraSmooth, 0.86);
        finalF0 = max(finalF0, 0.04);
    }

    // UE base Roughness, Clear Coat, Anisotropy and Specular are independent inputs.
    // These lobes are evaluated for wet and dry fragments; the clear-coat lobe has its own roughness.
    float ueCoat = clamp(lfxSurf_Ue5Surface.y, 0.0, 1.0);
    float ueAnisotropy = clamp(lfxSurf_Ue5Surface.z, -1.0, 1.0);
    if (ueCoat > 0.001) {
        float coatRoughness = lfxSurf_Ue5Coat.x >= 0.0
                ? clamp(lfxSurf_Ue5Coat.x, 0.03, 1.0) : 0.10;
        float coatFresnel = 0.04 + 0.96 * pow(1.0 - VdotH, 5.0);
        float coatLobe = clamp(lfxSurf_ggx(NdotH, coatRoughness) * 0.012, 0.0, 0.20);
        waterSpecAdd += vec3(0.94, 0.97, 1.0) * coatLobe * coatFresnel * ueCoat;
    }
    if (abs(ueAnisotropy) > 0.001) {
        float roughT = mix(0.34, 0.13, abs(ueAnisotropy));
        float roughB = mix(0.34, 0.72, abs(ueAnisotropy));
        if (ueAnisotropy < 0.0) { float swapRough = roughT; roughT = roughB; roughB = swapRough; }
        float anisoLobe = clamp(lfxSurf_dGgxAniso(roughT, roughB, NdotH,
                dot(halfViewKey, anisoT), dot(halfViewKey, anisoB)) * 0.012, 0.0, 0.16);
        waterSpecAdd += vec3(1.0) * anisoLobe * max(baseF0, 0.04) * abs(ueAnisotropy);
    }
    if (lfxSurf_Ue5Surface.x >= 0.0) extraSmooth = 1.0 - lfxSurf_Ue5Surface.x;
    if (lfxSurf_Ue5Surface.w >= 0.0) finalF0 = baseF0;

    vec3 combinedBaseN = lfxSurf_rnm(baseN, microDetailN);

    // Early-out clean dry UE 5.9 + Endfield multi-material pass when locally completely dry
    if (wetness <= 0.002 && dropletActivity <= 0.002 && sheenBoost <= 0.002 && frostLevel <= 0.002) {
        result.albedoMul = albedoMul;
        result.albedoAdd = albedoAdd;
        result.waterSpecAdd = waterSpecAdd;
        result.normalXY = combinedBaseN.xy * 0.5 + 0.5;
        result.normalHeight = baseHeight;
        result.normalAO = baseAO;
        float outputF0 = hasSpec && lfxSurf_Ue5Surface.w < 0.0 ? baseF0 : finalF0;
        result.specOut = vec4(clamp(extraSmooth, 0.0, 1.0), outputF0, baseSpecB, baseEmission);
        result.applied = true;
        return result;
    }

    // 5. Authentic Lagarde Porous Soaking, Capillary Wet-Front Rim & Organic Wading/Rain Spread
    // Preserve the filtered strand field used by hair shading. Only liquid
    // advection needs the discrete face frame at chart boundaries.
    if (hasFlow) {
        vec4 flowChart = lfxRainChart(lfxSurf_FlowTex, uv);
        vec2 direction = flowChart.rg * 2.0 - 1.0;
        gravityDir = dot(direction, direction) > 1e-4 ? normalize(direction) : vec2(0.0, 1.0);
        tangentDir = vec2(gravityDir.y, -gravityDir.x);
        upwardExposure = flowChart.b;
    }
    float wickStrength = clamp(zones.r * (isCottonKnit ? 1.25 : 1.0), 0.0, 1.0);
    vec2 flowUv;
    float fwDrop;
    if (projectWater) {
        flowUv = primaryChart;
        fwDrop = projectedFw;
        if (lfxSurf_ModeParams.y > 0.5) {
            float grid = max(16.0, lfxSurf_ModeParams.z);
            flowUv = (floor(flowUv * grid) + 0.5) / grid;
            crossUv = (floor(crossUv * grid) + 0.5) / grid;
            fwDrop = 0.0018;
            crossFw = fwDrop;
        }
    } else {
        vec2 evalUv = uv;
        fwDrop = fwUv;
        if (lfxSurf_ModeParams.y > 0.5) {
            float grid = max(16.0, lfxSurf_ModeParams.z);
            evalUv = (floor(uv * grid) + 0.5) / grid;
            fwDrop = 0.0018;
        }
        float atlasScale = lfxSurf_AtlasParams.x > 0.0 ? lfxSurf_AtlasParams.x : 1.0;
        flowUv = vec2(dot(evalUv, tangentDir), dot(evalUv, gravityDir)) * atlasScale;
        fwDrop *= atlasScale;
        crossUv = flowUv;
        crossFw = fwDrop;
    }

    float dropMaskZone = zones.g * min(1.0, sqrt(max(lfxSurf_DropParams0.y, 0.0)));
    float localDropActivity = dropMaskZone > 0.001 ? dropletActivity : 0.0;
    float runoffTime = timeSec * lfxSurf_DropParams0.z;
    float runoffSlope = clamp(1.18 - abs(upwardExposure * 2.0 - 1.0), 0.18, 1.0);

    // Follow the same animated chart and scale as the beads. The local contact
    // mask has already been applied, so dry faces cannot start a new wet patch.
    float poreDetail = lfxSurf_valueNoise(flowUv * vec2(185.0, 119.0) + seed);
    vec3 panel = lfxRainPanel(flowUv, fwDrop, seed, wetness, upwardExposure, stainNoise,
            poreDetail, lfxSurf_DropParams1.z, lfxSurf_DropParams1.x * runoffSlope * dropMaskZone,
            max(submersion, wadingSoakMask));
    float stainMask = panel.x;
    float effectiveWet = wetness * max(wadingSoakMask, mix(0.19, 1.0, stainMask));
    float capillaryFront = clamp(4.0 * stainMask * (1.0 - stainMask) * wetness * (0.20 + 0.49 * poreDetail)
            + wadingTideFront * smoothstep(0.0, 0.22, rawWetness) * 0.85, 0.0, 1.0);
    vec2 absorption = lfxRainAbsorption(matId, hasZones, basePorosity, isMetal, zones.r);
    float absorb = clamp((effectiveWet + capillaryFront * 0.28) * absorption.x, 0.0, 1.0);
    float darkenMul = 1.0 - clamp(lfxSurf_WetParams.x * 1.12, 0.0, 0.62) * absorb;
    albedoMul *= darkenMul;
    albedoAdd *= darkenMul;
    if (isHair) albedoMul *= (1.0 - result.hairWetTint);

    // 6. Surface drops and rivulets
    LfxSurfWater water = lfxSurf_emptyWater();
    LfxSurfWater other = lfxSurf_emptyWater();
    if (max(localDropActivity, wetness) > 0.008 && dropMaskZone > 0.001 && beadScale > 0.01) {
        lfxSurf_runoffLayer(water, flowUv, lfxSurf_DropParams0.x, runoffTime, seed, localDropActivity,
                            rainExposure, wetness, beadScale, lfxSurf_DropParams1.x, contactSteepness, fwDrop, runoffSlope);
        lfxSurf_runoffLayer(other, crossUv + vec2(0.37, 0.19), lfxSurf_DropParams0.x * 1.48, runoffTime * 0.76,
                            seed + 13.7, localDropActivity * 0.88, rainExposure, wetness, beadScale * 0.84,
                            lfxSurf_DropParams1.x * 0.68, contactSteepness, crossFw, runoffSlope);
    }
    if (localDropActivity > 0.008 && beadScale > 0.01) {
        lfxSurf_clusteredBeads(water, flowUv + vec2(0.17, 0.53), lfxSurf_DropParams0.x * 1.82,
                              seed + 29.3, localDropActivity * 0.61,
                              beadScale, contactSteepness, fwDrop);
        lfxSurf_clusteredBeads(other, crossUv + vec2(0.59, 0.11), lfxSurf_DropParams0.x * 2.80,
                              seed + 53.9, localDropActivity * 0.54,
                              beadScale * 0.86, contactSteepness * 0.94, crossFw);
        lfxSurf_pinpointDew(water, flowUv + vec2(0.61, 0.29), lfxSurf_DropParams0.w, seed + 47.1, localDropActivity * (0.76 + 0.24 * rainExposure), beadScale, contactSteepness, fwDrop);
    }

    if (projectWater && movingWeight > 0.001 && dropMaskZone > 0.001 && beadScale > 0.01) {
        vec2 delta = vec2(dot(movingDelta, chartU), dot(movingDelta, chartV));
        lfxSurf_addLensDrop(water, delta, (0.004 + 0.006 * movingWeight) * beadScale,
                movingWeight * (1.0 - submersion), 0.12, 1.23, seed, contactSteepness,
                fwDrop / max(uvPerMeter, 0.001));
    }
    mat2 primarySlope = mat2(tangentDir, gravityDir);
    mat2 secondarySlope = primarySlope;
    if (projectWater) {
        vec3 t = toBody * (lfxSurf_ViewToWorld * viewT);
        vec3 b = toBody * (lfxSurf_ViewToWorld * viewB);
        primarySlope = mat2(vec2(dot(chartU, t), dot(chartU, b)), vec2(dot(chartV, t), dot(chartV, b)));
        secondarySlope = mat2(vec2(dot(crossU, t), dot(crossU, b)), vec2(dot(crossV, t), dot(crossV, b)));
    }
    float lensBlend = lfxRainCapBlend(water.domeHeight, other.domeHeight, water.beadMask, other.beadMask);
    vec2 uvBeadSlope = mix(primarySlope * water.flowSlope, secondarySlope * other.flowSlope, lensBlend);
    vec2 uvTrailSlope = other.trailMask > water.trailMask ? secondarySlope * other.trailSlope : primarySlope * water.trailSlope;
    water.beadMask = max(water.beadMask, other.beadMask);
    water.trailMask = max(water.trailMask, other.trailMask);
    water.trailGlint = max(water.trailGlint, other.trailGlint);
    water.contactShadow = max(water.contactShadow, other.contactShadow);
    water.causticGlow = max(water.causticGlow, other.causticGlow);
    water.specGlint = max(water.specGlint, other.specGlint);
    water.domeHeight = max(water.domeHeight, other.domeHeight);
    float beadMask = clamp(water.beadMask * dropMaskZone, 0.0, 1.0);
    float trailMask = clamp(water.trailMask * dropMaskZone, 0.0, 1.0);
    float specGlint = clamp(water.specGlint * dropMaskZone, 0.0, 1.85);

    // Keep the entity texture lookup inside a fraction of a texel at UV boundaries.
    float texelClamp = 0.34 / max(lfxSurf_ModeParams.z, 32.0);
    result.refractUvOffset = lfxSurf_waterRefraction(uvBeadSlope, uvTrailSlope, beadMask, trailMask) * texelClamp;

    float lensPower = clamp(lfxSurf_DropParams1.y * 3.15, 0.44, 1.00) * mix(0.50, 1.0, contactSteepness);
    LfxSurfWaterColor liquidColor = lfxSurf_waterColor(water, dropMaskZone, lensPower, isMetal, NdotHSky);
    albedoMul *= liquidColor.transmission * liquidColor.caustic;
    albedoAdd *= liquidColor.transmission;
    float dampTrace = clamp(max(water.dampTrace, other.dampTrace) * dropMaskZone * (1.0 - submersion), 0.0, 1.0);
    float traceTint = lfxRainTransmission(trailMask, dampTrace, absorption.y, beadMask);
    albedoMul *= traceTint;
    albedoAdd *= traceTint;
    waterSpecAdd += liquidColor.sparkle * (isStockings || isNylonRipstop || isCottonKnit ? 2.15 : 1.0);

    float filmBreakup = panel.y;
    float filmLoad = lfxRainFilm(effectiveWet, max(rainExposure, submersion), filmBreakup, wickStrength);
    float waterFilm = clamp((filmLoad * mix(0.36, 0.92, filmBreakup) + wadingSoakMask * rawWetness * 0.30
            + dampTrace * mix(0.40, 0.15, wickStrength) + sheenBoost * 0.65) * zones.b, 0.0, 1.0);
    albedoAdd += vec3(0.068, 0.082, 0.102) * fresnel * waterFilm * (isStockings ? 0.10 : 1.0) * (1.0 - isMetal * 0.75) * (isFaceOrEye ? 0.0 : 1.0);

    // A broad sky reflection remains visible between individual pin highlights.
    // Use the shaded normal so that the lobe moves with the garment and eye.
    // Keep the author's colour below the film, especially on thin woven layers.
    if (waterFilm > 0.001 && !isFaceOrEye && !isBareSkin) {
        // Reflect the broad sky aperture across the weave. A closed-form
        // lobe keeps the reflected area on distant facets even when glitter
        // and both sides of a narrow rivulet merge into a single pixel.
        float transverse = dot(halfViewSky, grainT);
        float bend = (filmBreakup - 0.5) * 0.20;
        float sigma = mix(0.52, 0.27, filmBreakup);
        float offset = (transverse + bend) / sigma;
        float band = exp2(-1.65 * offset * offset);
        float sky = mix(0.10, 1.0, band) * (0.32 + 0.68 * NdotHSky * NdotHSky);
        float key = pow(NdotH, 24.0) * NdotL;
        float reflection = sky * (0.29 + 0.95 * filmBreakup) + 0.73 * key
                + panel.z * (0.35 + 0.65 * NdotHSky);
        float filmGain = isStockings ? 4.35 : (isCottonKnit || isNylonRipstop ? 2.04 :
                (isPvcVinyl || isMetalZone ? 0.32 : 0.65));
        vec3 tint = mix(vec3(1.0), sqrt(origLin / max(origLuma, 0.012)), isStockings ? 0.38 : 0.12);
        // The dome replaces the sharp reflection, but retains a broad image
        // of the sky. Removing all reflected light made distant beads black.
        float film = reflection * filmGain * min(0.12, lfxSurf_WetParams.w)
                * waterFilm * (1.0 - submersion);
        float lens = clamp(0.67 + 0.64 * water.causticGlow - 0.24 * water.contactShadow, 0.36, 1.30);
        vec3 reflected = mix(tint, vec3(0.80, 0.92, 1.0), isStockings ? 0.38 : 0.18);
        waterSpecAdd += reflected * (film / (1.0 + 0.72 * film)) * mix(1.0, lens, beadMask);
    }

    // 8. 4K-Sharp 3D Convex Dome Normal (_n, aligned with MC/Iris LabPBR 1.3 +u right, +v down TBN)
    vec3 dampedBaseN = normalize(mix(combinedBaseN, vec3(0.0, 0.0, 1.0), waterFilm * 0.10 * (1.0 - isMetal) * (isStockings || isPvcVinyl ? 0.15 : 1.0)));
    vec3 beadN = lfxSurf_waterDomeNormal(uvBeadSlope, clamp(lfxSurf_DropParams0.y * lfxSurf_DropParams1.w * 0.66, 0.70, 0.98));

    vec3 trailN = normalize(vec3(uvTrailSlope * clamp(lfxSurf_DropParams0.y * 0.56, 0.46, 0.82), 1.0));

    vec3 normalWithTrail = (trailMask > 0.005) ? lfxSurf_rnm(dampedBaseN, trailN) : dampedBaseN;
    if (trailMask > 0.005) {
        vec3 ridge = normalize(viewT * normalWithTrail.x + viewB * normalWithTrail.y + geoN * normalWithTrail.z);
        waterSpecAdd += lfxSurf_waterRidge(ridge, viewDir, halfViewKey, halfViewSky,
                water.trailGlint * lensPower * dropMaskZone * (1.0 - beadMask));
    }
    vec3 finalN = normalWithTrail;
    if (beadMask > 0.005) {
        // A drop bends the normal of the garment it sits on. The highlight follows the
        // actual sun, sky and camera through a shared reflection frame.
        vec3 dome = lfxSurf_rnm(dampedBaseN, beadN);
        finalN = normalize(mix(normalWithTrail, dome, beadMask));
        vec3 worldDome = normalize(viewT * dome.x + viewB * dome.y + geoN * dome.z);
        waterSpecAdd += lfxSurf_waterDomeGlint(worldDome, halfViewKey, halfViewSky, specGlint * lensPower);
    }
    // A parallax ray crosses the substrate before the transparent coat is shaded.
    // Keep height-only probes independent of procedural wet shading. The final shaded
    // sample still carries the full lens, ridge and refraction, including displaced UVs.
    float finalHeight = realAlbedo || (flags & 256) != 0
            ? clamp(baseHeight + water.domeHeight * dropMaskZone * 0.34 + trailMask * 0.06, 0.0, 1.0)
            : baseHeight;

    // 9. LabPBR 1.3 Specular (_s): preserve base satin roughness contrast so mirror-gloss beads & trails POP!
    float filmCap = isMetal > 0.5 ? min(lfxSurf_WetParams.z, 0.78)
            : (isStockings ? min(lfxSurf_WetParams.z, 0.56) : (isPvcVinyl ? min(lfxSurf_WetParams.z, wetCoatSmoothness) : lfxSurf_WetParams.z));
    float filmSmoothTarget = max(extraSmooth, min(filmCap, wetResponse.z));
    float wetSmoothness = mix(extraSmooth, filmSmoothTarget, waterFilm * (isMetal > 0.5 ? 0.48 : (isStockings ? 0.55 : 0.78)));
    float dropGloss = max(beadMask, trailMask * 0.92);
    wetSmoothness = mix(wetSmoothness, max(wetSmoothness, 0.996), dropGloss);

    if (isMetal < 0.5) {
        float filmF0 = max(finalF0, lfxSurf_WetParams.w);
        float beadF0 = max(filmF0, min(0.16, lfxSurf_WetParams.w * 1.65));
        finalF0 = mix(finalF0, filmF0, waterFilm * 0.78);
        finalF0 = mix(finalF0, beadF0, dropGloss);
        finalF0 = min(finalF0, LFXS_METAL_THRESHOLD - (1.0 / 255.0));
    }

    // 10. Optional extensible frost crystal layer (active only when frostLevel > 0)
    if (frostLevel > 0.002) {
        float frostNoise = lfxSurf_fbm2(uv * 28.0 + vec2(seed * 11.3, 4.1));
        float frostMask = smoothstep(1.0 - frostLevel * 1.15, 1.05 - frostLevel * 0.4, frostNoise);
        albedoAdd += vec3(0.42, 0.52, 0.62) * frostMask * 0.55;
        wetSmoothness = mix(wetSmoothness, 0.86, frostMask * 0.65);
        vec2 crystalSlope = vec2(lfxSurf_fbm2(uv * 56.0) - 0.5, lfxSurf_fbm2(uv * 56.0 + vec2(9.2, 3.7)) - 0.5) * 0.55 * frostMask;
        finalN = lfxSurf_rnm(finalN, normalize(vec3(crystalSlope, 1.0)));
    }

    result.albedoMul = albedoMul;
    result.albedoAdd = albedoAdd;
    result.waterSpecAdd = waterSpecAdd;
    result.normalXY = finalN.xy * 0.5 + 0.5;
    result.normalHeight = finalHeight;
    result.normalAO = baseAO;
    float outputF0 = hasSpec && lfxSurf_Ue5Surface.w < 0.0 ? baseF0 : finalF0;
    result.specOut = vec4(clamp(wetSmoothness, 0.0, 1.0), outputF0, baseSpecB, baseEmission);
    result.applied = true;
    return result;
}

void lfxSurf_cacheAlbedo(vec2 sourceUv, vec4 albedo) {
    vec2 uv = lfxSurf_localUv(sourceUv);
    if (lfxSurf_cachedAt(uv)) return;
    lfxSurf_cache = lfxSurf_evaluate(uv, albedo, LFXS_NEUTRAL_SPEC, true);
    lfxSurf_cacheUv = uv;
    lfxSurf_cacheValid = true;
}

vec2 lfxSurf_refractedUv(sampler2D albedo, vec2 uv) {
    if (lfxSurf_SpriteRect.z <= 0.0) return uv + lfxSurf_cache.refractUvOffset;
    vec2 extent = lfxSurf_SpriteRect.zw;
    vec2 margin = min(0.5 / vec2(textureSize(albedo, 0)), extent * 0.5);
    return clamp(uv + lfxSurf_cache.refractUvOffset * extent,
            lfxSurf_SpriteRect.xy + margin, lfxSurf_SpriteRect.xy + extent - margin);
}

vec4 lfxSurf_applyAlbedo(vec4 orig) {
    if (!lfxSurf_cache.applied) return orig;
    vec3 lin = pow(max(orig.rgb, vec3(0.0001)), vec3(2.2));
    float luma = dot(lin, vec3(0.2126, 0.7152, 0.0722));
    float darkFactor = clamp(1.0 - lfxSurf_cache.albedoMul.g, 0.0, 1.0);
    lin = mix(vec3(luma), lin, 1.0 + lfxSurf_WetParams.y * darkFactor + lfxSurf_cache.hairWetTint);
    float highlightRoom = mix(1.0, 0.62, smoothstep(0.62, 0.95, luma));
    // Material sheen respects highlightRoom to prevent white blowout; crystal water specular stays crisp!
    lin = max(lin * lfxSurf_cache.albedoMul
            + lfxSurf_cache.albedoAdd * highlightRoom
            + lfxSurf_cache.waterSpecAdd * mix(1.0, 0.85, smoothstep(0.75, 0.98, luma)), vec3(0.0));
    return vec4(pow(lin, vec3(1.0 / 2.2)), orig.a);
}

vec4 lfxSurf_normalOutput(LfxSurfResult result, vec4 orig) {
    if (!result.applied) return orig;
    return vec4(result.normalXY, result.normalAO, result.normalHeight);
}

vec4 lfxSurf_applyNormal(vec4 orig, vec2 sourceUv) {
    if (lfxSurf_Active == 0) return orig;
    vec2 uv = lfxSurf_localUv(sourceUv);
    if (lfxSurf_cachedAt(uv)) return lfxSurf_normalOutput(lfxSurf_cache, orig);
    return lfxSurf_normalOutput(lfxSurf_evaluate(uv, vec4(1.0), LFXS_NEUTRAL_SPEC, false), orig);
}

// The source pass selects these variants only for scalar height reads. Keep the
// pack's own sampler, gradients and UV transform intact for an inactive binding.
vec4 lfxSurf_heightProbe(vec4 orig, vec2 sourceUv) {
    if (lfxSurf_Active == 0) return orig;
    int flags = int(lfxSurf_ModeParams.w + 0.5);
    if ((flags & 256) != 0) return lfxSurf_applyNormal(orig, sourceUv);
    if ((flags & 32) != 0 && lfxSurf_noWetOverlay()) return orig;
    float height = (flags & 4) != 0
            ? lfxSurf_substrateHeight(texture(lfxSurf_NormalTex, lfxSurf_localUv(sourceUv)).a) : 1.0;
    return vec4(orig.rgb, height);
}

vec4 lfxSurf_texH(sampler2D s, vec2 uv) { return lfxSurf_heightProbe(texture(s, uv), uv); }
vec4 lfxSurf_texH(sampler2D s, vec2 uv, float bias) { return lfxSurf_heightProbe(texture(s, uv, bias), uv); }
vec4 lfxSurf_texLodH(sampler2D s, vec2 uv, float lod) { return lfxSurf_heightProbe(textureLod(s, uv, lod), uv); }
vec4 lfxSurf_texGradH(sampler2D s, vec2 uv, vec2 dx, vec2 dy) {
    return lfxSurf_heightProbe(textureGrad(s, uv, dx, dy), uv);
}

vec4 lfxSurf_applySpecular(vec4 orig, vec2 sourceUv) {
    if (lfxSurf_Active == 0) return orig;
    vec2 uv = lfxSurf_localUv(sourceUv);
    if (lfxSurf_cachedAt(uv)) return lfxSurf_cache.applied ? lfxSurf_cache.specOut : orig;
    return lfxSurf_evaluate(uv, vec4(1.0), orig, false).specOut;
}

vec3 lfxSurf_refractedColor(vec4 original, vec4 shifted) {
    // A shifted sample can land on a differently covered texel of an overlapping UV layer.
    if (abs(original.a - shifted.a) > 0.5 / 255.0) return original.rgb;
    return mix(original.rgb, shifted.rgb, 0.72);
}

vec4 lfxSurf_texA(sampler2D s, vec2 uv) {
    vec4 orig = texture(s, uv);
    if (lfxSurf_Active == 0 || orig.a < 0.01) return orig;
    lfxSurf_cacheAlbedo(uv, orig);
    if (dot(lfxSurf_cache.refractUvOffset, lfxSurf_cache.refractUvOffset) > 1e-11) {
        vec4 refr = texture(s, lfxSurf_refractedUv(s, uv));
        orig.rgb = lfxSurf_refractedColor(orig, refr);
    }
    return lfxSurf_applyAlbedo(orig);
}

vec4 lfxSurf_texLodA(sampler2D s, vec2 uv, float lod) {
    vec4 orig = textureLod(s, uv, lod);
    if (lfxSurf_Active == 0 || orig.a < 0.01) return orig;
    lfxSurf_cacheAlbedo(uv, orig);
    if (dot(lfxSurf_cache.refractUvOffset, lfxSurf_cache.refractUvOffset) > 1e-11) {
        vec4 refr = textureLod(s, lfxSurf_refractedUv(s, uv), lod);
        orig.rgb = lfxSurf_refractedColor(orig, refr);
    }
    return lfxSurf_applyAlbedo(orig);
}

vec4 lfxSurf_texGradA(sampler2D s, vec2 uv, vec2 dx, vec2 dy) {
    vec4 orig = textureGrad(s, uv, dx, dy);
    if (lfxSurf_Active == 0 || orig.a < 0.01) return orig;
    lfxSurf_cacheAlbedo(uv, orig);
    if (dot(lfxSurf_cache.refractUvOffset, lfxSurf_cache.refractUvOffset) > 1e-11) {
        vec4 refr = textureGrad(s, lfxSurf_refractedUv(s, uv), dx, dy);
        orig.rgb = lfxSurf_refractedColor(orig, refr);
    }
    return lfxSurf_applyAlbedo(orig);
}

vec4 lfxSurf_texN(sampler2D s, vec2 uv) { return lfxSurf_applyNormal(texture(s, uv), uv); }
vec4 lfxSurf_texLodN(sampler2D s, vec2 uv, float lod) { return lfxSurf_applyNormal(textureLod(s, uv, lod), uv); }
vec4 lfxSurf_texGradN(sampler2D s, vec2 uv, vec2 dx, vec2 dy) { return lfxSurf_applyNormal(textureGrad(s, uv, dx, dy), uv); }

vec4 lfxSurf_texS(sampler2D s, vec2 uv) { return lfxSurf_applySpecular(texture(s, uv), uv); }
vec4 lfxSurf_texLodS(sampler2D s, vec2 uv, float lod) { return lfxSurf_applySpecular(textureLod(s, uv, lod), uv); }
vec4 lfxSurf_texGradS(sampler2D s, vec2 uv, vec2 dx, vec2 dy) { return lfxSurf_applySpecular(textureGrad(s, uv, dx, dy), uv); }

// Photon Shaderpack uses a fragment LOD bias for entity material samples. Keep that contract when the
// matching sampler is augmented, including the albedo refraction lookup.
vec4 lfxSurf_texA(sampler2D s, vec2 uv, float bias) {
    vec4 orig = texture(s, uv, bias);
    if (lfxSurf_Active == 0 || orig.a < 0.01) return orig;
    lfxSurf_cacheAlbedo(uv, orig);
    if (dot(lfxSurf_cache.refractUvOffset, lfxSurf_cache.refractUvOffset) > 1e-11) {
        vec4 refr = texture(s, lfxSurf_refractedUv(s, uv), bias);
        orig.rgb = lfxSurf_refractedColor(orig, refr);
    }
    return lfxSurf_applyAlbedo(orig);
}

vec4 lfxSurf_texN(sampler2D s, vec2 uv, float bias) {
    return lfxSurf_applyNormal(texture(s, uv, bias), uv);
}

vec4 lfxSurf_texS(sampler2D s, vec2 uv, float bias) {
    return lfxSurf_applySpecular(texture(s, uv, bias), uv);
}
