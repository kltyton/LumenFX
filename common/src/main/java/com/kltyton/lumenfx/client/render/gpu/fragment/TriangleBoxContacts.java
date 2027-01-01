package com.kltyton.lumenfx.client.render.gpu.fragment;

/** Mesh-only voxel contacts. All projections are relative to the obstacle center. */
final class TriangleBoxContacts {
    private TriangleBoxContacts() {}

    static final String SOURCE = """
            // Three box axes, the face normal, and nine edge/edge cross products.
            // Use the maximal separating lower bound for moving triangles.
            bool boxAxes(mat3 tri, vec3 ext, vec3 travel, float angular,
                         out float gap, out vec3 normal, out float advanceBy) {
                gap=-1e30;
                advanceBy=0.0;
                normal=vec3(0);
                for (int k=0; k<13; ++k) {
                    vec3 axis=vec3(0);
                    axis[k%3]=1.0;
                    if (k==3) axis=triNormal(tri);
                    else if (k>3) axis=cross(axis,edgeOf(tri,(k-4)/3));
                    float len2=dot(axis,axis);
                    if (len2<1e-26) continue;
                    axis*=inversesqrt(len2);
                    vec3 proj=axis*tri;
                    float left=min(proj.x,min(proj.y,proj.z));
                    float right=-max(proj.x,max(proj.y,proj.z));
                    if (right>left || (left==right && dot(travel,axis)>0.0)) axis=-axis;
                    float d=max(left,right)-dot(ext,abs(axis));
                    if (d>gap) { gap=d; normal=axis; }
                    if (d>meshEps) {
                        float speed=angular-dot(travel,axis);
                        if (speed<=1e-12) return false;
                        advanceBy=max(advanceBy,(d-.25*meshEps)/speed);
                    }
                }
                return true;
            }

            // Clip the finite triangle, not its supporting plane. Three vertices
            // plus six cuts fit in nine entries. Integrate flat patches by area.
            vec4 wallMoment(mat3 tri, vec3 ext, vec3 center) {
                vec3 verts[9], dst[9];
                int count=3;
                for (int k=0;k<3;k++) verts[k]=tri[k];
                for (int k=0;k<6;k++) {
                    int axis=k/2, next=0;
                    float side=(k&1)==0 ? -1.0 : 1.0;
                    float bound=ext[axis]+2.0*meshEps;
                    for (int j=0;j<count;j++) {
                        vec3 a=verts[j], b=verts[(j+1)%count];
                        float da=bound-side*a[axis], db=bound-side*b[axis];
                        if (da>=0.0 && next<9) dst[next++]=a;
                        if (da*db<0.0 && next<9) dst[next++]=mix(a,b,da/(da-db));
                    }
                    if (next==0) return vec4(0);
                    count=next;
                    for (int j=0;j<count;j++) verts[j]=dst[j];
                }
                vec4 moment=vec4(0);
                for (int j=2;j<count;j++) {
                    vec3 a=verts[0], b=verts[j-1], c=verts[j];
                    moment+=vec4((a+b+c)/3.0-center,1.0)*length(cross(b-a,c-a));
                }
                if (moment.w>1e-12) return moment;
                for (int j=0;j<count;j++) moment+=vec4(verts[j]-center,1.0)*1e-12;
                return moment;
            }

            Sweep firstWall(Body body, vec3 p, vec4 q, vec3 travel, vec4 endQ) {
                Sweep best=noHit();
                vec4 moment=vec4(0);
                ivec2 range=meshRange(body);
                // Normalized linear interpolation has derivative bounded by the
                // quaternion chord divided by its minimum norm. integrate() keeps
                // the endpoints in one hemisphere.
                float angle=2.0*length(q-endQ)/max(.7071,length((q+endQ)*.5));
                for (int k=0;k<boxes.length();k++) {
                    vec3 lo=boxes[k].lo.xyz, hi=boxes[k].hi.xyz;
                    if (lo.x>=hi.x || any(lessThan(max(p,p+travel)+body.shape.z,lo))
                            || any(greaterThan(min(p,p+travel)-body.shape.z,hi))) continue;
                    vec3 offset=p-(lo+hi)*.5, ext=(hi-lo)*.5;
                    for (int j=range.x;j<range.y;j++) {
                        mat3 local=meshLocal(j);
                        float angular=angle*meshRadius(local);
                        mat3 tri=meshPose(local,q,offset);
                        if (any(lessThan(triMax(tri)+max(travel,vec3(0))+angular,-ext))
                                || any(greaterThan(triMin(tri)+min(travel,vec3(0))-angular,ext))) continue;
                        float t=0.0;
                        for (int it=0;it<20;it++) {
                            float gap, advanceBy;
                            vec3 axis;
                            if (!boxAxes(tri,ext,travel,angular,gap,axis,advanceBy)) break;
                            if (gap<=meshEps) {
                                vec4 patchMoment=wallMoment(tri,ext,offset+travel*t);
                                if (patchMoment.w<=0.0) break;
                                vec3 arm=patchMoment.xyz/patchMoment.w;
                                vec4 qt=normalize(mix(q,endQ,t));
                                vec3 bind=rotateBy(vec4(-qt.xyz,qt.w),arm);
                                vec3 delta=travel+rotateBy(endQ,bind)-rotateBy(q,bind);
                                if (t==0.0 && dot(delta,axis)>=-1e-8) break;
                                if (t<best.time-1e-5) { best=Sweep(t,axis,arm); moment=vec4(0); }
                                if (abs(t-best.time)<=1e-5 && dot(best.n,axis)>.9999) {
                                    moment+=patchMoment;
                                    best.lever=moment.xyz/moment.w;
                                }
                                break;
                            }
                            t+=advanceBy;
                            if (advanceBy<=0.0 || t>min(1.0,best.time+1e-5)) break;
                            tri=meshPose(local,normalize(mix(q,endQ,t)),offset+travel*t);
                        }
                    }
                }
                return best;
            }

            void overlapBox(Body body, vec3 p, vec4 q, vec3 lo, vec3 hi,
                            out float depth, out vec3 normal, out vec3 lever) {
                vec3 center=(lo+hi)*.5, ext=(hi-lo)*.5, offset=p-center;
                ivec2 range=meshRange(body);
                depth=0.0;
                normal=vec3(0);
                lever=vec3(0);
                bool touches=false;
                for (int j=range.x;j<range.y;j++) {
                    mat3 tri=meshPose(meshLocal(j),q,offset);
                    if (any(lessThan(triMax(tri),-ext)) || any(greaterThan(triMin(tri),ext))) continue;
                    float gap, stepSize;
                    vec3 axis;
                    if (!boxAxes(tri,ext,vec3(0),0.0,gap,axis,stepSize)) continue;
                    touches=true;
                    if (-gap<=depth) continue;
                    vec4 moment=wallMoment(tri,ext,offset);
                    if (moment.w<=0.0) continue;
                    depth=-gap;
                    normal=axis;
                    lever=moment.xyz/moment.w;
                }
                // A box fully inside solid material has no intersecting face.
                // Open sheets have no interior. Respect oriented voids in solids.
                if (!touches && points[int(body.shape.x)+2].w>=0.0) {
                    vec3 axis, witness;
                    float amount;
                    if (contained(vec3(0),range,q,offset,axis,amount,witness)) {
                        normal=-axis;
                        depth=amount+dot(abs(axis),ext);
                        lever=witness-offset;
                    }
                }
            }
            """;
}
