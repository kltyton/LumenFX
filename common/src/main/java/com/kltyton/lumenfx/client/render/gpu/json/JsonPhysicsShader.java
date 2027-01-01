package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import java.util.List;

/** Each pass is a separate dispatch. No workgroup assumes another workgroup has completed. */
final class JsonPhysicsShader {
    static final int NODE_BYTES = 96;
    static final String BODY = JsonGpuShaders.COMMON_STRUCTS + """
            layout(local_size_x = 64) in;
            layout(LFX_BINDING(0), std140) uniform Step {
                vec4 unused; vec4 shiftDt; vec4 planes[6]; uvec4 control;
            };
            layout(LFX_BINDING(1), std430) buffer ParticlesBuffer { ParticleStateGpu particles[]; };
            layout(LFX_BINDING(2), std430) readonly buffer EmittersBuffer { EmitterInstanceGpu emitters[]; };
            layout(LFX_BINDING(3), std430) readonly buffer ParamsBuffer { vec4 params[]; };
            layout(LFX_BINDING(4), std430) readonly buffer TilesBuffer { uvec4 tiles[]; };
            struct Node {
                vec4 prev; vec4 x; vec4 v; vec4 lambda;
                // std430 offsets 64/76/80/84/88/92. The same 96 bytes serve all solvers.
                vec3 change; int flux;
                int head; int link; float density; int scratch;
            };
            layout(LFX_BINDING(5), std430) buffer WorkBuffer { Node nodes[]; };

            uint base, n, id, i, h;
            int mode, width;
            float dt, radius, reach;
            vec4 interaction, contact, fields, flow, lattice, mixture, transport;
            uint domain, phaseTable;
            float tearRatio;

            // Stable phase membership across compaction, floating-origin changes and frame reordering.
            bool secondPhase(uint slot) {
                return mixture.x > 0.0 && float((slot * 2654435769u + 1013904223u) >> 8u) < mixture.x * 16777216.0;
            }

            uint bucket(ivec3 cell) {
                uvec3 u = uvec3(cell) * uvec3(73856093u, 19349663u, 83492791u);
                uint key = u.x ^ u.y ^ u.z;
                if (domain == 0u) return base + (key % n);
                uint slot = key % uint(params[domain].x);
                uint lo = domain + 1u, hi = domain + uint(params[domain].y);
                while (lo < hi) {
                    uint mid = (lo + hi) >> 1u;
                    if (slot < uint(params[mid].y)) hi = mid; else lo = mid + 1u;
                }
                return uint(params[lo].z) + (slot - uint(params[lo].x));
            }

            vec3 limited(vec3 v) {
                return v * min(1.0, contact.z * inversesqrt(max(1e-12, dot(v, v))));
            }

            // Only the lower indexed endpoint owns each multiplier. Vertical, horizontal and two diagonals.
            int edge(int a, int k) {
                if (mode == 7) {
                    bool xNext = a % width + 1 < width, zNext = (a / width) % width + 1 < width;
                    if (k == 0) return a + width * width;
                    if (k == 1 && xNext) return a + 1;
                    if (k == 2 && zNext) return a + width;
                    if (k == 3 && xNext && zNext) return a + 1 + width + width * width;
                    return -1;
                }
                int col = a % width;
                if (k == 0) return a + width;
                if (k == 1 && col + 1 < width) return a + 1;
                if (k == 2 && col + 1 < width) return a + width + 1;
                if (k == 3 && col > 0) return a + width - 1;
                return -1;
            }
            bool pinned(int a) {
                return mode != 7 && (a < width || (lattice.z > 0.0 && a / width == (int(n) - 1) / width));
            }

            bool torn(int a, int k) {
                return tearRatio > 0.0 && (uint(nodes[base+uint(a)].v.w) & (1u<<uint(k))) != 0u;
            }

            // Two-hop distance projection resists folds without penalizing rigid rotation.
            vec3 bendCorrection() {
                vec3 result = vec3(0.0);
                for (int dir = 0; dir < (mode == 5 ? 2 : 4); dir++) {
                    int stepSize = (dir < 2 ? width : 1) * (dir % 2 == 0 ? 1 : -1);
                    int b = int(i) + 2 * stepSize;
                    if (b < 0 || b >= int(n) || (dir >= 2 && b / width != int(i) / width)) continue;
                    if (nodes[base + uint(b)].x.w < 0.0 || nodes[base + uint(int(i) + stepSize)].x.w < 0.0) continue;
                    int lower = min(int(i), b);
                    if (torn(lower,dir/2) || torn(lower+abs(stepSize),dir/2)) continue;
                    vec3 d = nodes[id].x.xyz - nodes[base + uint(b)].x.xyz;
                    float r = length(d);
                    if (r > 1e-6) result += d * ((4.0 * radius - r) / (r * (pinned(b) ? 1.0 : 2.0)));
                }
                return result * (lattice.x * (mode == 5 ? 0.25 : 0.125));
            }

            // The determinant of the three mean edge vectors is signed. Each corner
            // gathers the same Jacobi solution, with no scatter or float atomics.
            vec3 volumeCorrection() {
                int plane = width * width;
                ivec3 size = ivec3(width, int(n) / plane, width);
                ivec3 coord = ivec3(int(i) % width, int(i) / plane, (int(i) / width) % width);
                float side = 2.0 * radius;
                vec3 sum = vec3(0.0);
                float count = 0.0;
                for (int corner = 0; corner < 8; corner++) {
                    ivec3 bits = ivec3(corner, corner >> 1, corner >> 2) & ivec3(1);
                    ivec3 cell = coord - bits;
                    if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell + 1, size))) continue;
                    uint start = base + uint(cell.x + plane * cell.y + width * cell.z);
                    mat3 edges = mat3(0.0);
                    bool complete = true;
                    for (int k = 0; k < 8; k++) {
                        ivec3 bit = ivec3(k, k >> 1, k >> 2) & ivec3(1);
                        vec4 point = nodes[start + uint(bit.x + plane * bit.y + width * bit.z)].x;
                        if (point.w < 0.0) { complete = false; break; }
                        edges += outerProduct(point.xyz - nodes[start].x.xyz, vec3(bit) * 0.5 - 0.25);
                    }
                    if (!complete) continue;
                    mat3 cof = mat3(cross(edges[1],edges[2]), cross(edges[2],edges[0]), cross(edges[0],edges[1]));
                    float norm2 = 0.5 * (dot(cof[0],cof[0]) + dot(cof[1],cof[1]) + dot(cof[2],cof[2]));
                    vec3 grad = cof * (vec3(bits) * 0.5 - 0.25);
                    vec3 stepV = grad * ((side * side * side - dot(edges[0],cof[0])) / max(1e-14, norm2));
                    sum += stepV * min(1.0, (0.25 * side) / max(1e-8, length(stepV)));
                    count++;
                }
                return sum * (0.35 * lattice.y / max(count, 1.0));
            }

            ivec3 latticeCoord(int a) {
                if (mode == 7) return ivec3(a % width, a / (width * width), (a / width) % width);
                return ivec3(a % width, a / width, 0);
            }
            void constraints(uint gid) {
                uint broken = uint(nodes[id].v.w);
                float alpha = fields.w / (dt * dt);
                vec4 change = vec4(0.0);
                for (int k = 0; k < (mode == 5 ? 1 : 4); k++) {
                    int b = edge(int(i), k);
                    if (b < 0 || b >= int(n) || nodes[base + uint(b)].x.w < 0.0) continue;
                    float weights = float(!pinned(int(i))) + float(!pinned(b));
                    if (weights == 0.0) continue;
                    float rest = 2.0 * radius * (mode == 7 ? (k == 3 ? sqrt(3.0) : 1.0) : (k >= 2 ? sqrt(2.0) : 1.0));
                    float error = distance(nodes[id].x.xyz, nodes[base + uint(b)].x.xyz) - rest;
                    if (tearRatio > 0.0) {
                        if (error > (tearRatio-1.0)*rest) broken |= 1u << uint(k);
                        if ((broken & (1u << uint(k))) != 0u) continue;
                    }
                    change[k] = -(error + alpha * nodes[id].lambda[k]) / (weights + alpha);
                }
                change *= mode == 5 ? 0.5 : 0.25;
                if (tearRatio > 0.0) {
                    nodes[id].v.w = float(broken);
                    particles[gid].colorRibbon.z = (particles[gid].colorRibbon.z & 0x0fffffffu) | (broken << 28u);
                }
                nodes[id].change = change.xyz;
                nodes[id].flux = floatBitsToInt(change.w);
                nodes[id].lambda += change;
            }
            vec3 correction() {
                vec3 dx = vec3(0.0);
                for (int k = 0; k < (mode == 5 ? 1 : 4); k++) {
                    int offset = k == 0 ? width : (k == 1 ? 1 : (k == 2 ? width + 1 : width - 1));
                    if (mode == 7) offset = k == 0 ? width * width : (k == 1 ? 1 : (k == 2 ? width : 1 + width + width * width));
                    for (int end = 0; end <= 1; end++) {
                        int a = int(i) - end * offset;
                        if (a < 0) continue;
                        int b = edge(a, k);
                        if (b < 0 || b >= int(n) || (end == 1 && b != int(i))) continue;
                        if (nodes[base + uint(a)].x.w < 0.0 || nodes[base + uint(b)].x.w < 0.0) continue;
                        vec3 delta = nodes[id].x.xyz - nodes[base + uint(end == 0 ? b : a)].x.xyz;
                        uint owner = base + uint(a);
                        float dl = k == 3 ? intBitsToFloat(nodes[owner].flux) : nodes[owner].change[k];
                        dx += delta * (dl / max(length(delta), 1e-6));
                    }
                }
                return dx;
            }

            // Liquid scratch is immutable between the first and final passes. Parcel
            // mass survives a phase change. Density changes its represented volume.
            uint material(uint k) { return phaseTable + 3u + 4u*k; }
            void prepareLiquid(uint gid, bool born) {
                if (transport.x < 1.0) {
                    bool second = secondPhase(i);
                    nodes[id].v.w = second ? mixture.y : 1.0;
                    nodes[id].lambda = vec4(second ? 1.0 : 0.0,0.0,nodes[id].v.w,interaction.z);
                    return;
                }
                int inlet = int(params[phaseTable+2u].x);
                uint first = uint(max(0,inlet));
                if (inlet < 0) {
                    float roll = float((i*2654435769u+1013904223u)>>8u)*(1.0/16777216.0);
                    while (first+1u < uint(transport.x) && roll >= params[material(first)].x) first++;
                }
                uint k = born ? first : min(particles[gid].colorRibbon.w & 15u, uint(transport.x)-1u);
                uint mat = material(k);
                float temp = born ? params[mat+1u].x : uintBitsToFloat(particles[gid].colorRibbon.z);
                nodes[id].v.w = params[material(first)].y;
                nodes[id].lambda = vec4(float(k),temp,params[mat].yz);
            }

            // A directed visit proposes half of an exchange. Apply both endpoints
            // even if the reverse visit was truncated. Never spin on another lane.
            void exchangeHeat(uint b, float weight, float stepTime, int cap) {
                float delta = nodes[b].lambda.y - nodes[id].lambda.y;
                if (delta == 0.0) return;
                vec4 at = params[material(uint(nodes[id].lambda.x))+1u];
                vec4 bt = params[material(uint(nodes[b].lambda.x))+1u];
                float conduct = at.y*bt.y/max(at.y+bt.y,1e-6);
                if (conduct <= 0.0) return;
                float ca = nodes[id].v.w*at.z, cb = nodes[b].v.w*bt.z;
                // Different emitters in one domain can have different neighbourhood budgets.
                int budget = domain == 0u ? 2*cap : 128;
                float limit = (0.9/float(budget))*ca*cb/(ca+cb);
                int q = int(delta*min(limit,stepTime*conduct*weight)*params[phaseTable+2u].z);
                if (q == 0 || atomicAdd(nodes[id].scratch,1) >= budget) return;
                if (atomicAdd(nodes[b].scratch,1) >= budget) return;
                atomicAdd(nodes[id].flux,q);
                atomicAdd(nodes[b].flux,-q);
            }

            void transferHeat(uint gid) {
                uint k = uint(nodes[id].lambda.x);
                uint mat = material(k);
                vec4 thermal = params[mat+1u], limit = params[mat+2u];
                float capacity = nodes[id].v.w*thermal.z;
                float temp = nodes[id].lambda.y + float(nodes[id].flux)/(params[phaseTable+2u].z*capacity);
                nodes[id].scratch = 0; // return the lane to the collision event accumulator
                temp = mix(temp,transport.y,1.0-exp(-dt*transport.z/thermal.z));
                // A parcel must accumulate the latent heat before it changes phase.
                // At most one transition per step, including for cyclic material graphs.
                float offset = thermal.w / thermal.z;
                bool hot = limit.y >= 0.0 && temp >= limit.x+offset;
                bool cold = limit.w >= 0.0 && temp <= limit.z-offset;
                if (hot || cold) {
                    k = uint(hot ? limit.y : limit.w);
                    float reference = hot ? limit.x : limit.z;
                    float energy = (temp-reference)*thermal.z + (hot ? -thermal.w : thermal.w);
                    mat = material(k);
                    temp = reference + energy/params[mat+1u].z;
                }
                vec3 pigment = params[mat+3u].xyz;
                float alpha = unpackHalf2x16(particles[gid].colorRibbon.y).y;
                float volume = nodes[id].v.w / params[mat].y;
                uint seq = particles[gid].colorRibbon.w & 0xfff00000u;
                seq |= (packHalf2x16(vec2(volume,0.0)) & 65535u) << 4u;
                particles[gid].colorRibbon = uvec4(packHalf2x16(pigment.rg),packHalf2x16(vec2(pigment.b,alpha)),
                        floatBitsToUint(clamp(temp,-273.0,10000.0)),seq | k);
            }

            // Bounded hash chains. Check the full cell key so hash aliases never duplicate a contact.
            void neighbors(bool densityPass, inout vec3 dx, inout vec3 dv) {
                vec3 x = nodes[id].x.xyz, v = nodes[id].v.xyz;
                ivec3 center = ivec3(floor(x / reach));
                int cap = int(contact.w), count = 0;
                // Each Jacobi sweep sees the updated state. Smooth forces must
                // share one frame of time, while impulses are velocity corrections.
                float forceStep = dt / params[h].z;
                bool phases = mode == 3 && transport.x > 0.0;
                float mass = mode == 3 ? nodes[id].v.w : 1.0;
                float rho = phases ? mass/nodes[id].lambda.z : 1.0, sum = 0.0;
                vec3 curl = vec3(0), gradient = vec3(0);
                vec3 contactDelta = vec3(0), contactImpulse = vec3(0);
                float contacts = 0.0;
                for (int q = 0; q < 27 && count < cap; q++) {
                    int code = (q + 13) % 27;
                    ivec3 cell = center + ivec3(code % 3, (code / 3) % 3, code / 9) - 1;
                    int link = nodes[bucket(cell)].head;
                    for (int hop = 0; hop <= cap && link >= 0 && count < cap; hop++) {
                        uint b = uint(link);
                        link = nodes[b].link;
                        if (b == id) continue;
                        vec3 other = nodes[b].x.xyz;
                        if (any(notEqual(ivec3(floor(other / reach)), cell))) continue;
                        vec3 d = x - other;
                        float r2 = dot(d, d);
                        if (r2 >= reach * reach) continue;
                        if (mode >= 5) {
                            if (r2 >= 4.0 * radius * radius) continue;
                            // The structural and shear constraints already own immediate neighbours.
                            ivec3 deltaCell = abs(latticeCoord(int(i)) - latticeCoord(int(b - base)));
                            if (all(lessThanEqual(deltaCell, ivec3(1)))) {
                                if (tearRatio <= 0.0) continue;
                                int lower = min(int(i), int(b-base)), upper = max(int(i), int(b-base));
                                bool separated = false;
                                for (int k=0; k<(mode==5 ? 1 : 4); k++)
                                    if (edge(lower,k)==upper && torn(lower,k)) separated=true;
                                if (!separated) continue;
                            }
                        }
                        float r = sqrt(r2), u = 1.0 - r / reach;
                        vec3 normal = r < 1e-6 ? vec3(b > id ? 1.0 : -1.0, 0.0, 0.0) : d / r;
                        // In an explicit shared domain a positive w is a liquid parcel's mass.
                        // Other solvers use a negative tag. Never use a foreign phase table,
                        // pressure or flock rule for the other endpoint.
                        int otherMode = domain == 0u ? mode : nodes[b].v.w > 0.0 ? 3 : int(-nodes[b].v.w);
                        if (otherMode != mode) {
                            if (densityPass || r >= 2.0*radius) continue;
                            float otherMass = otherMode == 3 ? nodes[b].v.w : 1.0;
                            float fraction = otherMass / (mass + otherMass);
                            vec2 coeff = mode == 3 ? nodes[b].lambda.xy : otherMode == 3 ? contact.xy
                                    : .5 * (contact.xy + nodes[b].lambda.xy);
                            vec3 rel = v - nodes[b].v.xyz;
                            float speed = dot(rel,normal);
                            vec3 slide = rel - normal*speed;
                            float approach = min(0.0,speed);
                            float slip = min(1.0,-coeff.y*approach/max(1e-6,length(slide)));
                            contactDelta += fraction*normal*(2.0*radius-r);
                            contactImpulse -= fraction*((1.0+coeff.x)*approach*normal+slip*slide);
                            contacts++;
                            count++;
                            continue;
                        }
                        count++;
                        if (densityPass) {
                            float w = 1.0 - r2 / (reach * reach);
                            float volume = phases ? nodes[b].v.w/nodes[b].lambda.z : 1.0;
                            rho += volume*w*w*w;
                            if (phases) exchangeHeat(b,u*u,forceStep,cap);
                            if (transport.w > 0.0)
                                curl += cross(v-nodes[b].v.xyz,normal) * (volume*w*w*r/reach);
                            continue;
                        }
                        vec3 relative = v - nodes[b].v.xyz;
                        if (mode == 2) {
                            dv += (normal * interaction.x * u - d * interaction.y - relative * interaction.z) * u;
                            sum += u;
                        } else if (mode == 3) {
                            float aRho = nodes[id].density, bRho = nodes[b].density;
                            float pressure = max(0.0, aRho + bRho - 2.0 * fields.z) * interaction.x;
                            vec4 aState = nodes[id].lambda, bState = nodes[b].lambda;
                            float tension = mixture.z, viscosity = interaction.z;
                            if (phases) {
                                uint a = material(uint(aState.x)), otherMat = material(uint(bState.x));
                                tension = 0.5*(params[a].w+params[otherMat].w);
                                viscosity = 0.5*(aState.w+bState.w);
                            }
                            if (transport.w > 0.0)
                                gradient += normal*(length(nodes[id].change)-length(nodes[b].change))*u;
                            float interfaceForce = aState.x != bState.x ? tension * u : -interaction.y;
                            dv += (normal * (pressure * u + interfaceForce) - relative * viscosity)
                                  * (u / (mass * aRho * bRho));
                        } else if (r < 2.0 * radius) {
                            float share = mode >= 5 && pinned(int(b - base)) ? 1.0 : 0.5;
                            dx += share * normal * (2.0 * radius - r);
                            float closing = min(0.0, dot(relative, normal));
                            vec3 tangent = relative - normal * dot(relative, normal);
                            float friction = min(1.0, -contact.y * closing / max(1e-6, length(tangent)));
                            dv -= share * ((1.0 + contact.x) * closing * normal + friction * tangent);
                            sum += 1.0;
                        } else if (mode == 4) {
                            dv -= forceStep * interaction.y * u * normal;
                        }
                    }
                }
                if (densityPass) {
                    nodes[id].density = rho;
                    nodes[id].change = curl;
                    return;
                }
                if (mode == 3 && (phases || mixture.x > 0.0)) {
                    float averageMass = phases ? params[phaseTable+2u].y : mix(1.0,mixture.y,mixture.x);
                    dv.y += mixture.w * (averageMass / nodes[id].lambda.z - 1.0);
                }
                if (transport.w > 0.0)
                    dv += transport.w*cross(gradient/max(length(gradient),1e-6),nodes[id].change.xyz);
                if (mode == 2 || mode == 3) dv *= forceStep;
                dv /= max(1.0, sum);
                dx /= max(1.0, sum);
                if (contacts > 0.0) {
                    // Smooth forces are integrated below. The contact impulse already
                    // corrected velocity and must not move the particle a second time.
                    if (mode == 2 || mode == 3) dx -= contactImpulse * dt / contacts;
                    dx += contactDelta / contacts;
                    dv += contactImpulse / contacts;
                }
            }

            // A negative count references the original immutable collision list.
            uint worldMarker() {
                float entry = params[h + 6u].x;
                return entry < 0.0 ? uint(-entry - 1.0) : h + 6u;
            }

            // Closest point in barycentric coordinates. Degenerate faces still have edges.
            vec3 closestWeights(vec3 a, vec3 b, vec3 c) {
                vec3 ab = b-a, ac = c-a, bc = c-b, norm = cross(ab,ac);
                float det = dot(norm,norm);
                if (det > 1e-16) {
                    float y = dot(cross(-a,ac),norm) / det;
                    float z = dot(cross(ab,-a),norm) / det;
                    if (min(y,z) >= 0.0 && y+z <= 1.0) return vec3(1.0-y-z,y,z);
                }
                float u = clamp(dot(-a,ab)/max(1e-20,dot(ab,ab)),0.0,1.0);
                float v = clamp(dot(-a,ac)/max(1e-20,dot(ac,ac)),0.0,1.0);
                float w = clamp(dot(-b,bc)/max(1e-20,dot(bc,bc)),0.0,1.0);
                vec3 p = a+u*ab, q = a+v*ac, r = b+w*bc;
                if (dot(r,r) < min(dot(p,p),dot(q,q))) return vec3(0,1.0-w,w);
                return dot(p,p) < dot(q,q) ? vec3(1.0-u,u,0) : vec3(1.0-v,0,v);
            }

            // Shared narrow phase for externally supplied meshes and the live cloth lattice.
            void sweepFace(vec3 a, vec3 b, vec3 c, vec3 va, vec3 vb, vec3 vc, vec3 delta, float elapsed,
                           float thickness, inout float first, inout vec3 normal, inout float escape, inout vec3 motion) {
                float time = 0.0;
                for (int it=0; it<16 && time <= min(first,1.0); it++) {
                    float pose = elapsed + time*(1.0-elapsed);
                    vec3 pa = a + pose*va - time*delta, pb = b + pose*vb - time*delta;
                    vec3 pc = c + pose*vc - time*delta;
                    vec3 w = closestWeights(pa,pb,pc);
                    vec3 sep = -(w.x*pa + w.y*pb + w.z*pc);
                    float dist = length(sep);
                    vec3 face = cross(pb-pa,pc-pa);
                    if (dist < 1e-7 && dot(face,face) < 1e-16) break;
                    vec3 dir = dist < 1e-7 ? normalize(face) : sep/dist;
                    vec3 velocity = w.x*va + w.y*vb + w.z*vc;
                    if (dist < 1e-7 && dot(dir,delta-velocity*(1.0-elapsed)) > 0.0) dir = -dir;
                    float gap = dist-thickness;
                    if (gap <= 0.00001) {
                        if (time < first || (time == first && -gap > escape)) {
                            first = time; normal = dir; escape = max(0.0,-gap); motion = velocity;
                        }
                        break;
                    }
                    float speed = max(dot(va,dir),max(dot(vb,dir),dot(vc,dir)))*(1.0-elapsed)-dot(delta,dir);
                    if (speed <= 1e-8) break;
                    time += gap/speed;
                }
            }

            bool clothAdjacent(int slot) {
                return all(lessThanEqual(abs(latticeCoord(int(i))-latticeCoord(slot)),ivec3(1)));
            }

            bool fabricFace(int a, int b, int c, vec3 start, vec3 delta, float elapsed, inout float first,
                            inout vec3 normal, inout float escape, inout vec3 motion) {
                // Incident triangles and their one-ring are already handled by the lattice constraints.
                if (clothAdjacent(a) || clothAdjacent(b) || clothAdjacent(c)) return false;
                uint u = base+uint(a), v = base+uint(b), w = base+uint(c);
                if (min(nodes[u].x.w,min(nodes[v].x.w,nodes[w].x.w)) < 0.0) return false;
                vec3 pa = nodes[u].prev.xyz, pb = nodes[v].prev.xyz, pc = nodes[w].prev.xyz;
                vec3 qa = nodes[u].x.xyz, qb = nodes[v].x.xyz, qc = nodes[w].x.xyz;
                vec3 lower = min(min(pa,qa),min(min(pb,qb),min(pc,qc)));
                vec3 upper = max(max(pa,qa),max(max(pb,qb),max(pc,qc)));
                if (any(greaterThan(lower,max(start,start+delta)+radius)) ||
                    any(lessThan(upper,min(start,start+delta)-radius))) return false;
                sweepFace(pa-start,pb-start,pc-start,qa-pa,qb-pb,qc-pc,delta,elapsed,radius,first,normal,escape,motion);
                return true;
            }

            // Up to 128 strips per cloth. The endpoints of every swept triangle lie
            // inside its strip's box, including faces with no corner in the query cells.
            bool stripCloth() {
                return n >= 6u && n <= 1024u && width >= 2 && int(n) >= width*2 && int(n)%width == 0;
            }

            // Pass 2. Even a dead leader must bound its surviving neighbours. The
            // density lane belongs only to liquids elsewhere and is free on cloth.
            void boundStrip() {
                uint end = n-uint(width)-1u;
                if ((i&7u)!=0u || i>=end) return;
                vec3 lo = vec3(1e30), hi = vec3(-1e30);
                for (uint k=i;k<=min(i+8u,end);k++) {
                    uint a = base+k, b = a+uint(width);
                    vec3 pa = nodes[a].prev.xyz, qa = nodes[a].x.xyz;
                    vec3 pb = nodes[b].prev.xyz, qb = nodes[b].x.xyz;
                    lo = min(lo,min(min(pa,qa),min(pb,qb)));
                    hi = max(hi,max(max(pa,qa),max(pb,qb)));
                }
                // Six lanes per eight origins. At least three vertices follow
                // the last possible origin, so even a partial final strip fits.
                uint k = base+6u*(i/8u);
                nodes[k].density = lo.x; nodes[k+1u].density = lo.y; nodes[k+2u].density = lo.z;
                nodes[k+3u].density = hi.x; nodes[k+4u].density = hi.y; nodes[k+5u].density = hi.z;
            }

            void sweptStrips(vec3 start, vec3 delta, float elapsed, inout float first,
                             inout vec3 normal, inout float escape, inout vec3 motion) {
                vec3 lo = min(start,start+delta)-radius, hi = max(start,start+delta)+radius;
                int budget = int(contact.w), end = int(n)-width-1;
                for (int row=0;row<end && budget>0;row+=8) {
                    uint p = base+6u*uint(row/8);
                    vec3 l = vec3(nodes[p].density,nodes[p+1u].density,nodes[p+2u].density);
                    vec3 hbox = vec3(nodes[p+3u].density,nodes[p+4u].density,nodes[p+5u].density);
                    if (any(greaterThan(l,hi)) || any(lessThan(hbox,lo))) continue;
                    for (int a=row;a<min(row+8,end) && budget>0;a++) {
                        int b = a+1, c = a+width;
                        if (b%width==0 || clothAdjacent(b) || clothAdjacent(c) || torn(b,3)) continue;
                        bool touched = !torn(a,0) && !torn(a,1) &&
                            fabricFace(a,b,c,start,delta,elapsed,first,normal,escape,motion);
                        if (!torn(b,0) && !torn(c,1) &&
                            fabricFace(b,c+1,c,start,delta,elapsed,first,normal,escape,motion)) touched=true;
                        if (touched) budget--;
                    }
                }
            }

            bool queried(int index, ivec3 lo, ivec3 hi) {
                ivec3 cell = ivec3(floor(nodes[base+uint(index)].x.xyz/reach));
                return all(greaterThanEqual(cell,lo)) && all(lessThan(cell,hi));
            }

            // Look up either end of the shared diagonal. A stretched face can cross a cell without B
            // being in the query. Prefer B, then C, then the unshared corner so each face runs once.
            void sweepFabric(vec3 start, vec3 delta, float elapsed, inout float first,
                             inout vec3 normal, inout float escape, inout vec3 motion) {
                if (stripCloth()) {
                    sweptStrips(start,delta,elapsed,first,normal,escape,motion);
                    return;
                }
                ivec3 head = ivec3(floor(start/reach));
                ivec3 tail = ivec3(floor((start+delta)/reach));
                ivec3 lo = max(min(head,tail),tail-ivec3(2))-1;
                ivec3 size = min(max(head,tail),tail+ivec3(2))+2-lo;
                int cap = int(contact.w), budget = cap;
                for (int cellIndex=0; cellIndex<size.x*size.y*size.z && budget>0; cellIndex++) {
                    int code = (cellIndex+size.x*size.y*size.z/2)%(size.x*size.y*size.z);
                    ivec3 cell = lo+ivec3(code%size.x,(code/size.x)%size.y,code/(size.x*size.y));
                    int link = nodes[bucket(cell)].head;
                    for (int hop=0; hop<=cap && link>=0 && budget>0; hop++) {
                        uint slot = uint(link);
                        link = nodes[slot].link;
                        int owner = int(slot-base);
                        if (clothAdjacent(owner)) continue;
                        if (any(notEqual(ivec3(floor(nodes[slot].x.xyz/reach)),cell))) continue;
                        for (int corner=0; corner<4 && budget>0; corner++) {
                            int a = owner-(corner&1)-(corner>>1)*width;
                            if (a<0 || a%width+1>=width || a/width+1>=int(n)/width) continue;
                            int b = a+1, c = a+width;
                            if (torn(b,3) || clothAdjacent(b) || clothAdjacent(c)) continue;
                            if (owner!=b && queried(b,lo,lo+size)) continue;
                            if (owner!=b && owner!=c && queried(c,lo,lo+size)) continue;
                            budget--;
                            if (corner!=3 && !torn(a,0) && !torn(a,1))
                                fabricFace(a,b,c,start,delta,elapsed,first,normal,escape,motion);
                            if (corner!=0 && !torn(b,0) && !torn(c,1))
                                fabricFace(b,c+1,c,start,delta,elapsed,first,normal,escape,motion);
                        }
                    }
                }
            }

            // Conservative advancement on a moving separating plane. Both poses and all
            // triangle velocities are expressed relative to the same floating origin.
            void sweepMesh(uint mesh, vec3 start, vec3 delta, float elapsed, inout float first,
                           inout vec3 normal, inout float escape, inout vec3 motion) {
                vec4 origin = params[mesh];
                vec3 p = start - origin.xyz;
                vec3 lo = min(p,p+delta)-radius, hi = max(p,p+delta)+radius;
                uint node = mesh+1u, end = node+uint(origin.w);
                while (node < end) {
                    vec4 aabb = params[node], upper = params[node+1u];
                    if (any(greaterThan(aabb.xyz,hi)) || any(lessThan(upper.xyz,lo))) {
                        node += uint(aabb.w);
                        continue;
                    }
                    node += 2u;
                    if (upper.w == 0.0) continue;
                    vec3 a = params[node].xyz-p, b = params[node+1u].xyz-p, c = params[node+2u].xyz-p;
                    vec3 va = params[node+3u].xyz, vb = params[node+4u].xyz, vc = params[node+5u].xyz;
                    node += 6u;
                    sweepFace(a,b,c,va,vb,vc,delta,elapsed,radius,first,normal,escape,motion);
                }
            }

            // World and mesh hits compete for the same earliest time of impact.
            void sweep(inout vec3 x, inout vec3 v, uint mesh) {
                vec3 start = nodes[id].prev.xyz;
                vec3 delta = x - start;
                uint marker = worldMarker();
                int boxes = int(params[marker].x);
                float elapsed = 0.0;
                // Project residual travel onto the contact plane. One contact per
                // independent axis is enough for an axis-aligned corner.
                for (int impact = 0; impact < 3; impact++) {
                    float first = 2.0;
                    vec3 normal = vec3(0.0);
                    float escape = 0.0;
                    for (int b = 0; b < boxes; b++) {
                        uint p = marker + 1u + 2u * uint(b);
                        vec3 lo = params[p].xyz - radius - start;
                        vec3 hi = params[p + 1u].xyz + radius - start;
                        // Cheap broad phase before the full slab intersection.
                        if (any(greaterThan(lo, max(delta, vec3(0)))) ||
                            any(lessThan(hi, min(delta, vec3(0))))) continue;
                        float nearT = -1e20, farT = 1.0, depth = 1e20;
                        vec3 face = vec3(0.0), push = vec3(0.0);
                        for (int axis = 0; axis < 3; axis++) {
                            float speed = delta[axis];
                            float gap = min(-lo[axis], hi[axis]);
                            if (gap < depth) {
                                depth = gap;
                                push = vec3(0.0);
                                push[axis] = -lo[axis] < hi[axis] ? -1.0 : 1.0;
                            }
                            if (abs(speed) < 1e-8) {
                                if (gap < 0.0) farT = -1.0;
                                continue;
                            }
                            float a = lo[axis] / speed, z = hi[axis] / speed;
                            if (min(a, z) > nearT) {
                                nearT = min(a, z);
                                face = vec3(0.0);
                                face[axis] = -sign(speed);
                            }
                            farT = min(farT, max(a, z));
                        }
                        if (depth >= 0.0 && dot(delta, push) <= depth) {
                            if (first > 0.0 || depth > escape) {
                                first = 0.0; escape = depth; normal = push;
                            }
                        } else if (nearT >= 0.0 && nearT <= farT && nearT < first) {
                            first = nearT; normal = face;
                        }
                    }
                    vec3 motion = vec3(0.0);
                    if (mesh != 0u) sweepMesh(mesh, start, delta, elapsed, first, normal, escape, motion);
                    if (mode == 6 && lattice.w > 1.5)
                        sweepFabric(start,delta,elapsed,first,normal,escape,motion);
                    if (first > 1.0) {
                        x = start + delta;
                        return;
                    }
                    vec3 surfaceVelocity = motion/dt;
                    vec3 relative = v - surfaceVelocity;
                    float vn = dot(relative, normal);
                    nodes[id].scratch = floatBitsToInt(max(intBitsToFloat(nodes[id].scratch), -vn));
                    if (vn < 0.0) {
                        // Suppress bounces below a fraction of the particle radius. A kick or
                        // removal of the block wakes the particle on the next step.
                        float bounce = (-vn <= sqrt(19.62 * min(0.025, 0.22 * radius)) && normal.y > 0.5) ? 0.0 : contact.x;
                        v = limited(surfaceVelocity + (relative - vn * normal) * (1.0 - contact.y) - vn * bounce * normal);
                    }
                    start += delta * first + (escape + 0.0001) * normal;
                    // When correcting an initial overlap, keep any outward travel.
                    float inward = min(0.0, dot(delta - motion*(1.0-elapsed), normal));
                    delta = (delta - inward * normal) * (1.0 - first);
                    elapsed += first * (1.0-elapsed);
                    if (dot(delta, delta) < 1e-14) break;
                }
                x = start;
            }

            // Snapshot offsets share the existing parameter SSBO; no extra binding per field.
            vec3 evaluateFields(uint offset, vec3 x, vec3 v) {
                if (offset == 0u) return vec3(0.0);
                vec3 force = vec3(0.0);
                uint count = min(32u, uint(params[offset].x));
                for (uint f = 0u; f < count; f++) {
                    uint b = offset + 1u + 3u * f;
                    vec4 volume = params[b], axis = params[b+1u], spec = params[b+2u];
                    vec3 r = x - volume.xyz;
                    float axial = dot(r, axis.xyz), radial = length(r - axis.xyz * axial);
                    float t = length(r) / volume.w;
                    int shape = int(spec.y);
                    if (shape == 1) t = max(max(abs(r.x), abs(r.z))/volume.w, abs(r.y)/axis.w);
                    if (shape == 2) t = length(r - axis.xyz * clamp(axial, -axis.w, axis.w)) / volume.w;
                    if (shape == 3) t = max(radial/volume.w, abs(axial)/axis.w);
                    if (shape == 4) t = max(radial/max(1e-6, volume.w * (.5 + .5*axial/axis.w)), abs(axial)/axis.w);
                    if (shape == 5) t = abs(axial)/axis.w;
                    if (t >= 1.0) continue;
                    float weight = spec.z * pow(1.0-t, spec.w);
                    vec3 direction = r / max(length(r), 1e-5);
                    int kind = int(spec.x);
                    if (kind == 0) force += axis.xyz * weight;
                    if (kind == 1) force += direction * weight;
                    if (kind == 2) force += cross(axis.xyz, r) * weight / max(radial, 0.01*volume.w);
                    if (kind == 3) force -= v * weight;
                    if (kind == 4) force += cross(v, axis.xyz) * weight;
                    if (kind == 5) force += direction * spec.z * (1.0-smoothstep(0.0,0.2,abs(t-0.8)));
                    if (kind == 6) force -= direction * weight / (1.0 + 16.0*t*t);
                }
                return force;
            }
            vec3 fieldForce(vec3 x, vec3 v) {
                if (flow.w == 0.0) return flow.xyz;
                vec4 lists = params[uint(flow.w)];
                return flow.xyz + evaluateFields(uint(lists.x), x, v) + lists.z * evaluateFields(uint(lists.y), x, v);
            }

            // Sprite-only grids reuse the two uint lanes otherwise reserved for ribbon ordering.
            // x = position/age, v = velocity/quantity, change.xy = temperature and fuel.
            int adjacent(ivec3 cell, ivec3 dims) {
                if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, dims))) return -1;
                uint b = base + uint(cell.x + width * (cell.z + dims.z * cell.y));
                if (b >= base + n || nodes[b].x.w < 0.0) return -1;
                return int(b);
            }
            // Gas velocities live on the three positive faces of each cell. Pressure stores
            // dt/(rho*dx) times physical pressure, so the projection is a plain difference.
            // Each relaxation reads only the previous scalar lane and writes the other.
            bool outlet(ivec3 cell, ivec3 dims, int axis, int side, uint mask) {
                // An embedded solid is never an outlet, even on the same row.
                if (cell[axis] != (side > 0 ? dims[axis]-1 : 0)) return false;
                return (mask & (1u << uint(axis*2 + (side > 0 ? 1 : 0)))) != 0u;
            }
            // Stackless traversal of the collision BVH. Test the current triangle, not
            // its swept bounds. Flat AABBs must survive the slab test on both sides.
            bool meshShadow(uint mesh, vec3 x, vec3 dir, vec3 inv, float farT) {
                vec4 origin=params[mesh];
                vec3 p=x-origin.xyz;
                uint node=mesh+1u, end=node+uint(origin.w);
                while (node<end) {
                    vec4 aabb=params[node], upper=params[node+1u];
                    vec3 a=(aabb.xyz-p-1e-5)*inv, b=(upper.xyz-p+1e-5)*inv;
                    vec3 lo=min(a,b), hi=max(a,b);
                    if (max(max(lo.x,lo.y),max(lo.z,.0001))>min(min(hi.x,hi.y),min(hi.z,farT))) {
                        node+=uint(aabb.w);
                        continue;
                    }
                    node+=2u;
                    if (upper.w==0.0) continue;
                    vec3 v0=params[node].xyz+params[node+3u].xyz;
                    vec3 ab=params[node+1u].xyz+params[node+4u].xyz-v0;
                    vec3 ac=params[node+2u].xyz+params[node+5u].xyz-v0;
                    node+=6u;
                    vec3 pv=cross(dir,ac);
                    float det=dot(ab,pv);
                    if (abs(det)<=1e-7*length(ab)*length(ac)) continue;
                    vec3 tv=p-v0, qv=cross(tv,ab);
                    float u=dot(tv,pv)/det, v=dot(dir,qv)/det, t=dot(ac,qv)/det;
                    if (u>=-1e-6 && v>=-1e-6 && u+v<=1.000001 && t>.0001 && t<farT) return true;
                }
                return false;
            }

            // A ray per occupied cell and light, never per camera sample. Includes
            // loaded geometry outside the simulated gas and terminates at point lights.
            uint sceneMask(vec3 x) {
                uint marker=worldMarker(), count=uint(params[marker].x), bits=0u;
                uvec2 lamps=uvec2(params[h+6u].yz);
                uint mesh=uint(params[h+6u].w);
                for (uint l=0u; l<lamps.y; l++) {
                    vec4 light=params[lamps.x+l];
                    vec3 d=light.w>0.0 ? light.xyz-x : light.xyz;
                    float dist=length(d);
                    if (dist<1e-6 || (light.w>0.0 && dist>=light.w)) continue;
                    vec3 dir=d/dist;
                    vec3 inv=mix(vec3(1),vec3(-1),lessThan(dir,vec3(0)))/max(abs(dir),vec3(1e-8));
                    float farT=light.w>0.0 ? dist : 1e6;
                    for (uint b=0u; b<count; b++) {
                        uint k=marker+1u+2u*b;
                        vec3 a=(params[k].xyz-x)*inv, z=(params[k+1u].xyz-x)*inv;
                        vec3 lo=min(a,z), hi=max(a,z);
                        if (max(max(lo.x,lo.y),max(lo.z,.0001))<min(min(hi.x,hi.y),min(hi.z,farT))) {
                            bits|=1u<<l;
                            break;
                        }
                    }
                    if (mesh!=0u && (bits & (1u<<l))==0u && meshShadow(mesh,x,dir,inv,farT))
                        bits|=1u<<l;
                }
                return bits;
            }
            void projectGas(uint pass, uint gid, ivec3 cell, ivec3 dims, uint mask) {
                if (nodes[id].x.w < 0.0) return;
                vec3 velocity = particles[gid].velAndLife.xyz;
                float div = 0.0, neighborsP = 0.0, degree = 0.0;
                for (int axis = 0; axis < 3; axis++) {
                    ivec3 e = ivec3(0);
                    e[axis] = 1;
                    int right = adjacent(cell+e, dims);
                    bool high = outlet(cell,dims,axis,1,mask);
                    bool low = outlet(cell,dims,axis,-1,mask);
                    if (pass == 8u) {
                        velocity[axis] = right < 0 ? (high ? max(0.0,nodes[id].lambda[axis]+nodes[id].density) : 0.0)
                                : nodes[id].lambda[axis] -
                                (nodes[right].density - nodes[id].density);
                        continue;
                    }
                    int left = adjacent(cell-e, dims);
                    if (pass == 5u) {
                        if (right < 0) velocity[axis] = high ? max(0.0,velocity[axis]) : 0.0;
                        div += velocity[axis];
                        if (left >= 0) div -= particles[gid - id + uint(left)].velAndLife[axis];
                        else if (low) div -= min(0.0,velocity[axis]);
                        continue;
                    }
                    // Zero exterior pressure replaces the no-flux wall stencil.
                    if (low) degree++;
                    if (high) degree++;
                    if (left >= 0) {
                        neighborsP += pass == 6u ? nodes[left].density : intBitsToFloat(nodes[left].scratch);
                        degree++;
                    }
                    if (right >= 0) {
                        neighborsP += pass == 6u ? nodes[right].density : intBitsToFloat(nodes[right].scratch);
                        degree++;
                    }
                }
                if (pass == 5u) {
                    nodes[id].lambda = vec4(velocity, div);
                    nodes[id].density = 0.0;
                } else if (pass == 8u) {
                    particles[gid].velAndLife.xyz = velocity;
                    // Integrated gas never uses sprite width. Zero the mask on empty
                    // cells and when the last blocker has left this window.
                    if (params[h+6u].y>0.0 && uintBitsToFloat(particles[gid].colorRibbon.z)>.0001)
                        particles[gid].sizeRotRand.x=float(sceneMask(nodes[id].x.xyz));
                } else {
                    float next = (neighborsP - nodes[id].lambda.w) / max(1.0, degree);
                    if (pass == 6u) nodes[id].scratch = floatBitsToInt(mix(nodes[id].density, next, 0.72));
                    else nodes[id].density = mix(intBitsToFloat(nodes[id].scratch), next, 0.72);
                }
            }

            bool solid(vec3 x) {
                uint marker = worldMarker();
                for (uint b = 0u; b < uint(params[marker].x); b++) {
                    uint p = marker + 1u + b * 2u;
                    if (all(greaterThanEqual(x, params[p].xyz)) && all(lessThanEqual(x, params[p+1u].xyz))) return true;
                }
                return false;
            }
            // Grid history feeds buoyancy and combustion on the next sweep. Drivers may
            // truncate instead of rounding packHalf2x16. Pre-round this bounded [0,8]
            // state to a representable binary16 value, including the subnormal range.
            uint gridHistory(vec2 state) {
                uvec2 bits = floatBitsToUint(state);
                uvec2 even = (bits + 4095u + ((bits >> 13u) & 1u)) & 0xffffe000u;
                vec2 tiny = roundEven(state * 16777216.0) * (1.0 / 16777216.0);
                return packHalf2x16(mix(uintBitsToFloat(even), tiny, lessThan(state, vec2(1.0 / 16384.0))));
            }
            void simulateGrid(uint pass, EmitterInstanceGpu em, uint gid, float age, vec3 velocity, bool local, int steps) {
                bool water = mode == 8;
                int layers = water ? 1 : max(1, int(em.slotInfo.y) / (width * width));
                ivec3 dims = ivec3(width, layers, water ? int(em.slotInfo.y) / width : width);
                ivec3 cell = ivec3(int(i) % width, int(i) / (width * dims.z), (int(i) / width) % dims.z);
                uint mask = em.spawnInfo.w >> 8u;
                if (pass >= 5u) {
                    if (pass==8u && (em.spawnInfo.w & 128u)!=0u) particles[gid].sizeRotRand.x=0.0;
                    projectGas(pass, gid, cell, dims, mask);
                    return;
                }
                vec3 offset = vec3(cell) - 0.5 * vec3(dims - 1);
                offset.y = float(cell.y);
                float spacing = radius * 2.0;
                bool oriented = (em.spawnInfo.w & 32u) != 0u;
                vec4 invRot = vec4(-em.quat.xyz,em.quat.w);
                vec3 center = oriented ? transformLocalToOrigin(em,offset*spacing)
                        : (local ? vec3(0.0) : em.curPosAndScaleY.xyz) + offset * spacing;
                vec4 surface = params[h + 6u];
                if (water) center.y += surface.w;
                float source = (em.spawnInfo.w & 64u)!=0u ? 0.0 : exp(-dot(offset.xz, offset.xz) * 0.6) * float(cell.y == 0);
                float speedCap = min(contact.z, 12.0);
                float tick = min(dt / float(steps), 0.25 * spacing / (speedCap + (water ? 4.5 : 0.1)));
                if (pass == 1u) {
                    bool born = control.y == 0u && ((i + em.slotInfo.y - em.slotInfo.w % em.slotInfo.y)
                                % em.slotInfo.y < em.spawnInfo.x || nodes[id].prev.w < 0.0);
                    float quantity = born ? (water ? 0.25 + 0.2 * source : source) : uintBitsToFloat(particles[gid].colorRibbon.z);
                    vec2 heatFuel = born ? (water ? vec2(0.0) : vec2(source)) : unpackHalf2x16(particles[gid].colorRibbon.w);
                    if (born) velocity = water ? vec3(surface.y, 0.0, surface.z) : vec3(0);
                    if (!water && params[h+1u].w > 0.0) {
                        nodes[id].flux = 0;
                        nodes[id].head = 0;
                        nodes[id].link = 0;
                        if (i==0u && n<4u && params[h+1u].w>1.0)
                            for (uint k=n; k<4u; ++k) nodes[base+k].link=0;
                    }
                    nodes[id].x = vec4(center, solid(center) ? -1.0 : age);
                    nodes[id].v = vec4(velocity, quantity);
                    nodes[id].change = vec3(heatFuel, 0.0);
                    return;
                }
                if (pass == 2u || age < 0.0) return;
                if (nodes[id].x.w < 0.0) {
                    particles[gid].sizeRotRand.xy = vec2(0.0);
                    particles[gid].velAndLife.xyz = vec3(0.0);
                    // Negative zero retains zero mass when an obstacle leaves. Its sign bit
                    // marks an opaque cell to the lighting pass without another grid.
                    particles[gid].colorRibbon.zw = uvec2(water ? 0u : 0x80000000u,0u);
                    return;
                }
                vec4 state = nodes[id].v;
                vec2 thermal = nodes[id].change.xy;
                float sumFlux = 0.0;
                vec3 acceleration = vec3(0.0);
                vec2 heatFlux = vec2(0.0);
                vec3 curl = vec3(0), curlGradient = vec3(0);
                for (int k = 0; k < 6; k++) {
                    int axis = k / 2;
                    if (water && axis == 1) continue;
                    int side = 2 * (k % 2) - 1;
                    ivec3 dir = ivec3(0);
                    dir[axis] = side;
                    int b = adjacent(cell + dir, dims);
                    vec4 other = state;
                    vec2 otherHeat = thermal;
                    if (b >= 0) {
                        other = nodes[b].v;
                        otherHeat = nodes[b].change.xy;
                    } else {
                        other[axis] = -state[axis];
                    }
                    float speed = 0.5 * float(side) * (other[axis] + state[axis]);
                    if (!water) {
                        speed = b < 0 ? 0.0 : (side > 0 ? state[axis] : -other[axis]);
                        if (pass == 3u) curl += 0.5 * cross(vec3(dir), other.xyz);
                        if (pass == 4u) curlGradient += 0.5 * vec3(dir) * (b < 0 ? nodes[id].lambda.w : nodes[b].lambda.w);
                    }
                    if (b < 0 && outlet(cell,dims,axis,side,mask))
                        speed = max(0.0,float(side)*state[axis]);
                    sumFlux += speed * (speed > 0.0 ? state.w : other.w);
                    heatFlux += speed * (speed > 0.0 ? thermal : otherHeat);
                    acceleration += min(0.0, speed) * (state.xyz - other.xyz);
                    if (water) {
                        acceleration[axis] -= 0.5 * float(side) * 9.81 * other.w;
                        sumFlux += 0.5 * sqrt(9.81 * max(state.w, other.w)) * (state.w - other.w);
                    } else if (pass == 4u) {
                        float pressure = b >= 0 ? nodes[b].density : nodes[id].density;
                        acceleration[axis] -= 0.5 * float(side) * pressure;
                    }
                }
                if (pass == 3u) {
                    // Conservative quantity transport, with a local compressibility pressure for hot gas.
                    nodes[id].lambda = vec4(curl, length(curl));
                    nodes[id].density = max(0.0, state.w - tick * sumFlux / spacing) * interaction.x;
                    return;
                }
                float q = state.w - tick * sumFlux / spacing;
                vec3 force = fieldForce(center, oriented ? rotateQuat(em.quat,state.xyz) : state.xyz);
                if (oriented) force = rotateQuat(invRot,force);
                vec3 v = state.xyz + tick * (acceleration / spacing + force);
                float drive = flow.w == 0.0 ? 0.0 : params[uint(flow.w)].w;
                if (water) {
                    q = clamp(q, 0.0, 2.0);
                    v.y = 0.0;
                    if (drive > 0.0) {
                        // Paddle forcing acts on momentum only. Transport foam with the same face
                        // flux as the water and generate it at compressive, steep wave fronts.
                        float phase = em.vfOriginOff.w * 4.4 + offset.z * 0.17;
                        v.x += tick * drive * exp(-0.55 * float(cell.x * cell.x)) * (sin(phase) + 0.32*sin(1.71*phase));
                        float crest = smoothstep(.26, .37, q) * smoothstep(.01, .10, -sumFlux/spacing);
                        thermal.x = clamp((thermal.x - tick*heatFlux.x/spacing + tick*crest*5.0) * exp(-tick*1.6), 0., 1.);
                        vec3 tint = mix(vec3(.035,.29,.52), vec3(.92,.99,1.), thermal.x);
                        particles[gid].colorRibbon.xy = uvec2(packHalf2x16(tint.rg), packHalf2x16(vec2(tint.b, .75+.25*thermal.x)));
                    }
                    center.y += q - 0.25;
                } else {
                    vec3 curlDirection = curlGradient / max(1e-5, length(curlGradient));
                    v += tick * cross(curlDirection, nodes[id].lambda.xyz) * 0.6;
                    thermal = max(vec2(0.0), thermal - tick * heatFlux / spacing);
                    if ((em.spawnInfo.w & 1u) != 0u) {
                        thermal += tick * source * vec2(2.0, 3.0);
                        q += tick * source * 2.0;
                    }
                    if (mode == 10) {
                        float burned = min(thermal.y, tick * max(0.0, thermal.x - 0.08) * interaction.x);
                        thermal += vec2(2.0 * burned, -burned);
                        q += burned;
                    }
                    thermal = min(thermal * exp(-tick * vec2(0.8, 0.12)), vec2(8.0));
                    q = clamp(q * exp(-tick * interaction.w), 0.0, 4.0);
                    vec3 up = oriented ? rotateQuat(invRot,vec3(0,1,0)) : vec3(0,1,0);
                    v += up * tick * (thermal.x * 3.0 - q * 0.15);
                }
                v *= min(1.0, speedCap / max(1e-6, length(v))) * exp(-tick * interaction.w);
                if (any(isnan(v)) || any(isinf(v)) || isnan(q) || isinf(q)) {
                    particles[gid].posAndAge.w = -1.0;
                    return;
                }
                particles[gid].posAndAge.xyz = center;
                particles[gid].velAndLife.xyz = v;
                particles[gid].colorRibbon.zw = uvec2(floatBitsToUint(q), gridHistory(thermal));
                particles[gid].sizeRotRand.xy = vec2(spacing * (water ? 1.1 : 1.6 * smoothstep(0.001, 0.25, q)));
                if (!water) {
                    float heat = mode == 10 ? clamp(thermal.x, 0.0, 1.0) : 0.0;
                    vec3 rgb = mix(vec3(0.32,0.36,0.43), vec3(1.0,0.22 + 0.58 * heat,0.055), heat);
                    particles[gid].colorRibbon.xy = uvec2(packHalf2x16(rgb.rg), packHalf2x16(vec2(rgb.b, min(0.9, q))));
                }
            }

            // Immutable posed triangle stream. CDF and barycentric coordinates use a stable
            // per-slot seed. No host-side particle positions or per-particle texture reads.
            void sampleSurface(uint start, uint sampling, uint seed, out vec3 p, out vec4 color) {
                uvec3 meta = uvec3(params[start].xyz);
                float u = rand01(seed);
                uint lo = 0u, hi = meta.x - 1u;
                for (int step = 0; step < 14 && lo < hi; ++step) {
                    uint mid = (hi + lo) >> 1u;
                    if (u < params[start + 1u + 7u * mid].x) hi = mid;
                    else lo = mid + 1u;
                }
                uint a = start + 1u + 7u * lo;
                float r = sqrt(rand01(seed)), s = rand01(seed);
                vec3 w = vec3(1.0 - r, r * (1.0 - s), r * s);
                if (sampling != 0u) {
                    uint k = pcgHash(seed) % 3u;
                    w = vec3(0.0);
                    w[k] = sampling == 1u ? 1.0 : s;
                    w[(k+1u)%3u] = 1.0 - w[k];
                }
                vec4 pos = params[a+1u]*w.x + params[a+3u]*w.y + params[a+5u]*w.z;
                p = pos.xyz;
                color = params[a+2u]*w.x + params[a+4u]*w.y + params[a+6u]*w.z;
                if (meta.y != 0u) {
                    vec2 uv = clamp(vec2(pos.w, dot(w, params[a].yzw)), vec2(0.0), vec2(1.0));
                    uvec2 xy = min(uvec2(uv * vec2(meta.yz)), meta.yz - 1u);
                    uint index = xy.y * meta.y + xy.x;
                    vec4 texels = params[start + 1u + 7u * meta.x + index/2u];
                    uvec2 bits = uvec2(index%2u == 0u ? texels.xy : texels.zw);
                    color *= unpackUnorm4x8(bits.x | (bits.y << 16u)).bgra;
                }
            }

            void bindSurface(EmitterInstanceGpu em, uint gid, uint header, bool local, float age) {
                uvec4 map = uvec4(params[header]);
                vec4 settings = params[header+1u];
                float t = settings.x < 0.0 ? clamp(age / max(particles[gid].velAndLife.w, 0.00001), 0.0, 1.0) : settings.x;
                uint seed = pcgHash(i ^ em.spawnInfo.z);
                vec3 p;
                vec4 color;
                sampleSurface(map.x, map.w, seed, p, color);
                if (map.z == 3u) {
                    vec3 b;
                    vec4 c;
                    sampleSurface(map.y, map.w, seed, b, c);
                    float f = smoothstep(0.0, 1.0, t);
                    p = mix(p, b, f);
                    color = mix(color, c, f);
                } else if (map.z != 0u) {
                    if (map.z == 2u) t = 1.0 - t;
                    seed = pcgHash(seed + 314159u);
                    float delay = 0.55 * rand01(seed);
                    float f = smoothstep(delay, 1.0, t);
                    float phi = 6.2831853 * rand01(seed);
                    float lift = 0.4 + 1.2 * rand01(seed);
                    p += vec3(cos(phi), lift, sin(phi)) * (settings.y * f * (0.15 + 0.85 * rand01(seed)));
                    color.a *= 1.0 - smoothstep(0.6, 1.0, f);
                }
                if (color.a < settings.z || dot(color.rgb, vec3(0.2126, 0.7152, 0.0722)) < settings.w)
                    color.a = 0.0;
                particles[gid].posAndAge.xyz = local ? p : transformLocalToOrigin(em, p);
                particles[gid].colorRibbon.xy = uvec2(packHalf2x16(color.rg),packHalf2x16(color.ba));
            }

            // The gas snapshot is immutable during transfer. A failed reservation, including
            // a full or inactive destination, never consumes a liquid parcel.
            void depositVapor(uint gid, EmitterInstanceGpu liquid) {
                float table=params[h+1u].w;
                if (table>=0.0) return;
                uint r=uint(params[uint(-table)+2u].w);
                if (r==0u) return;
                uvec4 route=uvec4(params[r]);
                bool reversible=params[r+1u].w>0.0;
                float age=particles[gid].posAndAge.w;
                if (age<0.0) {
                    // Only previously deposited slots qualify. Hash links are dead after the
                    // final neighbor solve. Their prefix becomes a one-frame free stack.
                    if (reversible && age==-2.0 && (liquid.spawnInfo.w & 5u)==1u) {
                        int ticket=atomicAdd(nodes[route.y+(route.w>>4u)].link,1);
                        nodes[base+uint(ticket)].link=int(i);
                    }
                    return;
                }
                if ((particles[gid].colorRibbon.w & 15u)!=(route.w&15u)) return;
                EmitterInstanceGpu sink=emitters[route.z];
                vec4 grid=params[route.x+1u];
                int w=int(grid.z);
                ivec3 dims=ivec3(w,int(sink.slotInfo.y)/(w*w),w);
                vec3 pos=particles[gid].posAndAge.xyz-sink.curPosAndScaleY.xyz;
                if ((sink.spawnInfo.w & 32u)!=0u) {
                    vec3 scale=vec3(sink.prevPosAndScaleX.w,sink.curPosAndScaleY.w,sink.timeAndScaleZ.w);
                    if (any(lessThan(abs(scale),vec3(1e-6)))) return;
                    pos=rotateQuat(vec4(-sink.quat.xyz,sink.quat.w),pos)/scale;
                }
                pos=pos/(2.0*grid.x)+vec3(.5*float(w-1),0,.5*float(w-1));
                if (any(lessThan(pos,vec3(-.5))) || any(greaterThanEqual(pos,vec3(dims)-.5))) return;
                ivec3 cell=ivec3(floor(pos+.5));
                uint k=uint(cell.x+w*(cell.z+w*cell.y)), dest=route.y+k;
                if (k>=uint(params[route.x].x) || nodes[dest].x.w<0.0) return;
                ParticleStateGpu gas=particles[sink.slotInfo.x+k];
                if (gas.posAndAge.w<0.0) return;
                int cap=int(floor((4.0-uintBitsToFloat(gas.colorRibbon.z))*65536.0));
                int mass=int(roundEven(nodes[id].v.w*params[r+1u].x*65536.0));
                int old=atomicAdd(nodes[dest].flux,0);
                for (int tries=0;tries<16 && old+mass<=cap;tries++) {
                    int observed=atomicCompSwap(nodes[dest].flux,old,old+mass);
                    if (observed==old) {
                        float heat=clamp(uintBitsToFloat(particles[gid].colorRibbon.z)*.01,0.0,8.0);
                        atomicAdd(nodes[dest].head,int(roundEven(float(mass)*heat)));
                        particles[gid].posAndAge.w=reversible ? -2.0 : -1.0;
                        return;
                    }
                    old=observed;
                }
            }
            void storeGas(uint gid, float q, vec2 heat) {
                particles[gid].colorRibbon.zw=uvec2(floatBitsToUint(q),gridHistory(heat));
                vec2 blueAlpha=unpackHalf2x16(particles[gid].colorRibbon.y);
                particles[gid].colorRibbon.y=packHalf2x16(vec2(blueAlpha.x,min(.9,q)));
                particles[gid].sizeRotRand.xy=vec2(params[h+1u].x*3.2*smoothstep(.001,.25,q));
            }

            void commitVapor(uint gid) {
                if (params[h+1u].w<=0.0 || nodes[id].flux==0) return;
                float q=uintBitsToFloat(particles[gid].colorRibbon.z)+float(nodes[id].flux)/65536.0;
                vec2 heat=unpackHalf2x16(particles[gid].colorRibbon.w);
                heat.x=min(8.0,heat.x+float(nodes[id].head)/65536.0);
                storeGas(gid,q,heat);
            }

            float returnParcel(uint r, uint lane, float available, float temp, vec3 velocity, vec3 position) {
                vec4 spec=params[r+1u];
                if (!(temp<=spec.y) || available<roundEven(spec.w*spec.x*65536.0)) return 0.0;
                // One writer per gas cell, one claim per dormant slot across all workgroups.
                // Unaffordable mixed-mass slots can retry next frame without changing either phase.
                int ticket=atomicAdd(nodes[base+lane].link,-1)-1;
                if (ticket<0) return 0.0;
                uvec4 src=uvec4(params[r+2u]);
                uint slot=uint(nodes[src.y+uint(ticket)].link);
                float mass=nodes[src.y+slot].v.w;
                float debit=roundEven(mass*spec.x*65536.0);
                if (debit<=0.0 || debit>available) return 0.0;
                uint dest=emitters[src.z].slotInfo.x+slot;
                uint mat=uint(-params[src.x+1u].w)+3u+4u*src.w;
                vec3 tint=params[mat+3u].xyz;
                float volume=mass/params[mat].y;
                float alpha=unpackHalf2x16(particles[dest].colorRibbon.y).y;
                uint seq=(particles[dest].colorRibbon.w & 0xfff00000u)
                         | ((packHalf2x16(vec2(volume,0.0)) & 65535u)<<4u);
                particles[dest].posAndAge=vec4(position,0.0);
                particles[dest].velAndLife.xyz=velocity;
                particles[dest].colorRibbon=uvec4(packHalf2x16(tint.rg),packHalf2x16(vec2(tint.b,alpha)),
                                                  floatBitsToUint(temp),seq|src.w);
                return debit;
            }

            void condenseGrid(uint gid, EmitterInstanceGpu em) {
                float tag=params[h+1u].w;
                if (tag<=1.0 || nodes[id].x.w<0.0 || (em.spawnInfo.w & 4u)!=0u) return;
                ParticleStateGpu gas=particles[gid];
                if (gas.posAndAge.w<0.0) return;
                uint first=uint(tag);
                uint count=1u+(uint(params[first].w)>>4u);
                vec4 older=vec4(0.0);
                if (count>1u) older=params[first+3u];
                float reserve=count==1u ? params[first+1u].z : older.w;
                float q=uintBitsToFloat(gas.colorRibbon.z);
                if (q<=reserve) return;
                vec2 heat=unpackHalf2x16(gas.colorRibbon.w);
                float temp=100.0*heat.x/q;
                vec3 velocity=gas.velAndLife.xyz;
                if ((em.spawnInfo.w & 32u)!=0u) {
                    vec3 scale=vec3(em.prevPosAndScaleX.w,em.curPosAndScaleY.w,em.timeAndScaleZ.w);
                    if (any(lessThan(abs(scale),vec3(1e-6)))) return;
                    velocity=rotateQuat(em.quat,velocity*scale);
                }
                // Rotate priority spatially and over time. Each cell reads the same
                // pre-deposit snapshot, debits its own balance, then commits once.
                uint start=count==1u ? 0u : (i+uint(max(0.0,gas.posAndAge.w)*20.0))%count;
                float available=(q-reserve)*65536.0, debit=0.0;
                for (uint k=0u; k<count && available>debit; ++k) {
                    uint index=(start+k)%count;
                    uint route=first;
                    if (index!=0u) route=uint(older[index-1u]);
                    debit+=returnParcel(route,count-1u-index,available-debit,temp,velocity,gas.posAndAge.xyz);
                }
                if (debit<=0.0) return;
                float left=q-debit/65536.0;
                heat.x*=left/q;
                storeGas(gid,left,heat);
            }

            void main() {
                uvec4 tile = tiles[gl_WorkGroupID.x];
                h = tile.x; i = tile.y + gl_LocalInvocationIndex; base = tile.w; id = base + i;
                vec4 cfg = params[h];
                n = uint(cfg.x);
                if (i >= n || control.y >= uint(cfg.z)) return;
                if (control.x>=5u && (control.x==9u ? cfg.y!=3.0 : cfg.y<9.0)) return;
                EmitterInstanceGpu em = emitters[tile.z];
                uint gid = em.slotInfo.x + i;
                uint pass = control.x;
                if (pass==9u) { depositVapor(gid,em); return; }
                if (pass==10u) { commitVapor(gid); return; }
                if (pass==11u) { condenseGrid(gid,em); return; }
                bool local = cfg.w == 1.0 || cfg.w == 3.0;
                domain = cfg.w < 0.0 ? uint(-cfg.w) : 0u;
                if (pass == 0u) {
                    nodes[id].scratch = 0; // peak approach speed, reused as pressure scratch on gas grids
                    if ((em.spawnInfo.w & 2u) != 0u) nodes[id].prev = vec4(0,0,0,-1);
                    else nodes[id].prev = particles[gid].posAndAge - vec4(local ? vec3(0.0) : shiftDt.xyz, 0.0);
                    return;
                }
                mode = int(cfg.y);
                dt = clamp(shiftDt.w, 0.00001, 0.1);
                vec4 sizes = params[h + 1u];
                radius = sizes.x; reach = sizes.y; width = int(sizes.z);
                interaction = params[h + 2u]; contact = params[h + 3u];
                fields = params[h + 4u]; flow = params[h + 5u];
                bool fabric = mode >= 5 && mode <= 7;
                lattice = fabric && sizes.w > 0.0 ? params[uint(sizes.w)] : vec4(0.0);
                tearRatio = fabric && cfg.w >= 2.0 ? params[uint(sizes.w)+1u].x : 0.0;
                phaseTable = mode == 3 ? uint(abs(sizes.w)) : 0u;
                mixture = phaseTable > 0u ? params[phaseTable] : vec4(0.0);
                transport = mode == 3 && sizes.w < 0.0 ? params[phaseTable+1u] : vec4(0.0);
                bool hashed = (mode > 0 && mode <= 4) || lattice.w > 0.0;
                vec3 x = particles[gid].posAndAge.xyz, v = particles[gid].velAndLife.xyz;
                float age = particles[gid].posAndAge.w;
                if (mode == 0 && sizes.w > 0.0) {
                    if (pass == 4u && age >= 0.0) bindSurface(em, gid, uint(sizes.w), local, age);
                    return;
                }
                if (mode >= 8) {
                    simulateGrid(pass, em, gid, age, v, local, int(cfg.z));
                    return;
                }
                if (pass == 1u) {
                    nodes[id].head = -1;
                    if (control.y == 0u) {
                        nodes[id].lambda = vec4(0.0);
                        vec3 anchor = local ? vec3(0.0) : em.curPosAndScaleY.xyz;
                        bool born = (i + em.slotInfo.y - em.slotInfo.w % em.slotInfo.y) % em.slotInfo.y < em.spawnInfo.x;
                        if (born || nodes[id].prev.w < 0.0) nodes[id].prev.xyz = x - min(dt, max(0.0, age)) * v;
                        if (fabric && (born || pinned(int(i)))) {
                            x = anchor + vec3(float(int(i) % width) - 0.5 * float(width - 1), -float(int(i) / width), 0.0) * (2.0 * radius);
                            if (mode == 7) {
                                ivec3 xyz = ivec3(int(i) % width, int(i) / (width * width), (int(i) / width) % width);
                                x = anchor + (vec3(xyz) - 0.5 * vec3(width - 1, int(n) / (width * width) - 1, width - 1)) * (2.0 * radius);
                            }
                            nodes[id].prev.xyz = x;
                            v = vec3(0.0);
                        }
                        vec3 d = anchor - x;
                        vec3 force = fieldForce(x, v) + (fields.x * d + fields.y * vec3(d.z,0,-d.x)) / max(length(d), radius);
                        v = limited((v + force * dt) * exp(-interaction.w * dt));
                        if (fabric && pinned(int(i))) v = vec3(0.0);
                    }
                    nodes[id].x = vec4(x, age);
                    nodes[id].v = vec4(v, 0.0);
                    bool init = (i + em.slotInfo.y - em.slotInfo.w % em.slotInfo.y) % em.slotInfo.y < em.spawnInfo.x;
                    if (mode == 3) {
                        nodes[id].flux = 0;
                        prepareLiquid(gid,init || nodes[id].prev.w < 0.0);
                    }
                    if (domain != 0u && mode != 3) {
                        nodes[id].v.w = -float(mode);
                        nodes[id].lambda.xy = contact.xy;
                    }
                    if (tearRatio > 0.0 && !(control.y == 0u && init)) {
                        uint mask = particles[gid].colorRibbon.z >> 28u;
                        // Slot reuse replaces either endpoint, including the non-owning one.
                        if (control.y == 0u && mask != 0u && em.spawnInfo.x != 0u) {
                            for (int k=0; k<(mode==5 ? 1 : 4); k++) {
                                int b = edge(int(i),k);
                                if (b >= 0 && b < int(n) && (uint(b)+em.slotInfo.y-em.slotInfo.w%em.slotInfo.y)
                                        % em.slotInfo.y < em.spawnInfo.x) mask &= ~(1u << uint(k));
                            }
                        }
                        nodes[id].v.w = float(mask);
                    }
                    return;
                }
                if (pass==2u && mode==6 && lattice.w>1.5 && stripCloth()) boundStrip();
                if (age < 0.0) return;
                if (pass == 2u) {
                    if (hashed) nodes[id].link = atomicExchange(nodes[bucket(ivec3(floor(nodes[id].x.xyz / reach)))].head, int(id));
                    return;
                }
                x = nodes[id].x.xyz; v = nodes[id].v.xyz;
                vec3 dx = vec3(0.0), dv = vec3(0.0);
                if (pass == 3u) {
                    if (mode == 3) neighbors(true, dx, dv);
                    if (fabric) constraints(gid);
                    return;
                }
                if (hashed && (!fabric || !pinned(int(i)))) {
                    neighbors(false, dx, dv);
                    if (transport.x > 0.0) transferHeat(gid);
                    if (mode == 2 || mode == 3) dx += dv * dt;
                }
                if (fabric && !pinned(int(i))) {
                    vec3 projected = correction();
                    if (lattice.x > 0.0) projected += bendCorrection();
                    if (lattice.y > 0.0) projected += volumeCorrection();
                    dx += projected;
                    dv += projected / dt;
                }
                x += dx;
                v = limited(v + dv);
                uint fieldSet = flow.w == 0.0 ? 0u : uint(params[uint(flow.w)].x);
                uint mesh = fieldSet == 0u ? 0u : uint(params[fieldSet].y);
                if ((!fabric || !pinned(int(i))) && (params[h + 6u].x != 0.0 || mesh != 0u
                        || (mode == 6 && lattice.w > 1.5))) sweep(x, v, mesh);
                if (any(isnan(x)) || any(isinf(x)) || any(isnan(v)) || any(isinf(v))) {
                    particles[gid].posAndAge.w = -1.0;
                    return;
                }
                particles[gid].posAndAge.xyz = x;
                particles[gid].velAndLife.xyz = v;
            }
            """;

    static ShaderProgram compile() {
        return JsonGpuShaderCompiler.buildProgram("LumenFXJsonPhysics", BODY, 64, List.of(
                new ShaderBinding.UniformBuffer("Step", 0, 0, 0),
                new ShaderBinding.StorageBuffer("ParticlesBuffer", ComputeAccess.READ_WRITE, 0, 1, 1),
                new ShaderBinding.StorageBuffer("EmittersBuffer", ComputeAccess.READ_ONLY, 0, 2, 2),
                new ShaderBinding.StorageBuffer("ParamsBuffer", ComputeAccess.READ_ONLY, 0, 3, 3),
                new ShaderBinding.StorageBuffer("TilesBuffer", ComputeAccess.READ_ONLY, 0, 4, 4),
                new ShaderBinding.StorageBuffer("WorkBuffer", ComputeAccess.READ_WRITE, 0, 5, 5)
        ));
    }
}
