package com.kltyton.lumenfx.client.render.gpu.fragment;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.render.gpu.json.GpuProgramCompiler;
import java.util.ArrayList;

/** Fixed, trusted rigid-body kernels. The caller alternates old and new state after each dispatch. */
public final class FragmentKernels {
    public static final int GROUP = 64;

    private static final String SHARED = """
            layout(local_size_x = 64) in;
            struct Pose { vec4 pos; vec4 q; vec4 vel; vec4 spin; };
            vec3 rotateBy(vec4 q, vec3 v) {
                return v + 2.0 * cross(q.xyz, cross(q.xyz, v) + q.w * v);
            }
            """;

    private static final String RIGID = SHARED + """
            struct Body { vec4 center; vec4 ix; vec4 iy; vec4 iz; vec4 shape; };
            vec3 limited(vec3 v, float maxSpeed) {
                return v * min(1.0, maxSpeed / max(1e-12, length(v)));
            }
            mat3 inertiaWorld(Body b, vec4 q) {
                mat3 r = mat3(rotateBy(q,vec3(1,0,0)), rotateBy(q,vec3(0,1,0)), rotateBy(q,vec3(0,0,1)));
                return r * mat3(b.ix.xyz, b.iy.xyz, b.iz.xyz) * transpose(r);
            }
            float effectiveMass(vec3 lever, vec3 axis, mat3 inv) {
                vec3 arm = cross(lever,axis);
                return max(0.0,dot(arm,inv*arm));
            }
            """;

    private static final String PREDICT = RIGID + """
            struct Obstacle { vec4 lo; vec4 hi; };
            layout(LFX_BINDING(0),std430) readonly buffer Bodies { Body bodies[]; };
            layout(LFX_BINDING(1),std430) readonly buffer Points { vec4 points[]; };
            layout(LFX_BINDING(2),std430) readonly buffer Previous { Pose previous[]; };
            layout(LFX_BINDING(3),std430) readonly buffer Controls { vec4 env; vec4 mat; vec4 hit; vec4 kick; };
            layout(LFX_BINDING(4),std430) readonly buffer Boxes { Obstacle boxes[]; };
            layout(LFX_BINDING(5),std430) writeonly buffer Next { Pose result[]; };

            // Normal and Coulomb tangential impulses at a contact lever in world coordinates.
            void collision(inout vec3 v, inout vec3 w, mat3 inv, float im, vec3 lever, vec3 n) {
                vec3 cv = v + cross(w, lever);
                float normalSpeed = dot(cv, n);
                if (normalSpeed >= 0.0) return;
                vec3 arm = cross(lever, n);
                float bounce = normalSpeed < -0.45 ? env.w : 0.0;
                float j = -(1.0 + bounce) * normalSpeed / (im + max(0.0, dot(arm, inv * arm)));
                v += n * (j * im);
                w += inv * (arm * j);
                cv = v + cross(w, lever);
                vec3 tangent = cv - n * dot(cv, n);
                float speed = length(tangent);
                if (speed > 1e-6) {
                    tangent /= speed;
                    vec3 ta = cross(lever, tangent);
                    float friction = min(mat.x * j, speed / (im + max(0.0, dot(ta, inv * ta))));
                    v -= tangent * (friction * im);
                    w -= inv * (ta * friction);
                }
            }

            vec4 contactBall(Body b, Pose pose, int index) {
                vec4 ball = points[int(b.shape.x + b.shape.y) + index];
                return vec4(rotateBy(pose.q,ball.xyz),ball.w);
            }
            // One prepared instance fits in a single 64-lane group. Include this step's kick in
            // both participants' predicted paths before testing relative motion.
            shared vec4 forecastV[64];
            shared vec4 forecastW[64];
            shared vec4 forecastQ[64];
            shared float wallLimit[64];
            shared int firstPair[64];
            vec4 integrate(vec4 q, vec3 w, float dt) {
                return normalize(q + 0.5 * dt * vec4(q.w*w + cross(w,q.xyz),-dot(w,q.xyz)));
            }
            struct Sweep { float time; vec3 n; vec3 lever; };
            Sweep noHit() { return Sweep(2.0,vec3(0),vec3(0)); }
            #ifdef LFX_TRIANGLE_WALLS
            Sweep firstWall(Body b, vec3 p, vec4 q, vec3 travel, vec4 endQ);
            #else
            // Conservative advancement against the rounded AABB. The separating plane at
            // the closest point gives a lower bound to impact, including edge and corner cases.
            float sweepBox(vec3 origin, vec3 travel, float radius, vec3 lo, vec3 hi,
                           float limit, out vec3 normal) {
                float t = 0.0;
                for (int it = 0; it < 10; ++it) {
                    vec3 c = origin + travel*t;
                    vec3 d = c - clamp(c,lo,hi);
                    float dist = length(d);
                    if (dist < 1e-8) return 2.0; // initially embedded: discrete depenetration below
                    normal = d / dist;
                    float closing = -dot(travel,normal);
                    if (closing < 1e-8) return 2.0;
                    float gap = dist-radius;
                    if (gap <= 0.000001) return t;
                    t += gap/closing;
                    if (t > limit) return 2.0;
                }
                return t;
            }
            Sweep firstWall(Body b, vec3 p, vec4 q, vec3 travel, vec4 endQ) {
                Sweep best = noHit();
                for (int k = 0; k < boxes.length(); ++k) {
                    vec3 lo = boxes[k].lo.xyz, hi = boxes[k].hi.xyz;
                    if (lo.x >= hi.x) continue;
                    if (any(lessThan(max(p,p+travel)+b.shape.z,lo))
                        || any(greaterThan(min(p,p+travel)-b.shape.z,hi))) continue;
                    for (int j = 0; j < int(b.shape.w); ++j) {
                        vec4 ball = points[int(b.shape.x+b.shape.y)+j];
                        vec3 start = rotateBy(q,ball.xyz), end = rotateBy(endQ,ball.xyz);
                        vec3 n;
                        float t = sweepBox(p+start,travel+(end-start),ball.w,lo,hi,min(1.0,best.time),n);
                        if (t < best.time) best = Sweep(t,n,mix(start,end,t)-n*ball.w);
                    }
                }
                return best;
            }
            #endif
            Sweep forecast(int id) {
                Body b = bodies[id];
                Pose s = previous[id];
                vec3 delta = s.pos.xyz-hit.xyz;
                float distanceToHit = length(delta);
                float falloff = hit.w > 0.0 ? 1.0 - smoothstep(0.0,hit.w,distanceToHit) : 0.0;
                vec3 impulse = (kick.xyz + kick.w*delta/max(distanceToHit,1e-6))*falloff;
                float stress = length(impulse);
                bool linked = b.ix.w > 0.0 && s.vel.w < .5;
                bool locked = s.pos.w < 0.0 && !linked && stress < mat.z;
                bool sleeping = s.pos.w >= .45 && stress < 1e-7;
                vec3 v = vec3(0), w = vec3(0);
                if (b.center.w > 0.0 && !locked && !sleeping && mat.w < 0.0) {
                    float drag = exp(-mat.y * env.x);
                    v = limited(s.vel.xyz+impulse*b.center.w-vec3(0,env.y*env.x,0),96.0)*drag;
                    w = limited(s.spin.xyz+inertiaWorld(b,s.q)*cross(-delta,impulse),80.0)*drag;
                }
                forecastV[id] = vec4(v,locked ? 0.0 : b.center.w);
                forecastW[id] = vec4(w,stress);
                vec4 endQ = integrate(s.q,w,env.x);
                forecastQ[id] = endQ;
                Sweep wall = noHit();
                if (dot(v,v)+dot(w,w)>0.0) wall = firstWall(b,s.pos.xyz,s.q,v*env.x,endQ);
                wallLimit[id] = wall.time;
                return wall;
            }
            """;

    private static final String BALL_CONTACTS = """
            // Keep the deepest initial overlap, otherwise the first time of impact. The stable
            // quadratic root uses relative motion of both proxies, including their rotated offsets.
            bool contactPatch(Body a, Pose sa, Body b, Pose sb, int i, int k,
                              out vec3 normal, out float depth, out vec3 armA, out vec3 armB, out float time) {
                vec3 delta = sa.pos.xyz - sb.pos.xyz;
                float broad = a.shape.z + b.shape.z;
                vec3 travel = (forecastV[i].xyz-forecastV[k].xyz)*env.x;
                float limit = min(1.0,min(wallLimit[i],wallLimit[k]));
                float nearest = clamp(-dot(delta,travel)/max(dot(travel,travel),1e-20),0.0,limit);
                vec3 nearPoint = delta+travel*nearest;
                if (dot(nearPoint,nearPoint) > broad*broad) return false;
                depth = 0.0;
                time = 2.0;
                bool first = i < k;
                int best = 65536;
                for (int ia = 0; ia < int(a.shape.w); ++ia) {
                    vec4 pa = contactBall(a,sa,ia);
                    vec3 endA = rotateBy(forecastQ[i],points[int(a.shape.x+a.shape.y)+ia].xyz);
                    for (int ib = 0; ib < int(b.shape.w); ++ib) {
                        vec4 pb = contactBall(b,sb,ib);
                        vec3 d = delta + (pa.xyz - pb.xyz);
                        float radius = pa.w + pb.w;
                        vec3 endB = rotateBy(forecastQ[k],points[int(b.shape.x+b.shape.y)+ib].xyz);
                        vec3 motion = travel + ((endA-pa.xyz)-(endB-pb.xyz));
                        float separation = dot(d,d)-radius*radius;
                        float t = 0.0;
                        if (separation >= 0.0) {
                            float closing = -dot(d,motion);
                            if (closing <= 0.0) continue;
                            float disc = closing*closing - dot(motion,motion)*separation;
                            if (disc < 0.0) continue;
                            t = separation / (closing+sqrt(disc));
                            if (t > min(time,limit)) continue;
                            d += motion * t;
                        }
                        float dist = length(d);
                        float overlap = max(0.0,radius - dist);
                        int key = first ? ia*16 + ib : ib*16 + ia;
                        if (t == time && (overlap < depth || (overlap == depth && key >= best))) continue;
                        best = key;
                        depth = overlap;
                        time = t;
                        normal = dist > 1e-7 ? d/dist : vec3(first ? 1.0 : -1.0,0,0);
                        armA = mix(pa.xyz,endA,t) - normal*(pa.w - depth*.5);
                        armB = mix(pb.xyz,endB,t) + normal*(pb.w - depth*.5);
                    }
                }
                return time <= 1.0;
            }
            """;

    private static final String INTEGRATE = """
            void main() {
                uint lane = gl_GlobalInvocationID.x;
                bool valid = lane < uint(previous.length());
                // No invocation may exit before both barriers. Spare lanes use a valid input
                // index but perform no contact search and never write a pose.
                uint i = valid ? lane : 0u;
                Sweep wall = noHit();
                if (valid) wall = forecast(int(i));
                barrier();
                Body b = bodies[i];
                Pose s = previous[i];
                float im = b.center.w;
                float dt = env.x;
                vec3 p = s.pos.xyz, v = forecastV[i].xyz, w = forecastW[i].xyz;
                vec4 q = s.q;
                float stress = forecastW[i].w;
                mat3 inv = inertiaWorld(b,q);
                vec3 speedChange = vec3(0), spinChange = vec3(0), correction = vec3(0);
                float impactTime = 2.0;
                vec3 impactPush = vec3(0), impactSpin = vec3(0);
                float impactStress = 0.0;
                bool supported = false;
                int parent = int(b.ix.w) - 1;
                bool attached = parent >= 0 && s.vel.w < .5;
                bool linked = attached;
                int chosen = -1;
                int neighbors = valid && im > 0.0 && mat.w < 0.0 ? previous.length() : 0;
                for (int k = 0; k < neighbors; ++k) {
                    if (uint(k) == i) continue;
                    Pose other = previous[k];
                    Body ob = bodies[k];
                    bool otherAttached = ob.ix.w > 0.0 && other.vel.w < .5;
                    if ((attached && k == parent) || (otherAttached && int(ob.ix.w) == int(i)+1)) {
                        linked = true;
                        stress = max(stress,other.spin.w*.6);
                        continue;
                    }
                    vec3 n, ra, rb;
                    float depth, time;
                    if (!contactPatch(b,s,ob,other,int(i),k,n,depth,ra,rb,time)) continue;
                    if (time > 0.0 && time >= impactTime) continue;
                    float otherIm = forecastV[k].w;
                    mat3 otherInv = otherIm > 0.0 ? inertiaWorld(ob,other.q) : mat3(0);
                    float reciprocal = im + otherIm;
                    vec3 dv = v + cross(w,ra) - forecastV[k].xyz - cross(forecastW[k].xyz,rb);
                    float closing = max(0.0,-dot(s.vel.xyz + cross(s.spin.xyz,ra)
                            - other.vel.xyz - cross(other.spin.xyz,rb),n));
                    float approach = max(0.0, -dot(dv,n));
                    float denom = reciprocal + effectiveMass(ra,n,inv) + effectiveMass(rb,n,otherInv);
                    float j = (1.0 + (approach > .45 ? env.w : 0.0)) * approach / denom;
                    // Static support forces alone must not wake, unpin or break a resting body.
                    float contactLoad = (1.0 + (closing > .45 ? env.w : 0.0))*closing/denom;
                    if (forecastW[k].w > 0.0 || forecastW[i].w > 0.0) contactLoad = max(contactLoad,j);
                    vec3 tangent = dv - n*dot(dv,n);
                    float slip = length(tangent);
                    vec3 push = n*j;
                    if (slip > 1e-6) {
                        tangent /= slip;
                        float td = reciprocal + effectiveMass(ra,tangent,inv) + effectiveMass(rb,tangent,otherInv);
                        push -= tangent*min(mat.x*j,slip/td);
                    }
                    if (time > 0.0) {
                        chosen = k;
                        impactTime = time;
                        impactPush = push*im;
                        impactSpin = inv*cross(ra,push);
                        impactStress = contactLoad;
                        continue;
                    }
                    stress = max(stress,contactLoad);
                    speedChange += push*im;
                    spinChange += inv*cross(ra,push);
                    correction += n*(max(0.0,depth - .00001)*.8*im/reciprocal);
                    supported = supported || n.y > .5;
                }
                if (valid) firstPair[i] = chosen;
                barrier();
                if (!valid) return;
                if (im == 0.0) { result[i] = s; return; }
                if (mat.w >= 0.0) {
                    // Do not rely on FMA contraction in mix() to hit the final value exactly.
                    if (mat.w >= 1.0) {
                        result[i] = Pose(vec4(b.center.xyz,-1),vec4(0,0,0,1),vec4(0),vec4(0));
                        return;
                    }
                    vec4 target = vec4(0,0,0, q.w < 0.0 ? -1.0 : 1.0);
                    result[i] = Pose(vec4(mix(p,b.center.xyz,mat.w), -1.0),
                            normalize(mix(q,target,mat.w)), vec4(0,0,0,s.vel.w), vec4(0));
                    return;
                }
                // Only a mutual first hit may exchange momentum. A third proxy along the old
                // trajectory must not absorb an impulse after the nearer hit has deflected it.
                if (chosen >= 0 && forecastV[chosen].w > 0.0 && firstPair[chosen] != int(i)) {
                    impactTime = 2.0;
                    impactStress = 0.0;
                }
                stress = max(stress,impactStress);
                if ((!attached && s.pos.w < 0.0 && stress < mat.z) || (s.pos.w >= 0.45 && stress < 1e-7)) {
                    s.spin.w = 0.0;
                    result[i] = s; return;
                }
                float quiet = s.pos.w < 0.0 || forecastW[i].w > 0.0 ? 0.0 : s.pos.w;
                v = limited(v + speedChange,96.0);
                w = limited(w + spinChange,80.0);
                p += correction;
                float remaining = dt;
                if (impactTime <= 1.0) {
                    p += v*(dt*impactTime);
                    q = integrate(q,w,dt*impactTime);
                    remaining *= 1.0-impactTime;
                    v = limited(v+impactPush,96.0);
                    w = limited(w+impactSpin,80.0);
                    supported = supported || impactPush.y > .00001;
                }
                // A collision or an old penetration can change the trajectory. Never reuse a
                // static hit from a superseded path. Bound the number of secondary wall bounces.
                bool changed = impactTime <= 1.0 || dot(correction,correction)+dot(speedChange,speedChange)
                               + dot(spinChange,spinChange) > 0.0;
                for (int bounce = 0; bounce < 3 && remaining > 0.0; ++bounce) {
                    vec4 endQ = integrate(q,w,remaining);
                    if (changed) wall = firstWall(b,p,q,v*remaining,endQ);
                    if (wall.time > 1.0) { p += v*remaining; q = endQ; break; }
                    p += v*(wall.time*remaining);
                    q = normalize(mix(q,endQ,wall.time));
                    collision(v,w,inertiaWorld(b,q),im,wall.lever,wall.n);
                    supported = supported || wall.n.y > .5;
                    remaining *= 1.0-wall.time;
                    changed = true;
                }
                inv = inertiaWorld(b,q);
                // Re-evaluate overlap on the final pose, including off-centre torque.
                for (int k = 0; k < boxes.length(); ++k) {
                    vec3 lo = boxes[k].lo.xyz, hi = boxes[k].hi.xyz;
                    if (lo.x >= hi.x) continue;
                    vec3 broad = p-clamp(p,lo,hi);
                    if (dot(broad,broad) >= b.shape.z*b.shape.z) continue;
                    float deepest = 0.0;
                    vec3 axisN = vec3(0), lever = vec3(0);
                    #ifdef LFX_TRIANGLE_WALLS
                    overlapBox(b,p,q,lo,hi,deepest,axisN,lever);
                    #else
                    for (int a = 0; a < int(b.shape.w); ++a) {
                        vec4 ball = points[int(b.shape.x+b.shape.y)+a];
                        vec3 localCenter = rotateBy(q,ball.xyz);
                        vec3 center = p + localCenter;
                        vec3 d = center - clamp(center, lo, hi);
                        float dist = length(d);
                        if (dist >= ball.w) continue;
                        vec3 n;
                        if (dist > 1e-6) {
                            n = d / dist;
                        } else {
                            vec3 face = min(center-lo,hi-center);
                            int axis = face.x < face.y ? 0 : 1;
                            if (face.z < face[axis]) axis = 2;
                            n = vec3(0);
                            n[axis] = center[axis] - lo[axis] < hi[axis] - center[axis] ? -1.0 : 1.0;
                            dist = -face[axis];
                        }
                        if (ball.w - dist <= deepest) continue;
                        deepest = ball.w - dist;
                        axisN = n;
                        lever = localCenter - n*ball.w;
                    }
                    #endif
                    if (deepest <= 0.0) continue;
                    p += axisN * deepest;
                    collision(v,w,inv,im,lever,axisN);
                    supported = supported || axisN.y > 0.5;
                }
                // Exact vertex support on the ground. Average a flat contact patch to avoid artificial torque.
                float bottom = 1e10;
                vec3 feet = vec3(0);
                int count = 0;
                for (int j = 0; j < int(b.shape.y); ++j) {
                    vec3 f = rotateBy(q, points[int(b.shape.x)+j].xyz);
                    if (f.y < bottom - 0.0001) { feet = vec3(0); count = 0; }
                    bottom = min(bottom, f.y);
                    if (f.y <= bottom + 0.0001) { feet += f; ++count; }
                }
                if (p.y + bottom <= env.z + 1e-6) {
                    p.y = env.z - bottom;
                    collision(v,w,inv,im,feet/float(max(1,count)),vec3(0,1,0));
                    supported = true;
                }
                if (supported) w *= exp(-dt*3.0);
                if (linked) {
                    // Temporary support flag consumed by the following bond pass. The public pose
                    // never exposes this encoding. Connected members vote after constraint solving.
                    if (supported) quiet += 2.0;
                } else {
                    quiet = supported && dot(v,v) < .0016 && dot(w,w) < .0049 ? quiet + dt : 0.0;
                    if (quiet >= 0.45) { v = vec3(0); w = vec3(0); }
                }
                result[i] = Pose(vec4(p,quiet), q, vec4(limited(v,96.0),s.vel.w), vec4(limited(w,80.0),stress));
            }
            """;

    private static final String BONDS = RIGID + """
            layout(LFX_BINDING(0),std430) readonly buffer Bodies { Body bodies[]; };
            layout(LFX_BINDING(1),std430) readonly buffer Previous { Pose previous[]; };
            layout(LFX_BINDING(2),std430) readonly buffer Controls { vec4 env; vec4 mat; vec4 hit; vec4 kick; };
            layout(LFX_BINDING(3),std430) writeonly buffer Next { Pose result[]; };
            int degree(int id) {
                int n = bodies[id].ix.w > 0.0 && previous[id].vel.w < .5 ? 1 : 0;
                for (int k = 0; k < previous.length(); ++k)
                    if (int(bodies[k].ix.w) == id+1 && previous[k].vel.w < .5) ++n;
                return max(1,n);
            }
            Pose solveLinks(int id) {
                Pose s = previous[id];
                if (bodies[id].center.w == 0.0) return s;
                vec3 dv = vec3(0), dw = vec3(0);
                float bias = .16/max(env.x,1e-5);
                // Jacobi gather. Each endpoint computes the same impulse at the same world anchor.
                // The reaction changes both momenta without atomic writes to neighbouring poses.
                for (int child = 0; child < previous.length(); ++child) {
                    Body b = bodies[child];
                    int parent = int(b.ix.w)-1;
                    if (parent < 0 || (id != parent && id != child)) continue;
                    Pose pb = previous[child];
                    if (pb.vel.w >= .5) continue;
                    Body a = bodies[parent];
                    Pose pa = previous[parent];
                    // Skip a sleeping link as a pair. When one endpoint wakes, both lanes must
                    // participate immediately or half of the reaction impulse would be lost.
                    bool restingA = pa.pos.w < 0.0 || (pa.pos.w >= .45 && pa.pos.w < 2.0);
                    bool restingB = pb.pos.w >= .45 && pb.pos.w < 2.0;
                    if (restingA && restingB) continue;
                    float ma = pa.pos.w < 0.0 ? 0.0 : a.center.w;
                    float mb = b.center.w;
                    mat3 ia = ma > 0.0 ? inertiaWorld(a,pa.q) : mat3(0);
                    mat3 ib = inertiaWorld(b,pb.q);
                    vec3 rest = b.center.xyz - a.center.xyz;
                    vec3 sep = pb.pos.xyz - pa.pos.xyz;
                    vec3 ra = sep * .5, rb = -ra;
                    vec3 err = sep - .5*(rotateBy(pa.q,rest) + rotateBy(pb.q,rest));
                    vec3 motion = pb.vel.xyz + cross(pb.spin.xyz,rb) - pa.vel.xyz - cross(pa.spin.xyz,ra);
                    vec3 rhs = motion + limited(bias*err,24.0);
                    vec3 axis = rhs/max(length(rhs),1e-12);
                    float mass = ma+mb+effectiveMass(ra,axis,ia)+effectiveMass(rb,axis,ib);
                    vec3 impulse = -rhs/mass;
                    vec3 rotation = pb.q.xyz*pa.q.w - pa.q.xyz*pb.q.w - cross(pb.q.xyz,pa.q.xyz);
                    rotation *= dot(pa.q,pb.q) < 0.0 ? -2.0 : 2.0;
                    vec3 spin = pb.spin.xyz - pa.spin.xyz + ia*cross(ra,impulse) + ib*cross(rb,impulse)
                              + limited(bias*rotation,16.0);
                    vec3 axisW = spin/max(length(spin),1e-12);
                    vec3 torque = -spin/max(1e-20,dot(axisW,(ia+ib)*axisW));
                    float load = max(length(impulse),length(torque)/max(.001,length(rest)));
                    load = max(load,max(pb.spin.w,pa.spin.w*.6));
                    if (load >= b.iy.w) {
                        if (id == child) { s.vel.w = 1.0; s.spin.w = max(s.spin.w,load); }
                        continue;
                    }
                    float share = b.iz.w / float(max(degree(parent),degree(child)));
                    if (id == child) {
                        dv += share * mb * impulse;
                        dw += share * (ib * (cross(rb,impulse) + torque));
                    } else {
                        dv -= share * ma * impulse;
                        dw -= share * (ia * (cross(ra,impulse) + torque));
                    }
                }
                s.vel.xyz = limited(s.vel.xyz+dv,96.0);
                s.spin.xyz = limited(s.spin.xyz+dw,80.0);
                return s;
            }

            // The importer guarantees a forest and <=64 bodies. Resolve the current forest
            // after breakage inside one work group, without reading any other lane's output SSBO.
            shared int nextParent[64];
            shared int rootOf[64];
            shared vec4 vote[64];
            void main() {
                int id = int(gl_GlobalInvocationID.x);
                int count = previous.length();
                Pose s;
                if (id < count) {
                    s = solveLinks(id);
                    nextParent[id] = s.vel.w < .5 ? int(bodies[id].ix.w)-1 : -1;
                    bool anchored = bodies[id].center.w == 0.0 || s.pos.w < 0.0;
                    bool support = anchored || s.pos.w >= 2.0;
                    if (s.pos.w >= 2.0) s.pos.w -= 2.0;
                    Pose before = previous[id];
                    // A static support supplies a gravity-balancing velocity after the solve.
                    // Test actual drift before solving and residual angular motion after it.
                    float gravityAllowance = env.y * env.x + .04;
                    bool moving = dot(before.vel.xyz,before.vel.xyz) >= .0016
                               || dot(before.spin.xyz,before.spin.xyz) >= .0049
                               || dot(s.vel.xyz,s.vel.xyz) >= gravityAllowance*gravityAllowance
                               || dot(s.spin.xyz,s.spin.xyz) >= .0049;
                    bool split = before.vel.w < .5 && s.vel.w >= .5;
                    vote[id] = vec4(anchored ? 1.0 : s.pos.w, support ? 1.0 : 0.0,
                            (!anchored && (moving || split)) ? 1.0 : 0.0, split ? 1.0 : 0.0);
                }
                barrier();
                if (id < count) {
                    int root = id;
                    for (int depth = 0; depth < 64; ++depth) {
                        int next = nextParent[root];
                        if (next < 0) break;
                        root = next;
                    }
                    rootOf[id] = root;
                }
                barrier();
                if (id >= count) return;
                if (bodies[id].center.w == 0.0 || s.pos.w < 0.0) { result[id] = s; return; }
                bool support = env.y == 0.0;
                bool moving = false;
                float quiet = 1.0;
                int members = 0;
                for (int k=0; k<count; ++k) {
                    if (rootOf[k] == rootOf[id]) {
                        members++;
                        quiet = min(quiet,vote[k].x);
                        support = support || vote[k].y > .5;
                        moving = moving || vote[k].z > .5;
                    }
                    if (vote[k].w > .5) {
                        int parent = int(bodies[k].ix.w)-1;
                        if (parent >= 0 && rootOf[parent] == rootOf[id]) moving = true;
                    }
                }
                if (members > 1) {
                    if (moving || (!support && quiet < .45)) s.pos.w = 0.0;
                    else s.pos.w = min(.45,quiet+env.x);
                    if (s.pos.w >= .45) {
                        s.vel.xyz = vec3(0);
                        s.spin = vec4(0);
                    }
                } else if (moving) s.pos.w = 0.0;
                result[id] = s;
            }
            """;

    private static final String INHERIT = RIGID + """
            layout(LFX_BINDING(0),std430) readonly buffer OldBodies { Body oldBodies[]; };
            layout(LFX_BINDING(1),std430) readonly buffer NewBodies { Body newBodies[]; };
            layout(LFX_BINDING(2),std430) readonly buffer Previous { Pose previous[]; };
            layout(LFX_BINDING(3),std430) readonly buffer Mapping { vec4 indices; };
            layout(LFX_BINDING(4),std430) writeonly buffer Next { Pose result[]; };
            int oldRoot(int id) {
                for (int depth = 0; depth < 64; ++depth) {
                    int next = int(oldBodies[id].ix.w)-1;
                    if (next < 0 || previous[id].vel.w >= .5) break;
                    id = next;
                }
                return id;
            }
            void main() {
                int i = int(gl_GlobalInvocationID.x);
                if (i >= result.length()) return;
                int pivot = int(indices.x), count = int(indices.y);
                if (i < pivot || i >= pivot+count) {
                    int oldId = i < pivot ? i : i-count+1;
                    Pose survivor = previous[oldId];
                    // Cutting a support can remove the entire constraint pass. Wake its former
                    // island here, including detached singletons. Preserve unrelated sleepers.
                    if (survivor.pos.w > 0.0 && oldRoot(oldId) == oldRoot(pivot))
                        survivor.pos.w = 0.0;
                    result[i] = survivor;
                    return;
                }
                Pose s = previous[pivot];
                vec3 offset = rotateBy(s.q,newBodies[i].center.xyz-oldBodies[pivot].center.xyz);
                // Rigid velocity field at each child's centroid, including orbital momentum.
                s.pos = vec4(s.pos.xyz+offset,0.0);
                s.vel = vec4(s.vel.xyz+cross(s.spin.xyz,offset),0.0);
                s.spin.w = 0.0;
                result[i] = s;
            }
            """;

    private static final String TRANSFORM = SHARED + """
            struct Vertex { vec4 p; vec4 n; vec4 uv; };
            layout(LFX_BINDING(0),std430) readonly buffer BindVertices { Vertex source[]; };
            layout(LFX_BINDING(1),std430) readonly buffer Poses { Pose poses[]; };
            layout(LFX_BINDING(2),std430) writeonly buffer DrawVertices { Vertex outputVertices[]; };
            void main() {
                uint i = gl_GlobalInvocationID.x;
                if (i >= uint(source.length())) return;
                Vertex v = source[i];
                Pose s = poses[int(v.p.w)];
                v.p.xyz = s.pos.xyz + rotateBy(s.q, v.p.xyz);
                v.n.xyz = rotateBy(s.q, v.n.xyz);
                outputVertices[i] = v;
            }
            """;

    public record Programs(ShaderProgram step, ShaderProgram transform, ShaderProgram bonds, ShaderProgram inherit) {}
    private static volatile Programs compiled;
    private static volatile ShaderProgram triangles;

    /** Kept separate to avoid increasing the default kernel's code size or binding count. */
    public static ShaderProgram compileTriangles() {
        ShaderProgram value = triangles;
        if (value != null) return value;
        synchronized (FragmentKernels.class) {
            if (triangles == null) triangles = program("mesh_step", 5,
                    "#define LFX_TRIANGLE_WALLS 1\n" + PREDICT + TriangleNarrowPhase.SOURCE + TriangleBoxContacts.SOURCE + INTEGRATE,
                    "Bodies", "Points", "Previous", "Controls", "Boxes", "Next", "BindVertices");
            return triangles;
        }
    }

    public static Programs compile() {
        Programs value = compiled;
        if (value != null) return value;
        synchronized (FragmentKernels.class) {
            if (compiled == null) compiled = new Programs(
                    program("step", PREDICT + BALL_CONTACTS + INTEGRATE, "Bodies", "Points", "Previous", "Controls", "Boxes", "Next"),
                    program("transform", TRANSFORM, "BindVertices", "Poses", "DrawVertices"),
                    program("bonds", BONDS, "Bodies", "Previous", "Controls", "Next"),
                    program("inherit", INHERIT, "OldBodies", "NewBodies", "Previous", "Mapping", "Next"));
            return compiled;
        }
    }

    private static ShaderProgram program(String id, String body, String... buffers) {
        return program(id, buffers.length - 1, body, buffers);
    }

    private static ShaderProgram program(String id, int output, String body, String... buffers) {
        var slots = new ArrayList<ShaderBinding>();
        for (int n = 0; n < buffers.length; n++) {
            var access = n == output ? ComputeAccess.WRITE_ONLY : ComputeAccess.READ_ONLY;
            slots.add(new ShaderBinding.StorageBuffer(buffers[n], access, 0, n, n));
        }
        return GpuProgramCompiler.compile("lfx_fragment_v4_" + id, body, GROUP, slots);
    }

    private FragmentKernels() {}
}
