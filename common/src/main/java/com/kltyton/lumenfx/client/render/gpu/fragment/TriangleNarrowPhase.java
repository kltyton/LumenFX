package com.kltyton.lumenfx.client.render.gpu.fragment;

/** Optional closed-mesh contact patch. Uses the same forecasts and solver as the sphere path. */
final class TriangleNarrowPhase {
    private TriangleNarrowPhase() {}

    static final String SOURCE = """
            layout(LFX_BINDING(6),std430) readonly buffer BindVertices { vec4 meshData[]; };
            const float meshEps = 0.000003;
            ivec2 meshRange(Body body) {
                int point = int(body.shape.x);
                return ivec2(points[point].w,points[point+1].w);
            }
            // Each column is one corner. The bind mesh has three vec4s per rendered vertex.
            mat3 meshLocal(int triangle) {
                int index = triangle*9;
                return mat3(meshData[index].xyz, meshData[index+3].xyz, meshData[index+6].xyz);
            }
            mat3 meshPose(mat3 local, vec4 q, vec3 center) {
                return mat3(center+rotateBy(q,local[0]), center+rotateBy(q,local[1]), center+rotateBy(q,local[2]));
            }
            vec3 triMin(mat3 p) { return min(p[0],min(p[1],p[2])); }
            vec3 triMax(mat3 p) { return max(p[0],max(p[1],p[2])); }
            vec3 edgeOf(mat3 p, int i) { return p[(i+1)%3]-p[i]; }
            vec3 triNormal(mat3 p) { return cross(p[1]-p[0],p[2]-p[0]); }
            float meshRadius(mat3 p) { return max(length(p[0]),max(length(p[1]),length(p[2]))); }

            // Triangle SAT including in-plane edge normals when the faces are parallel.
            // Every positive gap supplies a lower bound on travel time to first intersection.
            // For translation this is the interval entry time. For rotation the projected
            // closing speed is bounded by the angular speed times each triangle's local radius.
            bool triangleStep(mat3 a, mat3 b, vec3 delta, vec3 travel, float angular,
                              out float gap, out float advanceBy, out vec3 normal, out vec3 entry) {
                vec3 na = triNormal(a), nb = triNormal(b);
                float aa = dot(na,na), bb = dot(nb,nb);
                if (min(aa,bb) < 1e-28) return false;
                vec3 perp = cross(na,nb);
                int count = dot(perp,perp) <= 1e-9*aa*bb ? 17 : 11;
                gap = -1e20;
                normal = vec3(0);
                advanceBy = 0.0;
                entry = vec3(0);
                for (int j=0; j<count; ++j) {
                    vec3 axis;
                    if (j == 0) axis = na;
                    else if (j == 1) axis = nb;
                    else if (j < 11) axis = cross(edgeOf(a,(j-2)/3),edgeOf(b,(j-2)%3));
                    else if (j < 14) axis = cross(na,edgeOf(a,j-11));
                    else axis = cross(nb,edgeOf(b,j-14));
                    float len2 = dot(axis,axis);
                    if (len2 <= 1e-28) continue;
                    axis *= inversesqrt(len2);
                    vec3 pa = axis*a, pb = axis*b;
                    float left = min(pa.x,min(pa.y,pa.z)) - max(pb.x,max(pb.y,pb.z));
                    float right = min(pb.x,min(pb.y,pb.z)) - max(pa.x,max(pa.y,pa.z));
                    float distance = max(left,right);
                    if (left < right || (left == right && dot(delta,axis) < 0.0)) axis = -axis;
                    if (distance > gap || (distance == gap && abs(dot(axis,delta)) > abs(dot(normal,delta)))) {
                        normal = axis;
                        gap = distance;
                    }
                    if (distance > meshEps) {
                        float speed = angular - dot(travel,axis);
                        if (speed < 1e-12) return false;
                        float dt = (distance - .25*meshEps)/speed;
                        if (dt > advanceBy) { advanceBy = dt; entry = axis; }
                    }
                }
                return true;
            }

            // The initial AABB test uses the entire translational interval plus a radius swept
            // by rotation. The narrow phase evaluates the actual orientation at each trial.
            bool intersectMoving(mat3 la, mat3 lb, int i, int k, vec3 delta, vec3 travel,
                                 float limit, out float time, out float depth, out vec3 normal,
                                 out mat3 a, out mat3 b) {
                vec4 qa = previous[i].q, qb = previous[k].q;
                a = meshPose(la,qa,delta);
                b = meshPose(lb,qb,vec3(0));
                float angular = env.x*(length(forecastW[i].xyz)*meshRadius(la)
                                      +length(forecastW[k].xyz)*meshRadius(lb));
                float pad = angular*limit+meshEps;
                if (any(lessThan(triMax(a)+max(vec3(0),travel*limit)+pad,triMin(b))) ||
                    any(greaterThan(triMin(a)+min(vec3(0),travel*limit)-pad,triMax(b)))) return false;
                time = 0.0;
                vec3 entry = vec3(0);
                for (int it=0; it<20; ++it) {
                    float gap, advanceBy;
                    vec3 next;
                    if (!triangleStep(a,b,delta+travel*time,travel,angular,gap,advanceBy,normal,next)) return false;
                    if (gap <= meshEps) {
                        if (time > 0.0) normal = entry;
                        depth = time == 0.0 ? max(0.0,-gap) : 0.0;
                        return true;
                    }
                    if (advanceBy <= 0.0 || time+advanceBy > limit) return false;
                    entry = next;
                    time += advanceBy;
                    a = meshPose(la,normalize(mix(qa,forecastQ[i],time)),delta+travel*time);
                    b = meshPose(lb,normalize(mix(qb,forecastQ[k],time)),vec3(0));
                }
                return false;
            }

            bool inFace(vec3 p, mat3 tri, vec3 n) {
                for (int j=0; j<3; ++j) {
                    vec3 e = edgeOf(tri,j);
                    if (dot(n,cross(e,p-tri[j])) < -meshEps*length(e)) return false;
                }
                return true;
            }
            // Intersections of edges with the other triangle's finite face. Include vertices
            // on a shared plane, then test segment pairs for coplanar crossings without a vertex inside.
            void faceWitness(mat3 a, mat3 b, inout vec4 sum) {
                vec3 n = normalize(triNormal(b));
                for (int j=0; j<3; ++j) {
                    vec3 p = a[j], q = a[(j+1)%3];
                    float d = dot(p-b[0],n), h = dot(q-b[0],n);
                    if (abs(d)<=meshEps && inFace(p,b,n)) sum += vec4(p,1);
                    if (d*h < 0.0) {
                        vec3 v = mix(p,q,d/(d-h));
                        if (inFace(v,b,n)) sum += vec4(v,1);
                    }
                }
            }
            vec3 contactPoint(mat3 a, mat3 b, inout vec4 line) {
                vec4 sum = vec4(0);
                faceWitness(a,b,sum);
                faceWitness(b,a,sum);
                float distance = 1e30;
                vec3 closest = vec3(0);
                for (int i=0; i<3; ++i) {
                    vec3 u = edgeOf(a,i);
                    float uu = max(dot(u,u),1e-24);
                    for (int k=0; k<3; ++k) {
                        vec3 v = edgeOf(b,k), rel = a[i]-b[k];
                        float uv = dot(u,v), vv = max(dot(v,v),1e-24);
                        float ur = dot(u,rel), vr = dot(v,rel);
                        float det = uu*vv-uv*uv;
                        if (det <= 1e-7*uu*vv) {
                            // Coplanar motion can hit along a segment with zero overlap area.
                            // Integrate this segment by length rather than counting shared corners.
                            vec3 offset = cross(u,rel);
                            if (dot(offset,offset)<=meshEps*meshEps*uu) {
                                float left = max(0.0,min(-ur,uv-ur)/uu);
                                float right = min(1.0,max(-ur,uv-ur)/uu);
                                if (right>left) line += vec4(a[i]+u*(.5*(left+right)),1)*((right-left)*sqrt(uu));
                            }
                        }
                        float s = det > 1e-7*uu*vv ? clamp((uv*vr-vv*ur)/det,0.0,1.0) : 0.0;
                        float t = clamp((vr+uv*s)/vv,0.0,1.0);
                        s = clamp((uv*t-ur)/uu,0.0,1.0);
                        vec3 left = a[i]+s*u, right = b[k]+t*v;
                        vec3 p = .5*(left+right);
                        float d = dot(left-right,left-right);
                        if (d <= meshEps*meshEps) sum += vec4(p,1);
                        if (d < distance) { distance = d; closest = p; }
                    }
                }
                return sum.w > 0.0 ? sum.xyz/sum.w : closest;
            }

            // For face impacts, use the centroid of the clipped contact polygon. Averaging
            // triangle-pair witnesses equally would turn a centered blow into a large torque
            // just because the two surfaces have different triangulations.
            vec4 faceMoment(mat3 a, mat3 b, vec3 axis) {
                vec3 n = normalize(triNormal(b));
                if (abs(dot(n,axis)) < .99999 || abs(dot(normalize(triNormal(a)),n)) < .99999)
                    return vec4(0);
                if (abs(dot(a[0]-b[0],n)) > 4.0*meshEps) return vec4(0);
                vec3 poly[7], work[7];
                poly[0] = a[0]; poly[1] = a[1]; poly[2] = a[2];
                int count = 3;
                for (int j=0; j<3; ++j) {
                    vec3 inward = cross(n,edgeOf(b,j));
                    int next = 0;
                    for (int h=0; h<count; ++h) {
                        vec3 start = poly[h], end = poly[(h+1)%count];
                        float d = dot(inward,start-b[j]), e = dot(inward,end-b[j]);
                        if (d >= 0.0 && next<7) work[next++] = start;
                        if (d*e < 0.0 && next<7) work[next++] = mix(start,end,d/(d-e));
                    }
                    if (next < 3) return vec4(0);
                    count = next;
                    for (int h=0; h<count; ++h) poly[h] = work[h];
                }
                vec4 sum = vec4(0);
                for (int j=2; j<count; ++j) {
                    vec3 x=poly[0], y=poly[j-1], z=poly[j];
                    sum += vec4((x+y+z)/3.0,1)*length(cross(y-x,z-x));
                }
                return sum;
            }

            vec2 shapeInterval(Body body, vec4 q, vec3 axis) {
                vec3 local = rotateBy(vec4(-q.xyz,q.w),axis);
                vec2 range = vec2(1e20,-1e20);
                for (int i=0; i<int(body.shape.y); ++i) {
                    float h = dot(local,points[int(body.shape.x)+i].xyz);
                    range = vec2(min(range.x,h),max(range.y,h));
                }
                return range;
            }
            // Once two surfaces intersect, estimate a separating displacement from the live
            // meshes, not from zero-thickness faces. The SAT hit remains the contact witness.
            void exitAlong(int i, int k, vec3 delta, vec3 axis, inout float best, inout vec3 normal) {
                if (dot(axis,axis)<1e-28) return;
                axis = normalize(axis);
                vec2 a = shapeInterval(bodies[i],previous[i].q,axis)+dot(delta,axis);
                vec2 b = shapeInterval(bodies[k],previous[k].q,axis);
                float plus = b.y-a.x, minus = a.y-b.x;
                if (min(plus,minus) < best) {
                    best = max(0.0,min(plus,minus));
                    normal = plus < minus ? axis : -axis;
                }
            }

            // Full containment has no intersecting surface pair. A winding test on a boundary
            // vertex distinguishes material, a through-hole, and the inside of an oriented cavity.
            bool contained(vec3 point, ivec2 range, vec4 q, vec3 center,
                           out vec3 normal, out float depth, out vec3 witness) {
                float angle = 0.0, best = 1e30;
                vec3 closest = vec3(0);
                for (int j=range.x; j<range.y; ++j) {
                    mat3 p = meshPose(meshLocal(j),q,center-point);
                    vec3 n = triNormal(p);
                    if (dot(n,n) < 1e-28) continue;
                    n = normalize(n);
                    vec3 len = vec3(length(p[0]),length(p[1]),length(p[2]));
                    if (min(len.x,min(len.y,len.z)) < meshEps) return false;
                    float num = dot(p[0],cross(p[1],p[2]));
                    float den = len.x*len.y*len.z + dot(p[0],p[1])*len.z
                             + dot(p[1],p[2])*len.x + dot(p[2],p[0])*len.y;
                    if (num != 0.0) angle += 2.0*atan(num,den);
                    vec3 v = dot(p[0],n)*n;
                    if (inFace(v,p,n)) {
                        if (dot(v,v)<best) { closest=v; best=dot(v,v); }
                    } else {
                        for (int e=0; e<3; ++e) {
                            vec3 d = edgeOf(p,e);
                            v = p[e]-d*clamp(dot(d,p[e])/max(dot(d,d),1e-24),0.0,1.0);
                            if (dot(v,v)<best) { closest=v; best=dot(v,v); }
                        }
                    }
                }
                if (abs(angle)<6.2831853 || best<=meshEps*meshEps) return false;
                depth = sqrt(best);
                normal = closest/depth;
                witness = point+closest*.5;
                return true;
            }

            // Evaluate both endpoints in the same order and coordinate system for equal, opposite
            // impulses. Position B is the origin, so precision does not depend on world coordinates.
            bool meshPair(int i, int k, out vec3 normal, out float depth,
                          out vec3 armA, out vec3 armB, out float time) {
                Body bodyA = bodies[i], bodyB = bodies[k];
                vec3 delta = previous[i].pos.xyz - previous[k].pos.xyz;
                vec3 travel = (forecastV[i].xyz-forecastV[k].xyz)*env.x;
                float limit = min(1.0,min(wallLimit[i],wallLimit[k]));
                float nearest = clamp(-dot(delta,travel)/max(dot(travel,travel),1e-20),0.0,limit);
                if (length(delta+nearest*travel)>bodyA.shape.z+bodyB.shape.z+meshEps) return false;
                ivec2 ra = meshRange(bodyA), rb = meshRange(bodyB);
                float typeA = points[int(bodyA.shape.x)+2].w, typeB = points[int(bodyB.shape.x)+2].w;
                bool convex = typeA > 0.0 && typeB > 0.0;
                vec4 sum = vec4(0);
                vec4 area = vec4(0), line = vec4(0);
                time = 2.0;
                depth = 1e20;
                normal = vec3(0);
                int staticPairs = 0;
                for (int x=ra.x; x<ra.y; ++x) {
                    mat3 la = meshLocal(x);
                    for (int y=rb.x; y<rb.y; ++y) {
                        float t, d;
                        vec3 axis;
                        mat3 a, b;
                        if (!intersectMoving(la,meshLocal(y),i,k,delta,travel,min(limit,time+1e-5),
                                t,d,axis,a,b)) continue;
                        if (t == 0.0) {
                            // Limit projection refinement on very dense coincident patches.
                            if (!convex) {
                                // A projection through the whole object would bridge holes and
                                // re-entrant faces. Use local patch penetration for general shells.
                                if (time > 0.0 || d>depth) { depth=d; normal=axis; }
                            } else if (staticPairs++ < 32) {
                                exitAlong(i,k,delta,axis,depth,normal);
                                exitAlong(i,k,delta,triNormal(a),depth,normal);
                                exitAlong(i,k,delta,triNormal(b),depth,normal);
                            }
                            if (time > 0.0) { sum = vec4(0); area = vec4(0); line = vec4(0); }
                        } else {
                            if (time == 0.0 || t > time+1e-5) continue;
                            if (t < time-1e-5) {
                                sum = vec4(0);
                                area = vec4(0);
                                line = vec4(0);
                                normal = axis;
                            } else if (dot(axis,travel)<dot(normal,travel)) normal = axis;
                        }
                        time = min(time,t);
                        sum += vec4(contactPoint(a,b,line),1);
                        area += faceMoment(a,b,normal);
                    }
                }
                if (time > 0.0) {
                    vec3 v, n;
                    float amount;
                    vec3 pa = delta+rotateBy(previous[i].q,meshLocal(ra.x)[0]);
                    vec3 pb = rotateBy(previous[k].q,meshLocal(rb.x)[0]);
                    if (typeB >= 0.0 && contained(pa,rb,previous[k].q,vec3(0),n,amount,v)) {
                        normal = n; depth = amount; time = 0.0; sum = vec4(v,1); area = vec4(0); line = vec4(0);
                    } else if (typeA >= 0.0 && contained(pb,ra,previous[i].q,delta,n,amount,v)) {
                        normal = -n; depth = amount; time = 0.0; sum = vec4(v,1); area = vec4(0); line = vec4(0);
                    } else depth = 0.0;
                }
                if (time>1.0 || sum.w==0.0) return false;
                armB = area.w > 1e-12 ? area.xyz/area.w : (line.w>meshEps ? line.xyz/line.w : sum.xyz/sum.w);
                armA = armB-(delta+travel*time);
                return true;
            }
            bool contactPatch(Body a, Pose sa, Body b, Pose sb, int i, int k,
                              out vec3 normal, out float depth, out vec3 armA, out vec3 armB, out float time) {
                if (i < k) return meshPair(i,k,normal,depth,armA,armB,time);
                bool found = meshPair(k,i,normal,depth,armB,armA,time);
                if (found) normal = -normal;
                return found;
            }
            """;
}
