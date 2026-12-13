#ifndef LFX_RAIN_WATER_LENS_GLSL
#define LFX_RAIN_WATER_LENS_GLSL

// Liquid optics shared by entity material shading and the world rain pass.
struct LfxSurfWater {
    vec2 flowSlope;
    float beadMask;
    float domeHeight;
    float contactShadow;
    float causticGlow;
    float specGlint;
    float trailMask;
    float trailGlint;
    float dampTrace;
    vec2 trailSlope;
};

LfxSurfWater lfxSurf_emptyWater() {
    LfxSurfWater w;
    w.flowSlope = vec2(0.0);
    w.beadMask = 0.0;
    w.domeHeight = 0.0;
    w.contactShadow = 0.0;
    w.causticGlow = 0.0;
    w.specGlint = 0.0;
    w.trailMask = 0.0;
    w.trailGlint = 0.0;
    w.dampTrace = 0.0;
    w.trailSlope = vec2(0.0);
    return w;
}

// Screen-pixel-accurate fwidth-antialiased crystal-clear 3D jewel raindrop.
// Glass-clear interior belly, razor-thin dark lower meniscus, focused caustic crescent,
// and brilliant dual sky-dome catchlights that sparkle cleanly in both sun and shade.
void lfxSurf_addLensDrop(
        inout LfxSurfWater acc,
        vec2 delta,
        float radius,
        float presence,
        float teardropStretch,
        float glintScale,
        float shapeSeed,
        float contactSteepness,
        float aaWidth) {
    if (presence <= 0.002 || radius <= 0.00025) return;

    vec2 shaped = delta;
    if (teardropStretch > 0.01) {
        float yStretch = (shaped.y < 0.0) ? mix(1.0, 0.50, teardropStretch) : mix(1.0, 0.96, teardropStretch);
        shaped.y *= yStretch;
        float upperPinch = (1.0 - smoothstep(-radius * 1.25, 0.0, delta.y)) * teardropStretch;
        shaped.x *= (1.0 + upperPinch * 0.40);
    }

    if (dot(shaped, shaped) > 1.85 * radius * radius) return;
    vec2 u = shaped / radius;
    float r2 = dot(u, u);
    float rRaw = sqrt(max(r2, 1e-8));

    // Zero-trig Chebyshev algebraic contour warp (replaces slow atan + 3x sin/cos with pure FMA!)
    vec2 dir = u / rRaw;
    float c2 = dir.x * dir.x - dir.y * dir.y;
    float s2 = 2.0 * dir.x * dir.y;
    float c3 = dir.x * c2 - dir.y * s2;
    float s3 = dir.y * c2 + dir.x * s2;
    float s4 = 2.0 * s2 * c2;
    // Fast per-drop organic rotation phase from shapeSeed (zero per-pixel atan!)
    float pA = fract(shapeSeed * 0.713) * 2.0 - 1.0;
    float pB = fract(shapeSeed * 1.379) * 2.0 - 1.0;
    float warp = 1.0
            + 0.11 * (s2 * pA + c2 * pB)
            + 0.065 * (c3 * pB - s3 * pA)
            + 0.032 * s4;
    float invWarp = 1.0 / max(warp, 0.72);
    float r = rRaw * invWarp;
    float aa = clamp(aaWidth / max(radius, 0.00065), 0.012, 0.36);

    // Tight crisp contact shadow directly beneath the lower rim
    vec2 shU = (shaped - vec2(0.03, 0.13) * radius) / radius;
    float shR = length(shU) * invWarp;

    // Coverage, including the shadow, falls with projected area below a pixel.
    presence *= smoothstep(0.16, 0.80, radius / max(aaWidth, 0.00001));
    float inside = (1.0 - smoothstep(1.0 - aa, 1.0 + aa * 0.30, r)) * presence;
    float outerShadow = (1.0 - smoothstep(0.76 - aa, 1.10 + aa, shR)) * (1.0 - inside * 0.98) * presence;
    acc.contactShadow = max(acc.contactShadow, outerShadow * mix(0.15, 0.37, contactSteepness)
                            * (1.0 - acc.beadMask));

    if (inside <= 0.001) return;

    // High-curvature crystal water-dome normal so Iris RT sky/environment reflections pop inside every bead
    vec2 uWarped = u * invWarp;
    vec2 domeFlowXY = clamp(uWarped, -0.96, 0.96) * mix(0.48, 0.95, contactSteepness);
    float heightCap = sqrt(max(0.0, 1.0 - min(r * r, 1.0)));


    // 1. Hair-thin dark refractive meniscus rim ONLY along the outer edge (belly stays 100% crystal clear!)
    float perimeterRim = smoothstep(0.79 - aa, 0.98, r) * inside;
    float lowerRimWeight = mix(0.32, 1.0, smoothstep(-0.20, 0.68, u.y));
    float interior = heightCap * inside;
    acc.contactShadow = max(acc.contactShadow * (1.0 - interior),
            perimeterRim * lowerRimWeight * mix(0.22, 0.49, contactSteepness) * (1.0 - acc.domeHeight));

    // 2. Focused lower internal sky-caustic crescent (concentrated light refracted through the water lens)
    vec2 causticOff = uWarped - vec2(0.055 + 0.105 * pB, 0.44 + 0.068 * pA);
    float causticBell = exp(-dot(causticOff, causticOff) * 8.8) * (1.0 - smoothstep(0.76, 0.95, r));
    acc.causticGlow = max(acc.causticGlow, causticBell * inside * 1.08);

    float weight = lfxRainCapBlend(acc.domeHeight, interior, acc.beadMask, inside);
    // Integrate narrow highlights across the pixel as a dome recedes.
    float resolved = smoothstep(0.38, 2.05, radius / max(aaWidth, 0.00001));
    acc.specGlint = mix(acc.specGlint, inside * glintScale * resolved, weight);
    acc.flowSlope = mix(acc.flowSlope, domeFlowXY, weight);
    acc.beadMask = max(acc.beadMask, inside);
    acc.domeHeight = max(acc.domeHeight, interior);
}

// Tier 1: Slender capillary sliding teardrops with glistening transparent meandering rivulet trails
void lfxSurf_runoffLayer(inout LfxSurfWater acc, vec2 uv, float density, float seconds, float seed,
                         float retained, float feed, float moisture, float beadScale, float streakWeight,
                         float contactSteepness, float pixelWidth, float slope) {
    if (pixelWidth * density >= 0.34 || max(retained, moisture) <= 0.025) return;
    LfxRainTrack track = lfxRainCatchment(uv, density, seconds, seed, retained, feed, moisture, beadScale,
                                        streakWeight, pixelWidth, slope);
    float aa = clamp(pixelWidth * density * 0.70, 0.003, 0.22);
    lfxSurf_addLensDrop(acc, track.sourceA, track.radius.x, track.presence, 0.06, 0.98,
                       track.seed, contactSteepness, aa);
    lfxSurf_addLensDrop(acc, track.sourceB, track.radius.y, track.presence, 0.09, 0.98,
                       track.seed + 0.23, contactSteepness, aa);
    lfxSurf_addLensDrop(acc, track.head, track.radius.z, track.presence, track.slide, 1.12,
                       track.capSeeds.x + 0.41, contactSteepness, aa);
    if (track.settledRadius > 0.00025) {
        lfxSurf_addLensDrop(acc, track.settled, track.settledRadius, track.presence, 0.0, 1.12,
                           track.capSeeds.y + 0.41, contactSteepness, aa);
    }
    acc.trailMask = track.trail;
    acc.trailSlope = track.trailSlope;
    acc.trailGlint = track.trailGlint;
    acc.dampTrace = track.dampTrace;
}

struct LfxSurfWaterColor {
    float transmission;
    float caustic;
    vec3 sparkle;
};

LfxSurfWaterColor lfxSurf_waterColor(LfxSurfWater water, float zone, float power, float metal, float skyHalf) {
    float shadow = clamp(water.contactShadow * zone, 0.0, 1.0);
    float caustic = clamp(water.causticGlow * zone, 0.0, 1.0);
    vec3 sparkle = vec3(0.042, 0.056, 0.072) * caustic * power * (1.0 - metal * 0.30);
    return LfxSurfWaterColor(1.0 - clamp(shadow * 0.57 * power, 0.0, 0.55),
                             1.0 + caustic * 0.34 * power, sparkle);
}

// The ridge reflects a narrow strip of sky. Do not bake this into
// the diffuse colour or apply it to the surrounding absorbed moisture.
vec3 lfxSurf_waterRidge(vec3 n, vec3 view, vec3 key, vec3 sky, float weight) {
    float grazing = 1.0 - clamp(dot(n, view), 0.0, 1.0);
    float fresnel = 0.0204 + 0.9796 * pow(grazing, 5.0);
    float direct = pow(clamp(dot(n, key), 0.0, 1.0), 78.0);
    float broad = pow(clamp(dot(n, sky), 0.0, 1.0), 16.0);
    // A bank facing open sky picks up a broad reflection. The opposite
    // bank transmits the substrate even when viewed squarely from the front.
    float openSky = smoothstep(-0.24, 0.43, dot(reflect(-view, n), sky - view));
    return vec3(0.86, 0.93, 1.0) * weight *
            (0.46 * direct + 0.25 * broad + (0.065 + 0.65 * fresnel) * openSky);
}

vec2 lfxSurf_waterRefraction(vec2 beadSlope, vec2 trailSlope, float bead, float trail) {
    vec2 offset = -(beadSlope * bead + trailSlope * (0.78 + 0.29 * trail) * (1.0 - bead));
    return offset / max(length(offset), 1.0);
}

vec3 lfxSurf_waterDomeNormal(vec2 slope, float strength) {
    vec2 xy = slope * strength;
    float len = length(xy);
    if (len > 0.95) xy *= 0.95 / len;
    return vec3(xy, sqrt(max(0.05, 1.0 - dot(xy, xy))));
}

vec3 lfxSurf_waterDomeGlint(vec3 dome, vec3 halfKey, vec3 halfSky, float weight) {
    float pin = pow(max(dot(dome, halfKey), 0.0), 128.0);
    float sky = pow(max(dot(dome, halfSky), 0.0), 46.0);
    return vec3(0.83, 0.92, 1.0) * (0.48 * pin + 0.16 * sky) * weight;
}

#endif
