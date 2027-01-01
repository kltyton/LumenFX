// Offline snapshot sampling. Only folded constants reach the resource pack.
// Use the same units for all local positions. Grid storage is x + width * (y + height * z).
import {check, literal, math} from './values.mjs';

function randomSequence(seed) {
    let state=seed;
    return ()=>{
        state=(Math.imul(1664525,state)+1013904223)>>>0;
        return state/4294967296;
    };
}

function grid(size,channels,data,path) {
    check(size.every(v=>Number.isInteger(v)&&v>=1&&v<=65536)&&
        size[0]*size[1]*size[2]*channels===data.length,'GRID',path,'Grid shape does not match the sample array');
    return ([x,y,z],channel)=>data[(x+size[0]*(y+size[1]*z))*channels+channel];
}

function trilinear(read,coords,size,channel=0) {
    const base=coords.map(Math.floor);
    let result=0;
    for(let mask=0;mask<8;mask++) {
        let weight=1;
        const at=base.map((k,i)=>{
            const t=coords[i]-k;
            const upper=mask&(1<<i);
            weight*=upper?t:1-t;
            return upper?Math.min(k+1,size[i]-1):k;
        });
        result+=read(at,channel)*weight;
    }
    return result;
}

function meshPoints({vertices,indices,count,seed},path) {
    check(vertices.length%3===0&&indices.length%3===0&&indices.every(i=>
        Number.isInteger(i)&&i>=0&&i<vertices.length/3),'MESH',path,'Expected xyz vertices and valid triangle indices');
    const point=i=>vertices.slice(indices[i]*3,indices[i]*3+3);
    const cumulative=[];
    let area=0;
    for(let i=0;i<indices.length;i+=3) {
        const a=point(i),b=point(i+1),c=point(i+2);
        const u=b.map((v,j)=>v-a[j]),v=c.map((x,j)=>x-a[j]);
        area+=Math.hypot(...math('cross',{a:u,b:v},path));
        cumulative.push(area);
    }
    check(area>0,'MESH',path,'All triangles are degenerate');
    const random=randomSequence(seed);
    return Array.from({length:count},()=>{
        const pick=area*random();
        let lo=0,hi=cumulative.length-1;
        while(lo<hi) {
            const mid=(lo+hi)>>1;
            if(cumulative[mid]>pick)hi=mid;
            else lo=mid+1;
        }
        const i=lo*3,a=point(i),b=point(i+1),c=point(i+2);
        const root=Math.sqrt(random()),t=random();
        return literal(a.map((v,j)=>(1-root)*v+root*((1-t)*b[j]+t*c[j])),{type:'vec3'},path);
    });
}

export function sampleSnapshot(op,p,path) {
    switch(op) {
        case 'seeded_random':
            check(p.min<=p.max,'RANGE',path,'min exceeds max');
            return p.min+(p.max-p.min)*randomSequence(p.seed)();
        case 'component': return p.vector['xyz'.indexOf(p.axis)];
        case 'point_at':
            check(p.index<p.points.length,'INDEX',path+'.in.index','Point index out of bounds');
            return p.points[p.index];
        case 'sample_texture': {
            const size=[p.width,p.height,1],read=grid(size,4,p.pixels,path+'.in.pixels');
            // Clamp to edge, with texel centres at (i+0.5)/dimension.
            const xy=[p.u,p.v,0].map((v,i)=>Math.max(0,Math.min(size[i]-1,v*size[i]-.5)));
            return [0,1,2,3].map(c=>p.filter==='nearest'?read(xy.map(Math.round),c):trilinear(read,xy,size,c));
        }
        case 'sample_mesh': return meshPoints(p,path);
        case 'sample_bone': {
            check(p.palette.length%16===0&&p.joint<p.palette.length/16,
                'BONE',path+'.in.joint','Expected an available column-major joint matrix');
            return math('transform',{point:p.point,matrix:p.palette.slice(p.joint*16,p.joint*16+16)},path);
        }
        case 'sample_entity': {
            check(p.positions.length%3===0,'ENTITY',path+'.in.positions','Expected entity xyz triples');
            let best=-1,distance=p.radius;
            for(let i=0;i<p.positions.length;i+=3) {
                const d=Math.hypot(p.positions[i]-p.point[0],p.positions[i+1]-p.point[1],p.positions[i+2]-p.point[2]);
                if(d<distance||(d===distance&&best<0)) {best=i;distance=d;}
            }
            check(best>=0,'ENTITY',path,'No entity within the search radius');
            return p.positions.slice(best,best+3);
        }
        case 'sample_sdf': {
            const read=grid(p.size,1,p.distances,path+'.in.distances');
            check(p.step.every(s=>s>0),'STEP',path+'.in.step','Expected positive sample spacing');
            const rel=p.point.map((v,i)=>(v-p.origin[i])/p.step[i]);
            check(rel.every((v,i)=>v>=0&&v<=p.size[i]-1),'BOUNDS',path+'.in.point','Point outside signed distance field');
            return trilinear(read,rel,p.size);
        }
        case 'sample_block':
        case 'sample_environment': {
            const block=op==='sample_block',data=block?p.palette_indices:p.weather_light;
            const read=grid(p.size,block?1:4,data,path);
            const rel=p.point.map((v,i)=>Math.floor(v-p.origin[i]));
            check(p.origin.every(Number.isInteger)&&rel.every((v,i)=>v>=0&&v<p.size[i]),
                'BOUNDS',path,'Expected integer origin and a point inside the captured block region');
            check(data.every(v=>v>=0&&(block?Number.isSafeInteger(v):v<=1)),'GRID',path,
                block?'Expected nonnegative block indices':'Weather and light channels must lie in [0,1]');
            return read(rel,block?0:['rain','thunder','sky','block'].indexOf(p.channel));
        }
        default: return math(op,p,path);
    }
}
