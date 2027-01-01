// Camera, timeline and hit testing are kept free of DOM state. Coordinates
// use CSS pixels so a high-density display does not change pointer behavior.
import {view,projectSplat} from './gizmo.mjs';
import {hostDirection} from './particles.mjs';

export function fitCamera(cam,caches,width,height) {
    const bounds=caches.filter(Boolean).map(c=>c.summary.bounds);
    const min=[0,1,2].map(i=>Math.min(...bounds.map(b=>b.min[i])));
    const max=[0,1,2].map(i=>Math.max(...bounds.map(b=>b.max[i])));
    if(bounds.length) {
        cam.target=min.map((n,i)=>(n+max[i])/2);
        const diameter=Math.max(.3,Math.hypot(...min.map((n,i)=>max[i]-n)));
        cam.scale=Math.max(1e-12,.8*Math.min(width,height)/diameter);
    }
    cam.center=[width/2,height/2];
}

export function pan(cam,dx,dy) {
    const {basis,scale}=view(cam);
    cam.target=cam.target.map((v,i)=>v-(dx*basis[i][0]+dy*basis[i][1])/(scale*scale));
}
export function zoom(cam,delta,x,y) {
    const before=cam.scale;
    cam.scale=Math.min(1e7,Math.max(1e-12,before*Math.exp(Math.max(-2,Math.min(2,-delta*.0012)))));
    pan(cam,(x-cam.center[0])*(1-cam.scale/before),(y-cam.center[1])*(1-cam.scale/before));
}
export function activeTime(cache,t,dt) {
    const {start,end}=cache.summary;
    if(start===end)return start;
    const next=t+dt,period=end-start;
    if(next>=start&&next<=end)return next;
    return start+((next-start)%period+period)%period;
}
export function visibleRows(cache,index,emitter) {
    const rows=cache?.frames[index]?.rows??[];
    return emitter?rows.filter(r=>r.emitter===emitter):rows;
}

export function hitTest(points,x,y) {
    let hit,min=Infinity;
    for(const p of points) {
        const d=Math.hypot(x-p.x,y-p.y);
        if(d<=Math.max(10,p.radius)&&d<=min) {hit=p;min=d;}
    }
    return hit;
}

const inks=['#58eac1','#ffb869'];
const axes=['#fc8278','#9cdf91','#89bfff'];
const wire={entity:'#9e89ce',block:'#6098b8',triangle:'#79a9b9'};
const offset=(p,v,s)=>p.map((n,i)=>n+v[i]*s);

export function renderReview(ctx,cam,layers,{emitter,selected,scene=true,hits=true,track=true,delta=true}={}) {
    const projection=view(cam),{project,scale}=projection,points=[];
    const line=(a,b)=>{ctx.moveTo(...project(a));ctx.lineTo(...project(b));};
    const path=path=>{for(let i=1;i<path.length;i++)line(path[i-1],path[i]);};
    const dot=(p,r,fill)=>{
        ctx.beginPath();
        ctx.arc(...project(p),r,0,Math.PI*2);
        if(fill)ctx.fill();else ctx.stroke();
    };
    const a=layers[0],b=layers[1];
    if(scene) {
        const reference=layers.find(layer=>layer?.cache.frames[layer.index]);
        const y=reference?.cache.floor??0;
        const unit=10**Math.floor(Math.log10(100/scale));
        const x=Math.floor(cam.target[0]/unit)*unit,z=Math.floor(cam.target[2]/unit)*unit;
        const n=Math.min(160,Math.ceil(Math.hypot(...cam.center)/(unit*scale)));
        ctx.strokeStyle='#273748';ctx.beginPath();
        for(let i=-n;i<=n;i++) {
            line([x-n*unit,y,z+i*unit],[x+n*unit,y,z+i*unit]);
            line([x+i*unit,y,z-n*unit],[x+i*unit,y,z+n*unit]);
        }
        ctx.stroke();
    }
    for(const [slot,layer] of layers.entries()) {
        if(!layer)continue;
        const {cache,index}=layer,f=cache.frames[index];
        if(!f)continue;
        const ink=inks[slot];
        ctx.save();
        if(scene) {
            if(slot)ctx.setLineDash([4,4]);
            if(cache.scene) {
                const outlines=cache.scene.outlines(f.time);
                ctx.globalAlpha=.55;
                for(const kind of Object.keys(wire)) {
                    ctx.beginPath();ctx.strokeStyle=slot?ink:wire[kind];
                    for(const obj of outlines)if(obj.kind===kind)path(obj.points);
                    ctx.stroke();
                }
                ctx.globalAlpha=1;
            }
            for(const obj of cache.anchors) {
                ctx.strokeStyle=ink;ctx.globalAlpha=.48;
                dot(obj.position,4,false);
                if(obj.kind==='light')dot(obj.position,Math.min(obj.radius*scale,20000),false);
                else if(obj.kind==='splat') {
                    const {major,minor,angle}=projectSplat(projection,obj);
                    ctx.beginPath();ctx.ellipse(...project(obj.position),major,minor,angle,0,Math.PI*2);ctx.stroke();
                }
                else {
                    const extent=obj.size.map(x=>x/2);
                    const corners=Array.from({length:8},(_,i)=>obj.position.map((v,j)=>v+(i>>j&1?1:-1)*extent[j]));
                    ctx.beginPath();
                    for(let i=0;i<8;i++)for(const d of [1,2,4])if(!(i&d))line(corners[i],corners[i|d]);
                    ctx.stroke();
                }
            }
            ctx.globalAlpha=1;
            const pose=f.pose??cache.host.pose(f.time);
            for(const [axis,color] of axes.entries()) {
                ctx.strokeStyle=color;ctx.lineWidth=2;ctx.beginPath();
                const direction=hostDirection(pose,[0,1,2].map(i=>Number(axis===i)));
                line(f.host,offset(f.host,direction,34/scale));
                ctx.stroke();
            }
            ctx.setLineDash([]);ctx.lineWidth=1;
        }
        if(track&&selected) {
            ctx.strokeStyle=ink;ctx.lineWidth=1.75;ctx.beginPath();
            for(const segment of cache.segments(selected))path(segment.map(s=>s.position));
            ctx.stroke();ctx.lineWidth=1;
        }
        if(hits) {
            ctx.strokeStyle=ink;
            for(const hit of cache.contacts) {
                if(selected&&hit.id!==selected||emitter&&!hit.id.startsWith(emitter+':'))continue;
                if(!selected&&(f.time<hit.time||f.time-hit.time>.15))continue;
                dot(hit.position,3,false);
                ctx.beginPath();line(hit.position,offset(hit.position,hit.normal,17/scale));ctx.stroke();
            }
        }
        const rows=visibleRows(cache,index,emitter);
        for(const row of rows) {
            const [x,y]=project(row.position);
            points.push({x,y,slot,row,radius:Math.min(18,Math.max(3,Math.abs(row.width)*scale*.5))});
        }
        ctx.restore();
    }
    if(delta&&a&&b) {
        ctx.strokeStyle='#f5ad6ba0';ctx.beginPath();
        for(const row of visibleRows(a.cache,a.index,emitter)) {
            const other=b.cache.lookup(b.index,row.id);
            if(other&&row.emitter===other.emitter)line(row.position,other.position);
        }
        ctx.stroke();
    }
    for(const p of points) {
        const {row,slot,radius}=p;
        ctx.strokeStyle=inks[slot];ctx.fillStyle=inks[slot]+'9f';
        if(!slot)dot(row.position,radius,true);
        dot(row.position,radius+slot,false);
        if(selected===row.id) {
            ctx.strokeStyle='#f6fbff';ctx.lineWidth=2;
            dot(row.position,radius+5,false);ctx.lineWidth=1;
            ctx.strokeStyle=inks[slot];ctx.beginPath();
            line(row.position,offset(row.position,row.velocity,.1));ctx.stroke();
        }
    }
    return points;
}
