package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderCapabilities;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import java.nio.ByteBuffer;
import java.util.List;
import org.lwjgl.util.shaderc.Shaderc;

/**
 * GLSL 450 compute shaders for the GPU-driven JSON particle engine, compiled once via LWJGL Shaderc
 * into dual Vulkan 1.2 + OpenGL 4.5 SPIR-V modules for LumenFX's cross-backend {@code ComputeRuntime}.
 */
public final class JsonGpuShaders {
    static final int SIM_WORKGROUP = 64;
    static final int SPRITE_WORKGROUP = 64;
    static final int RIBBON_WORKGROUP = 64;

    private static final String COMMON_STRUCTS = """
            struct EmitterDefGpu {
                vec4 startDirAndPad;
                vec4 velMinAndFlags;
                vec4 velMaxAndUvDist;
                vec4 accelAndNoiseFreq;
                vec4 noiseStrengthAndAngle;
                vec4 noiseScrollAndShapeType;
                vec4 shapeSizeAndAtlasRow;
                vec4 vfMinAndOffX;
                vec4 vfMaxAndOffY;
                vec4 vfSeedAndOffZ;
                uvec4 vfDimsAndOffset;
                uvec4 renderParams;
                uvec4 lutBase0;
                uvec4 lutBase1;
                uvec4 lutBase2;
                uvec4 lutBase3;
            };

            struct EmitterInstanceGpu {
                vec4 prevPosAndScaleX;
                vec4 curPosAndScaleY;
                vec4 quat;
                vec4 tint;
                vec4 timeAndScaleZ;
                uvec4 slotInfo;    // x=particleSlotBase, y=maxParticles, z=defIdx, w=spawnStartCursor
                uvec4 spawnInfo;   // x=spawnCount, y=ribbonGen, z=seedHash, w=flags (bit0=emitting, bit1=reset, bit2=paused)
                vec4 vfOriginOff;  // xyz=origin-adjusted vector field offset, w=emitterElapsedAge
            };

            struct ParticleStateGpu {
                vec4 posAndAge;    // xyz=pos (world-origin-rel or local), w=ageSeconds (<0 dead)
                vec4 velAndLife;   // xyz=vel, w=lifetimeSeconds
                vec4 sizeRotRand;  // x=width, y=height, z=rotation, w=random01
                uvec4 colorRibbon; // x=packHalf2x16(sr,sg), y=packHalf2x16(sb,sa), z=ribbonGen, w=birthSeq
            };

            const uint FLAG_LOCAL_SPACE = 1u << 0u;
            const uint FLAG_IS_RIBBON = 1u << 1u;
            const uint FLAG_ATTACH_HEAD = 1u << 2u;
            const uint FLAG_UV_DISTANCE = 1u << 3u;
            const uint FLAG_SCALE_SIZE_WITH_OWNER = 1u << 4u;
            const uint FLAG_HAS_VECTOR_FIELD = 1u << 5u;
            const uint FLAG_VF_SOURCE_COORDS = 1u << 6u;
            const uint FLAG_VF_TILE_X = 1u << 7u;
            const uint FLAG_VF_TILE_Y = 1u << 8u;
            const uint FLAG_VF_TILE_Z = 1u << 9u;
            const uint FLAG_VF_OWNER_SCALE = 1u << 10u;
            const uint FLAG_HAS_DISPLACEMENT_NOISE = 1u << 11u;
            const uint FLAG_SHAPE_SURFACE = 1u << 12u;
            const uint FLAG_COLOR_RANDOM_TIME = 1u << 13u;
            const uint FLAG_START_COLOR_RANDOM_TIME = 1u << 14u;
            """;

    private static final String COMMON_HELPERS = """
            uint pcgHash(uint v) {
                uint state = v * 747796405u + 2891336453u;
                uint word = ((state >> ((state >> 28u) + 4u)) ^ state) * 277803737u;
                return (word >> 22u) ^ word;
            }

            float rand01(inout uint state) {
                state = pcgHash(state);
                return float(state & 0x00ffffffu) * (1.0 / 16777216.0);
            }

            vec3 rotateQuat(vec4 q, vec3 v) {
                vec3 t = 2.0 * cross(q.xyz, v);
                return v + q.w * t + cross(q.xyz, t);
            }

            vec3 transformLocalToOrigin(EmitterInstanceGpu em, vec3 p) {
                vec3 scaled = p * vec3(em.prevPosAndScaleX.w, em.curPosAndScaleY.w, em.timeAndScaleZ.w);
                return em.curPosAndScaleY.xyz + rotateQuat(em.quat, scaled);
            }

            float sampleLut(uint lutBase, float t, float r) {
                float ft = clamp(t, 0.0, 1.0) * 63.0;
                uint i0 = uint(ft);
                uint i1 = min(i0 + 1u, 63u);
                float frac = ft - float(i0);
                vec2 s = mix(curveLut[lutBase + i0], curveLut[lutBase + i1], frac);
                return mix(s.x, s.y, r);
            }

            vec4 sampleColorLut(uint colorBase, float t, float r, bool randomTime) {
                float pos = randomTime ? r : t;
                float blend = randomTime ? 0.0 : r;
                return vec4(
                    sampleLut(colorBase + 0u, pos, blend),
                    sampleLut(colorBase + 64u, pos, blend),
                    sampleLut(colorBase + 128u, pos, blend),
                    sampleLut(colorBase + 192u, pos, blend)
                );
            }

            int vfWrapIndex(float value, int size, bool tile) {
                if (tile) {
                    value -= floor(value / float(size)) * float(size);
                }
                return clamp(int(value), 0, size - 1);
            }

            vec3 sampleVectorField(EmitterDefGpu def, uint flags, vec3 coord) {
                bool src = (flags & FLAG_VF_SOURCE_COORDS) != 0u;
                bool tx = (flags & FLAG_VF_TILE_X) != 0u;
                bool ty = (flags & FLAG_VF_TILE_Y) != 0u;
                bool tz = (flags & FLAG_VF_TILE_Z) != 0u;
                vec3 p = src ? vec3(coord.x * 100.0, coord.z * 100.0, coord.y * 100.0) : coord;
                bool tileA = tx;
                bool tileB = src ? tz : ty;
                bool tileC = src ? ty : tz;
                vec3 bMin = def.vfMinAndOffX.xyz;
                vec3 bMax = def.vfMaxAndOffY.xyz;
                vec3 dims = vec3(def.vfDimsAndOffset.xyz);
                vec3 inv = dims / max(bMax - bMin, vec3(1e-6));
                vec3 tc = (p - bMin) * inv - 0.5;
                vec3 fl = floor(tc);
                vec3 fr = tc - fl;
                int sx = int(def.vfDimsAndOffset.x);
                int sy = int(def.vfDimsAndOffset.y);
                int sz = int(def.vfDimsAndOffset.z);
                int x0 = vfWrapIndex(fl.x, sx, tileA);
                int x1 = vfWrapIndex(fl.x + 1.0, sx, tileA);
                int y0 = vfWrapIndex(fl.y, sy, tileB);
                int y1 = vfWrapIndex(fl.y + 1.0, sy, tileB);
                int z0 = vfWrapIndex(fl.z, sz, tileC);
                int z1 = vfWrapIndex(fl.z + 1.0, sz, tileC);
                uint base = def.vfDimsAndOffset.w;
                vec3 v000 = vfData[base + uint(x0 + sx * (y0 + sy * z0))].xyz;
                vec3 v100 = vfData[base + uint(x1 + sx * (y0 + sy * z0))].xyz;
                vec3 v010 = vfData[base + uint(x0 + sx * (y1 + sy * z0))].xyz;
                vec3 v110 = vfData[base + uint(x1 + sx * (y1 + sy * z0))].xyz;
                vec3 v001 = vfData[base + uint(x0 + sx * (y0 + sy * z1))].xyz;
                vec3 v101 = vfData[base + uint(x1 + sx * (y0 + sy * z1))].xyz;
                vec3 v011 = vfData[base + uint(x0 + sx * (y1 + sy * z1))].xyz;
                vec3 v111 = vfData[base + uint(x1 + sx * (y1 + sy * z1))].xyz;
                vec3 c00 = mix(v000, v100, fr.x);
                vec3 c10 = mix(v010, v110, fr.x);
                vec3 c01 = mix(v001, v101, fr.x);
                vec3 c11 = mix(v011, v111, fr.x);
                vec3 res = mix(mix(c00, c10, fr.y), mix(c01, c11, fr.y), fr.z);
                return src ? vec3(res.x, res.z, res.y) : res;
            }

            float hashNoise3(vec3 p) {
                vec3 i = floor(p);
                vec3 f = fract(p);
                vec3 u = f * f * (3.0 - 2.0 * f);
                float n000 = fract(sin(dot(i + vec3(0,0,0), vec3(127.1, 311.7, 74.7))) * 43758.5453);
                float n100 = fract(sin(dot(i + vec3(1,0,0), vec3(127.1, 311.7, 74.7))) * 43758.5453);
                float n010 = fract(sin(dot(i + vec3(0,1,0), vec3(127.1, 311.7, 74.7))) * 43758.5453);
                float n110 = fract(sin(dot(i + vec3(1,1,0), vec3(127.1, 311.7, 74.7))) * 43758.5453);
                float n001 = fract(sin(dot(i + vec3(0,0,1), vec3(127.1, 311.7, 74.7))) * 43758.5453);
                float n101 = fract(sin(dot(i + vec3(1,0,1), vec3(127.1, 311.7, 74.7))) * 43758.5453);
                float n011 = fract(sin(dot(i + vec3(0,1,1), vec3(127.1, 311.7, 74.7))) * 43758.5453);
                float n111 = fract(sin(dot(i + vec3(1,1,1), vec3(127.1, 311.7, 74.7))) * 43758.5453);
                float nx00 = mix(n000, n100, u.x);
                float nx10 = mix(n010, n110, u.x);
                float nx01 = mix(n001, n101, u.x);
                float nx11 = mix(n011, n111, u.x);
                return mix(mix(nx00, nx10, u.y), mix(nx01, nx11, u.y), u.z) * 2.0 - 1.0;
            }

            bool sphereInFrustum(vec3 relPos, float radius) {
                for (int i = 0; i < 6; i++) {
                    if (dot(frustumPlanes[i].xyz, relPos) + frustumPlanes[i].w < -radius) {
                        return false;
                    }
                }
                return true;
            }
            """;

    private static final String SIM_STEP_BODY = """
            layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;

            """ + COMMON_STRUCTS + """

            layout(LFX_BINDING(0), std140) uniform FrameUniforms {
                vec4 camPosRelAndTime;
                vec4 originDeltaAndDt;
                vec4 frustumPlanes[6];
                uvec4 counts; // x=emitterCount, y=simTileCount, z=unused, w=unused
            };
            layout(LFX_BINDING(1), std430) readonly buffer DefsBuffer { EmitterDefGpu defs[]; };
            layout(LFX_BINDING(2), std430) readonly buffer EmittersBuffer { EmitterInstanceGpu emitters[]; };
            layout(LFX_BINDING(3), std430) buffer ParticlesBuffer { ParticleStateGpu particles[]; };
            layout(LFX_BINDING(4), std430) readonly buffer CurveLutBuffer { vec2 curveLut[]; };
            layout(LFX_BINDING(5), std430) readonly buffer VfBuffer { vec4 vfData[]; };
            layout(LFX_BINDING(6), std430) readonly buffer SimTilesBuffer { uvec2 simTiles[]; }; // x=emIdx, y=localTileStart

            """ + COMMON_HELPERS + """

            vec3 sampleShapePosition(EmitterDefGpu def, uint flags, inout uint rng, out vec3 outDir) {
                uint shapeType = floatBitsToUint(def.noiseScrollAndShapeType.w);
                vec3 sz = def.shapeSizeAndAtlasRow.xyz;
                bool surface = (flags & FLAG_SHAPE_SURFACE) != 0u;
                outDir = def.startDirAndPad.xyz;
                if (shapeType == 0u) { // POINT
                    return vec3(0.0);
                } else if (shapeType == 1u) { // BOX
                    vec3 p = (vec3(rand01(rng), rand01(rng), rand01(rng)) * 2.0 - 1.0) * sz;
                    if (surface) {
                        uint face = pcgHash(rng) % 6u;
                        float sgn = (face & 1u) == 0u ? -1.0 : 1.0;
                        if (face < 2u) p.x = sgn * sz.x;
                        else if (face < 4u) p.y = sgn * sz.y;
                        else p.z = sgn * sz.z;
                    }
                    return p;
                } else if (shapeType == 2u || shapeType == 6u) { // SPHERE / HEMISPHERE
                    float u = rand01(rng) * 2.0 - 1.0;
                    if (shapeType == 6u) u = abs(u);
                    float theta = rand01(rng) * 6.28318530718;
                    float rad = sqrt(max(0.0, 1.0 - u * u));
                    vec3 dir = vec3(rad * cos(theta), u, rad * sin(theta));
                    float r = surface ? 1.0 : pow(rand01(rng), 1.0 / 3.0);
                    outDir = dir;
                    return dir * (sz * r);
                } else if (shapeType == 3u) { // CYLINDER
                    float theta = rand01(rng) * 6.28318530718;
                    float r = surface ? 1.0 : sqrt(rand01(rng));
                    float y = (rand01(rng) * 2.0 - 1.0) * sz.y;
                    vec3 dir = vec3(cos(theta), 0.0, sin(theta));
                    outDir = dir;
                    return vec3(dir.x * sz.x * r, y, dir.z * sz.z * r);
                } else if (shapeType == 4u) { // CONE
                    float theta = rand01(rng) * 6.28318530718;
                    float h = rand01(rng) * sz.y;
                    float radAtH = sz.x + h * tan(def.noiseStrengthAndAngle.w);
                    float r = surface ? radAtH : sqrt(rand01(rng)) * radAtH;
                    vec3 dir = normalize(vec3(cos(theta) * sin(def.noiseStrengthAndAngle.w), cos(def.noiseStrengthAndAngle.w), sin(theta) * sin(def.noiseStrengthAndAngle.w)));
                    outDir = dir;
                    return vec3(cos(theta) * r, h, sin(theta) * r);
                } else if (shapeType == 5u) { // CIRCLE
                    float theta = rand01(rng) * 6.28318530718;
                    float r = surface ? 1.0 : sqrt(rand01(rng));
                    vec3 dir = vec3(cos(theta), 0.0, sin(theta));
                    outDir = dir;
                    return vec3(dir.x * sz.x * r, 0.0, dir.z * sz.z * r);
                } else if (shapeType == 7u) { // EDGE
                    return vec3((rand01(rng) * 2.0 - 1.0) * sz.x, 0.0, 0.0);
                } else { // BOX_EDGE
                    uint edge = pcgHash(rng) % 12u;
                    float t = rand01(rng) * 2.0 - 1.0;
                    float s1 = ((edge & 1u) == 0u) ? -1.0 : 1.0;
                    float s2 = ((edge & 2u) == 0u) ? -1.0 : 1.0;
                    if (edge < 4u) return vec3(t * sz.x, s1 * sz.y, s2 * sz.z);
                    if (edge < 8u) return vec3(s1 * sz.x, t * sz.y, s2 * sz.z);
                    return vec3(s1 * sz.x, s2 * sz.y, t * sz.z);
                }
            }

            void integrateParticle(EmitterDefGpu def, EmitterInstanceGpu em, uint flags,
                                   inout vec3 pos, inout vec3 vel, inout float rot,
                                   float ageStart, float life, float pRand, float totalStep) {
                const float MAX_SUBSTEP = 1.0 / 60.0;
                float remaining = totalStep;
                float age = ageStart;
                bool hasVf = (flags & FLAG_HAS_VECTOR_FIELD) != 0u;
                bool vfOwnerScale = (flags & FLAG_VF_OWNER_SCALE) != 0u;
                float ownerScale = max(1e-4, abs(em.prevPosAndScaleX.w));
                float freq = def.accelAndNoiseFreq.w;
                vec3 vfStrength = def.noiseStrengthAndAngle.xyz;

                while (remaining > 1e-6) {
                    float stepDt = min(remaining, MAX_SUBSTEP);
                    float midNorm = clamp((age + stepDt * 0.5) / max(life, 1e-5), 0.0, 1.0);
                    vec3 acc = def.accelAndNoiseFreq.xyz + vec3(
                        sampleLut(def.lutBase3.x, midNorm, pRand),
                        sampleLut(def.lutBase3.y, midNorm, pRand),
                        sampleLut(def.lutBase3.z, midNorm, pRand)
                    );
                    if (hasVf) {
                        float sc = vfOwnerScale ? ownerScale : 1.0;
                        vec3 vfCoord = (pos / sc + em.vfOriginOff.xyz) * freq;
                        acc += sampleVectorField(def, flags, vfCoord) * vfStrength;
                    }
                    float drag = max(0.0, sampleLut(def.lutBase1.z, midNorm, pRand));
                    float decay = exp(-drag * stepDt);
                    float dragFactor = drag > 1e-5 ? (1.0 - decay) / drag : stepDt;
                    vec3 nextVel = vel * decay + acc * dragFactor;
                    vec3 velOverLife = vec3(
                        sampleLut(def.lutBase2.x, midNorm, pRand),
                        sampleLut(def.lutBase2.y, midNorm, pRand),
                        sampleLut(def.lutBase2.z, midNorm, pRand)
                    );
                    pos += (vel + nextVel) * (stepDt * 0.5) + velOverLife * stepDt;
                    rot += sampleLut(def.lutBase1.x, midNorm, pRand) * stepDt;
                    vel = nextVel;
                    age += stepDt;
                    remaining -= stepDt;
                }
            }

            void main() {
                uint wg = gl_WorkGroupID.x;
                if (wg >= counts.y) return;

                uvec2 tile = simTiles[wg];
                uint emIdx = tile.x;
                if (emIdx >= counts.x) return;

                EmitterInstanceGpu em = emitters[emIdx];
                uint localSlot = tile.y + gl_LocalInvocationIndex;
                uint maxP = em.slotInfo.y;
                if (localSlot >= maxP) return;
                uint gid = em.slotInfo.x + localSlot;

                uint emFlags = em.spawnInfo.w;
                ParticleStateGpu p = particles[gid];
                if ((emFlags & 2u) != 0u) { // firstFrameReset
                    p.posAndAge = vec4(0.0, 0.0, 0.0, -1.0);
                    p.velAndLife = vec4(0.0);
                    p.sizeRotRand = vec4(0.0);
                    p.colorRibbon = uvec4(0u);
                }

                EmitterDefGpu def = defs[em.slotInfo.z];
                uint defFlags = floatBitsToUint(def.velMinAndFlags.w);
                bool localSpace = (defFlags & FLAG_LOCAL_SPACE) != 0u;

                // Shift existing world-space particles if floating origin shifted
                if (!localSpace && p.posAndAge.w >= 0.0) {
                    p.posAndAge.xyz -= originDeltaAndDt.xyz;
                }

                bool paused = (emFlags & 4u) != 0u;
                float dt = paused ? 0.0 : originDeltaAndDt.w;

                // Check if this slot is newly spawned this frame
                uint spawnCount = em.spawnInfo.x;
                uint spawnStart = em.slotInfo.w;
                bool spawnedHere = false;
                uint spawnOrdinal = 0u;
                if (spawnCount > 0u) {
                    // Check if localSlot is in ring range [spawnStart, spawnStart + spawnCount) mod maxP
                    uint startMod = spawnStart % maxP;
                    uint dist = (localSlot >= startMod) ? (localSlot - startMod) : (localSlot + maxP - startMod);
                    if (dist < spawnCount) {
                        // In case spawnCount > maxP, take the latest ordinal landing on this slot
                        uint wraps = (spawnCount - 1u - dist) / maxP;
                        spawnOrdinal = dist + wraps * maxP;
                        spawnedHere = true;
                    }
                }

                if (spawnedHere) {
                    uint birthSeq = spawnStart + spawnOrdinal;
                    uint rng = pcgHash(em.spawnInfo.z ^ (birthSeq * 2654435761u) ^ 0x9e3779b9u);
                    float frac = (float(spawnOrdinal) + 0.5) / float(max(spawnCount, 1u));
                    float subAge = dt * (1.0 - frac);
                    float emNorm = em.timeAndScaleZ.x;
                    float life = max(1e-4, sampleLut(def.lutBase0.x, emNorm, rand01(rng)));
                    float w = sampleLut(def.lutBase0.y, emNorm, rand01(rng));
                    float h = sampleLut(def.lutBase0.z, emNorm, rand01(rng));
                    float rot = sampleLut(def.lutBase0.w, emNorm, rand01(rng));
                    float pRand = rand01(rng);
                    vec4 startCol = sampleColorLut(def.lutBase3.w, emNorm, rand01(rng), (defFlags & FLAG_START_COLOR_RANDOM_TIME) != 0u);

                    vec3 shapeDir;
                    vec3 shapeLocal = sampleShapePosition(def, defFlags, rng, shapeDir);
                    float startSpd = sampleLut(def.lutBase1.y, emNorm, rand01(rng));
                    vec3 randVel = mix(def.velMinAndFlags.xyz, def.velMaxAndUvDist.xyz, vec3(rand01(rng), rand01(rng), rand01(rng)));
                    vec3 velLocal = shapeDir * startSpd + randVel;

                    vec3 spawnPos;
                    vec3 spawnVel;
                    if (localSpace) {
                        spawnPos = shapeLocal;
                        spawnVel = velLocal;
                    } else {
                        vec3 emPos = mix(em.prevPosAndScaleX.xyz, em.curPosAndScaleY.xyz, frac);
                        vec3 scaleVec = vec3(em.prevPosAndScaleX.w, em.curPosAndScaleY.w, em.timeAndScaleZ.w);
                        spawnPos = emPos + rotateQuat(em.quat, shapeLocal * scaleVec);
                        spawnVel = rotateQuat(em.quat, velLocal * scaleVec);
                    }

                    if (subAge > 1e-6 && subAge < life) {
                        integrateParticle(def, em, defFlags, spawnPos, spawnVel, rot, 0.0, life, pRand, subAge);
                    }

                    p.posAndAge = vec4(spawnPos, subAge >= life ? -1.0 : subAge);
                    p.velAndLife = vec4(spawnVel, life);
                    p.sizeRotRand = vec4(w, h, rot, pRand);
                    p.colorRibbon = uvec4(packHalf2x16(startCol.rg), packHalf2x16(startCol.ba), em.spawnInfo.y, birthSeq);
                    particles[gid] = p;
                    return;
                }

                // Existing particle advance
                if (p.posAndAge.w >= 0.0) {
                    float age = p.posAndAge.w;
                    float life = p.velAndLife.w;
                    if (dt > 0.0) {
                        if (age + dt >= life) {
                            p.posAndAge.w = -1.0;
                        } else {
                            vec3 pos = p.posAndAge.xyz;
                            vec3 vel = p.velAndLife.xyz;
                            float rot = p.sizeRotRand.z;
                            integrateParticle(def, em, defFlags, pos, vel, rot, age, life, p.sizeRotRand.w, dt);
                            p.posAndAge = vec4(pos, age + dt);
                            p.velAndLife.xyz = vel;
                            p.sizeRotRand.z = rot;
                        }
                    }
                    particles[gid] = p;
                }
            }
            """;

    private static final String EMIT_SPRITES_BODY = """
            layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;

            """ + COMMON_STRUCTS + """

            layout(LFX_BINDING(0), std140) uniform FrameUniforms {
                vec4 camPosRelAndTime;
                vec4 originDeltaAndDt;
                vec4 frustumPlanes[6];
                uvec4 counts; // x=totalEmitterCount, y=totalSpriteTileCount, z=poolCount, w=unused
            };
            layout(LFX_BINDING(1), std430) readonly buffer DefsBuffer { EmitterDefGpu defs[]; };
            layout(LFX_BINDING(2), std430) readonly buffer EmittersBuffer { EmitterInstanceGpu emitters[]; };
            layout(LFX_BINDING(3), std430) readonly buffer ParticlesBuffer { ParticleStateGpu particles[]; };
            layout(LFX_BINDING(4), std430) readonly buffer CurveLutBuffer { vec2 curveLut[]; };
            layout(LFX_BINDING(5), std430) readonly buffer PoolTilesBuffer { uvec2 poolTiles[]; }; // x=emIdx, y=(poolIdx<<16)|localTileStart
            layout(LFX_BINDING(6), std430) writeonly buffer OutVerticesBuffer { float outVerts[]; };
            layout(LFX_BINDING(7), std430) buffer DrawCmdBuffer { uint drawCmd[]; }; // 4 uints per pool: [vertexCount, instanceCount, firstVertex, firstInstance]
            layout(LFX_BINDING(8), std430) readonly buffer PoolMetaBuffer { uvec4 poolMeta[]; }; // x=vertexBaseInstances, y=maxOutputInstances, z=drawCmdBaseUints, w=0

            // Dummy binding alias so COMMON_HELPERS compiles cleanly without vfData
            vec4 vfData[1];

            """ + COMMON_HELPERS + """

            vec4 computeAtlasRect(int frame, int cols, int rows, int selectedRow) {
                int total = (selectedRow >= 0) ? cols : (cols * rows);
                int idx = frame % total;
                if (idx < 0) idx += total;
                int col = idx % cols;
                int row = (selectedRow >= 0) ? selectedRow : (idx / cols);
                float u0 = float(col) / float(cols);
                float v0 = float(row) / float(rows);
                float u1 = float(col + 1) / float(cols);
                float v1 = float(row + 1) / float(rows);
                return vec4(u0, v0, u1, v1);
            }

            void main() {
                uint wg = gl_WorkGroupID.x;
                if (wg >= counts.y) return;

                uvec2 tile = poolTiles[wg];
                EmitterInstanceGpu em = emitters[tile.x];
                uint localSlot = (tile.y & 0xffffu) + gl_LocalInvocationIndex;
                uint poolIdx = tile.y >> 16u;
                uint maxP = em.slotInfo.y;
                uint liveCand = min(em.slotInfo.w + em.spawnInfo.x, maxP);
                if (localSlot >= liveCand) return;

                ParticleStateGpu p = particles[em.slotInfo.x + localSlot];
                if (p.posAndAge.w < 0.0) return;

                float life = max(p.velAndLife.w, 1e-5);
                float ageNorm = clamp(p.posAndAge.w / life, 0.0, 1.0);
                EmitterDefGpu def = defs[em.slotInfo.z];
                uint defFlags = floatBitsToUint(def.velMinAndFlags.w);

                vec3 posOrigin = p.posAndAge.xyz;
                if ((defFlags & FLAG_HAS_DISPLACEMENT_NOISE) != 0u) {
                    vec3 freqPos = posOrigin * def.accelAndNoiseFreq.w + def.noiseScrollAndShapeType.xyz * p.posAndAge.w;
                    float pr = p.sizeRotRand.w;
                    posOrigin += def.noiseStrengthAndAngle.xyz * vec3(
                        hashNoise3(freqPos + vec3(pr * 31.0, 0.0, 0.0)),
                        hashNoise3(freqPos + vec3(0.0, pr * 47.0, 0.0)),
                        hashNoise3(freqPos + vec3(0.0, 0.0, pr * 61.0))
                    );
                }
                if ((defFlags & FLAG_LOCAL_SPACE) != 0u) {
                    posOrigin = transformLocalToOrigin(em, posOrigin);
                }
                vec3 relPos = posOrigin - camPosRelAndTime.xyz;

                float sizeScale = sampleLut(def.lutBase1.w, ageNorm, p.sizeRotRand.w);
                float ownerW = ((defFlags & FLAG_LOCAL_SPACE) != 0u || (defFlags & FLAG_SCALE_SIZE_WITH_OWNER) != 0u) ? abs(em.prevPosAndScaleX.w) : 1.0;
                float ownerH = ((defFlags & FLAG_LOCAL_SPACE) != 0u || (defFlags & FLAG_SCALE_SIZE_WITH_OWNER) != 0u) ? abs(em.curPosAndScaleY.w) : 1.0;
                float w = p.sizeRotRand.x * sizeScale * ownerW;
                float h = p.sizeRotRand.y * sizeScale * ownerH;
                float radius = max(abs(w), abs(h)) * 1.5;
                if (radius <= 1e-5 || !sphereInFrustum(relPos, radius)) return;

                vec4 startCol = vec4(unpackHalf2x16(p.colorRibbon.x), unpackHalf2x16(p.colorRibbon.y));
                vec4 lifeCol = sampleColorLut(def.lutBase3.w + 256u, ageNorm, p.sizeRotRand.w, (defFlags & FLAG_COLOR_RANDOM_TIME) != 0u);
                vec4 col = startCol * lifeCol * em.tint;
                if (col.a <= 1e-4 && (col.r + col.g + col.b) <= 1e-4) return;

                uvec4 meta = poolMeta[poolIdx];
                uint cmdInstSlot = meta.z + 1u;
                uint localOut = atomicAdd(drawCmd[cmdInstSlot], 1u);
                if (localOut >= meta.y) {
                    atomicAdd(drawCmd[cmdInstSlot], 0xffffffffu);
                    return;
                }
                uint outIdx = meta.x + localOut;

                uint cols = def.renderParams.w >> 16u;
                uint rows = def.renderParams.w & 0xffffu;
                int atlasRow = floatBitsToInt(def.shapeSizeAndAtlasRow.w);
                float phase = sampleLut(def.lutBase2.w, ageNorm, p.sizeRotRand.w);
                int frame0 = int(floor(phase));
                float frac = phase - float(frame0);
                vec4 uv0 = computeAtlasRect(frame0, int(cols), int(rows), atlasRow);
                vec4 uv1 = computeAtlasRect(frame0 + 1, int(cols), int(rows), atlasRow);

                uint customBase = def.lutBase3.w + 512u;
                float c0 = sampleLut(customBase + 0u, ageNorm, p.sizeRotRand.w);
                float c1 = sampleLut(customBase + 64u, ageNorm, p.sizeRotRand.w);
                float c2 = sampleLut(customBase + 128u, ageNorm, p.sizeRotRand.w);
                float c3 = sampleLut(customBase + 192u, ageNorm, p.sizeRotRand.w);

                uint o = outIdx * 48u;
                outVerts[o + 0u] = relPos.x;
                outVerts[o + 1u] = relPos.y;
                outVerts[o + 2u] = relPos.z;
                outVerts[o + 3u] = w;
                outVerts[o + 4u] = h;
                outVerts[o + 5u] = p.sizeRotRand.z;
                outVerts[o + 6u] = uv0.x;
                outVerts[o + 7u] = uv0.y;
                outVerts[o + 8u] = uv0.z;
                outVerts[o + 9u] = uv0.w;
                outVerts[o + 10u] = col.r;
                outVerts[o + 11u] = col.g;
                outVerts[o + 12u] = col.b;
                outVerts[o + 13u] = col.a;
                outVerts[o + 14u] = ageNorm;
                outVerts[o + 15u] = p.sizeRotRand.w;
                outVerts[o + 16u] = life;
                outVerts[o + 17u] = camPosRelAndTime.w - p.posAndAge.w;
                outVerts[o + 18u] = c0;
                outVerts[o + 19u] = c1;
                outVerts[o + 20u] = c2;
                outVerts[o + 21u] = c3;
                outVerts[o + 22u] = uv1.x;
                outVerts[o + 23u] = uv1.y;
                outVerts[o + 24u] = uv1.z;
                outVerts[o + 25u] = uv1.w;
                outVerts[o + 26u] = frac;
                outVerts[o + 27u] = 0.0;
                outVerts[o + 28u] = 0.0;
                outVerts[o + 29u] = 0.0;
                outVerts[o + 30u] = 15.0;
                for (uint k = 31u; k < 48u; k++) outVerts[o + k] = 0.0;
                outVerts[o + 43u] = 0.5;
                outVerts[o + 44u] = 0.5;
            }
            """;

    private static final String EMIT_RIBBONS_BODY = """
            layout(local_size_x = 64, local_size_y = 1, local_size_z = 1) in;

            """ + COMMON_STRUCTS + """

            layout(LFX_BINDING(0), std140) uniform FrameUniforms {
                vec4 camPosRelAndTime;
                vec4 originDeltaAndDt;
                vec4 frustumPlanes[6];
                uvec4 counts; // x=totalRibbonEmitterCount, y=unused, z=poolCount, w=unused
            };
            layout(LFX_BINDING(1), std430) readonly buffer DefsBuffer { EmitterDefGpu defs[]; };
            layout(LFX_BINDING(2), std430) readonly buffer EmittersBuffer { EmitterInstanceGpu emitters[]; };
            layout(LFX_BINDING(3), std430) readonly buffer ParticlesBuffer { ParticleStateGpu particles[]; };
            layout(LFX_BINDING(4), std430) readonly buffer CurveLutBuffer { vec2 curveLut[]; };
            layout(LFX_BINDING(5), std430) readonly buffer PoolEmittersBuffer { uvec2 poolEmitters[]; }; // x=emIdx, y=poolIdx
            layout(LFX_BINDING(6), std430) writeonly buffer OutVerticesBuffer { float outVerts[]; };
            layout(LFX_BINDING(7), std430) buffer DrawCmdBuffer { uint drawCmd[]; };
            layout(LFX_BINDING(8), std430) readonly buffer PoolMetaBuffer { uvec4 poolMeta[]; }; // x=vertexBaseInstances, y=maxOutputInstances, z=drawCmdBaseUints, w=0

            vec4 vfData[1];

            """ + COMMON_HELPERS + """

            shared vec4 sPosW[258];      // xyz=camRelPos, w=width
            shared vec4 sColor[258];     // rgba
            shared vec4 sParticle[258];  // x=ageNorm, y=random, z=life, w=born
            shared vec4 sCustom[258];    // c0..c3
            shared uint sRibbonGen[258];
            shared float sDist[258];
            shared uint sStripStart[258];
            shared uint sStripEnd[258];
            shared uint sSegMap[258];    // raw node index a for each raw segment (a -> a+1)
            shared uint sRawCount;
            shared uint sRawSegCount;
            shared uint sBaseOut;
            shared uint sSubdivisions;
            shared float sTotalStripLen[258];

            vec3 catmullRom(vec3 p0, vec3 p1, vec3 p2, vec3 p3, float t) {
                float t2 = t * t;
                float t3 = t2 * t;
                return 0.5 * (
                    (2.0 * p1) +
                    (-p0 + p2) * t +
                    (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t2 +
                    (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t3
                );
            }

            vec3 catmullRomTangent(vec3 p0, vec3 p1, vec3 p2, vec3 p3, float t) {
                float t2 = t * t;
                return 0.5 * (
                    (-p0 + p2) +
                    2.0 * (2.0 * p0 - 5.0 * p1 + 4.0 * p2 - p3) * t +
                    3.0 * (-p0 + 3.0 * p1 - 3.0 * p2 + p3) * t2
                );
            }

            vec3 computeSide(vec3 relPos, vec3 tangent, float width) {
                vec3 viewDir = -relPos;
                vec3 side = cross(tangent, viewDir);
                float sq = dot(side, side);
                if (sq < 1e-10) {
                    side = cross(tangent, vec3(0.0, 1.0, 0.0));
                    sq = dot(side, side);
                }
                if (sq < 1e-10) {
                    side = cross(tangent, vec3(1.0, 0.0, 0.0));
                    sq = dot(side, side);
                }
                if (sq > 1e-12) {
                    side *= inversesqrt(sq);
                } else {
                    side = vec3(1.0, 0.0, 0.0);
                }
                return side * (width * 0.5);
            }

            void main() {
                uint wg = gl_WorkGroupID.x;
                if (wg >= counts.x) return;
                uint lid = gl_LocalInvocationIndex;

                uvec2 work = poolEmitters[wg];
                uint emIdx = work.x;
                uint poolIdx = work.y;
                EmitterInstanceGpu em = emitters[emIdx];
                EmitterDefGpu def = defs[em.slotInfo.z];
                uint defFlags = floatBitsToUint(def.velMinAndFlags.w);
                uint maxP = min(em.slotInfo.y, 256u);
                uint slotBase = em.slotInfo.x;
                uint endCursor = em.slotInfo.w + em.spawnInfo.x;
                uint nCand = min(endCursor, maxP);
                uint oldestSeq = (endCursor > maxP) ? (endCursor - maxP) : 0u;

                // Thread 0 compacts live nodes in strict birth order & computes bounds/arc lengths
                if (lid == 0u) {
                    uint outN = 0u;
                    uint newestSlot = 0u;
                    vec3 bMin = vec3(1e20);
                    vec3 bMax = vec3(-1e20);
                    float maxW = 0.0;
                    float ownerW = ((defFlags & FLAG_LOCAL_SPACE) != 0u || (defFlags & FLAG_SCALE_SIZE_WITH_OWNER) != 0u)
                            ? abs(em.prevPosAndScaleX.w) : 1.0;

                    for (uint i = 0u; i < nCand; i++) {
                        uint slot = slotBase + ((oldestSeq + i) % maxP);
                        ParticleStateGpu p = particles[slot];
                        if (p.posAndAge.w < 0.0) continue;
                        newestSlot = slot;

                        float life = max(p.velAndLife.w, 1e-5);
                        float ageNorm = clamp(p.posAndAge.w / life, 0.0, 1.0);
                        vec3 posOrigin = p.posAndAge.xyz;
                        if ((defFlags & FLAG_LOCAL_SPACE) != 0u) {
                            posOrigin = transformLocalToOrigin(em, posOrigin);
                        }
                        vec3 relPos = posOrigin - camPosRelAndTime.xyz;
                        float width = p.sizeRotRand.x * sampleLut(def.lutBase1.w, ageNorm, p.sizeRotRand.w) * ownerW;
                        vec4 startCol = vec4(unpackHalf2x16(p.colorRibbon.x), unpackHalf2x16(p.colorRibbon.y));
                        vec4 lifeCol = sampleColorLut(def.lutBase3.w + 256u, ageNorm, p.sizeRotRand.w, (defFlags & FLAG_COLOR_RANDOM_TIME) != 0u);
                        vec4 col = startCol * lifeCol * em.tint;
                        uint customBase = def.lutBase3.w + 512u;
                        vec4 cust = vec4(
                            sampleLut(customBase + 0u, ageNorm, p.sizeRotRand.w),
                            sampleLut(customBase + 64u, ageNorm, p.sizeRotRand.w),
                            sampleLut(customBase + 128u, ageNorm, p.sizeRotRand.w),
                            sampleLut(customBase + 192u, ageNorm, p.sizeRotRand.w)
                        );

                        sPosW[outN] = vec4(relPos, width);
                        sColor[outN] = col;
                        sParticle[outN] = vec4(ageNorm, p.sizeRotRand.w, life, camPosRelAndTime.w - p.posAndAge.w);
                        sCustom[outN] = cust;
                        sRibbonGen[outN] = p.colorRibbon.z;
                        bMin = min(bMin, relPos);
                        bMax = max(bMax, relPos);
                        maxW = max(maxW, abs(width));
                        outN++;
                    }

                    // Attach head node at current emitter pose if enabled
                    if (outN > 0u && (defFlags & FLAG_ATTACH_HEAD) != 0u) {
                        uint newest = outN - 1u;
                        vec3 headRel = em.curPosAndScaleY.xyz - camPosRelAndTime.xyz;
                        if (length(headRel - sPosW[newest].xyz) > 1e-5) {
                            float pRand = sParticle[newest].y;
                            ParticleStateGpu np = particles[newestSlot];
                            float headW = np.sizeRotRand.x * sampleLut(def.lutBase1.w, 0.0, pRand) * ownerW;
                            vec4 startCol = vec4(unpackHalf2x16(np.colorRibbon.x), unpackHalf2x16(np.colorRibbon.y));
                            vec4 lifeCol = sampleColorLut(def.lutBase3.w + 256u, 0.0, pRand, (defFlags & FLAG_COLOR_RANDOM_TIME) != 0u);
                            uint customBase = def.lutBase3.w + 512u;
                            sPosW[outN] = vec4(headRel, headW);
                            sColor[outN] = startCol * lifeCol * em.tint;
                            sParticle[outN] = vec4(0.0, pRand, sParticle[newest].z, camPosRelAndTime.w);
                            sCustom[outN] = vec4(
                                sampleLut(customBase + 0u, 0.0, pRand),
                                sampleLut(customBase + 64u, 0.0, pRand),
                                sampleLut(customBase + 128u, 0.0, pRand),
                                sampleLut(customBase + 192u, 0.0, pRand)
                            );
                            sRibbonGen[outN] = sRibbonGen[newest];
                            bMin = min(bMin, headRel);
                            bMax = max(bMax, headRel);
                            maxW = max(maxW, abs(headW));
                            outN++;
                        }
                    }

                    sRawCount = outN;
                    sRawSegCount = 0u;
                    sBaseOut = 0u;
                    sSubdivisions = max(1u, def.renderParams.y);

                    if (outN >= 2u) {
                        vec3 center = (bMin + bMax) * 0.5;
                        float radius = length(bMax - center) + maxW;
                        if (sphereInFrustum(center, radius)) {
                            uint rawSegs = 0u;
                            uint first = 0u;
                            while (first < outN) {
                                uint last = first + 1u;
                                uint gen = sRibbonGen[first];
                                while (last < outN && sRibbonGen[last] == gen) last++;
                                if (last - first >= 2u) {
                                    float accDist = 0.0;
                                    sDist[first] = 0.0;
                                    for (uint k = first + 1u; k < last; k++) {
                                        accDist += length(sPosW[k].xyz - sPosW[k - 1u].xyz);
                                        sDist[k] = accDist;
                                    }
                                    if (accDist > 1e-6) {
                                        for (uint k = first; k + 1u < last; k++) {
                                            if (length(sPosW[k + 1u].xyz - sPosW[k].xyz) > 1e-6) {
                                                sSegMap[rawSegs] = k;
                                                sStripStart[rawSegs] = first;
                                                sStripEnd[rawSegs] = last - 1u;
                                                sTotalStripLen[rawSegs] = accDist;
                                                rawSegs++;
                                            }
                                        }
                                    }
                                }
                                first = last;
                            }
                            if (rawSegs > 0u) {
                                uvec4 meta = poolMeta[poolIdx];
                                uint cmdInstSlot = meta.z + 1u;
                                uint totalOut = rawSegs * sSubdivisions;
                                uint reserved = atomicAdd(drawCmd[cmdInstSlot], totalOut);
                                if (reserved + totalOut <= meta.y) {
                                    sRawSegCount = rawSegs;
                                    sBaseOut = meta.x + reserved;
                                } else {
                                    // Roll back overflow reservation
                                    atomicAdd(drawCmd[cmdInstSlot], 0u - totalOut);
                                }
                            }
                        }
                    }
                }
                barrier();

                uint rawSegs = sRawSegCount;
                if (rawSegs == 0u) return;

                uint subdiv = sSubdivisions;
                uint totalOut = rawSegs * subdiv;
                uint baseOut = sBaseOut;
                bool uvByDist = (defFlags & FLAG_UV_DISTANCE) != 0u;
                float uvDistDenom = max(def.velMaxAndUvDist.w, 1e-5);

                for (uint idx = lid; idx < totalOut; idx += 64u) {
                    uint rawIdx = idx / subdiv;
                    uint subStep = idx % subdiv;
                    uint a = sSegMap[rawIdx];
                    uint b = a + 1u;
                    uint first = sStripStart[rawIdx];
                    uint lastIdx = sStripEnd[rawIdx];
                    uint before = (a > first) ? (a - 1u) : first;
                    uint after = (b < lastIdx) ? (b + 1u) : lastIdx;

                    float t0 = float(subStep) / float(subdiv);
                    float t1 = float(subStep + 1u) / float(subdiv);

                    vec3 pBefore = sPosW[before].xyz;
                    vec3 pA = sPosW[a].xyz;
                    vec3 pB = sPosW[b].xyz;
                    vec3 pAfter = sPosW[after].xyz;

                    vec3 pos0 = catmullRom(pBefore, pA, pB, pAfter, t0);
                    vec3 pos1 = catmullRom(pBefore, pA, pB, pAfter, t1);
                    vec3 tan0 = catmullRomTangent(pBefore, pA, pB, pAfter, t0);
                    vec3 tan1 = catmullRomTangent(pBefore, pA, pB, pAfter, t1);
                    if (dot(tan0, tan0) < 1e-10) tan0 = pos1 - pos0;
                    if (dot(tan1, tan1) < 1e-10) tan1 = pos1 - pos0;

                    float w0 = mix(sPosW[a].w, sPosW[b].w, t0);
                    float w1 = mix(sPosW[a].w, sPosW[b].w, t1);
                    vec3 side0 = computeSide(pos0, tan0, w0);
                    vec3 side1 = computeSide(pos1, tan1, w1);
                    if (dot(side0, side1) < 0.0) side1 = -side1;

                    float stripLen = sTotalStripLen[rawIdx];
                    float d0 = mix(sDist[a], sDist[b], t0);
                    float d1 = mix(sDist[a], sDist[b], t1);
                    float denom0 = uvByDist ? uvDistDenom : stripLen;

                    vec4 col0 = mix(sColor[a], sColor[b], t0);
                    vec4 col1 = mix(sColor[a], sColor[b], t1);
                    vec4 part0 = mix(sParticle[a], sParticle[b], t0);
                    vec4 part1 = mix(sParticle[a], sParticle[b], t1);
                    part0.y = sParticle[a].y;
                    part1.y = (subStep + 1u == subdiv) ? sParticle[b].y : sParticle[a].y;
                    vec4 cust0 = mix(sCustom[a], sCustom[b], t0);
                    vec4 cust1 = mix(sCustom[a], sCustom[b], t1);

                    uint o = (baseOut + idx) * 59u;
                    outVerts[o + 0u] = pos0.x; outVerts[o + 1u] = pos0.y; outVerts[o + 2u] = pos0.z;
                    outVerts[o + 3u] = pos1.x; outVerts[o + 4u] = pos1.y; outVerts[o + 5u] = pos1.z;
                    outVerts[o + 6u] = side0.x; outVerts[o + 7u] = side0.y; outVerts[o + 8u] = side0.z;
                    outVerts[o + 9u] = side1.x; outVerts[o + 10u] = side1.y; outVerts[o + 11u] = side1.z;
                    outVerts[o + 12u] = d0 / denom0;
                    outVerts[o + 13u] = d1 / denom0;
                    outVerts[o + 14u] = d0 / stripLen;
                    outVerts[o + 15u] = d1 / stripLen;
                    outVerts[o + 16u] = 1.0; outVerts[o + 17u] = 0.0;
                    outVerts[o + 18u] = 1.0; outVerts[o + 19u] = 0.0;
                    outVerts[o + 20u] = col0.r; outVerts[o + 21u] = col0.g; outVerts[o + 22u] = col0.b; outVerts[o + 23u] = col0.a;
                    outVerts[o + 24u] = part0.x; outVerts[o + 25u] = part0.y; outVerts[o + 26u] = part0.z; outVerts[o + 27u] = part0.w;
                    outVerts[o + 28u] = cust0.x; outVerts[o + 29u] = cust0.y; outVerts[o + 30u] = cust0.z; outVerts[o + 31u] = cust0.w;
                    outVerts[o + 32u] = col1.r; outVerts[o + 33u] = col1.g; outVerts[o + 34u] = col1.b; outVerts[o + 35u] = col1.a;
                    outVerts[o + 36u] = part1.x; outVerts[o + 37u] = part1.y; outVerts[o + 38u] = part1.z; outVerts[o + 39u] = part1.w;
                    outVerts[o + 40u] = cust1.x; outVerts[o + 41u] = cust1.y; outVerts[o + 42u] = cust1.z; outVerts[o + 43u] = cust1.w;
                    outVerts[o + 44u] = 15.0;
                    outVerts[o + 45u] = 1.0; outVerts[o + 46u] = 0.0; outVerts[o + 47u] = 1.0; outVerts[o + 48u] = 0.0;
                    outVerts[o + 49u] = 1.0; outVerts[o + 50u] = 0.0; outVerts[o + 51u] = 1.0; outVerts[o + 52u] = 0.0;
                    outVerts[o + 53u] = pos0.x; outVerts[o + 54u] = pos0.y; outVerts[o + 55u] = pos0.z;
                    outVerts[o + 56u] = pos1.x; outVerts[o + 57u] = pos1.y; outVerts[o + 58u] = pos1.z;
                }
            }
            """;

    private final ShaderProgram simStep;
    private final ShaderProgram emitSprites;
    private final ShaderProgram emitRibbons;

    private static volatile JsonGpuShaders cached;

    private JsonGpuShaders(ShaderProgram simStep, ShaderProgram emitSprites, ShaderProgram emitRibbons) {
        this.simStep = simStep;
        this.emitSprites = emitSprites;
        this.emitRibbons = emitRibbons;
    }

    public static JsonGpuShaders compileAll() {
        JsonGpuShaders existing = cached;
        if (existing != null) return existing;
        synchronized (JsonGpuShaders.class) {
            if (cached != null) return cached;
            ShaderProgram sim = buildProgram("LumenFXJsonSimStep", SIM_STEP_BODY, SIM_WORKGROUP, List.of(
                    new ShaderBinding.UniformBuffer("FrameUniforms", 0, 0, 0),
                    new ShaderBinding.StorageBuffer("DefsBuffer", ComputeAccess.READ_ONLY, 0, 1, 1),
                    new ShaderBinding.StorageBuffer("EmittersBuffer", ComputeAccess.READ_ONLY, 0, 2, 2),
                    new ShaderBinding.StorageBuffer("ParticlesBuffer", ComputeAccess.READ_WRITE, 0, 3, 3),
                    new ShaderBinding.StorageBuffer("CurveLutBuffer", ComputeAccess.READ_ONLY, 0, 4, 4),
                    new ShaderBinding.StorageBuffer("VfBuffer", ComputeAccess.READ_ONLY, 0, 5, 5),
                    new ShaderBinding.StorageBuffer("SimTilesBuffer", ComputeAccess.READ_ONLY, 0, 6, 6)
            ));
            ShaderProgram sprites = buildProgram("LumenFXJsonEmitSprites", EMIT_SPRITES_BODY, SPRITE_WORKGROUP, List.of(
                    new ShaderBinding.UniformBuffer("FrameUniforms", 0, 0, 0),
                    new ShaderBinding.StorageBuffer("DefsBuffer", ComputeAccess.READ_ONLY, 0, 1, 1),
                    new ShaderBinding.StorageBuffer("EmittersBuffer", ComputeAccess.READ_ONLY, 0, 2, 2),
                    new ShaderBinding.StorageBuffer("ParticlesBuffer", ComputeAccess.READ_ONLY, 0, 3, 3),
                    new ShaderBinding.StorageBuffer("CurveLutBuffer", ComputeAccess.READ_ONLY, 0, 4, 4),
                    new ShaderBinding.StorageBuffer("PoolTilesBuffer", ComputeAccess.READ_ONLY, 0, 5, 5),
                    new ShaderBinding.StorageBuffer("OutVerticesBuffer", ComputeAccess.WRITE_ONLY, 0, 6, 6),
                    new ShaderBinding.StorageBuffer("DrawCmdBuffer", ComputeAccess.READ_WRITE, 0, 7, 7),
                    new ShaderBinding.StorageBuffer("PoolMetaBuffer", ComputeAccess.READ_ONLY, 0, 8, 8)
            ));
            ShaderProgram ribbons = buildProgram("LumenFXJsonEmitRibbons", EMIT_RIBBONS_BODY, RIBBON_WORKGROUP, List.of(
                    new ShaderBinding.UniformBuffer("FrameUniforms", 0, 0, 0),
                    new ShaderBinding.StorageBuffer("DefsBuffer", ComputeAccess.READ_ONLY, 0, 1, 1),
                    new ShaderBinding.StorageBuffer("EmittersBuffer", ComputeAccess.READ_ONLY, 0, 2, 2),
                    new ShaderBinding.StorageBuffer("ParticlesBuffer", ComputeAccess.READ_ONLY, 0, 3, 3),
                    new ShaderBinding.StorageBuffer("CurveLutBuffer", ComputeAccess.READ_ONLY, 0, 4, 4),
                    new ShaderBinding.StorageBuffer("PoolEmittersBuffer", ComputeAccess.READ_ONLY, 0, 5, 5),
                    new ShaderBinding.StorageBuffer("OutVerticesBuffer", ComputeAccess.WRITE_ONLY, 0, 6, 6),
                    new ShaderBinding.StorageBuffer("DrawCmdBuffer", ComputeAccess.READ_WRITE, 0, 7, 7),
                    new ShaderBinding.StorageBuffer("PoolMetaBuffer", ComputeAccess.READ_ONLY, 0, 8, 8)
            ));
            cached = new JsonGpuShaders(sim, sprites, ribbons);
            return cached;
        }
    }

    public ShaderProgram simStep() { return simStep; }
    public ShaderProgram emitSprites() { return emitSprites; }
    public ShaderProgram emitRibbons() { return emitRibbons; }

    private static ShaderProgram buildProgram(String name, String body, int workgroupX, List<ShaderBinding> bindings) {
        String vkSrc = "#version 450\n#define LFX_BINDING(b) set = 0, binding = b\n" + body;
        String glSrc = "#version 450\n#define LFX_BINDING(b) binding = b\n" + body;
        byte[] vkSpv = compileSpirv(name + ".vk.comp", vkSrc, Shaderc.shaderc_target_env_vulkan, Shaderc.shaderc_env_version_vulkan_1_2);
        byte[] glSpv = compileSpirv(name + ".gl.comp", glSrc, Shaderc.shaderc_target_env_opengl, Shaderc.shaderc_env_version_opengl_4_5);
        var builder = ShaderProgram.builder(name)
                .vulkanSpirv(vkSpv)
                .openglSpirv(glSpv)
                .vulkanEntryPoint("main")
                .openglEntryPoint("main")
                .workgroup(workgroupX, 1, 1)
                .capabilities(new ShaderCapabilities(false, false, false, true));
        for (ShaderBinding b : bindings) builder.binding(b);
        return builder.build();
    }

    private static byte[] compileSpirv(String filename, String source, int targetEnv, int envVersion) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0L) throw new IllegalStateException("Failed to initialize Shaderc compiler");
        long options = Shaderc.shaderc_compile_options_initialize();
        if (options == 0L) {
            Shaderc.shaderc_compiler_release(compiler);
            throw new IllegalStateException("Failed to initialize Shaderc options");
        }
        try {
            Shaderc.shaderc_compile_options_set_target_env(options, targetEnv, envVersion);
            Shaderc.shaderc_compile_options_set_optimization_level(options, Shaderc.shaderc_optimization_level_performance);
            long result = Shaderc.shaderc_compile_into_spv(compiler, source, Shaderc.shaderc_compute_shader, filename, "main", options);
            if (result == 0L) throw new IllegalStateException("Shaderc returned null result for " + filename);
            try {
                int status = Shaderc.shaderc_result_get_compilation_status(result);
                if (status != Shaderc.shaderc_compilation_status_success) {
                    String err = Shaderc.shaderc_result_get_error_message(result);
                    throw new IllegalStateException("Shaderc compilation failed for " + filename + " (status " + status + "): " + err);
                }
                ByteBuffer bytes = Shaderc.shaderc_result_get_bytes(result);
                if (bytes == null || bytes.remaining() == 0) {
                    throw new IllegalStateException("Shaderc produced empty SPIR-V for " + filename);
                }
                byte[] copy = new byte[bytes.remaining()];
                bytes.get(copy);
                return copy;
            } finally {
                Shaderc.shaderc_result_release(result);
            }
        } finally {
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }
}
