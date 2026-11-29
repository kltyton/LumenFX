package com.kltyton.lumenfx.runtime.gl.json;

import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL43C;

/**
 * GLSL 430 Core compute shaders for the direct OpenGL 4.3+ GPU-driven JSON particle engine.
 *
 * <p>Uses a 3-dispatch mega-buffer architecture matching the Blaze3D GPU runtime:
 * <ol>
 *   <li>{@code SIM_SOURCE}: tile-based particle simulation &amp; spawning across all active emitters.</li>
 *   <li>{@code EMIT_SPRITES_SOURCE}: single unified dispatch emitting 22-float billboard vertices directly
 *       into the shared sprite mega-VBO and updating per-pool {@code DrawArraysIndirectCommand}s.</li>
 *   <li>{@code EMIT_RIBBONS_SOURCE}: single unified dispatch sorting ribbon chains per emitter and emitting
 *       22-float camera-facing ribbon vertices into the shared ribbon mega-VBO.</li>
 * </ol>
 */
public final class DirectGlJsonGpuShaders {
    public static final int SIM_WORKGROUP = 64;
    public static final int SPRITE_WORKGROUP = 64;
    public static final int RIBBON_WORKGROUP = 64;
    public static final int LUT_SAMPLES = 64;
    public static final int DEF_FLOATS = 56;
    public static final int EMITTER_FLOATS = 32;
    public static final int PARTICLE_FLOATS = 24;
    public static final int VERTEX_FLOATS = 22;

    private DirectGlJsonGpuShaders() {
    }

    private static final String COMMON_HELPERS = """
            #version 430 core

            const uint LUT_SAMPLES = 64u;
            const uint DEF_FLOATS = 56u;
            const uint EMITTER_FLOATS = 32u;
            const uint PARTICLE_FLOATS = 24u;
            const uint VERTEX_FLOATS = 22u;
            const float TWO_PI = 6.28318530718;
            const float PI = 3.14159265359;

            layout(std140, binding = 0) uniform FrameUniforms {
                vec4 camPosAndTime;    // xyz = camera world pos (relative to origin), w = frameTimeSeconds
                vec4 camRightAndDt;    // xyz = camRight, w = dtSeconds
                vec4 camUpAndOriginX;  // xyz = camUp, w = originShiftX
                vec4 camFwdAndOriginY; // xyz = camForward, w = originShiftY
                vec4 originZAndCounts; // x = originShiftZ, y = simTileCount, z = spriteTileCount, w = ribbonEmitterCount
            };

            layout(std430, binding = 1) readonly buffer DefsBuffer { float defs[]; };
            layout(std430, binding = 2) readonly buffer EmittersBuffer { float emitters[]; };
            layout(std430, binding = 3) buffer ParticlesBuffer { float particles[]; };
            layout(std430, binding = 4) readonly buffer CurveLutBuffer { float lut[]; };

            uint pcgHash(uint v) {
                uint state = v * 747796405u + 2891336453u;
                uint word = ((state >> ((state >> 28u) + 4u)) ^ state) * 277803737u;
                return (word >> 22u) ^ word;
            }

            float hashFloat(inout uint rng) {
                rng = pcgHash(rng);
                return float(rng) * (1.0 / 4294967296.0);
            }

            float evalScalarLut(uint offset, float t, float randVal) {
                float u = clamp(t, 0.0, 1.0) * float(LUT_SAMPLES - 1u);
                uint i0 = uint(floor(u));
                uint i1 = min(i0 + 1u, LUT_SAMPLES - 1u);
                float frac = u - float(i0);
                uint base0 = offset + i0 * 2u;
                uint base1 = offset + i1 * 2u;
                float lo = mix(lut[base0], lut[base1], frac);
                float hi = mix(lut[base0 + 1u], lut[base1 + 1u], frac);
                return mix(lo, hi, randVal);
            }

            vec4 evalColorLut(uint offset, float t, float randVal) {
                float u = clamp(t, 0.0, 1.0) * float(LUT_SAMPLES - 1u);
                uint i0 = uint(floor(u));
                uint i1 = min(i0 + 1u, LUT_SAMPLES - 1u);
                float frac = u - float(i0);
                uint base0 = offset + i0 * 8u;
                uint base1 = offset + i1 * 8u;
                vec4 lo0 = vec4(lut[base0], lut[base0 + 1u], lut[base0 + 2u], lut[base0 + 3u]);
                vec4 hi0 = vec4(lut[base0 + 4u], lut[base0 + 5u], lut[base0 + 6u], lut[base0 + 7u]);
                vec4 lo1 = vec4(lut[base1], lut[base1 + 1u], lut[base1 + 2u], lut[base1 + 3u]);
                vec4 hi1 = vec4(lut[base1 + 4u], lut[base1 + 5u], lut[base1 + 6u], lut[base1 + 7u]);
                return mix(mix(lo0, lo1, frac), mix(hi0, hi1, frac), randVal);
            }

            vec3 quatRotate(vec4 q, vec3 v) {
                vec3 t = 2.0 * cross(q.xyz, v);
                return v + q.w * t + cross(q.xyz, t);
            }

            void writeVertex(uint outIdx, vec3 pos, vec2 uv0, vec4 col, vec4 pData, vec4 custom, vec3 nextSub, vec2 uv1);
            """;

    private static final String WRITE_VERTEX_STUB = """
            void writeVertex(uint outIdx, vec3 pos, vec2 uv0, vec4 col, vec4 pData, vec4 custom, vec3 nextSub, vec2 uv1) {
            }
            """;

    private static final String WRITE_VERTEX_IMPL = """
            void writeVertex(uint outIdx, vec3 pos, vec2 uv0, vec4 col, vec4 pData, vec4 custom, vec3 nextSub, vec2 uv1) {
                uint b = outIdx * VERTEX_FLOATS;
                outVerts[b + 0u] = pos.x;
                outVerts[b + 1u] = pos.y;
                outVerts[b + 2u] = pos.z;
                outVerts[b + 3u] = uv0.x;
                outVerts[b + 4u] = uv0.y;
                outVerts[b + 5u] = col.r;
                outVerts[b + 6u] = col.g;
                outVerts[b + 7u] = col.b;
                outVerts[b + 8u] = col.a;
                outVerts[b + 9u] = pData.x;
                outVerts[b + 10u] = pData.y;
                outVerts[b + 11u] = pData.z;
                outVerts[b + 12u] = pData.w;
                outVerts[b + 13u] = custom.x;
                outVerts[b + 14u] = custom.y;
                outVerts[b + 15u] = custom.z;
                outVerts[b + 16u] = custom.w;
                outVerts[b + 17u] = nextSub.x;
                outVerts[b + 18u] = nextSub.y;
                outVerts[b + 19u] = nextSub.z;
                outVerts[b + 20u] = uv1.x;
                outVerts[b + 21u] = uv1.y;
            }
            """;

    public static final String SIM_SOURCE = COMMON_HELPERS + """
            layout(std430, binding = 5) readonly buffer SimTilesBuffer { uvec2 simTiles[]; };
            """ + WRITE_VERTEX_STUB + """

            layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;

            vec3 sampleBoxPerimeter(inout uint rng, vec3 size, vec3 thick) {
                float hx = max(0.0001, size.x * 0.5);
                float hy = max(0.0001, size.y * 0.5);
                float hz = max(0.0001, size.z * 0.5);
                float sx = (hashFloat(rng) * 2.0 - 1.0) * hx;
                float sy = (hashFloat(rng) * 2.0 - 1.0) * hy;
                float sz = (hashFloat(rng) * 2.0 - 1.0) * hz;
                float pick = hashFloat(rng) * 3.0;
                if (pick < 1.0) {
                    float signX = hashFloat(rng) < 0.5 ? -1.0 : 1.0;
                    sx = signX * mix(hx * max(0.0, 1.0 - thick.x), hx, hashFloat(rng));
                } else if (pick < 2.0) {
                    float signY = hashFloat(rng) < 0.5 ? -1.0 : 1.0;
                    sy = signY * mix(hy * max(0.0, 1.0 - thick.y), hy, hashFloat(rng));
                } else {
                    float signZ = hashFloat(rng) < 0.5 ? -1.0 : 1.0;
                    sz = signZ * mix(hz * max(0.0, 1.0 - thick.z), hz, hashFloat(rng));
                }
                return vec3(sx, sy, sz);
            }

            void sampleShape(uint dBase, inout uint rng, out vec3 localOffset, out vec3 localDir) {
                uint shapeType = floatBitsToUint(defs[dBase + 20u]);
                bool surface = defs[dBase + 21u] > 0.5;
                vec3 sz = vec3(defs[dBase + 22u], defs[dBase + 23u], defs[dBase + 24u]);
                float angle = defs[dBase + 25u];
                bool hasUnity = defs[dBase + 26u] > 0.5;
                vec3 uPos = vec3(defs[dBase + 27u], defs[dBase + 28u], defs[dBase + 29u]);
                vec4 uRot = vec4(defs[dBase + 30u], defs[dBase + 31u], defs[dBase + 32u], defs[dBase + 33u]);
                float radThick = defs[dBase + 34u];
                float randDirAmt = defs[dBase + 35u];
                float sphDirAmt = defs[dBase + 36u];
                float arcRad = defs[dBase + 37u];
                float donutRing = defs[dBase + 38u];
                float donutTube = defs[dBase + 39u];
                vec3 boxThick = vec3(defs[dBase + 40u], defs[dBase + 41u], defs[dBase + 42u]);

                float inner = hasUnity ? (1.0 - radThick) : 0.0;
                float az = hashFloat(rng) * (hasUnity ? arcRad : TWO_PI);
                float rad = surface ? 1.0 : sqrt(inner * inner + hashFloat(rng) * (1.0 - inner * inner));

                localOffset = vec3(0.0);
                if (shapeType == 1u) { // BOX
                    if (hasUnity && (boxThick.x > 0.0 || boxThick.y > 0.0 || boxThick.z > 0.0)) {
                        localOffset = sampleBoxPerimeter(rng, sz, boxThick);
                    } else {
                        localOffset = vec3(hashFloat(rng) - 0.5, hashFloat(rng) - 0.5, hashFloat(rng) - 0.5) * sz;
                    }
                } else if (shapeType == 2u) { // BOX_EDGE
                    localOffset = sampleBoxPerimeter(rng, sz, vec3(0.0));
                } else if (shapeType == 3u || shapeType == 4u) { // SPHERE / HEMISPHERE
                    float z = (shapeType == 4u) ? hashFloat(rng) : (hashFloat(rng) * 2.0 - 1.0);
                    float rxy = sqrt(max(0.0, 1.0 - z * z));
                    float rr = surface ? 1.0 : pow(inner * inner * inner + hashFloat(rng) * (1.0 - inner * inner * inner), 1.0 / 3.0);
                    localOffset = vec3(cos(az) * rxy, z, sin(az) * rxy) * (sz * 0.5 * rr);
                } else if (shapeType == 5u) { // CONE
                    float h = hashFloat(rng) * max(0.0, sz.y);
                    float baseR = max(0.0001, sz.x * 0.5);
                    float r = (baseR + h * tan(angle)) * rad;
                    localOffset = vec3(cos(az) * r, h, sin(az) * r);
                } else if (shapeType == 6u) { // CYLINDER
                    float r = max(0.0001, sz.x * 0.5) * rad;
                    localOffset = vec3(cos(az) * r, (hashFloat(rng) - 0.5) * sz.y, sin(az) * r);
                } else if (shapeType == 7u) { // CIRCLE
                    float r = max(0.0001, sz.x * 0.5) * rad;
                    localOffset = vec3(cos(az) * r, 0.0, sin(az) * r);
                } else if (shapeType == 8u) { // EDGE
                    localOffset = vec3((hashFloat(rng) - 0.5) * sz.x, 0.0, 0.0);
                } else if (shapeType == 9u) { // DONUT
                    float tubeA = hashFloat(rng) * TWO_PI;
                    float tr = donutTube * (surface ? 1.0 : sqrt(hashFloat(rng)));
                    float ring = donutRing + cos(tubeA) * tr;
                    localOffset = vec3(cos(az) * ring, sin(tubeA) * tr, sin(az) * ring);
                }

                vec3 startDir = vec3(defs[dBase + 6u], defs[dBase + 7u], defs[dBase + 8u]);
                if (shapeType == 3u || shapeType == 4u || shapeType == 7u || shapeType == 9u) {
                    float len = length(localOffset);
                    localDir = len > 1e-5 ? (localOffset / len) : startDir;
                } else if (shapeType == 5u) {
                    float tanA = tan(angle);
                    localDir = normalize(vec3(cos(az) * tanA, 1.0, sin(az) * tanA));
                } else {
                    localDir = startDir;
                }

                if (hasUnity) {
                    if (sphDirAmt > 0.0001) {
                        float olen = length(localOffset);
                        vec3 sph = olen > 1e-5 ? (localOffset / olen) : localDir;
                        localDir = normalize(mix(localDir, sph, clamp(sphDirAmt, 0.0, 1.0)));
                    }
                    if (randDirAmt > 0.0001) {
                        float rz = hashFloat(rng) * 2.0 - 1.0;
                        float ra = hashFloat(rng) * TWO_PI;
                        float rr = sqrt(max(0.0, 1.0 - rz * rz));
                        vec3 rnd = vec3(cos(ra) * rr, rz, sin(ra) * rr);
                        localDir = normalize(mix(localDir, rnd, clamp(randDirAmt, 0.0, 1.0)));
                    }
                    localOffset = quatRotate(uRot, localOffset) + uPos;
                    localDir = quatRotate(uRot, localDir);
                }
            }

            void main() {
                uint tileIdx = gl_WorkGroupID.x;
                uint simTileCount = uint(originZAndCounts.y);
                if (tileIdx >= simTileCount) return;

                uvec2 tile = simTiles[tileIdx];
                uint emIdx = tile.x;
                uint localSlot = tile.y + gl_LocalInvocationID.x;

                uint eBase = emIdx * EMITTER_FLOATS;
                uint capacity = floatBitsToUint(emitters[eBase + 1u]);
                if (localSlot >= capacity) return;

                uint defIdx = floatBitsToUint(emitters[eBase + 0u]);
                uint slotBase = floatBitsToUint(emitters[eBase + 2u]);
                uint spawnStart = floatBitsToUint(emitters[eBase + 3u]);
                uint spawnCount = floatBitsToUint(emitters[eBase + 4u]);
                uint frameSeed = floatBitsToUint(emitters[eBase + 5u]);
                float emElapsed = emitters[eBase + 6u];
                float normCycle = emitters[eBase + 7u];
                vec3 emPos = vec3(emitters[eBase + 8u], emitters[eBase + 9u], emitters[eBase + 10u]);
                vec4 emRot = vec4(emitters[eBase + 11u], emitters[eBase + 12u], emitters[eBase + 13u], emitters[eBase + 14u]);
                vec3 emScale = vec3(emitters[eBase + 15u], emitters[eBase + 16u], emitters[eBase + 17u]);
                vec4 emTint = vec4(emitters[eBase + 18u], emitters[eBase + 19u], emitters[eBase + 20u], emitters[eBase + 21u]);
                float simDt = emitters[eBase + 22u];
                bool resetEmitter = emitters[eBase + 23u] > 0.5;

                uint pBase = (slotBase + localSlot) * PARTICLE_FLOATS;
                uint dBase = defIdx * DEF_FLOATS;

                // LUT offsets packed into defs[43..55]
                uint lutLifetime = floatBitsToUint(defs[dBase + 43u]);
                uint lutStartSpeed = floatBitsToUint(defs[dBase + 44u]);
                uint lutWidth = floatBitsToUint(defs[dBase + 45u]);
                uint lutHeight = floatBitsToUint(defs[dBase + 46u]);
                uint lutRotation = floatBitsToUint(defs[dBase + 47u]);
                uint lutAngVel = floatBitsToUint(defs[dBase + 48u]);
                uint lutStartColor = floatBitsToUint(defs[dBase + 49u]);
                uint lutSizeOverLife = floatBitsToUint(defs[dBase + 50u]);
                uint lutColorOverLife = floatBitsToUint(defs[dBase + 51u]);
                uint lutDrag = floatBitsToUint(defs[dBase + 52u]);
                uint lutForceX = floatBitsToUint(defs[dBase + 53u]); // X, Y, Z consecutive (each 128 floats)
                uint lutVelX = floatBitsToUint(defs[dBase + 54u]);   // X, Y, Z consecutive (each 128 floats)
                uint lutAtlas = floatBitsToUint(defs[dBase + 55u]);

                if (resetEmitter) {
                    particles[pBase + 7u] = 0.0; // dead (lifetime <= 0)
                }

                // Check if this slot is designated to spawn a new particle this frame
                bool shouldSpawn = false;
                if (spawnCount > 0u) {
                    uint rel = (localSlot + capacity - (spawnStart % capacity)) % capacity;
                    if (rel < spawnCount) shouldSpawn = true;
                }

                if (shouldSpawn) {
                    uint rng = pcgHash(frameSeed ^ (localSlot * 1664525u + 1013904223u));
                    vec3 localOffset, localDir;
                    sampleShape(dBase, rng, localOffset, localDir);

                    vec3 worldPos = emPos + quatRotate(emRot, localOffset * emScale);
                    vec3 worldDir = quatRotate(emRot, localDir * emScale);
                    float dLen = length(worldDir);
                    worldDir = dLen > 1e-5 ? (worldDir / dLen) : vec3(0.0, 1.0, 0.0);

                    float life = max(0.02, evalScalarLut(lutLifetime, normCycle, hashFloat(rng)));
                    float speed = evalScalarLut(lutStartSpeed, normCycle, hashFloat(rng));
                    float w = max(0.005, evalScalarLut(lutWidth, normCycle, hashFloat(rng)) * emScale.x);
                    float h = max(0.005, evalScalarLut(lutHeight, normCycle, hashFloat(rng)) * emScale.x);
                    float rotDeg = degrees(evalScalarLut(lutRotation, normCycle, hashFloat(rng)));
                    float angVelDeg = degrees(evalScalarLut(lutAngVel, normCycle, hashFloat(rng)));
                    float curveRand = hashFloat(rng);
                    vec4 startCol = evalColorLut(lutStartColor, normCycle, hashFloat(rng));

                    vec3 vMin = vec3(defs[dBase + 0u], defs[dBase + 1u], defs[dBase + 2u]);
                    vec3 vMax = vec3(defs[dBase + 3u], defs[dBase + 4u], defs[dBase + 5u]);
                    vec3 randV = mix(vMin, vMax, vec3(hashFloat(rng), hashFloat(rng), hashFloat(rng)));
                    vec3 vel = worldDir * speed + randV;

                    vec4 colLife = evalColorLut(lutColorOverLife, 0.0, curveRand);
                    vec4 defTint = vec4(defs[dBase + 16u], defs[dBase + 17u], defs[dBase + 18u], defs[dBase + 19u]);
                    vec4 col = startCol * colLife * defTint * emTint;
                    float sizeMult = evalScalarLut(lutSizeOverLife, 0.0, curveRand);

                    particles[pBase + 0u] = worldPos.x;
                    particles[pBase + 1u] = worldPos.y;
                    particles[pBase + 2u] = worldPos.z;
                    particles[pBase + 3u] = vel.x;
                    particles[pBase + 4u] = vel.y;
                    particles[pBase + 5u] = vel.z;
                    particles[pBase + 6u] = 0.0;        // age
                    particles[pBase + 7u] = life;       // lifetime (>0 means alive)
                    particles[pBase + 8u] = w;          // startWidth
                    particles[pBase + 9u] = h;          // startHeight
                    particles[pBase + 10u] = max(0.001, w * sizeMult);
                    particles[pBase + 11u] = max(0.001, h * sizeMult);
                    particles[pBase + 12u] = rotDeg;
                    particles[pBase + 13u] = angVelDeg;
                    particles[pBase + 14u] = curveRand;
                    particles[pBase + 15u] = evalScalarLut(lutAtlas, 0.0, curveRand);
                    particles[pBase + 16u] = startCol.r;
                    particles[pBase + 17u] = startCol.g;
                    particles[pBase + 18u] = startCol.b;
                    particles[pBase + 19u] = startCol.a;
                    particles[pBase + 20u] = col.r;
                    particles[pBase + 21u] = col.g;
                    particles[pBase + 22u] = col.b;
                    particles[pBase + 23u] = col.a;
                    return;
                }

                // Advance existing live particle
                float life = particles[pBase + 7u];
                if (life <= 0.0) return;

                vec3 pos = vec3(particles[pBase + 0u], particles[pBase + 1u], particles[pBase + 2u]);
                pos -= vec3(camUpAndOriginX.w, camFwdAndOriginY.w, originZAndCounts.x);

                float age = particles[pBase + 6u] + simDt;
                if (age >= life) {
                    particles[pBase + 7u] = 0.0;
                    return;
                }

                float t = clamp(age / life, 0.0, 1.0);
                float curveRand = particles[pBase + 14u];
                vec3 vel = vec3(particles[pBase + 3u], particles[pBase + 4u], particles[pBase + 5u]);

                vec3 acc = vec3(defs[dBase + 9u], defs[dBase + 10u], defs[dBase + 11u]);
                vec3 force = acc + vec3(
                        evalScalarLut(lutForceX, t, curveRand),
                        evalScalarLut(lutForceX + 128u, t, curveRand),
                        evalScalarLut(lutForceX + 256u, t, curveRand));

                vec3 noiseStr = vec3(defs[dBase + 12u], defs[dBase + 13u], defs[dBase + 14u]);
                float noiseFreq = defs[dBase + 15u];
                if (noiseStr.x != 0.0 || noiseStr.y != 0.0 || noiseStr.z != 0.0) {
                    float phase = (emElapsed + age) * noiseFreq;
                    force.x += sin(pos.y * noiseFreq + phase) * noiseStr.x;
                    force.y += cos(pos.z * noiseFreq + phase * 1.13) * noiseStr.y;
                    force.z += sin(pos.x * noiseFreq - phase * 0.91) * noiseStr.z;
                }

                vel += force * simDt;
                float dragVal = evalScalarLut(lutDrag, t, curveRand);
                if (dragVal > 0.0) {
                    vel *= max(0.0, 1.0 - dragVal * simDt);
                }

                vec3 addVel = vec3(
                        evalScalarLut(lutVelX, t, curveRand),
                        evalScalarLut(lutVelX + 128u, t, curveRand),
                        evalScalarLut(lutVelX + 256u, t, curveRand));
                pos += (vel + addVel) * simDt;

                float sizeMult = evalScalarLut(lutSizeOverLife, t, curveRand);
                float curW = max(0.001, particles[pBase + 8u] * sizeMult);
                float curH = max(0.001, particles[pBase + 9u] * sizeMult);
                float rotDeg = particles[pBase + 12u] + particles[pBase + 13u] * simDt;
                vec4 startCol = vec4(particles[pBase + 16u], particles[pBase + 17u], particles[pBase + 18u], particles[pBase + 19u]);
                vec4 colLife = evalColorLut(lutColorOverLife, t, curveRand);
                vec4 defTint = vec4(defs[dBase + 16u], defs[dBase + 17u], defs[dBase + 18u], defs[dBase + 19u]);
                vec4 col = startCol * colLife * defTint * emTint;
                float subImg = evalScalarLut(lutAtlas, t, curveRand);

                particles[pBase + 0u] = pos.x;
                particles[pBase + 1u] = pos.y;
                particles[pBase + 2u] = pos.z;
                particles[pBase + 3u] = vel.x;
                particles[pBase + 4u] = vel.y;
                particles[pBase + 5u] = vel.z;
                particles[pBase + 6u] = age;
                particles[pBase + 10u] = curW;
                particles[pBase + 11u] = curH;
                particles[pBase + 12u] = rotDeg;
                particles[pBase + 15u] = subImg;
                particles[pBase + 20u] = col.r;
                particles[pBase + 21u] = col.g;
                particles[pBase + 22u] = col.b;
                particles[pBase + 23u] = col.a;
            }
            """;

    public static final String EMIT_SPRITES_SOURCE = COMMON_HELPERS + """
            layout(std430, binding = 5) readonly buffer SpriteTilesBuffer { uvec2 spriteTiles[]; };
            layout(std430, binding = 6) writeonly buffer OutVerticesBuffer { float outVerts[]; };
            layout(std430, binding = 7) buffer DrawCmdBuffer { uint drawCmd[]; };
            layout(std430, binding = 8) readonly buffer PoolMetaBuffer { uvec4 poolMeta[]; };
            """ + WRITE_VERTEX_IMPL + """

            layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;

            void main() {
                uint tileIdx = gl_WorkGroupID.x;
                uint spriteTileCount = uint(originZAndCounts.z);
                if (tileIdx >= spriteTileCount) return;

                uvec2 tile = spriteTiles[tileIdx];
                uint emIdx = tile.x;
                uint poolIdx = tile.y >> 16u;
                uint localSlot = (tile.y & 0xffffu) + gl_LocalInvocationID.x;

                uint eBase = emIdx * EMITTER_FLOATS;
                uint capacity = floatBitsToUint(emitters[eBase + 1u]);
                if (localSlot >= capacity) return;

                uint slotBase = floatBitsToUint(emitters[eBase + 2u]);
                uint pBase = (slotBase + localSlot) * PARTICLE_FLOATS;
                float life = particles[pBase + 7u];
                if (life <= 0.0) return;

                vec4 col = vec4(particles[pBase + 20u], particles[pBase + 21u], particles[pBase + 22u], particles[pBase + 23u]);
                if (col.a <= 0.002) return;

                uvec4 meta = poolMeta[poolIdx]; // x=vertexBaseVerts, y=maxVerts, z=drawCmdBaseUints, w=atlasCols|(atlasRows<<16)
                uint reserved = atomicAdd(drawCmd[meta.z], 6u);
                if (reserved + 6u > meta.y) {
                    atomicMin(drawCmd[meta.z], meta.y);
                    return;
                }

                vec3 relPos = vec3(particles[pBase + 0u], particles[pBase + 1u], particles[pBase + 2u]) - camPosAndTime.xyz;
                float hw = particles[pBase + 10u] * 0.5;
                float hh = particles[pBase + 11u] * 0.5;
                float rotRad = radians(particles[pBase + 12u]);
                float cs = cos(rotRad);
                float sn = sin(rotRad);
                vec3 rightAxis = (camRightAndDt.xyz * cs + camUpAndOriginX.xyz * sn) * hw;
                vec3 upAxis = (-camRightAndDt.xyz * sn + camUpAndOriginX.xyz * cs) * hh;

                uint cols = max(1u, meta.w & 0xffffu);
                uint rows = max(1u, (meta.w >> 16u) & 0xffffu);
                float u0 = 0.0, v0 = 0.0, u1 = 1.0, v1 = 1.0;
                float nextDu = 0.0, nextDv = 0.0, subLerp = 0.0;
                if (cols > 1u || rows > 1u) {
                    uint total = cols * rows;
                    float rawIdx = clamp(particles[pBase + 15u], 0.0, float(total) - 0.0001);
                    uint idx0 = uint(floor(rawIdx));
                    uint idx1 = min(idx0 + 1u, total - 1u);
                    subLerp = rawIdx - float(idx0);
                    float du = 1.0 / float(cols);
                    float dv = 1.0 / float(rows);
                    u0 = float(idx0 % cols) * du;
                    v0 = float(idx0 / cols) * dv;
                    u1 = u0 + du;
                    v1 = v0 + dv;
                    nextDu = float(idx1 % cols) * du - u0;
                    nextDv = float(idx1 / cols) * dv - v0;
                }

                float age = particles[pBase + 6u];
                vec4 pData = vec4(clamp(age / life, 0.0, 1.0), particles[pBase + 14u], life, camPosAndTime.w - age);
                vec4 custom = vec4(emitters[eBase + 24u], emitters[eBase + 25u], emitters[eBase + 26u], emitters[eBase + 27u]);
                vec3 nextSub = vec3(nextDu, nextDv, subLerp);

                vec3 bl = relPos - rightAxis - upAxis;
                vec3 br = relPos + rightAxis - upAxis;
                vec3 tr = relPos + rightAxis + upAxis;
                vec3 tl = relPos - rightAxis + upAxis;

                uint outBase = meta.x + reserved;
                writeVertex(outBase + 0u, bl, vec2(u0, v1), col, pData, custom, nextSub, vec2(u0, v1));
                writeVertex(outBase + 1u, br, vec2(u1, v1), col, pData, custom, nextSub, vec2(u1, v1));
                writeVertex(outBase + 2u, tr, vec2(u1, v0), col, pData, custom, nextSub, vec2(u1, v0));
                writeVertex(outBase + 3u, bl, vec2(u0, v1), col, pData, custom, nextSub, vec2(u0, v1));
                writeVertex(outBase + 4u, tr, vec2(u1, v0), col, pData, custom, nextSub, vec2(u1, v0));
                writeVertex(outBase + 5u, tl, vec2(u0, v0), col, pData, custom, nextSub, vec2(u0, v0));
            }
            """;

    public static final String EMIT_RIBBONS_SOURCE = COMMON_HELPERS + """
            layout(std430, binding = 5) readonly buffer RibbonWorkBuffer { uvec2 ribbonWork[]; };
            layout(std430, binding = 6) writeonly buffer OutVerticesBuffer { float outVerts[]; };
            layout(std430, binding = 7) buffer DrawCmdBuffer { uint drawCmd[]; };
            layout(std430, binding = 8) readonly buffer PoolMetaBuffer { uvec4 poolMeta[]; };
            """ + WRITE_VERTEX_IMPL + """

            const uint MAX_RIBBON_NODES = 256u;
            shared uint sSlot[MAX_RIBBON_NODES];
            shared float sAge[MAX_RIBBON_NODES];
            shared float sCumDist[MAX_RIBBON_NODES];
            shared uint sCount;
            shared uint sOutBase;
            shared float sTotalLen;

            layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;

            void main() {
                uint workIdx = gl_WorkGroupID.x;
                uint ribbonCount = uint(originZAndCounts.w);
                if (workIdx >= ribbonCount) return;

                uvec2 work = ribbonWork[workIdx];
                uint emIdx = work.x;
                uint poolIdx = work.y;
                uint eBase = emIdx * EMITTER_FLOATS;
                uint capacity = floatBitsToUint(emitters[eBase + 1u]);
                uint slotBase = floatBitsToUint(emitters[eBase + 2u]);

                if (gl_LocalInvocationID.x == 0u) {
                    sCount = 0u;
                    sOutBase = 0u;
                    sTotalLen = 1e-5;
                }
                barrier();

                for (uint i = gl_LocalInvocationID.x; i < capacity; i += 64u) {
                    uint pBase = (slotBase + i) * PARTICLE_FLOATS;
                    if (particles[pBase + 7u] > 0.0) {
                        uint idx = atomicAdd(sCount, 1u);
                        if (idx < MAX_RIBBON_NODES) {
                            sSlot[idx] = slotBase + i;
                            sAge[idx] = particles[pBase + 6u];
                        }
                    }
                }
                barrier();

                uint n = min(sCount, MAX_RIBBON_NODES);
                if (n < 2u) return;

                if (gl_LocalInvocationID.x == 0u) {
                    // Insertion sort descending by age (oldest -> newest)
                    for (uint i = 1u; i < n; i++) {
                        uint keySlot = sSlot[i];
                        float keyAge = sAge[i];
                        int j = int(i) - 1;
                        while (j >= 0 && sAge[j] < keyAge) {
                            sSlot[j + 1] = sSlot[j];
                            sAge[j + 1] = sAge[j];
                            j--;
                        }
                        sSlot[j + 1] = keySlot;
                        sAge[j + 1] = keyAge;
                    }
                    sCumDist[0] = 0.0;
                    for (uint i = 1u; i < n; i++) {
                        uint pa = sSlot[i - 1u] * PARTICLE_FLOATS;
                        uint pb = sSlot[i] * PARTICLE_FLOATS;
                        vec3 a = vec3(particles[pa], particles[pa + 1u], particles[pa + 2u]);
                        vec3 b = vec3(particles[pb], particles[pb + 1u], particles[pb + 2u]);
                        sCumDist[i] = sCumDist[i - 1u] + length(b - a);
                    }
                    sTotalLen = max(1e-5, sCumDist[n - 1u]);
                    uvec4 meta = poolMeta[poolIdx];
                    uint needed = (n - 1u) * 6u;
                    uint reserved = atomicAdd(drawCmd[meta.z], needed);
                    if (reserved + needed <= meta.y) {
                        sOutBase = meta.x + reserved;
                    } else {
                        atomicMin(drawCmd[meta.z], meta.y);
                        sOutBase = 0xffffffffu;
                    }
                }
                barrier();

                if (sOutBase == 0xffffffffu) return;

                vec4 custom = vec4(emitters[eBase + 24u], emitters[eBase + 25u], emitters[eBase + 26u], emitters[eBase + 27u]);
                vec4 uvScaleOff = vec4(emitters[eBase + 28u], emitters[eBase + 29u], emitters[eBase + 30u], emitters[eBase + 31u]);

                for (uint i = gl_LocalInvocationID.x; i < n - 1u; i += 64u) {
                    uint pa = sSlot[i] * PARTICLE_FLOATS;
                    uint pb = sSlot[i + 1u] * PARTICLE_FLOATS;
                    vec3 posA = vec3(particles[pa], particles[pa + 1u], particles[pa + 2u]) - camPosAndTime.xyz;
                    vec3 posB = vec3(particles[pb], particles[pb + 1u], particles[pb + 2u]) - camPosAndTime.xyz;

                    uint pPrev = sSlot[i > 0u ? (i - 1u) : 0u] * PARTICLE_FLOATS;
                    uint pNext = sSlot[min(i + 2u, n - 1u)] * PARTICLE_FLOATS;
                    vec3 posPrev = vec3(particles[pPrev], particles[pPrev + 1u], particles[pPrev + 2u]) - camPosAndTime.xyz;
                    vec3 posNext = vec3(particles[pNext], particles[pNext + 1u], particles[pNext + 2u]) - camPosAndTime.xyz;

                    vec3 tanA = posB - posPrev;
                    vec3 tanB = posNext - posA;
                    vec3 sideA = cross(camFwdAndOriginY.xyz, tanA);
                    vec3 sideB = cross(camFwdAndOriginY.xyz, tanB);
                    sideA = length(sideA) > 1e-5 ? normalize(sideA) : camRightAndDt.xyz;
                    sideB = length(sideB) > 1e-5 ? normalize(sideB) : sideA;

                    float wa = max(0.001, particles[pa + 10u] * 0.5);
                    float wb = max(0.001, particles[pb + 10u] * 0.5);
                    vec3 sa = sideA * wa;
                    vec3 sb = sideB * wb;

                    float ua = (sCumDist[i] / sTotalLen) * uvScaleOff.x + uvScaleOff.z;
                    float ub = (sCumDist[i + 1u] / sTotalLen) * uvScaleOff.x + uvScaleOff.z;
                    float vLo = uvScaleOff.w;
                    float vHi = uvScaleOff.y + uvScaleOff.w;

                    vec4 colA = vec4(particles[pa + 20u], particles[pa + 21u], particles[pa + 22u], particles[pa + 23u]);
                    vec4 colB = vec4(particles[pb + 20u], particles[pb + 21u], particles[pb + 22u], particles[pb + 23u]);
                    float ageA = particles[pa + 6u], lifeA = max(1e-4, particles[pa + 7u]);
                    float ageB = particles[pb + 6u], lifeB = max(1e-4, particles[pb + 7u]);
                    vec4 pdA = vec4(clamp(ageA / lifeA, 0.0, 1.0), particles[pa + 14u], lifeA, camPosAndTime.w - ageA);
                    vec4 pdB = vec4(clamp(ageB / lifeB, 0.0, 1.0), particles[pb + 14u], lifeB, camPosAndTime.w - ageB);

                    uint outIdx = sOutBase + i * 6u;
                    writeVertex(outIdx + 0u, posA - sa, vec2(ua, vLo), colA, pdA, custom, vec3(0.0), vec2(ua, vLo));
                    writeVertex(outIdx + 1u, posA + sa, vec2(ua, vHi), colA, pdA, custom, vec3(0.0), vec2(ua, vHi));
                    writeVertex(outIdx + 2u, posB + sb, vec2(ub, vHi), colB, pdB, custom, vec3(0.0), vec2(ub, vHi));
                    writeVertex(outIdx + 3u, posA - sa, vec2(ua, vLo), colA, pdA, custom, vec3(0.0), vec2(ua, vLo));
                    writeVertex(outIdx + 4u, posB + sb, vec2(ub, vHi), colB, pdB, custom, vec3(0.0), vec2(ub, vHi));
                    writeVertex(outIdx + 5u, posB - sb, vec2(ub, vLo), colB, pdB, custom, vec3(0.0), vec2(ub, vLo));
                }
            }
            """;

    public static int compileComputeProgram(String source, String debugName) {
        int shader = GL20C.glCreateShader(GL43C.GL_COMPUTE_SHADER);
        if (shader == 0) return 0;
        GL20C.glShaderSource(shader, source);
        GL20C.glCompileShader(shader);
        if (GL20C.glGetShaderi(shader, GL20C.GL_COMPILE_STATUS) == 0) {
            String log = GL20C.glGetShaderInfoLog(shader, 4096);
            GL20C.glDeleteShader(shader);
            throw new IllegalStateException("Failed to compile " + debugName + ": " + log);
        }
        int prog = GL20C.glCreateProgram();
        if (prog == 0) {
            GL20C.glDeleteShader(shader);
            return 0;
        }
        GL20C.glAttachShader(prog, shader);
        GL20C.glLinkProgram(prog);
        GL20C.glDeleteShader(shader);
        if (GL20C.glGetProgrami(prog, GL20C.GL_LINK_STATUS) == 0) {
            String log = GL20C.glGetProgramInfoLog(prog, 4096);
            GL20C.glDeleteProgram(prog);
            throw new IllegalStateException("Failed to link " + debugName + ": " + log);
        }
        return prog;
    }
}
