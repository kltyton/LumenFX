package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import java.util.List;

/**
 * One workgroup per independent route. Its bounded event queue is in shared memory, so there
 * is no device-wide counter reset, cross-group wait or event readback. Sources can fan out,
 * but a destination cannot be another group's source or have two producers in the same dispatch.
 */
final class JsonEventShader {
    static final String BODY = JsonGpuShaders.COMMON_STRUCTS + """
            layout(local_size_x = 64) in;
            layout(LFX_BINDING(0), std430) readonly buffer Routes { uvec4 routes[]; };
            layout(LFX_BINDING(1), std430) readonly buffer DefsBuffer { EmitterDefGpu defs[]; };
            layout(LFX_BINDING(2), std430) readonly buffer EmittersBuffer { EmitterInstanceGpu emitters[]; };
            layout(LFX_BINDING(3), std430) buffer ParticlesBuffer { ParticleStateGpu particles[]; };
            layout(LFX_BINDING(4), std430) readonly buffer CurveLutBuffer { vec2 curveLut[]; };
            layout(LFX_BINDING(5), std430) readonly buffer WorkBuffer { vec4 work[]; };
            shared uint events[256];
            shared uint produced, consumed;
            """ + JsonGpuShaders.COMMON_LUT + JsonGpuShaders.COMMON_SHAPE + """
            void main() {
                uint lane = gl_LocalInvocationIndex;
                uint route = 2u * gl_WorkGroupID.x;
                uvec4 link = routes[route], config = routes[route + 1u];
                EmitterInstanceGpu parent = emitters[link.x], child = emitters[link.y];
                if (lane == 0u) { produced = 0u; consumed = 0u; }
                barrier();
                uint limit = min(256u, min(config.y, child.slotInfo.y));
                float threshold = uintBitsToFloat(config.w);
                for (uint k = lane; k < link.w; k += 64u) {
                    uint slot = parent.slotInfo.x + k;
                    ParticleStateGpu p = particles[slot];
                    uint node = (link.z + k) * 6u;
                    bool live = p.posAndAge.w >= 0.0;
                    uint size = parent.slotInfo.y;
                    // The regular simulation already advanced every survivor by positive dt.
                    // A routed pool has no CPU birth ring. Only new writes have age zero.
                    bool birth = (config.x & 4u) != 0u ? p.posAndAge.w == 0.0
                            : (k + size - parent.slotInfo.w % size) % size < parent.spawnInfo.x;
                    birth = birth || (work[node].w == -2.0 && p.posAndAge.w == 0.0);
                    uint kind = config.x & 3u;
                    float speed = kind == 2u ? work[node + 5u].w : length(p.velAndLife.xyz);
                    bool emit = kind == 0u ? birth && live :
                                kind == 1u ? !birth && !live && work[node].w >= 0.0 :
                                live && speed > 0.0;
                    if (emit && speed >= threshold && !any(isnan(p.posAndAge.xyz)) && !any(isinf(p.posAndAge.xyz))
                            && !any(isnan(p.velAndLife.xyz)) && !any(isinf(p.velAndLife.xyz))) {
                        uint q = atomicAdd(produced, 1u);
                        if (q < limit) events[q] = slot;
                    }
                }
                barrier();
                uint count = min(produced, limit);
                if (count == 0u) return;
                EmitterDefGpu def = defs[child.slotInfo.z];
                uint flags = floatBitsToUint(def.velMinAndFlags.w);
                float t = child.timeAndScaleZ.x;
                vec3 scale = vec3(child.prevPosAndScaleX.w, child.curPosAndScaleY.w, child.timeAndScaleZ.w);
                for (uint k = lane; k < child.slotInfo.y; k += 64u) {
                    uint slot = child.slotInfo.x + k;
                    if (particles[slot].posAndAge.w >= 0.0) continue;
                    uint q = atomicAdd(consumed, 1u);
                    if (q >= count) break;
                    ParticleStateGpu p = particles[events[q]];
                    // Thermal parcels use the low sequence bits for the current phase.
                    uint seed = p.colorRibbon.w;
                    if ((parent.spawnInfo.w & 16u) != 0u) seed ^= pcgHash(events[q] - parent.slotInfo.x);
                    uint seq = pcgHash(seed ^ child.spawnInfo.z ^ floatBitsToUint(p.posAndAge.w));
                    uint rng = seq;
                    float life = max(1e-4, sampleLut(def.lutBase0.x, t, rand01(rng)));
                    float w = sampleLut(def.lutBase0.y, t, rand01(rng));
                    float h = sampleLut(def.lutBase0.z, t, rand01(rng));
                    float rot = sampleLut(def.lutBase0.w, t, rand01(rng));
                    float r = rand01(rng);
                    vec4 c = sampleColorLut(def.lutBase3.w, t, rand01(rng), (flags & FLAG_START_COLOR_RANDOM_TIME) != 0u);
                    vec3 dir;
                    vec3 offset = sampleShapePosition(def, flags, rng, dir);
                    vec3 v = dir * sampleLut(def.lutBase1.y, t, rand01(rng)) +
                        mix(def.velMinAndFlags.xyz, def.velMaxAndUvDist.xyz, vec3(rand01(rng), rand01(rng), rand01(rng)));
                    vec3 inherited = p.velAndLife.xyz * uintBitsToFloat(config.z);
                    particles[slot].posAndAge = vec4(p.posAndAge.xyz + rotateQuat(child.quat, offset * scale), 0.0);
                    particles[slot].velAndLife = vec4(inherited + rotateQuat(child.quat, v * scale), life);
                    particles[slot].sizeRotRand = vec4(w, h, rot, r);
                    particles[slot].colorRibbon = uvec4(packHalf2x16(c.rg), packHalf2x16(c.ba), child.spawnInfo.y, seq);
                }
            }
            """;

    static ShaderProgram compile() {
        return JsonGpuShaderCompiler.buildProgram("LumenFXJsonEvents", BODY, 64, List.of(
                new ShaderBinding.StorageBuffer("Routes", ComputeAccess.READ_ONLY, 0, 0, 0),
                new ShaderBinding.StorageBuffer("DefsBuffer", ComputeAccess.READ_ONLY, 0, 1, 1),
                new ShaderBinding.StorageBuffer("EmittersBuffer", ComputeAccess.READ_ONLY, 0, 2, 2),
                new ShaderBinding.StorageBuffer("ParticlesBuffer", ComputeAccess.READ_WRITE, 0, 3, 3),
                new ShaderBinding.StorageBuffer("CurveLutBuffer", ComputeAccess.READ_ONLY, 0, 4, 4),
                new ShaderBinding.StorageBuffer("WorkBuffer", ComputeAccess.READ_ONLY, 0, 5, 5)
        ));
    }
}
