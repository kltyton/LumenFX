import {check} from './values.mjs';

// World-space or emitter-local blocks. Bake LFVF v1 so the runtime will not
// apply the centimetre/Y-Z conversion reserved for imported source data.
export function fieldSource(p,path) {
    const length=Math.hypot(...p.axis);
    check(length>=1e-4,'FIELD',path+'.in.axis','Axis must have nonzero length');
    return new Map([[{...p,axis:p.axis.map(x=>x/length)},1]]);
}

export function fieldMix({a,b,factor},path) {
    // Merge paths by source identity. A diamond never duplicates its entire subtree.
    const terms=new Map(a);
    for(const [src,scale] of b) {
        const weight=(terms.get(src)??0)+factor*scale;
        check(Math.abs(weight)<=65504,'FIELD',path,'Field coefficient exceeds half range');
        if(weight===0) terms.delete(src);
        else terms.set(src,weight);
    }
    check(terms.size<=32,'BUDGET',path,'At most 32 force sources per grid');
    return terms;
}

function evaluate(terms,x,y,z) {
    let vx=0,vy=0,vz=0;
    for(const [src,weight] of terms) {
        const dx=x-src.position[0],dy=y-src.position[1],dz=z-src.position[2];
        const d=Math.hypot(dx,dy,dz),r=d/src.radius;
        if(r>=1)continue;
        const [ax,ay,az]=src.axis;
        const edge=src.kind==='shock_front'?Math.max(0,1-Math.abs(r-.8)*5):1-r;
        const f=weight*src.strength*(edge>0?edge**src.falloff:0);
        if(src.kind==='directional') {
            vx+=ax*f; vy+=ay*f; vz+=az*f;
        } else if(d>1e-10) {
            if(src.kind==='vortex') {
                // The cross product vanishes on the vortex axis.
                const w=f/d;
                vx+=(ay*dz-az*dy)*w; vy+=(az*dx-ax*dz)*w; vz+=(ax*dy-ay*dx)*w;
            } else {
                const w=src.kind==='sink'?-f/src.radius:f/d;
                vx+=dx*w; vy+=dy*w; vz+=dz*w;
            }
        }
    }
    return [vx,vy,vz];
}

// Node 22 does not require DataView.setFloat16. Use round-to-nearest-even
// on the original Number to avoid an intermediate float32 double rounding.
export function half(x,path) {
    const sign=x<0?32768:0;
    const a=Math.abs(x);
    check(a<=65504,'FIELD',path,'Field sample exceeds binary16 range');
    const e=Math.max(-14,Math.min(15,Math.floor(Math.log2(a))));
    const m=a*2**(10-e), i=Math.floor(m);
    const up=m-i>.5 || (m-i===.5 && (i&1));
    return sign+((e+14)*1024+i+(up?1:0));
}

export function newFields(id) {
    const [ns,key]=id.split(':');
    const assets=[], arrows=[], paths=new Set();
    let cells=0;
    function bake(node,p,path) {
        const dims=[p.width,p.height,p.depth],count=p.width*p.height*p.depth;
        cells+=count;
        check(cells<=262144 && assets.length<32,'BUDGET',path,'Maximum 262144 total field cells and 32 grids');
        const lo=p.min.map(Math.fround),hi=p.max.map(Math.fround);
        check(lo.every((v,k)=>hi[k]-v>=1e-5 && Math.max(Math.abs(v),Math.abs(hi[k]))<=1e8),
            'FIELD',path,'Expected increasing bounds representable on the GPU');
        const name=key+'/'+node.id.toLowerCase(), field=ns+':'+name;
        check(!paths.has(field),'FIELD',path,'Field IDs collide after lowercasing');
        paths.add(field);
        const bytes=new Uint8Array(48+count*8),data=new DataView(bytes.buffer);
        [0x4656464c,1,...dims].forEach((v,i)=>data.setUint32(i*4,v,true));
        [...lo,...hi].forEach((v,i)=>data.setFloat32(20+i*4,v,true));
        data.setUint32(44,8,true);
        const step=dims.map((n,k)=>(hi[k]-lo[k])/n);
        let at=48;
        for(let z=0;z<dims[2];z++)for(let y=0;y<dims[1];y++)for(let x=0;x<dims[0];x++) {
            const position=[x,y,z].map((v,k)=>lo[k]+(v+.5)*step[k]);
            const force=evaluate(p.field,...position);
            for(let k=0;k<3;k++)data.setUint16(at+2*k,half(force[k],path),true);
            at+=8;
            if(!assets.length && y===Math.floor(dims[1]/2) && x%Math.ceil(dims[0]/14)===0 && z%Math.ceil(dims[2]/14)===0)
                arrows.push({position,force});
        }
        assets.push({path:'assets/'+ns+'/lumenfx/vector_fields/'+name+'.lfvf',bytes});
        return field;
    }
    return {assets,arrows,bake};
}

// Preview samples the actual quantized asset. Match the game centre and wrap
// conventions. The offline preview assumes an owner at the origin, scale one.
export function fieldSampler(bytes) {
    const data=new DataView(bytes.buffer,bytes.byteOffset,bytes.byteLength);
    const dims=[8,12,16].map(i=>data.getUint32(i,true));
    const count=dims[0]*dims[1]*dims[2];
    if(data.getUint32(0,true)!==0x4656464c||data.getUint32(4,true)!==1||data.getUint32(44,true)!==8||
       !count||count>262144||bytes.length!==48+count*8)throw new RangeError('Expected a baked LFVF v1 field');
    const lo=[20,24,28].map(i=>data.getFloat32(i,true));
    const inv=dims.map((n,i)=>n/(data.getFloat32(32+4*i,true)-lo[i]));
    const values=new Float32Array(3*count);
    for(let i=0;i<count;i++)for(let k=0;k<3;k++) {
        const bits=data.getUint16(48+8*i+2*k,true);
        const exponent=(bits>>10)&31, fraction=bits&1023;
        if(exponent===31)throw new RangeError('Non-finite field component');
        values[3*i+k]=(bits>>15?-1:1)*(exponent?(1024+fraction)*2**(exponent-25):fraction*2**-24);
    }
    const lower=[0,0,0],upper=[0,0,0],blend=[0,0,0],stride=[3,3*dims[0],3*dims[0]*dims[1]];
    const tile=['tile_x','tile_y','tile_z'];
    return function sample(position,time,noise) {
        for(let i=0;i<3;i++) {
            const n=dims[i];
            const p=((position[i]+time*noise.scroll[i])*noise.frequency-lo[i])*inv[i]-.5;
            const j=Math.floor(p);
            blend[i]=p-j;
            if(noise[tile[i]]) {
                lower[i]=((j%n+n)%n)*stride[i];
                upper[i]=((j%n+n+1)%n)*stride[i];
            } else {
                lower[i]=Math.min(n-1,Math.max(0,j))*stride[i];
                upper[i]=Math.min(n-1,Math.max(0,j+1))*stride[i];
            }
        }
        const out=[0,0,0];
        for(let i=0;i<8;i++) {
            const index=(i&1?upper:lower)[0]+(i&2?upper:lower)[1]+(i&4?upper:lower)[2];
            const weight=(i&1?blend[0]:1-blend[0])*(i&2?blend[1]:1-blend[1])*(i&4?blend[2]:1-blend[2]);
            for(let k=0;k<3;k++)out[k]+=weight*values[index+k];
        }
        for(let k=0;k<3;k++)out[k]*=noise.strength[k];
        return out;
    };
}
