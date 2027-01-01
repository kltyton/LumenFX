package com.kltyton.lumenfx.client.render.gpu.json;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import java.util.List;

/** GPU density splatting, dual-grid surface extraction and gas integration. Output uses the
 * existing explicit-corner ribbon ABI so depth, material passes and indirect draws are shared. */
final class JsonMediumShader {
    static final String BODY = JsonGpuShaders.COMMON_STRUCTS + """
            layout(local_size_x=64) in;
            layout(LFX_BINDING(0),std140) uniform Medium {
                vec4 cameraSpacing; vec4 optics;
            #ifdef LFX_INTEGRATE
                vec4 previous; ivec4 sources; uvec4 atlas; uvec4 work; vec4 lights[8];
                vec4 unionCenter; ivec4 unionDims; vec4 layouts[4];
            #else
                vec4 unused[6]; uvec4 work;
            #endif
            };
            layout(LFX_BINDING(1),std430) readonly buffer ParticlesBuffer { ParticleStateGpu particles[]; };
            layout(LFX_BINDING(2),std430) readonly buffer EmittersBuffer { EmitterInstanceGpu emitters[]; };
            layout(LFX_BINDING(3),std430) buffer DensityBuffer { uint density[]; };
            layout(LFX_BINDING(4),std430) writeonly buffer OutVerticesBuffer { float data[]; };
            layout(LFX_BINDING(5),std430) buffer DrawCmdBuffer { uint cmd[]; };
            layout(LFX_BINDING(6),std430) readonly buffer PoolMetaBuffer { uvec4 pools[]; };
            int res;
            EmitterInstanceGpu em;
            vec3 center;
            float spacing;
            float concentration;
            bool mixed() { return work.x<=2u && optics.w>0.0; }
            bool pigmented() { return work.x<=2u && optics.w<0.0; }
            uint layerSize() { return uint(res*res*res); }

            void put3(uint p, vec3 v) {
                data[p]=v.x; data[p+1u]=v.y; data[p+2u]=v.z;
            }
            void put4(uint p, vec4 v) {
                put3(p, v.xyz); data[p+3u]=v.w;
            }
            uint quad(vec3 a, vec3 b, vec3 c, vec3 d, vec4 rgba, vec3 normal) {
                uvec4 pool=pools[work.z];
                uint slot=atomicAdd(cmd[pool.z+1u],1u);
                if (slot>=pool.y) { atomicAdd(cmd[pool.z+1u],0xffffffffu); return 0xffffffffu; }
                uint o=(pool.x+slot)*59u;
                put3(o,a); put3(o+3u,b); put3(o+6u,c); put3(o+9u,d);
                put4(o+12u,vec4(0,1,0,1)); put4(o+16u,vec4(1,0,1,0));
                // In a mixture, U is the interpolated mass-field ratio, not a repeating tile.
                if (mixed()) {
                    put4(o+12u,vec4(concentration));
                }
                vec4 col=rgba*em.tint;
                put4(o+20u,col); put4(o+24u,vec4(0,0,spacing,spacing)); put4(o+28u,vec4(normal,1));
                put4(o+32u,col); put4(o+36u,vec4(0,0,spacing,spacing)); put4(o+40u,vec4(normal,1));
                data[o+44u]=65551.0;
                put4(o+45u,vec4(0,1,0,1)); put4(o+49u,vec4(0,1,0,1));
                put3(o+53u,(a+c)*0.5); put3(o+56u,(b+d)*0.5);
                return o;
            }

            uint index3(ivec3 p) { return uint(p.x+res*(p.y+res*p.z)); }
            float units() { return pigmented() ? -optics.w : 4096.0; }
            float field(ivec3 p) { return float(density[index3(p)])/units()-optics.x; }

            // A convertible parcel carries its mass/density ratio. Q7 accommodates even
            // 262144 coincident 100x expansions (3,355,443,200 < 2^32). Others stay Q12.
            void splat(uint id) {
                if (id>=em.slotInfo.y) return;
                ParticleStateGpu p=particles[em.slotInfo.x+id];
                if (p.posAndAge.w<0.0) return;
                vec3 f=(p.posAndAge.xyz-em.curPosAndScaleY.xyz)/spacing+vec3(0.5*float(res-1));
                if (any(lessThan(f,vec3(-2))) || any(greaterThan(f,vec3(res+1)))) return;
                bool second=mixed() && float((id*2654435769u+1013904223u)>>8u)<optics.w*16777216.0;
                vec3 tint=vec3(unpackHalf2x16(p.colorRibbon.x),unpackHalf2x16(p.colorRibbon.y).x);
                float scale=units();
                if (pigmented() && scale==128.0) {
                    float volume=unpackHalf2x16(p.colorRibbon.w>>4u).x;
                    scale*=volume>0.0 && volume<=100.0 ? volume : 1.0;
                }
                ivec3 low=ivec3(floor(f))-1;
                for (int z=0;z<4;z++) for (int y=0;y<4;y++) for (int x=0;x<4;x++) {
                    ivec3 v=low+ivec3(x,y,z);
                    if (any(lessThan(v,ivec3(1))) || any(greaterThanEqual(v,ivec3(res-1)))) continue;
                    vec3 d=vec3(v)-f;
                    float w=1.0-0.25*dot(d,d);
                    if (w>0.0) {
                        uint weight=uint(scale*w*w*w+0.5);
                        atomicAdd(density[index3(v)],weight);
                        if (second) atomicAdd(density[index3(v)+layerSize()],weight);
                        if (pigmented()) for (uint k=0u;k<3u;k++)
                            atomicAdd(density[index3(v)+(k+1u)*layerSize()],uint(float(weight)*clamp(tint[k],0.0,1.0)+0.5));
                    }
                }
            }

            // Average the twelve edge crossings of one cell. Re-evaluating a cell
            // in its neighbours gives bit-identical shared vertices without a weld pass.
            vec3 dual(ivec3 v) {
                vec3 result=vec3(0);
                float count=0;
                for (int axis=0;axis<3;axis++) {
                    ivec3 a=ivec3(0); a[axis]=1;
                    for (int k=0;k<4;k++) {
                        ivec3 b=v+a.zxy*(k&1)+a.yzx*(k>>1);
                        float u=field(b), w=field(b+a);
                        if ((u>0.0)==(w>0.0)) continue;
                        result+=vec3(b)+vec3(a)*(u/(u-w));
                        count+=1.0;
                    }
                }
                return center+(result/max(1.0,count)-vec3(0.5*float(res-1)))*spacing;
            }
            // Exit through the first free surface, never through a disconnected lobe.
            // Sample the same trilinear density used to define edge crossings.
            float pathLength(vec3 position, vec3 normal) {
                vec3 origin=(position-center)/spacing+vec3(0.5*float(res-1));
                vec3 ray=position/max(1e-6,length(position));
                if (dot(ray,normal)>0.0) ray=-ray;
                int steps=clamp(int(-optics.y),1,32);
                float last=0.0;
                for (int i=0;i<steps;i++) {
                    vec3 q=origin+ray*(float(i)+0.5);
                    ivec3 cell=ivec3(floor(q));
                    if (any(lessThan(cell,ivec3(0))) || any(greaterThanEqual(cell,ivec3(res-1))))
                        return spacing*float(i);
                    vec3 f=fract(q);
                    float sampleValue=0.0;
                    for (int k=0;k<8;k++) {
                        ivec3 d=ivec3(k&1,(k>>1)&1,k>>2);
                        vec3 w=mix(1.0-f,f,vec3(d));
                        sampleValue+=w.x*w.y*w.z*field(cell+d);
                    }
                    if (sampleValue<=0.0) {
                        float exitAt=last/max(1e-8,last-sampleValue);
                        return spacing*max(0.0,float(i)-0.5+exitAt);
                    }
                    last=sampleValue;
                }
                return spacing*float(steps);
            }

            // Evaluate attributes in the dual cell, independently of the emitting face.
            // Reuse the 59-float explicit ribbon layout. The surface bit is opt-in.
            void surfaceCorner(uint o, uint k, ivec3 v, vec3 position, vec3 pigment) {
                float mass=0.0, second=0.0;
                vec3 gradient=vec3(0), dyes=vec3(0);
                for (int corner=0;corner<8;corner++) {
                    ivec3 delta=ivec3(corner&1,(corner>>1)&1,corner>>2);
                    uint idx=index3(v+delta);
                    float weight=float(density[idx]);
                    mass+=weight;
                    gradient+=(vec3(1.0)-2.0*vec3(delta))*weight;
                    if (mixed()) second+=float(density[idx+layerSize()]);
                    if (pigmented()) for (uint j=0u;j<3u;j++)
                        dyes[j]+=float(density[idx+(j+1u)*layerSize()]);
                }
                if (dot(gradient,gradient)<1e-10) gradient=position-center;
                vec3 n=dot(gradient,gradient)>1e-10 ? normalize(gradient) : vec3(0,1,0);
                vec3 color=pigmented() ? clamp(dyes/max(mass,1.0),0.0,1.0) : pigment;
                data[o+12u+k]=mixed() ? clamp(second/max(mass,1.0),0.0,1.0) : float(k&1u);
                data[o+16u+k]=pathLength(position,n);
                put3(o+(k<2u ? 20u+12u*k : 45u+3u*(k-2u)),color*em.tint.rgb);
                put4(o+(k<2u ? 28u+12u*k : 24u+12u*(k-2u)),vec4(n,spacing));
            }
            void smoothQuad(ivec3 v, ivec3 b, ivec3 c, vec3 a0, vec3 a1, vec3 a2, vec3 a3) {
                ParticleStateGpu particle=particles[em.slotInfo.x];
                vec4 base=vec4(unpackHalf2x16(particle.colorRibbon.x),unpackHalf2x16(particle.colorRibbon.y));
                uint o=quad(a0,a1,a2,a3,base,vec3(0));
                if (o==0xffffffffu) return;
                data[o+44u]=327695.0;
                surfaceCorner(o,0u,v,a0,base.rgb);
                surfaceCorner(o,1u,v-b,a1,base.rgb);
                surfaceCorner(o,2u,v-c,a2,base.rgb);
                surfaceCorner(o,3u,v-b-c,a3,base.rgb);
            }
            void surface(uint id) {
                if (id>=uint(res*res*res)) return;
                ivec3 v=ivec3(int(id)%res,int(id)/res%res,int(id)/(res*res));
                float u=field(v);
                for(int axis=0;axis<3;axis++) {
                    ivec3 stepAxis=ivec3(0); stepAxis[axis]=1;
                    if (v[axis]>=res-1 || (u>0.0)==(field(v+stepAxis)>0.0)) continue;
                    ivec3 b=stepAxis.zxy, c=stepAxis.yzx;
                    if (mixed()) {
                        float t=u/(u-field(v+stepAxis));
                        uint i=index3(v)+layerSize(), j=index3(v+stepAxis)+layerSize();
                        float other=mix(float(density[i]),float(density[j]),t);
                        concentration=clamp(other/(4096.0*optics.x),0.0,1.0);
                    }
                    vec3 a0=dual(v), a1=dual(v-b), a2=dual(v-c), a3=dual(v-b-c);
                    if (optics.y<0.0) {
                        if (u>0.0) smoothQuad(v,c,b,a0,a2,a1,a3);
                        else smoothQuad(v,b,c,a0,a1,a2,a3);
                        continue;
                    }
                    vec3 norm=cross(a1-a0,a2-a0);
                    if (dot(norm,norm)<1e-20) norm=vec3(stepAxis);
                    norm=normalize(norm)*sign(u>0.0 ? 1.0 : -1.0);
                    vec3 eye=-a0/max(0.0001,length(a0));
                    float edge=pow(1.0-clamp(abs(dot(norm,eye)),0.0,1.0),4.0);
                    ParticleStateGpu p=particles[em.slotInfo.x];
                    vec4 base=vec4(unpackHalf2x16(p.colorRibbon.x),unpackHalf2x16(p.colorRibbon.y));
                    if (pigmented()) {
                        float t=u/(u-field(v+stepAxis));
                        for (uint k=0u;k<3u;k++) {
                            uint layer=(1u+k)*layerSize();
                            float pigment=mix(float(density[index3(v)+layer]),float(density[index3(v+stepAxis)+layer]),t);
                            base[k]=clamp(pigment/(units()*optics.x),0.0,1.0);
                        }
                    }
                    vec3 key=normalize(vec3(-0.45,1,0.25));
                    float shine=pow(max(0.0,dot(reflect(-eye,norm),key)),32.0);
                    vec3 color=base.rgb*(0.68+0.32*norm.y)+vec3(0.35*edge+shine);
                    if (u>0.0) quad(a0,a2,a1,a3,vec4(color,base.a),norm);
                    else quad(a0,a1,a2,a3,vec4(color,base.a),norm);
                }
            }

            ivec3 dims;
            #ifdef LFX_INTEGRATE
            bool transformed() { return (atlas.w & 0x1000000u)!=0u; }

            // Sources are a dense prefix of signed, one-based indices. Resolve the
            // length before the loop: never index the emitter SSBO with a zero slot.
            int sourceCount() {
                return sources.x==0 ? 0 : sources.y==0 ? 1 : sources.z==0 ? 2 : sources.w==0 ? 3 : 4;
            }
            vec3 sourcePoint(int k, vec3 v) {
                EmitterInstanceGpu src=emitters[abs(sources[k])-1];
                vec3 xyz=unionCenter.xyz+(v-.5*vec3(dims-1))*spacing
                        -(src.curPosAndScaleY.xyz-cameraSpacing.xyz);
                if (layouts[k].w>0.0) {
                    vec3 scale=vec3(src.prevPosAndScaleX.w,src.curPosAndScaleY.w,src.timeAndScaleZ.w);
                    if (any(lessThan(abs(scale),vec3(1e-6)))) return vec3(-4.0);
                    xyz=rotateQuat(vec4(-src.quat.xyz,src.quat.w),xyz)/scale;
                }
                return xyz/layouts[k].z+.5*(layouts[k].x-1.0)*vec3(1,0,1);
            }
            vec3 sourceVoxel(int k, ivec3 cell) {
                ivec3 size=ivec3(layouts[k].xyx);
                if (any(lessThan(cell,ivec3(0))) || any(greaterThanEqual(cell,size))) return vec3(0);
                uint start=emitters[abs(sources[k])-1].slotInfo.x;
                ParticleStateGpu voxel=particles[start+uint(cell.x+size.x*(cell.z+size.z*cell.y))];
                if (voxel.posAndAge.w<0.0) return vec3(0);
                float q=max(0.0,uintBitsToFloat(voxel.colorRibbon.z));
                return vec3(q,sources[k]<0 ? q*clamp(unpackHalf2x16(voxel.colorRibbon.w).x,0.0,1.0) : 0.0,
                        voxel.colorRibbon.z==0x80000000u ? 1.0 : 0.0);
            }
            vec3 nearestSource(vec3 v) {
                vec3 result=vec3(0);
                for (int k=0;k<sourceCount();k++)
                    result+=sourceVoxel(k,ivec3(floor(sourcePoint(k,v)+.5)));
                return result;
            }
            #endif
            vec2 gas(ivec3 v) {
                if (any(lessThan(v,ivec3(0))) || any(greaterThanEqual(v,dims))) return vec2(0);
                uint i=uint(v.x+dims.x*(v.z+dims.z*v.y));
            #ifdef LFX_INTEGRATE
                if (transformed()) return nearestSource(vec3(v)).xy;
                vec2 total=vec2(0);
                for(int k=0;k<sourceCount();k++) {
                    uint start=emitters[abs(sources[k])-1].slotInfo.x;
                    ParticleStateGpu voxel=particles[start+i];
                    if (voxel.posAndAge.w<0.0) continue;
                    float q=max(0.0,uintBitsToFloat(voxel.colorRibbon.z));
                    total+=vec2(q,sources[k]<0 ? q*clamp(unpackHalf2x16(voxel.colorRibbon.w).x,0.0,1.0) : 0.0);
                }
                return total;
            #else
                ParticleStateGpu p=particles[em.slotInfo.x+i];
                if (p.posAndAge.w<0.0) return vec2(0);
                return vec2(uintBitsToFloat(p.colorRibbon.z),unpackHalf2x16(p.colorRibbon.w).x);
            #endif
            }
            vec2 sampleGas(vec3 p) {
            #ifdef LFX_INTEGRATE
                if (transformed()) {
                    // Interpolate in the native grid, never twice on a resampled common grid.
                    vec2 sum=vec2(0);
                    for (int k=0;k<sourceCount();k++) {
                        vec3 point=sourcePoint(k,p);
                        if (any(lessThan(point,vec3(-1))) || any(greaterThanEqual(point,layouts[k].xyx))) continue;
                        vec3 f=fract(point);
                        ivec3 cell=ivec3(floor(point));
                        for (int i=0;i<8;i++) {
                            ivec3 d=ivec3(i&1,(i>>1)&1,(i>>2)&1);
                            vec3 w=mix(1.0-f,f,vec3(d));
                            sum+=w.x*w.y*w.z*sourceVoxel(k,cell+d).xy;
                        }
                    }
                    return sum;
                }
            #endif
                ivec3 base=ivec3(floor(p));
                vec3 t=fract(p);
                vec2 result=vec2(0);
                for (int i=0;i<8;i++) {
                    ivec3 d=ivec3(i&1,(i>>1)&1,(i>>2)&1);
                    vec3 w=mix(1.0-t,t,vec3(d));
                    result+=w.x*w.y*w.z*gas(base+d);
                }
                return result;
            }

            // Integrate once per front-face tile. Camera-inside rays start at the eye.
            // Three faces tile the projected convex volume without transparent slice sorting.
            void volume(uint id) {
                int w=int(optics.w);
                dims=ivec3(w,int(em.slotInfo.y)/(w*w),w);
                vec3 halfBox=0.5*vec3(dims)*spacing;
                vec3 box=center+vec3(0,halfBox.y-0.5*spacing,0);
                bool inside=all(lessThanEqual(abs(box),halfBox));
                int faces=inside ? 6 : 3;
                int grid=int(sqrt(float(res*res)/float(faces)));
                int tile=int(id)/(grid*grid);
                if (tile>=faces) return;
                int axis=tile%3;
                if (!inside && abs(box[axis])<=halfBox[axis]) return;
                vec3 n=vec3(0); n[axis]=(inside ? tile>=3 : box[axis]<0.0) ? 1.0 : -1.0;
                vec3 da=n.zxy*halfBox*(2.0/float(grid)), db=n.yzx*halfBox*(2.0/float(grid));
                vec3 face=box+n*halfBox*(inside ? -1.0 : 1.0);
                vec3 corner=face+da*(float(int(id)%grid)-0.5*float(grid))
                                +db*(float(int(id)/grid%grid)-0.5*float(grid));
                vec3 pixel=corner+0.5*(da+db);
                float dist=length(pixel);
                if (dist<1e-6) return;
                vec3 ray=pixel/dist;
                vec3 inv=mix(vec3(1),vec3(-1),lessThan(ray,vec3(0)))/max(abs(ray),vec3(1e-6));
                vec3 farPoint=max((box-halfBox)*inv,(box+halfBox)*inv);
                float start=inside ? 0.0 : dist;
                float end=inside ? dist : min(farPoint.x,min(farPoint.y,farPoint.z));
                if (end<=start) return;
                int samples=clamp(int(ceil((end-start)*1.5/spacing)),1,64);
                float stepSize=(end-start)/float(samples);
                vec3 key=normalize(vec3(-0.45,1,0.25));
                float g=optics.z;
                float phase=(1.0-g*g)/pow(max(0.01,1.0+g*g-2.0*g*dot(ray,key)),1.5);
                float trans=1.0;
                vec3 energy=vec3(0);
                for (int s=0;s<samples && trans>0.006;s++) {
                    vec3 pos=(ray*(start+(float(s)+0.5)*stepSize)-box)/spacing+0.5*vec3(dims-1);
                    vec2 m=sampleGas(pos);
                    if (m.x<0.0001) continue;
                    float tau=0.0;
                    for (int k=1;k<=5;k++) tau+=gas(ivec3(floor(pos+key*float(k)+0.5))).x;
                    float shadow=exp(-tau*spacing*optics.y);
                    float absorb=1.0-exp(-stepSize*optics.y*m.x);
                    float heat=work.x==4u ? min(1.0,m.y) : 0.0;
                    vec3 scatter=vec3(.43,.49,.58)*(.23+.7*phase*shadow+.15*(1.0-shadow));
                    vec3 source=mix(scatter,vec3(2.0,0.25+heat*0.95,0.045+heat*heat*.25),heat);
                    energy+=trans*absorb*source;
                    trans*=1.0-absorb;
                }
                float alpha=1.0-trans;
                if (alpha<0.002) return;
                if (n[axis]<0.0) quad(corner,corner+da,corner+db,corner+da+db,vec4(energy/alpha,alpha),n);
                else quad(corner,corner+db,corner+da,corner+da+db,vec4(energy/alpha,alpha),n);
            }

            #ifdef LFX_INTEGRATE
            // Face-space atlas. The two parities are interleaved, so a moving allocation
            // boundary cannot overwrite a previous-frame cell that another ray still needs.
            uint address(int face,int grid,ivec2 uv,uint parity) {
                return 8u*(atlas.x+uint((face*grid+uv.y)*grid+uv.x))+4u*parity;
            }
            vec4 unpackRay(uint o) {
                return vec4(unpackHalf2x16(density[o]),unpackHalf2x16(density[o+1u]));
            }
            vec3 reciprocal(vec3 v) {
                return mix(vec3(1.0),vec3(-1.0),lessThan(v,vec3(0)))/max(abs(v),vec3(1e-7));
            }

            bool blocked(ivec3 v) {
                if (transformed()) return nearestSource(vec3(v)).z>0.0;
                if (any(lessThan(v,ivec3(0))) || any(greaterThanEqual(v,dims))) return false;
                uint i=uint(v.x+dims.x*(v.z+dims.z*v.y));
                for(int k=0;k<sourceCount();k++) {
                    uint start=emitters[abs(sources[k])-1].slotInfo.x;
                    if (particles[start+i].colorRibbon.z==0x80000000u && particles[start+i].posAndAge.w>=0.0)
                        return true;
                }
                return false;
            }

            uint sceneMask(vec3 pos) {
                uint mask=0u;
                for (int k=0;k<sourceCount();k++) {
                    EmitterInstanceGpu src=emitters[abs(sources[k])-1];
                    if ((src.spawnInfo.w&128u)==0u) continue;
                    ivec3 size=transformed() ? ivec3(layouts[k].xyx) : dims;
                    ivec3 cell=ivec3(floor((transformed() ? sourcePoint(k,pos) : pos)+.5));
                    if (any(lessThan(cell,ivec3(0))) || any(greaterThanEqual(cell,size))) continue;
                    uint index=src.slotInfo.x+uint(cell.x+size.x*(cell.z+size.z*cell.y));
                    if (particles[index].posAndAge.w>=0.0) mask|=uint(particles[index].sizeRotRand.x);
                }
                return mask;
            }
            float phaseFunction(float cosine) {
                float g=optics.z;
                return (1.0-g*g)/pow(max(.01,1.0+g*g-2.0*g*cosine),1.5);
            }
            vec3 illumination(vec3 pos,vec3 ray) {
                vec3 scattered=vec3(.13,.15,.18);
                uint hidden=(atlas.w&0x2000000u)!=0u ? sceneMask(pos) : 0u;
                for (uint l=0u;l<atlas.z;l++) {
                    if ((hidden & (1u<<l))!=0u) continue;
                    vec4 light=lights[2u*l];
                    bool directional=light.w==0.0;
                    vec3 lightPos=light.xyz+(transformed() ? center-unionCenter.xyz : vec3(0,-.5*float(dims.y-1)*spacing,0));
                    vec3 delta=directional ? light.xyz : lightPos-(pos-.5*vec3(dims-1))*spacing;
                    float distanceToLight=max(length(delta),1e-6);
                    vec3 dir=delta/distanceToLight;
                    float falloff=directional ? 1.0 : max(0.0,1.0-distanceToLight/light.w);
                    if (falloff<.001) continue;
                    vec3 exitCell=max((-0.5-pos)*reciprocal(dir),(vec3(dims)-0.5-pos)*reciprocal(dir));
                    float travel=max(0.0,min(exitCell.x,min(exitCell.y,exitCell.z)));
                    if (!directional) travel=min(travel,distanceToLight/spacing);
                    int steps=min(int(atlas.w & 255u),int(ceil(travel)));
                    float stride=travel/float(max(1,steps));
                    float tau=0.0;
                    for(int s=0;s<steps && tau<8.0;s++) {
                        vec3 tap=pos+dir*((float(s)+0.5)*stride);
                        ivec3 cell=ivec3(floor(tap+0.5));
                        if (blocked(cell)) { tau=80.0; break; }
                        tau+=gas(cell).x*stride*spacing*optics.y;
                    }
                    float phase=phaseFunction(dot(ray,dir));
                    vec4 lamp=lights[2u*l+1u];
                    scattered+=lamp.rgb*(lamp.a*falloff*falloff*phase*exp(-tau));
                }
                return scattered;
            }

            vec3 blackBodyTint(float heat) {
                return vec3(2.0,.25+heat*.95,.045+.25*heat*heat);
            }
            // Deterministic six-axis quadrature. Integrate emission along each
            // secondary ray, then evaluate the incoming light once at its
            // optical centroid. The history atlas never feeds back into lighting.
            vec3 indirect(vec3 pos,vec3 ray,int steps,int orders) {
                vec3 energy=vec3(0);
                float norm=0.0;
                for (int k=0;k<6;k++) {
                    vec3 dir=vec3(0);
                    dir[k/2]=(k&1)==0 ? -1.0 : 1.0;
                    float weight=phaseFunction(dot(ray,dir));
                    norm+=weight;
                    vec3 glow=vec3(0), origin=pos;
                    float throughput=1.0;
                    // A bounded path per quadrature direction. Each successive
                    // interaction transports only the surviving scattered fraction.
                    for (int order=0;order<orders && throughput>.001;order++) {
                        float trans=1.0, opacity=0.0, moment=0.0;
                        for (int s=1;s<=steps && trans>.01;s++) {
                            ivec3 cell=ivec3(floor(origin+.5))+ivec3(dir)*s;
                            if (any(lessThan(cell,ivec3(0))) || any(greaterThanEqual(cell,dims)) || blocked(cell)) break;
                            vec2 m=gas(cell);
                            if (m.x<.0001) continue;
                            float hot=clamp(m.y/m.x,0.0,1.0);
                            float mass=trans*(1.0-exp(-m.x*spacing*optics.y));
                            glow+=throughput*mass*hot*blackBodyTint(hot);
                            opacity+=mass*(1.0-hot);
                            moment+=float(s)*mass*(1.0-hot);
                            trans-=mass;
                        }
                        if (opacity<=.0001) break;
                        origin+=dir*(moment/opacity);
                        throughput*=opacity;
                        glow+=throughput*illumination(origin,dir);
                        vec3 next=((order+k)&1)==0 ? dir.zxy : -dir.yzx;
                        throughput*=.6*phaseFunction(dot(dir,next));
                        dir=next;
                    }
                    energy+=weight*glow;
                }
                return .6*energy/max(norm,.00001);
            }

            // Project the opacity centroid into the old box. Reject behind-eye,
            // disoccluded and materially different samples before temporal filtering.
            vec4 reproject(vec3 relative,vec3 halfBox,int grid,vec4 value) {
                if (previous.w<=0.0 || value.a<.003) return value;
                vec3 eyePoint=previous.xyz+relative;
                float len=length(eyePoint);
                if (len<1e-5) return value;
                vec3 ray=eyePoint/len, inv=reciprocal(ray);
                bool inner=all(lessThanEqual(abs(previous.xyz),halfBox));
                vec3 lo=(previous.xyz-halfBox)*inv, hi=(previous.xyz+halfBox)*inv;
                vec3 hit=inner ? min(max(lo,hi),vec3(1e20)) : -min(lo,hi);
                int a=hit.x<hit.y ? 0 : 1;
                if (hit.z<hit[a]) a=2;
                float t=inner ? hit[a] : -hit[a];
                if (t<=0.0 || (!inner && abs(previous.xyz[a])<=halfBox[a])) return value;
                vec3 f=(t*ray-previous.xyz)/halfBox;
                if (any(greaterThan(abs(f),vec3(1.001)))) return value;
                vec3 normal=vec3(0);
                normal[a]=(inner ? -1.0 : 1.0)*sign(f[a]);
                int face=a+(inner && normal[a]>0.0 ? 3 : 0);
                int oldGrid=int(sqrt(float(res*res)/(inner ? 6.0 : 3.0)));
                if (optics.x>0.0) oldGrid=(oldGrid+1)/2;
                if (oldGrid!=grid) return value;
                vec2 coord=vec2(dot(f,normal.zxy),dot(f,normal.yzx))*.5+.5;
                ivec2 uv=clamp(ivec2(coord*float(grid)),ivec2(0),ivec2(grid-1));
                uint o=address(face,grid,uv,1u-atlas.y);
                vec4 old=unpackRay(o);
                float z=uintBitsToFloat(density[o+2u]);
                float error=abs(z-len)/max(spacing,0.01*len)+6.0*abs(old.a-value.a);
                if (error>1.8 || old.a<.003) return value;
                vec3 bounds=0.05+0.25*abs(value.rgb);
                old.rgb=clamp(old.rgb,value.rgb-bounds,value.rgb+bounds);
                return mix(value,old,previous.w*max(0.0,1.0-error/1.8));
            }

            // Atlas texels are centre samples. Resolve in premultiplied space, in
            // a canonical order so both triangles at a shared vertex agree.
            vec4 faceSample(int face,int coarse,int fine,ivec2 vertex) {
                vec2 uv=vec2(vertex)*(float(coarse)/float(fine))-.5;
                ivec2 base=ivec2(floor(uv));
                vec4 sum=vec4(0);
                for (int q=0;q<4;q++) {
                    ivec2 bit=ivec2(q&1,q>>1);
                    ivec2 cell=clamp(base+bit,ivec2(0),ivec2(coarse-1));
                    vec2 w=mix(1.0-fract(uv),fract(uv),vec2(bit));
                    sum+=unpackRay(address(face,coarse,cell,atlas.y))*(w.x*w.y);
                }
                return sum;
            }

            // A tangent ray has no optical path. A ridge between two near
            // faces, or any edge seen from inside, instead has a finite path.
            // Express the vertex in integer box coordinates before mapping it
            // to all incident faces. Never sample an unrendered atlas face.
            ivec3 boxVertex(int axis,int fine,ivec2 vertex,int signN,bool inner) {
                ivec3 v;
                v[axis]=(inner ? -signN : signN)>0 ? fine : 0;
                v[(axis+1)%3]=signN>0 ? vertex.x : fine-vertex.x;
                v[(axis+2)%3]=signN>0 ? vertex.y : fine-vertex.y;
                return v;
            }
            vec4 edgeRay(int coarse,int fine,ivec3 v,bool inner,vec3 box,vec3 halfBox) {
                vec4 sum=vec4(0);
                float count=0.0;
                bool tangent=false;
                for (int k=0;k<3;k++) {
                    if (v[k]!=0 && v[k]!=fine) continue;
                    int side=v[k]>0 ? 1 : -1;
                    if (!inner && float(side)*box[k]>=-halfBox[k]) {
                        tangent=true;
                        continue;
                    }
                    int normal=inner ? -side : side;
                    int face=k+(inner && normal>0 ? 3 : 0);
                    ivec2 uv=ivec2(v[(k+1)%3],v[(k+2)%3]);
                    if (normal<0) uv=ivec2(fine)-uv;
                    sum+=faceSample(face,coarse,fine,uv);
                    count+=1.0;
                }
                return vec4(sum.rgb/max(sum.a,1e-7),tangent ? 0.0 : sum.a/max(count,1.0));
            }

            vec4 guidedRay(int face,int coarse,int fine,ivec2 vertex,vec3 entry,
                           vec3 ray,float path,vec3 box) {
                vec3 start=(entry-box)/spacing+.5*vec3(dims-1);
                vec2 uv=vec2(vertex)*(float(coarse)/float(fine))-.5;
                ivec2 nearest=clamp(ivec2(floor(uv+.5)),ivec2(0),ivec2(coarse-1));
                uint ref=address(face,coarse,nearest,atlas.y);
                float z=uintBitsToFloat(density[ref+2u]);
                float guide=0.0;
                for(int k=0;k<4;k++)
                    guide+=sampleGas(start+ray*((float(k)+.5)*path/(4.0*spacing))).x;
                float alpha=1.0-exp(-.25*guide*path*optics.y);
                vec4 total=vec4(0);
                float weight=0.0;
                for(int q=0;q<4;q++) {
                    ivec2 bit=ivec2(q&1,q>>1), at=ivec2(floor(uv))+bit;
                    if(any(lessThan(at,ivec2(0))) || any(greaterThanEqual(at,ivec2(coarse)))) continue;
                    vec2 bilinear=mix(1.0-fract(uv),fract(uv),vec2(bit));
                    uint o=address(face,coarse,at,atlas.y);
                    vec4 candidate=unpackRay(o);
                    float depth=abs(uintBitsToFloat(density[o+2u])-z)/max(spacing,path);
                    float lengthError=abs(uintBitsToFloat(density[o+3u])-path)/max(spacing,path);
                    float diff=abs(candidate.a-alpha)+.15*depth+.2*lengthError;
                    float weightHere=bilinear.x*bilinear.y*exp(-optics.x*diff);
                    total+=candidate*weightHere;
                    weight+=weightHere;
                }
                return weight>1e-7 ? total/weight : unpackRay(ref);
            }

            void resolveVolume(uint id) {
                int w=int(optics.w);
                dims=ivec3(w,int(em.slotInfo.y)/(w*w),w);
                if (transformed()) dims=unionDims.xyz;
                vec3 halfBox=.5*vec3(dims)*spacing;
                vec3 box=transformed() ? unionCenter.xyz : center+vec3(0,halfBox.y-.5*spacing,0);
                bool inner=all(lessThanEqual(abs(box),halfBox));
                int faces=inner ? 6 : 3;
                int fine=int(sqrt(float(res*res)/float(faces)));
                int coarse=optics.x>0.0 ? (fine+1)/2 : fine;
                bool integrate=work.x==5u;
                int grid=integrate ? coarse : fine;
                int face=int(id)/(grid*grid);
                if (face>=faces) return;
                int a=face%3;
                if (!inner && abs(box[a])<=halfBox[a]) return;
                vec3 n=vec3(0); n[a]=(inner ? face>=3 : box[a]<0.0) ? 1.0 : -1.0;
                vec3 da=n.zxy*halfBox*(2.0/float(grid)), db=n.yzx*halfBox*(2.0/float(grid));
                ivec2 cell=ivec2(int(id)%grid,int(id)/grid%grid);
                vec3 corner=box+n*halfBox*(inner ? -1.0 : 1.0)
                          +da*(float(cell.x)-.5*float(grid))+db*(float(cell.y)-.5*float(grid));
                vec3 point=corner+.5*(da+db);
                float dist=max(1e-6,length(point));
                vec3 ray=point/dist, inv=reciprocal(ray);
                vec3 farSide=max((box-halfBox)*inv,(box+halfBox)*inv);
                float nearT=inner ? 0.0 : dist;
                float farT=inner ? dist : min(farSide.x,min(farSide.y,farSide.z));
                float path=max(0.0,farT-nearT);
                vec3 start=(nearT*ray-box)/spacing+.5*vec3(dims-1);
                if (integrate) {
                    int steps=clamp(int(ceil(path*1.5/spacing)),1,96);
                    float ds=path/float(steps), trans=1.0, moment=0.0;
                    vec3 energy=vec3(0);
                    int scatter=int((atlas.w>>8u)&255u);
                    int orders=clamp(int((atlas.w>>16u)&255u),1,4);
                    // A centroid in a vacuum between two plumes samples neither
                    // plume. Keep a bounded set of disjoint scattering intervals.
                    vec4 scatterMass=vec4(0.0), scatterMoment=vec4(0.0);
                    int layer=0, lastTap=-1;
                    for(int k=0;k<steps && trans>.004;k++) {
                        float t=(float(k)+.5)*ds;
                        vec3 pos=start+ray*(t/spacing);
                        vec2 m=sampleGas(pos);
                        if(m.x<.0001) continue;
                        float heat=clamp(m.y/m.x,0.0,1.0);
                        vec3 emission=blackBodyTint(heat);
                        vec3 radiance=illumination(pos,ray);
                        float amount=trans*(1.0-exp(-m.x*optics.y*ds));
                        float mass=amount*(1.0-heat);
                        if (scatter>0 && mass>1e-8) {
                            if (lastTap>=0 && k>lastTap+1 && layer<3) ++layer;
                            scatterMass[layer]+=mass;
                            scatterMoment[layer]+=mass*t;
                            lastTap=k;
                        }
                        energy+=amount*mix(radiance,emission,heat);
                        moment+=amount*(nearT+t);
                        trans-=amount;
                    }
                    // Front-to-back throughput is already included in each weight.
                    // Contiguous smoke still evaluates exactly one secondary path.
                    if (scatter>0) for (int k=0; k<=layer; ++k) {
                        float mass=scatterMass[k];
                        if (mass<=1e-7) continue;
                        vec3 source=start+ray*(scatterMoment[k]/(mass*spacing));
                        energy+=mass*indirect(source,ray,scatter,orders);
                    }
                    float z=moment/max(.00001,1.0-trans);
                    vec4 current=reproject(ray*z-box,halfBox,grid,vec4(energy,1.0-trans));
                    uint o=address(face,grid,cell,atlas.y);
                    density[o]=packHalf2x16(current.rg);
                    density[o+1u]=packHalf2x16(current.ba);
                    density[o+2u]=floatBitsToUint(z);
                    density[o+3u]=floatBitsToUint(path);
                    return;
                }
                if (path<=0.0) return;
                vec4 colors[4];
                float peak=0.0;
                for (int q=0;q<4;q++) {
                    ivec2 offset=ivec2(q&1,q>>1);
                    ivec2 vertex=cell+(n[a]<0.0 ? offset : offset.yx);
                    ivec3 v=boxVertex(a,fine,vertex,int(n[a]),inner);
                    vec3 relative=(vec3(v)*(2.0/float(fine))-1.0)*halfBox;
                    vec3 position=box+relative;
                    float distanceToVertex=max(1e-6,length(position));
                    vec3 direction=position/distanceToVertex;
                    vec3 invDir=reciprocal(direction);
                    vec3 exitDistance=max((-halfBox-relative)*invDir,(halfBox-relative)*invDir);
                    float chord=inner ? distanceToVertex :
                            max(0.0,min(exitDistance.x,min(exitDistance.y,exitDistance.z)));
                    vec4 color;
                    if (any(equal(vertex,ivec2(0))) || any(equal(vertex,ivec2(fine)))) {
                        color=edgeRay(coarse,fine,v,inner,box,halfBox);
                    } else {
                        color=optics.x>0.0 ? guidedRay(face,coarse,fine,vertex,inner ? vec3(0) : position,
                                                     direction,chord,box)
                                           : faceSample(face,coarse,fine,vertex);
                        color.rgb/=max(color.a,1e-7);
                    }
                    if (!inner) {
                        // A grazing ray can travel far but never reach a full voxel.
                        // Reconstruct vacuum coverage at the chord midpoint to keep
                        // a subpixel side from becoming a solid line of centre samples.
                        vec3 inset=halfBox-abs(relative+.5*chord*direction);
                        vec3 coverage=inset/min(vec3(spacing),halfBox*.5);
                        color.a*=smoothstep(0.0,1.0,min(coverage.x,min(coverage.y,coverage.z)));
                    }
                    peak=max(peak,color.a);
                    colors[q]=color;
                }
                if (peak<.002) return;
                uint o=quad(corner,corner+(n[a]<0.0 ? da : db),corner+(n[a]<0.0 ? db : da),
                            corner+da+db,colors[0],n);
                if (o==0xffffffffu) return;
                put4(o+32u,colors[1]*em.tint);
                put4(o+24u,colors[2]*em.tint);
                put4(o+36u,colors[3]*em.tint);
                data[o+44u]=float(0x11000fu);
                data[o+45u]=spacing;
            }
            #endif

            uint broken(uint i) {
                return (em.spawnInfo.w&8u)==0u ? 0u : particles[em.slotInfo.x+i].colorRibbon.z>>28u;
            }

            void clothTriangle(uint i, uint j, uint k, vec2 uv, vec2 du, vec2 dv) {
                ParticleStateGpu first=particles[em.slotInfo.x+i];
                vec4 a=first.posAndAge, b=particles[em.slotInfo.x+j].posAndAge;
                vec4 c=particles[em.slotInfo.x+k].posAndAge;
                if (min(a.w,min(b.w,c.w))<0.0) return;
                vec3 n=cross(b.xyz-a.xyz,c.xyz-a.xyz);
                if (dot(n,n)<1e-20) return;
                vec3 eye=cameraSpacing.xyz;
                vec4 col=vec4(unpackHalf2x16(first.colorRibbon.x),unpackHalf2x16(first.colorRibbon.y));
                uint o=quad(a.xyz-eye,b.xyz-eye,c.xyz-eye,c.xyz-eye,col,normalize(n));
                if (o==0xffffffffu) return;
                data[o+44u]=float(0x9000fu);
                put4(o+12u,vec4(uv.x,du.x,dv.x,dv.x));
                put4(o+16u,vec4(uv.y,du.y,dv.y,dv.y));
            }

            // The down-left diagonal is owned by B. Both triangles must disappear when
            // it breaks. A perimeter tear affects just the adjacent half of this cell.
            void cloth(uint id) {
                uint w=uint(optics.w), rows=em.slotInfo.y/w;
                if (id>=(w-1u)*(rows-1u)) return;
                uint x=id%(w-1u), y=id/(w-1u), a=x+y*w, b=a+1u, c=a+w;
                uint mask=broken(b);
                if ((mask&8u)!=0u) return;
                vec2 stepUv=1.0/vec2(w-1u,rows-1u);
                vec2 uv=vec2(x,y)*stepUv, right=uv+vec2(stepUv.x,0), down=uv+vec2(0,stepUv.y);
                if ((broken(a)&3u)==0u) clothTriangle(a,b,c,uv,right,down);
                if ((mask&1u)==0u && (broken(c)&2u)==0u) clothTriangle(b,c+1u,c,right,uv+stepUv,down);
            }

            void main() {
                uint id=gl_GlobalInvocationID.x;
                res=int(work.w);
                em=emitters[work.y];
                spacing=cameraSpacing.w;
                center=em.curPosAndScaleY.xyz-cameraSpacing.xyz;
                if (work.x==0u) { if(id<layerSize()) {
                    density[id]=0u;
                    if (mixed()) density[id+layerSize()]=0u;
                    if (pigmented()) for (uint j=1u;j<=3u;j++) density[id+j*layerSize()]=0u;
                } }
                else if (work.x==1u) splat(id);
                else if (work.x==2u) surface(id);
                else if (work.x==7u) cloth(id);
            #ifdef LFX_INTEGRATE
                else resolveVolume(id);
            #else
                else volume(id);
            #endif
            }
            """;

    static ShaderProgram compile() {
        return compile(false);
    }

    static ShaderProgram compile(boolean integrated) {
        String source = integrated ? "#define LFX_INTEGRATE 1\n" + BODY : BODY;
        return JsonGpuShaderCompiler.buildProgram(integrated ? "LumenFXJsonVolume" : "LumenFXJsonMedium", source, 64, List.of(
                new ShaderBinding.UniformBuffer("Medium", 0, 0, 0),
                new ShaderBinding.StorageBuffer("ParticlesBuffer", ComputeAccess.READ_ONLY, 0, 1, 1),
                new ShaderBinding.StorageBuffer("EmittersBuffer", ComputeAccess.READ_ONLY, 0, 2, 2),
                new ShaderBinding.StorageBuffer("DensityBuffer", ComputeAccess.READ_WRITE, 0, 3, 3),
                new ShaderBinding.StorageBuffer("OutVerticesBuffer", ComputeAccess.WRITE_ONLY, 0, 4, 4),
                new ShaderBinding.StorageBuffer("DrawCmdBuffer", ComputeAccess.READ_WRITE, 0, 5, 5),
                new ShaderBinding.StorageBuffer("PoolMetaBuffer", ComputeAccess.READ_ONLY, 0, 6, 6)
        ));
    }
}
