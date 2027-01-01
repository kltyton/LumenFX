import {math} from './values.mjs';

// Editor-only orthographic camera. Coordinates below are in canvas pixels.
export function camera() {
    return {yaw:.7,pitch:.28,scale:95,target:[0,0,0],center:[320,268]};
}

export function view(camera) {
    const {yaw,pitch,scale,target,center}=camera;
    const a=Math.cos(yaw), b=Math.sin(yaw), c=Math.cos(pitch), d=Math.sin(pitch);
    const basis=[[a,d*b],[0,-c],[-b,d*a]].map(axis=>axis.map(x=>x*scale));
    const project=point=>center.map((x,i)=>x+basis.reduce((sum,v,j)=>sum+v[i]*(point[j]-target[j]),0));
    return {project,basis,scale};
}

const colors=['#ff8f7b','#8be98b','#88baff'];
const scenes=['light','volume','decal','splat'];
export function sceneObjects(nodes,effect) {
    if(!effect)return [];
    const offsets={light:0,volume:0,decal:0,splat:0};
    // Scene outputs are roots and cannot feed another output. Their relative
    // order within each kind matches serialization, even for shared inputs.
    return nodes.filter(n=>scenes.includes(n.op)).map(n=>({
        ...effect[n.op+'s'][offsets[n.op]++],kind:n.op,id:n.id,locked:n.in?.position?.ref,
        links:Object.fromEntries(Object.entries(n.in??{}).filter(([,v])=>v?.ref||v?.param).map(([k,v])=>[k,v.ref??'@'+v.param]))
    }));
}

// Rotate unit axes once per object, then scale the columns independently.
const identity=[[1,0,0],[0,1,0],[0,0,1]];
const projectVector=(basis,v)=>[0,1].map(k=>v.reduce((sum,x,j)=>sum+x*basis[j][k],0));
function localAxes(obj) {
    return obj.rotation?identity.map(vector=>math('rotate',{vector,quaternion:obj.rotation},'rotation')):identity;
}
export function splatAxes(obj) {
    return localAxes(obj).map((axis,i)=>axis.map(x=>x*obj.scale[i]));
}

// The screen ellipse has covariance M Mᵀ, where M contains the three
// projected principal axes. Compute the smaller radius via the 2x2 minors:
// this stays accurate even when the ellipse is nearly edge-on.
export function projectSplat(projection,obj) {
    const uv=splatAxes(obj).map(v=>projectVector(projection.basis,v));
    let xx=0,xy=0,yy=0;
    for(const [u,v] of uv) {xx+=u*u;xy+=u*v;yy+=v*v;}
    const major=Math.sqrt((xx+yy+Math.hypot(xx-yy,2*xy))*.5);
    const area=Math.hypot(...uv.map(([u,v],i)=>u*uv[(i+1)%3][1]-v*uv[(i+1)%3][0]));
    return {major,minor:major?area/major:0,angle:Math.atan2(2*xy,xx-yy)*.5};
}

export function editFields(obj) {
    switch(obj?.kind) {
        case 'splat': return ['position','scale','rotation'];
        case 'volume': case 'decal': return ['position','size'];
        case 'light':return ['position','radius'];
        case 'shape':return ['size'];
        default:return ['position'];
    }
}
export function linkedField(obj,field) {
    return field===editFields(obj)[0]?obj?.locked:obj?.links?.[field];
}

const det=([a,b],[c,d])=>a*d-b*c;
function ringAngle({u,v,x,y,area},[px,py]) {
    const p=[px-x,py-y];
    return Math.atan2(det(u,p)/area,det(p,v)/area);
}
function ringPoint({u,v,x,y},angle) {
    const a=Math.cos(angle),b=Math.sin(angle);
    return [x+a*u[0]+b*v[0],y+a*u[1]+b*v[1]];
}

export function editHandles(projection,obj,field) {
    if(!obj||linkedField(obj,field)||!editFields(obj).includes(field))return [];
    if(field==='rotation') {
        const [x,y]=projection.project(obj.position);
        const basis=projection.basis.map(v=>v.map(t=>t*77/projection.scale));
        return basis.flatMap((_,axis)=>{
            const u=basis[(axis+1)%3],v=basis[(axis+2)%3],area=det(u,v);
            return Math.abs(area)<77*77*.15?[]:[{axis,x,y,u,v,area,ring:true}];
        });
    }
    const handleView=field==='scale'?{...projection,basis:localAxes(obj).map(v=>projectVector(projection.basis,v))}:projection;
    return axes(handleView,obj.position).filter(h=>{
        if(obj.kind!=='shape')return true;
        if(obj.domain==='circle')return h.axis!==1;
        if(obj.domain==='edge')return h.axis===0;
        return obj.domain!=='cone'||h.axis!==2;
    });
}

export function draggedValue(obj,field,handle,from,to,snap=false) {
    if(field==='rotation') {
        const delta=ringAngle(handle,to)-ringAngle(handle,from);
        const degrees=snap?Math.round(delta*12/Math.PI)*15:delta*180/Math.PI;
        const then=math('axis_angle',{axis:identity[handle.axis],degrees},'rotation');
        return math('compose_rotation',{first:obj.rotation,then},'rotation');
    }
    const initial=field==='radius'?[obj.radius,obj.radius,obj.radius]:obj[field];
    const next=translate(handle,initial,from,to,snap);
    if(field==='radius')return Math.max(.25,Math.min(128,next[handle.axis]));
    if(field!=='position')next[handle.axis]=Math.max(obj.kind==='shape'?0:.001,next[handle.axis]);
    return next;
}

export function axes(view,position) {
    const [x,y]=view.project(position);
    return view.basis.flatMap(([dx,dy],axis)=>{
        const length=Math.hypot(dx,dy);
        if(length<.15*view.scale)return []; // View-aligned movement is ill-conditioned.
        const ux=dx/length,uy=dy/length;
        return [{axis,x,y,ux,uy,length,tip:[x+ux*100,y+uy*100]}];
    });
}

export function pick(handles,[px,py]) {
    if(handles[0]?.ring) {
        let nearest,limit=10;
        for(const h of handles) {
            const [x,y]=ringPoint(h,ringAngle(h,[px,py]));
            const d=Math.hypot(x-px,y-py);
            if(d<limit) {limit=d;nearest=h;}
        }
        return nearest;
    }
    return handles.find(({x,y,ux,uy})=>{
        const dx=px-x,dy=py-y,along=ux*dx+uy*dy;
        return along>=25&&along<=119&&Math.abs(dx*uy-dy*ux)<13;
    });
}

export function translate(handle,initial,from,to,snap=false) {
    const {axis,ux,uy,length}=handle;
    const change=((to[0]-from[0])*ux+(to[1]-from[1])*uy)/length;
    const out=initial.slice(), precision=snap?4:1000;
    out[axis]=Math.max(-1e12,Math.min(1e12,Math.round((initial[axis]+change)*precision)/precision));
    return out;
}

// Distances refer to the authored coordinates, not projected pixel lengths.
export function measure(object,target) {
    const distance=Math.hypot(...object.position.map((x,i)=>x-target[i]));
    return {distance,inside:['light','field_source'].includes(object.kind)?distance<=object.radius:undefined};
}

function outline(ctx,project,obj) {
    const {kind,position,size,radius,scale}=obj;
    const line=(a,b)=>{ctx.moveTo(...project(a));ctx.lineTo(...project(b));};
    ctx.beginPath();
    if(kind==='volume'||kind==='decal'||kind==='shape'&&['box','box_edge'].includes(obj.domain)) {
        const half=kind==='shape'?1:.5;
        const corners=Array.from({length:8},(_,i)=>position.map((x,j)=>x+size[j]*((i>>j&1)?half:-half)));
        for(let i=0;i<8;i++)for(const d of [1,2,4])if(!(i&d))line(corners[i],corners[i|d]);
    } else if(kind==='shape'&&obj.domain==='edge') {
        line([-size[0],0,0],[size[0],0,0]);
    } else if(kind==='shape'&&['circle','cone','cylinder'].includes(obj.domain)) {
        const cone=obj.domain==='cone', circle=obj.domain==='circle';
        const point=(t,y)=>{
            const r=size[0]+(cone?y*Math.tan(obj.angle):0);
            return [r*Math.cos(t),y,(cone?r:size[2])*Math.sin(t)];
        };
        const bottom=cone||circle?0:-size[1];
        for(const y of circle?[0]:[bottom,size[1]]) {
            ctx.moveTo(...project(point(0,y)));
            for(let i=1;i<=48;i++)ctx.lineTo(...project(point(i*Math.PI/24,y)));
        }
        if(!circle)for(let i=0;i<4;i++)line(point(i*Math.PI/2,bottom),point(i*Math.PI/2,size[1]));
    } else {
        const radii=kind==='light'||kind==='field_source'?[radius,radius,radius]:kind==='shape'?size:scale;
        const basis=localAxes(obj);
        if(kind==='field_source') {
            const length=Math.hypot(...obj.axis);
            line(position,position.map((x,i)=>x+obj.axis[i]*radius/length));
        }
        for(const [i,j] of [[0,2],[0,1],[1,2]]) {
            for(let k=0;k<=48;k++) {
                const angle=k*Math.PI/24;
                const p=position.map((v,a)=>v+Math.cos(angle)*radii[i]*basis[i][a]+Math.sin(angle)*radii[j]*basis[j][a]);
                if(kind==='shape'&&obj.domain==='hemisphere')p[1]=Math.abs(p[1]);
                if(k)ctx.lineTo(...project(p));else ctx.moveTo(...project(p));
            }
        }
    }
    ctx.stroke();
}

export function drawScene(ctx,view,objects,current,activeAxis,field=editFields(current)[0]) {
    ctx.save();
    ctx.lineWidth=2;
    for(const obj of objects) {
        if(current!==obj&&['shape','field_source','distribute'].includes(obj.kind))continue;
        const [x,y]=view.project(obj.position);
        const rgb=obj.color.slice(0,3).map(v=>Math.round(Math.min(1,Math.max(v,0))*255));
        ctx.fillStyle='rgb('+rgb.join(',')+')';
        ctx.strokeStyle='#93a8c0';
        if(current===obj){
            ctx.strokeStyle='#93a8c08c';
            ctx.setLineDash([6,5]);
            outline(ctx,view.project,obj);
            ctx.setLineDash([]);
            ctx.strokeStyle='#fff';
        }
        ctx.beginPath();ctx.arc(x,y,8,0,Math.PI*2);ctx.fill();ctx.stroke();
    }
    const handles=editHandles(view,current,field);
    ctx.lineWidth=4;
    ctx.font='bold 20px monospace';
    ctx.textAlign='center';
    ctx.textBaseline='middle';
    for(const h of handles) {
        const {axis,x,y,ux,uy}=h;
        ctx.strokeStyle=ctx.fillStyle=activeAxis===axis?'#ffeab0':colors[axis];
        if(h.ring) {
            ctx.beginPath();
            ctx.moveTo(...ringPoint(h,0));
            for(let i=1;i<=96;i++)ctx.lineTo(...ringPoint(h,i*Math.PI/48));
            ctx.stroke();
            ctx.fillText('XYZ'[axis],...ringPoint(h,.55));
            continue;
        }
        const [u,v]=h.tip;
        ctx.beginPath();ctx.moveTo(x+10*ux,y+10*uy);ctx.lineTo(u-7*ux,v-7*uy);ctx.stroke();
        ctx.beginPath();ctx.moveTo(u,v);ctx.lineTo(u-16*ux+8*uy,v-16*uy-8*ux);
        ctx.lineTo(u-16*ux-8*uy,v-16*uy+8*ux);ctx.fill();
        ctx.fillText('XYZ'[axis],u+15*ux,v+15*uy);
    }
    ctx.restore();
    return handles;
}
