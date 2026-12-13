#ifndef LFX_RAIN_RUNOFF_GLSL
#define LFX_RAIN_RUNOFF_GLSL

// A face chart stores a direction, not a colour. Bilinear sampling between
// unrelated islands rotates the *whole* chart inside the last half texel.
// The coordinates themselves stay continuous within each face.
vec4 lfxRainChart(sampler2D flowMap, vec2 uv) {
    ivec2 size = max(textureSize(flowMap, 0), ivec2(1));
    ivec2 cell = clamp(ivec2(floor(uv * vec2(size))), ivec2(0), size - ivec2(1));
    return texelFetch(flowMap, cell, 0);
}

// Zones A stores a discrete material ID. Keep both the live and baked paths in step.
// x = size, y = contact slope, z = upper film smoothness (authored gloss is preserved).
vec3 lfxRainResponse(float id, bool zoned) {
    if (!zoned || id >= 239.5) return vec3(0.88, 0.74, 1.00);
    if (id < 24.5)  return vec3(0.00, 0.00, 0.00);
    if (id < 49.5)  return vec3(0.42, 0.54, 0.63);
    if (id < 74.5)  return vec3(0.32, 0.50, 0.90);
    if (id < 99.5)  return vec3(0.45, 0.35, 0.35);
    if (id < 124.5) return vec3(0.81, 0.76, 0.79);
    if (id < 149.5) return vec3(0.62, 0.55, 0.54);
    if (id < 174.5) return vec3(0.87, 0.90, 0.94);
    if (id < 191.5) return vec3(1.00, 0.98, 1.00);
    if (id < 209.5) return vec3(0.82, 0.79, 0.80);
    return vec3(0.95, 0.94, 0.78);
}

struct LfxRainTrack {
    vec2 sourceA;
    vec2 sourceB;
    vec2 head;
    vec3 radius;
    vec2 settled;
    float settledRadius;
    float presence;
    float slide;
    float trail;
    vec2 trailSlope;
    float trailGlint;
    float dampTrace;
    float seed;
    vec2 capSeeds;
};

float lfxRainHash(vec2 point) {
    vec3 p = fract(vec3(point.xyx) * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}

// Smooth only where both caps are present. Comparing coverage alone switches
// the whole highlight to the last lens drawn as soon as two opaque cores meet.
float lfxRainCapBlend(float oldHeight, float newHeight, float oldMask, float newMask) {
    if (oldMask < 0.001) return 1.0;
    if (newMask < 0.001) return 0.0;
    return smoothstep(-0.19, 0.19, newHeight - oldHeight + 0.30 * (newMask - oldMask));
}

// Free water loses its mirror response before water inside the material has evaporated.
// Anchored low spots stay glossy longest. The dry end of this curve must be exactly zero.
float lfxRainFilm(float moisture, float feed, float lowSpot, float porosity) {
    float drain = smoothstep(0.04, 0.68, feed);
    float pooled = smoothstep(0.35, 0.93, moisture * 0.57 + lowSpot * 0.62);
    return moisture * mix(mix(0.26, 0.055, porosity), 1.0, max(drain, pooled * moisture));
}

// Moisture in the substrate persists after the refracting layer has drained.
// Only the narrow liquid core attenuates transmitted light on sealed surfaces.
float lfxRainTransmission(float core, float stain, float absorption, float bead) {
    float mantle = clamp(stain * absorption, 0.0, 0.48);
    float lens = clamp(core * (1.0 - bead), 0.0, 1.0);
    return (1.0 - mantle) * (1.0 - 0.21 * lens);
}

float lfxRainStainThreshold(float moisture, float exposure) {
    float saturation = clamp(moisture * (0.96 + exposure * 0.18), 0.0, 1.0);
    return mix(0.91, 0.29, saturation);
}

// x scales the diffuse response. y controls extra absorption in a swept path.
vec2 lfxRainAbsorption(float id, bool zoned, float porosity, float metal, float mask) {
    float base = mask * (1.0 - metal);
    if (zoned && (id < 49.5 || (id >= 174.5 && id < 191.5) || (id >= 209.5 && id < 239.5))) {
        return vec2(0.0);
    }
    bool cotton = zoned && id >= 74.5 && id < 99.5;
    bool sheer = zoned && id >= 124.5 && id < 149.5;
    bool leather = zoned && id >= 191.5 && id < 209.5;
    // A LabPBR blue channel may encode scattering instead of a pore value. A textile zone still absorbs water.
    base *= max(porosity, cotton ? 0.82 : (sheer ? 0.42 : 0.28));
    float strength = cotton ? 1.18 : (sheer ? 0.78 : (leather ? 0.62 : 1.0));
    float uptake = mix(0.18, 0.46, min(1.0, mask * (cotton ? 1.25 : 1.0))) * (sheer ? 0.26 : 1.0);
    return base * strength * vec2(1.0, uptake);
}

// A patch has persistent pinning sites. Successive showers use the same surface
// relief but arrive in different-sized packets and can leave a site untouched.
vec3 lfxRainRandom3(vec2 site) {
    vec3 p = fract(site.xyx * vec3(0.1031, 0.1030, 0.0973));
    p += dot(p, p.yxz + 33.33);
    return fract((p.xxy + p.yzz) * p.zyx);
}

// Neighbouring depressions share a catchment. Its gradient changes the
// spacing of pin sites, and its third component describes water retention.
vec3 lfxRainRelief(vec2 uv) {
    vec2 base = floor(uv);
    vec2 f = fract(uv);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(lfxRainRandom3(base), lfxRainRandom3(base + vec2(1.0, 0.0)), f.x),
               mix(lfxRainRandom3(base + vec2(0.0, 1.0)), lfxRainRandom3(base + 1.0), f.x), f.y);
}

// A soaked panel and the water sitting on it resolve at different distances.
// The chart is fixed to the material. Only the supply changes the wet front.
// x = filled pores, y = free film, z = coverage of the bank of a drainage path.
vec3 lfxRainPanel(vec2 chart, float pixel, float seed, float moisture, float exposure,
                  float grain, float pore, float contrast, float streak, float immersed) {
    vec2 origin = chart * vec2(23.0, 12.0) + vec2(seed * 3.1, seed * 7.7);
    vec3 bed = lfxRainRelief(origin);
    vec2 drift = vec2(bed.y - 0.5, bed.z - 0.5);
    vec3 folds = lfxRainRelief(origin * vec2(3.65, 1.42) + drift * vec2(0.86, 0.43));
    // Integrate fine ridges before they can shimmer. A broad patch survives
    // the loss of the individual drops without enlarging them in screen space.
    float resolved = 1.0 - smoothstep(0.12, 0.58, 84.0 * pixel);
    float fine = (pore - 0.5) * resolved;
    float basin = bed.x * 0.56 + grain * 0.27 + folds.y * 0.17 + fine * 0.10;
    float edge = lfxRainStainThreshold(moisture, exposure) + 0.105 * moisture;
    float width = mix(0.21, 0.065, contrast) + min(pixel * 5.5, 0.20);
    float filled = smoothstep(edge - width, edge + width, basin);
    float spill = smoothstep(0.13, 0.90, moisture + 0.36 * drift.y);
    // Measure across gravity-directed channels, never along the closed
    // contours of a noise field. Vary the bend, width and active length.
    float across = origin.x * 3.65 + 0.62 * drift.x + 0.26 * (folds.x - 0.5);
    float center = 0.32 + 0.36 * lfxRainHash(vec2(floor(across), seed + 7.4));
    float offset = fract(across) - center + 0.026 * fine;
    float course = abs(offset);
    float radius = (0.018 + 0.119 * spill) * (0.52 + 0.91 * folds.z);
    float aa = 0.018 + min(0.21, 31.0 * pixel);
    float path = 1.0 - smoothstep(max(0.0, radius - aa), radius + aa, course);
    float supply = spill * smoothstep(0.21, 0.68, folds.y * 0.53 + bed.z * 0.47)
            * clamp(streak, 0.0, 1.0) * (1.0 - immersed);
    float glancing = smoothstep(0.36, 0.73, 0.72 * folds.z + 0.28 * grain);
    float bank = 2.35 * path * (1.0 - path) * supply * resolved
            * smoothstep(-0.045, 0.06, offset) * glancing;
    float channel = path * supply * resolved;
    float coverage = mix(moisture, max(filled, channel), contrast * (1.0 - immersed));
    float sheet = smoothstep(0.28, 0.76, basin * 0.64 + coverage * 0.36);
    sheet = mix(sheet, 1.0, max(channel, immersed));
    // Keep coherent ribbons between separated specular drops. The narrow
    // lower branch is integrated away at long range, never the entire sheet.
    float ribbon = smoothstep(0.21, 0.66, folds.y + drift.x * 0.28);
    sheet *= mix(1.0, 0.32 + 0.68 * ribbon, contrast * (1.0 - immersed));
    return vec3(coverage, sheet, bank);
}

// A packet begins between 0 and 0.64 nominal intervals after its slot.
// Adjacent packets share the very same boundary, even after a supply pause.
// Return the interval index and fraction without a history texture or search.
vec2 lfxRainArrival(float dose, float key) {
    float slot = floor(dose);
    float arrival = slot + 0.64 * lfxRainHash(vec2(slot, key));
    float stepToNext = dose < arrival ? -1.0 : 1.0;
    float adjacent = slot + stepToNext;
    float other = adjacent + 0.64 * lfxRainHash(vec2(adjacent, key));
    float start = min(arrival, other);
    return vec2(min(slot, adjacent), (dose - start) / abs(other - arrival));
}

// The ends match the next row even where a long stream crosses a cell boundary.
// Two unequal bends between them are fixed to the surface, never to the eye.
float lfxRainBed(vec4 knots, float t) {
    float bend = t * (1.0 - t);
    return mix(knots.x, knots.y, t * t * (3.0 - 2.0 * t))
         + bend * (knots.z + knots.w * (t - 0.5));
}

// An off-axis strike trickles towards the local channel. The bend is
// shared by the drop, the wet footprint and the closest-approach test.
float lfxRainPath(vec4 knots, float y, float start, float inlet, float margin) {
    float offset = inlet * (1.0 - smoothstep(start, 1.0, y));
    return clamp(lfxRainBed(knots, y) + offset, margin, 1.0 - margin);
}

float lfxRainReach(vec3 packet, float slope) {
    float showers = smoothstep(0.07, 0.31, packet.x);
    return slope * showers * (0.21 + 0.79 * packet.y);
}

// Smaller pin sites fill in a stable order, then recede with the retained water.
// A random threshold with a finite shoulder avoids switching whole lenses on/off.
float lfxRainPinnedFill(float water, float key) {
    float start = 0.94 * (1.0 - key);
    return smoothstep(start, start + 0.13, water);
}

float lfxRainCharge(float amount) {
    return smoothstep(0.025, 0.36, amount) * (0.23 + 0.77 * amount);
}

// The swept envelope is fixed at the time of contact. Re-evaluating it with
// the evaporating radius would reconstruct an already consumed neighbour.
float lfxRainIntake(vec2 offset, float swept, float radius, float charge, float filled) {
    float reach = length(vec2(offset.x, offset.y * 1.35));
    float expansion = smoothstep(0.0, 0.94, filled);
    float contact = radius * mix(0.28, 1.0, sqrt(expansion));
    return (1.0 - smoothstep(0.69, 1.03, reach / max(contact, 0.0001)))
         * max(expansion, smoothstep(0.007, 0.051, swept)) * smoothstep(0.0, 0.18, charge);
}

vec2 lfxRainRelease(vec3 packet, float level) {
    return vec2(0.24 + 0.36 * packet.z + 0.10 * level, 0.066 + 0.165 * packet.x);
}

// Unequal tributaries feed a pinned cap in addition to a slow seep. Each
// contribution is monotone in the received dose and sums to one by release.
float lfxRainFill(float progress, vec3 packet) {
    float first = 0.025 + 0.46 * packet.y;
    float second = 0.32 + 0.45 * packet.x;
    float trickle = 0.10 + 0.57 * packet.z;
    float surge = mix(smoothstep(first, first + 0.063 + 0.17 * packet.x, progress),
                      smoothstep(second, second + 0.20 - 0.14 * packet.y, progress),
                      0.12 + 0.76 * packet.y);
    return mix(surge, progress, trickle);
}

// Coordinate +Y follows gravity. 'seconds' measures cumulative incoming water.
// Residual moisture can shrink a lens but cannot start a new packet.
LfxRainTrack lfxRainCatchment(vec2 uv, float density, float seconds, float seed,
                            float retained, float feed, float moisture, float beadScale, float runoff,
                            float pixelWidth, float slope) {
    vec2 grid = uv * density * vec2(1.0, 0.74);
    // Continuous, surface-locked relief. Only coverage and spacing depend
    // on this interpolated field. Each lens has a single discrete clock.
    vec3 relief = lfxRainRelief(grid * vec2(0.31, 0.37) + vec2(seed, 4.7 - seed));
    grid += (relief.xy - 0.5) * vec2(1.08, 0.86);
    float basin = smoothstep(0.19, 0.80, relief.z);
    float column = floor(grid.x);
    vec3 band = lfxRainRandom3(vec2(column, seed + 8.3));
    grid.y += band.x;
    vec2 cell = floor(grid);
    vec2 at = fract(grid);
    vec2 id = cell + vec2(seed * 1.37, 17.5 + seed);
    vec3 site = lfxRainRandom3(id);
    vec3 pore = lfxRainRandom3(id.yx + 19.28);
    vec3 edge = lfxRainRandom3(id + 71.86);
    vec4 knots = vec4(0.50 + (band.y - 0.5) * 0.21 + (edge.x - 0.5) * 0.21,
                      0.50 + (band.y - 0.5) * 0.21 + (lfxRainRandom3((cell + vec2(0.0, 1.0)) + vec2(seed * 1.37, 17.5 + seed) + 71.86).x - 0.5) * 0.21,
                      (edge.y - 0.5) * 0.39, (edge.z - 0.5) * 0.88);
    float load = clamp(retained, 0.0, 1.0);
    float supply = clamp(feed, 0.0, 1.0);
    float area = clamp(beadScale, 0.0, 1.5);
    // Film saturation limits the available water, not the age of each bead.
    // Slower, larger basins retain water longer, especially on level surfaces.
    float level = 1.0 - smoothstep(0.14, 0.73, slope);
    float capacity = 0.74 * pore.x + 0.26 * edge.z;
    float period = (3.2 + 7.0 * capacity + 3.2 * pore.y) * (1.0 + 0.87 * level);
    float key = site.y * 97.7 + pore.x * 51.2;
    vec2 arrival = lfxRainArrival(max(0.0, seconds) / period, key + 35.2);
    float cycle = arrival.x;
    float phase = cycle < 0.0 ? 0.0 : arrival.y;
    vec2 eventKey = vec2(cycle, key);
    vec3 packet = lfxRainRandom3(eventKey);
    vec3 lastPacket = lfxRainRandom3(eventKey - vec2(1.0, 0.0));
    float critical = 0.085 + 0.34 * site.x;
    float mobile = smoothstep(critical, critical + 0.23, load);
    // A new arrival can hit either bank. Remember the old entry point as
    // well, so its lens and trace stay in place while the new one fills.
    vec3 strike = lfxRainRandom3(eventKey.yx + 12.9);
    vec3 lastStrike = lfxRainRandom3((eventKey.yx - vec2(0.0, 1.0)) + 12.9);
    float fullRadius = min(0.192, (0.036 + 0.184 * capacity * capacity) * area * (1.0 + 0.12 * level));
    float margin = 0.051 + 1.21 * fullRadius;
    float upper = mix(0.54, 1.0 - margin * 0.82, level);
    float begin = mix(margin * 0.79, upper, strike.y);
    float lastBegin = mix(margin * 0.79, upper, lastStrike.y);
    float outlet = 1.0 - margin * 0.77;
    float range = outlet - begin;
    float lastRange = outlet - lastBegin;
    float spread = (0.5 - margin) * (0.68 + 0.32 * level);
    float inlet = (strike.x * 2.0 - 1.0) * spread;
    float lastInlet = (lastStrike.x * 2.0 - 1.0) * spread;
    float reach = lfxRainReach(packet, slope);
    vec2 release = lfxRainRelease(packet, level);
    vec2 previousRelease = lfxRainRelease(lastPacket, level);
    float start = release.x;
    float elapsed = clamp((phase - start) / release.y, 0.0, 1.0);
    // Pin briefly on a ridge, then release a second time. This curve only advances.
    float hold = 0.13 + 0.51 * strike.z;
    float pause = 0.285 * smoothstep(0.24, 0.92, edge.y * 0.39 + 0.61 * packet.y);
    float travel = (elapsed - clamp(elapsed - hold, 0.0, pause)) / (1.0 - pause);
    float sweep = travel * travel * (1.36 - 0.36 * travel);
    float distanceY = range * reach * sweep;
    float headY = begin + distanceY;
    float endY = lastBegin + lastRange * lfxRainReach(lastPacket, slope);
    vec2 origin = vec2(lfxRainPath(knots, begin, begin, inlet, margin), begin);
    vec2 head = vec2(lfxRainPath(knots, headY, begin, inlet, margin), headY);
    float grow = lfxRainFill(clamp(phase / start, 0.0, 1.0), packet);
    float settle = smoothstep(start + release.y, 1.0, phase);
    float charge = lfxRainCharge(packet.x);
    float previousCharge = cycle > 0.0 ? lfxRainCharge(lastPacket.x) : 0.0;
    float catchRadius = fullRadius * (0.49 + 0.51 * basin);
    float radius = catchRadius * mix(0.11, 1.0, smoothstep(0.015, 0.84, load)) * (0.92 + 0.08 * supply);
    float primary = mobile * charge * grow;

    // A second drop only feeds the head if the moving meniscus actually reaches
    // its location. Use closest approach along the swept path to prevent it from
    // reappearing behind the head. An offset neighbour may survive the whole pass.
    float pinY = 0.16 + 0.68 * site.y;
    float pinX = lfxRainBed(knots, pinY);
    float lateral = (pore.z - 0.5) * 0.62;
    vec2 pin = vec2(clamp(pinX + lateral, 0.195, 0.805), pinY);
    float secondary = smoothstep(0.30, 0.79, edge.z) * (0.016 + 0.39 * site.x * site.x);
    float refill = smoothstep(0.0, start, phase);
    float parked = smoothstep(0.08, 0.44, site.z);
    float edgeRadius = 0.78 + pow(secondary, 0.3333333);
    float nearY = clamp(pinY, begin, headY);
    float lastNearY = clamp(pinY, lastBegin, endY);
    vec2 closest = vec2(lfxRainPath(knots, nearY, begin, inlet, margin), nearY);
    vec2 lastClosest = vec2(lfxRainPath(knots, lastNearY, lastBegin, lastInlet, margin), lastNearY);
    float join = lfxRainIntake(pin - closest, distanceY,
                               catchRadius * (edgeRadius + 0.38 * packet.x), charge, grow);
    float lastJoin = lfxRainIntake(pin - lastClosest, endY - lastBegin,
                                   catchRadius * (edgeRadius + 0.38 * lastPacket.x), previousCharge, 1.0);
    // An untouched neighbour stays put through the cycle boundary. A captured
    // neighbour only refills from the following dose. Carry the mass downstream.
    float available = secondary * parked * mobile * (1.0 - lastJoin * (1.0 - refill));
    float intake = available * join;
    float tiny = primary * smoothstep(0.045, 0.21, distanceY) * (0.009 + 0.062 * site.z) * (1.0 - settle);
    float restShare = mix(0.30 + 0.43 * pore.x, 0.91, level);
    vec3 volumes = vec3(tiny,
                        secondary * (1.0 - parked) + available - intake,
                        (primary + intake - tiny) * mix(1.0, restShare, settle));
    vec3 radii = radius * pow(max(volumes, vec3(0.0)), vec3(0.3333333));
    // Reconstruct that same resting lens on the next pass, including the water
    // it picked up. Its centre, shape and radius agree on both sides of phase 0.
    vec2 settled = vec2(lfxRainPath(knots, endY, lastBegin, lastInlet, margin), endY);
    float drain = 1.0 - smoothstep(0.0, 0.27 + 0.39 * pore.z + 0.19 * level, phase);
    float lastVolume = mobile * (previousCharge + secondary * parked * lastJoin) * restShare;
    float restRadius = radius * pow(max(0.0, lastVolume), 0.3333333) * drain;
    vec2 massOffset = pin - head;
    float neckJoin = join * parked * (1.0 - smoothstep(0.0, 0.085, headY - pinY)) * (1.0 - settle);
    head += massOffset * neckJoin * secondary * 0.42;
    pin -= massOffset * neckJoin * 0.55;
    float screenFade = 1.0 - smoothstep(0.085, 0.34, pixelWidth * density);
    float presence = screenFade * smoothstep(0.025 + site.y * 0.16, 0.27 + site.y * 0.25, load);
    presence *= smoothstep(0.10, 0.41, basin * 0.65 + 0.47 * edge.x);

    // Keep the previous pass until its wake drains. Only swept portions carry
    // fresh water. Capillary wetting spreads farther and evaporates more slowly.
    float bed = lfxRainBed(knots, at.y);
    float aa = clamp(pixelWidth * density * 0.48, 0.003, 0.20);
    float startMask = smoothstep(begin - 0.035, begin + 0.049, at.y);
    float previousMask = smoothstep(lastBegin - 0.035, lastBegin + 0.049, at.y);
    float swept = startMask * (1.0 - smoothstep(headY - 0.057, headY + 0.016, at.y));
    float last = previousMask * (1.0 - smoothstep(endY - 0.057, endY + 0.016, at.y));
    float age = phase + 1.0 - previousRelease.x - previousRelease.y;
    float decay = 0.44 + 0.31 * site.y;
    float oldTrail = last * previousCharge * smoothstep(0.006, 0.071, endY - lastBegin);
    float newTrail = swept * charge * smoothstep(0.006, 0.071, distanceY);
    float oldTail = oldTrail * (1.0 - smoothstep(0.08, decay, age))
                  * (1.0 - smoothstep(0.04, 0.24 + 0.32 * lastPacket.x, endY - at.y));
    float fresh = newTrail * (1.0 - smoothstep(0.08, decay, phase - start - release.y))
                * (1.0 - smoothstep(0.04, 0.24 + 0.32 * packet.x, headY - at.y));
    float wetAge = 1.0 - smoothstep(0.0, 0.81 + 0.17 * edge.z, phase);
    float residue = max(oldTrail * wetAge, newTrail)
                  * smoothstep(critical * 0.61, critical + 0.18, moisture);
    float neck = max(fresh * (1.0 - smoothstep(0.0, 0.13, headY - at.y)),
                     oldTail * (1.0 - smoothstep(0.0, 0.13, endY - at.y)));
    float pulseClock = seconds * (0.17 + 0.19 * band.y) + band.x - grid.y * (0.16 + 0.32 * band.z);
    // Long threads appear only on well-fed connected paths. A slowly varying
    // upstream supply replaces the repeating bright, evenly spaced lines.
    float bucket = floor(pulseClock);
    float burst = mix(lfxRainHash(vec2(column + seed, bucket)),
                      lfxRainHash(vec2(column + seed, bucket + 1.0)), smoothstep(0.0, 1.0, fract(pulseClock)));
    float thread = smoothstep(0.64, 0.98, load) * smoothstep(0.39, 0.94, supply)
                 * smoothstep(0.51, 0.90, band.z) * smoothstep(0.37, 0.77, burst);
    float grainCoord = grid.y * 8.7;
    float knot = floor(grainCoord);
    float grain = mix(lfxRainHash(vec2(column + seed, knot + 17.4)),
                      lfxRainHash(vec2(column + seed, knot + 18.4)), smoothstep(0.0, 1.0, fract(grainCoord)));
    // Evaluate the two paths separately. Interpolating their centre lines
    // would drag the old wet mark sideways when a new drop starts moving.
    float currentBank = at.x - lfxRainPath(knots, at.y, begin, inlet, margin);
    float oldBank = at.x - lfxRainPath(knots, at.y, lastBegin, lastInlet, margin);
    float channel = at.x - bed;
    float connected = max(thread, max(fresh, oldTail) * mobile);
    float wet = connected * (2.0 - connected);
    float breaks = smoothstep(0.11, 0.59, grain + wet * 0.30);
    // The wet footprint spreads farther than the raised liquid core. Integrate
    // the two banks across a pixel once, including for a subpixel filament.
    float streamWidth = 0.008 + 0.018 * thread + (0.015 + 0.038 * capacity) * neck + 0.018 * wet;
    float width = streamWidth * area * (0.36 + 1.03 * grain + 0.24 * basin);
    float halfPixel = max(0.32 * width, aa);
    vec3 offsets = vec3(currentBank, oldBank, channel);
    vec3 profiles = 1.0 - smoothstep(vec3(width - halfPixel), vec3(width + halfPixel), abs(offsets));
    vec3 scores = profiles * vec3(fresh * mobile, oldTail * mobile, thread);
    float coverage = max(max(scores.x, scores.y), scores.z) * min(1.0, width / halfPixel);
    float offset = dot(offsets, scores) / max(dot(scores, vec3(1.0)), 0.00001);
    float trail = coverage * (2.0 - connected) * (0.10 + 0.90 * breaks)
                * slope * runoff * screenFade * smoothstep(0.16, 0.62, area);
    float tangent = (knots.y - knots.x) * 6.0 * at.y * (1.0 - at.y)
                  + (1.0 - 2.0 * at.y) * (knots.z + knots.w * (at.y - 0.5))
                  + knots.w * at.y * (1.0 - at.y);
    // A moving thread is a shallow convex lens. The centre transmits light,
    // the banks tilt to opposite sides, with a small trough where they recede.
    float acrossSlope = clamp(offset / max(width + aa * 0.6, 0.004), -1.0, 1.0);
    float bank = smoothstep(0.05, 0.76, abs(acrossSlope));
    float bend = acrossSlope * (0.59 + 0.68 * bank);
    float shaft = (grain - 0.5) * 0.45 + 0.24 * neck;
    // Lower volume narrows a pinned stream before the meniscus flattens.
    float tilt = sqrt(max(trail, 0.0));
    vec2 trailSlope = vec2(bend, -tangent * bend * 0.74 + shaft) * tilt;
    float glint = trail * (0.38 + 0.85 * bank + 0.18 * neck);

    // Retained moisture spreads laterally into an irregular, broader wetting
    // front. The rim is only present in some pores, and cannot act as a lens.
    float retainedPatch = smoothstep(0.055 + site.x * 0.15, 0.51 + 0.32 * pore.x, moisture);
    float skirt = (0.039 + 0.17 * retainedPatch) * (0.74 + 0.52 * grain) * sqrt(area);
    vec2 metric = vec2(1.0, 1.35);
    vec2 da = (at - origin) * metric;
    vec2 db = (at - pin) * metric;
    float wick = 0.0;
    vec3 marks = vec3(newTrail, oldTrail * wetAge, thread);
    if (any(lessThan(abs(offsets), vec3(skirt * 1.66 + aa))) && retainedPatch > 0.001
            && max(residue, thread) > 0.0001) {
        vec2 pores = grid * vec2(19.3, 16.7) + vec2(seed, 7.3);
        vec2 base = floor(pores);
        vec2 f = fract(pores);
        f = f * f * (3.0 - 2.0 * f);
        float fiber = mix(mix(lfxRainHash(base), lfxRainHash(base + vec2(1.0, 0.0)), f.x),
                          mix(lfxRainHash(base + vec2(0.0, 1.0)), lfxRainHash(base + 1.0), f.x), f.y);
        vec3 side = offsets + (grain - 0.5) * skirt * 0.49;
        float border = (0.54 + 0.86 * fiber) * skirt;
        vec3 spreadWet = (1.0 - smoothstep(vec3(0.07 * skirt), vec3(border + aa), abs(side))) * marks;
        float soak = max(spreadWet.x, max(spreadWet.y, spreadWet.z)) / max(0.001, max(marks.x, max(marks.y, marks.z)));
        float rim = 4.0 * soak * (1.0 - soak) * smoothstep(0.34, 0.88, fiber);
        wick = soak * (0.73 + 0.23 * grain) + 0.29 * rim;
    }
    float footprint = (1.0 - smoothstep(0.0, skirt + aa, length(db))) * volumes.y;
    // A damp halo grows under the cap before it slides. At the seam the
    // previous packet owns exactly the same footprint and absorbed volume.
    float previousWet = 1.0 - smoothstep(0.0, 0.82 + 0.15 * edge.x, phase);
    float deposited = max((1.0 - smoothstep(0.0, skirt + aa, length((at - settled) * metric)))
                          * lastVolume * previousWet,
                          (1.0 - smoothstep(0.0, skirt + aa, length((at - head) * metric)))
                          * volumes.z * mix(0.46, 1.0, settle));
    footprint = max(footprint, deposited) * presence;
    float sweptWet = max(residue, thread);
    float trace = max(footprint, wick * sweptWet * (2.0 - sweptWet) * slope * (0.67 + 0.36 * grain));
    trace *= retainedPatch * screenFade * min(1.0, skirt / aa) * smoothstep(0.05, 0.46, area) * runoff;
    float stretch = slope * smoothstep(0.009, 0.088, distanceY) * (0.31 + 0.45 * reach) * (1.0 - settle);
    return LfxRainTrack(da, db, (at - head) * metric, radii, (at - settled) * metric, restRadius,
                        presence, stretch, trail,
                        trailSlope, glint, trace, site.x, vec2(strike.z, lastStrike.z));
}

#endif
