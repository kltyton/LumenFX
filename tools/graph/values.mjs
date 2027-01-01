import {checkTable} from './medium-tables.mjs';
import {materialSlots} from './material-nodes.mjs';

export class GraphError extends Error {
    constructor(code, path, message) {
        super(message);
        this.code = code;
        this.path = path;
    }
    toJSON() { return {code:this.code, path:this.path, message:this.message}; }
}
export function check(ok, code, path, message) {
    if (!ok) throw new GraphError(code, path, message);
}
export const record = x => x !== null && typeof x === 'object' && !Array.isArray(x);
export const finite = x => Number.isFinite(x) && Math.abs(x) <= 1e12;
export const nameOk = x => typeof x === 'string' && /^[a-zA-Z][a-zA-Z0-9_]{0,63}$/.test(x)
    && !Object.hasOwn(Object.prototype,x);
export const resourceOk = x => typeof x === 'string' && x.length <= 256 &&
    /^[a-z0-9_-][a-z0-9_.-]*:[a-z0-9_-][a-z0-9_.-]*(\/[a-z0-9_-][a-z0-9_.-]*)*$/.test(x)
    && x.split(/[:/]/).every(s => !s.endsWith('.') && !/^(aux|con|prn|nul|lpt\d|com\d)(\.|$)/i.test(s));
const vector = (x, dims) => Array.isArray(x) && x.length === dims && x.every(finite);

export function literal(value, spec, path) {
    const {type, min, max, options} = spec;
    let ok;
    switch (type) {
        case 'enum': ok = options.includes(value); break;
        case 'resource': ok = resourceOk(value); break;
        case 'texture': ok = resourceOk(value) && value.endsWith('.png'); break;
        case 'samplers':
            check(record(value),'SAMPLER',path,'Expected a map of Sampler1–Sampler15 to PNG resource IDs');
            for(const [slot,asset] of Object.entries(value)) {
                check(materialSlots.includes(slot)&&slot!=='Sampler0','SAMPLER',path+'.'+slot,
                    'Use Sampler1–Sampler15 here. Sampler0 uses material.texture');
                literal(asset,{type:'texture'},path+'.'+slot);
            }
            return value;
        case 'formula': ok = typeof value==='string' && value.length>=1 && value.length<=512; break;
        case 'boolean': ok = typeof value === 'boolean'; break;
        case 'fragment2': case 'fragment3': case 'fragment4': ok = vector(value, Number(type.at(-1))); break;
        case 'vec3': ok = vector(value, 3); break;
        case 'rgba': case 'color': ok = vector(value, 4); break;
        case 'quat': ok = vector(value, 4) && Math.hypot(...value)>1e-10; break;
        case 'phases': case 'volume_lamps': checkTable(type,value,path,check); return value;
        case 'samples': ok = Array.isArray(value) && value.length>0 && value.length<=65536 && value.every(finite); break;
        case 'matrix': ok = vector(value,16); break;
        case 'integer': case 'number': case 'scalar': case 'fragment': case 'compute':
            ok = finite(value) && (type !== 'integer' || Number.isInteger(value))
                && (min == null || value >= min) && (max == null || value <= max);
            break;
        case 'curve': case 'gradient':
            ok = Array.isArray(value) && value.length>0 && value.length<=256 && value.every((k,i) =>
                record(k) && finite(k.time) && k.time >= 0 && k.time <= 1 && (!i || k.time>value[i-1].time)
                && (type==='curve' ? finite(k.value) && ['linear','constant','cubic'].includes(k.interpolation ?? 'linear')
                    && finite(k.arrive ?? 0) && finite(k.leave ?? 0) && Object.keys(k).every(key=>['time','value','arrive','leave','interpolation'].includes(key))
                    : vector(k.color,4) && Object.keys(k).every(key=>['time','color'].includes(key))));
            break;
        default: ok = false;
    }
    check(ok,'TYPE',path,'Expected '+type+(options?' '+options.join(' | '):'')+
        (min!=null?' >= '+min:'')+(max!=null?' <= '+max:''));
    return value;
}

export function sample(keys,f,get=k=>k.value) {
    if(f<=keys[0].time)return get(keys[0]);
    const i=keys.findIndex(k=>k.time>=f);
    if(i<0)return get(keys.at(-1));
    const a=keys[i-1], b=keys[i], width=b.time-a.time, s=(f-a.time)/width;
    if(s===1)return get(b);
    if(a.interpolation==='constant')return get(a);
    if(a.interpolation==='cubic') {
        return (2*s*s*s-3*s*s+1)*get(a)+(s*s*s-2*s*s+s)*width*(a.leave??0)
            +(-2*s*s*s+3*s*s)*get(b)+(s*s*s-s*s)*width*(b.arrive??0);
    }
    return get(a)+(get(b)-get(a))*s;
}

function degree(x) {
    if (x.add) return Math.max(...x.add.map(degree));
    if (x.multiply) return x.multiply.reduce((d,t)=>d+degree(t),0);
    return x.keys?.length>1 ? 3 : 0;
}

// Match ScalarFunction's flattened arity and bounded polynomial degree.
export function expression(op, a, b, path) {
    if (typeof a==='number' && typeof b==='number') {
        return literal(op==='add' ? a+b : a*b,{type:'number'},path);
    }
    const terms=[...(a[op] ?? [a]), ...(b[op] ?? [b])];
    check(terms.length<=(op==='add'?32:5),'ARITY',path,'ScalarFunction term limit');
    const value={[op]:terms};
    check(JSON.stringify(value).length<=16384 && degree(value)<=15,'CURVE_BUDGET',path,'ScalarFunction complexity limit');
    return value;
}

function unit(v,path) {
    const len=Math.hypot(...v);
    check(len>1e-10,'ROTATION',path,'Expected a nonzero axis or quaternion');
    return v.map(x=>x/len);
}

function rng(seed) {
    return ()=>((seed=(Math.imul(seed,1664525)+1013904223)>>>0)/2147483648-1);
}

function pathPoints(p,path) {
    check(p.vertices.length>=6&&p.vertices.length%3===0,'PATH',path+'.in.vertices','Expected two or more xyz triples');
    const points=[], distances=[];
    let length=0;
    for(let i=0;i<p.vertices.length+(p.closed?3:0);i+=3) {
        const first=i%p.vertices.length, v=p.vertices.slice(first,first+3);
        if(points.length) {
            const d=Math.hypot(...v.map((x,j)=>x-points.at(-1)[j]));
            if(d===0)continue;
            length+=d;
        }
        points.push(v);
        distances.push(length);
    }
    check(length>0,'PATH',path+'.in.vertices','All vertices coincide');
    let hi=1;
    return Array.from({length:p.count},(_,i)=>{
        const d=length*(i/Math.max(1,p.closed?p.count:p.count-1));
        while(hi<points.length-1&&distances[hi]<d)hi++;
        const f=(d-distances[hi-1])/(distances[hi]-distances[hi-1]);
        return points[hi-1].map((v,j)=>v+(points[hi][j]-v)*f);
    });
}

// Include every Hermite extremum. The sign at the ends of a sampling interval
// alone cannot detect a short excursion across a threshold and back.
function stationaryTimes(a,b,times) {
    if(a.interpolation!=='cubic')return;
    const width=b.time-a.time,delta=b.value-a.value;
    const left=width*(a.leave??0),right=width*(b.arrive??0);
    // Derivative with respect to normalized segment position.
    const A=3*(left+right-2*delta),B=2*(3*delta-2*left-right),C=left;
    const add=u=>{if(u>0&&u<1)times.add(a.time+width*u);};
    if(!A) {
        if(B)add(-C/B);
        return;
    }
    const disc=B*B-4*A*C;
    if(disc<=0)return;
    const q=-.5*(B+(B<0?-1:1)*Math.sqrt(disc));
    add(q/A);
    add(C/q);
}

// Bake crossings into ordinary burst markers. Include original key times for
// short plateaus, then bisect each monotone span, including constant steps.
function curveEvents(p,path) {
    const times=new Set(p.keys.map(k=>k.time));
    for(let i=1;i<p.keys.length;i++)stationaryTimes(p.keys[i-1],p.keys[i],times);
    for(let i=0;i<=p.samples;i++)times.add(i/p.samples);
    const events=[];
    let last=0, above=sample(p.keys,0)>=p.level;
    for(const time of [...times].sort((a,b)=>a-b)) {
        const next=sample(p.keys,time)>=p.level;
        if(above!==next&&(p.edge==='both'||p.edge===(next?'rising':'falling'))) {
            let a=last,b=time;
            for(let i=0;i<32;i++) {
                const mid=(a+b)*.5;
                if((sample(p.keys,mid)>=p.level)===above)a=mid;else b=mid;
            }
            check(events.length<256,'EVENT_BUDGET',path,'Track exceeds 256 markers');
            events.push({time:b*p.seconds,count:p.count,probability:1});
        }
        last=time;
        above=next;
    }
    return events;
}

export function math(op, p, path) {
    switch (op) {
        case 'number': return p.value;
        case 'vector': return [p.x,p.y,p.z];
        case 'rgba': return [p.r,p.g,p.b,p.a];
        case 'range':
            check(p.min<=p.max,'RANGE',path,'min exceeds max');
            return {min:p.min,max:p.max};
        case 'age': return {keys:[{time:0,value:0},{time:1,value:1}]};
        case 'curve': return {keys:p.keys};
        case 'gradient': return {stops:p.stops};
        case 'curve_keys': return p.keys;
        case 'gradient_stops': return p.stops;
        case 'blend_curves': return literal(Array.from({length:p.samples+1},(_,i)=>{
            const time=i/p.samples;
            return {time,value:(1-p.factor)*sample(p.a,time)+p.factor*sample(p.b,time)};
        }),{type:'curve'},path);
        case 'blend_gradients': {
            const times=[...new Set([...p.a,...p.b].map(k=>k.time))].sort((a,b)=>a-b);
            check(times.length<=256,'CURVE_BUDGET',path,'Merged gradient exceeds 256 stops');
            return literal(times.map(time=>({time,color:[0,1,2,3].map(i=>
                (1-p.factor)*sample(p.a,time,k=>k.color[i])+p.factor*sample(p.b,time,k=>k.color[i]))
            })),{type:'gradient'},path);
        }
        case 'sample_curve': return sample(p.keys,p.time);
        case 'sample_gradient': return [0,1,2,3].map(j=>sample(p.stops,p.time,k=>k.color[j]));
        case 'remap_curve': {
            const keys=Array.from({length:p.samples+1},(_,i)=>{
                const time=i/p.samples, u=Math.min(1,Math.max(0,sample(p.clock,time)));
                return {time,value:sample(p.keys,u)};
            });
            return {keys:literal(keys,{type:'curve'},path)};
        }
        case 'oscillator': {
            check(p.samples>=p.cycles*4,'SAMPLING',path+'.in.samples','Need at least four samples per cycle');
            const keys=Array.from({length:p.samples+1},(_,i)=>{
                const time=i/p.samples,x=(p.phase+p.cycles*time)%1;
                const wave=p.wave==='sine'?Math.sin(2*Math.PI*x):p.wave==='triangle'?1-4*Math.abs(x-.5):x<.5?1:-1;
                return {time,value:p.bias+p.amplitude*wave,...(p.wave==='pulse'?{interpolation:'constant'}:{})};
            });
            return {keys:literal(keys,{type:'curve'},path)};
        }
        case 'event_keys': {
            const keys=p.keys, events=[];
            check(keys.length%3===0 && keys.length<=3*256,'EVENT_BUDGET',path+'.in.keys',
                'Expected up to 256 time, count, probability triples');
            for(let i=0;i<keys.length;i+=3) {
                const at=k=>path+'.in.keys['+(i+k)+']';
                events.push({
                    time:literal(keys[i],{type:'number',min:0},at(0)),
                    count:literal(keys[i+1],{type:'integer',min:1,max:65536},at(1)),
                    probability:literal(keys[i+2],{type:'number',min:0,max:1},at(2))
                });
            }
            return events.sort((a,b)=>a.time-b.time);
        }
        case 'timer': {
            const events=[];
            for(let i=0;i<p.repeat;i++) {
                const count=Math.round(p.count*sample(p.envelope,i/Math.max(p.repeat-1,1)));
                literal(count,{type:'integer',min:0,max:65536},path+'.in.envelope');
                if(count)events.push({time:literal(p.start+i*p.interval,{type:'number'},path),count,probability:p.probability});
            }
            return events;
        }
        case 'combine_events':
            check(p.a.length+p.b.length<=256,'EVENT_BUDGET',path,'Track exceeds 256 markers');
            return [...p.a,...p.b].sort((a,b)=>a.time-b.time);
        case 'remap_events': return p.events.map(event=>({...event,
            time:literal(event.time/p.speed+p.offset,{type:'number',min:0},path+'.in.offset'),
            probability:event.probability*p.chance}));
        case 'curve_events': return curveEvents(p,path);
        case 'event_window':
            check(p.end>p.start,'TIME',path+'.in.end','End must be later than start');
            return p.events.filter(event=>event.time>=p.start&&event.time<p.end)
                .filter((_,index)=>index%p.stride===0).map(event=>({...event,time:event.time-(p.rebase?p.start:0)}));
        case 'jitter_events': {
            const random=rng(p.seed);
            return p.events.map(event=>({...event,
                time:literal(Math.max(0,event.time+random()*p.seconds),{type:'number'},path+'.in.seconds'),
                count:literal(Math.max(1,Math.round(event.count*(1+random()*p.amount))),{type:'integer',max:65536},path+'.in.amount')
            })).sort((a,b)=>a.time-b.time);
        }
        case 'path_points': return pathPoints(p,path);
        case 'scatter_points': {
            check(p.radius.every(x=>x>=0),'RANGE',path+'.in.radius','Expected nonnegative radii');
            const random=rng(p.seed);
            return p.points.map(point=>literal(point.map((v,k)=>v+p.radius[k]*random()),{type:'vec3'},path));
        }
        case 'distribute': return Array.from({length:p.count},(_,i)=>{
            const f=i/Math.max(1,p.count-1);
            const y=p.kind==='ring'?0:p.kind==='sphere'?1-2*(i+.5)/p.count:2*f-1;
            const turns=p.kind==='ring'?i/p.count:p.kind==='sphere'?i*(3-Math.sqrt(5))/2:p.turns*f;
            const a=2*Math.PI*(turns+p.phase);
            const radius=sample(p.radius,f)*(p.kind==='sphere'?Math.sqrt(1-y*y):1);
            const point=p.kind==='line'?[y,y,y]:[Math.cos(a)*radius,y,Math.sin(a)*radius];
            return literal(point.map((v,k)=>v*p.extent[k]+p.position[k]),{type:'vec3'},path);
        });
        case 'transform_points': return p.points.map(point=>
            literal(math('transform',{point,matrix:p.matrix},path),{type:'vec3'},path));
        case 'add': case 'multiply': return expression(op,p.a,p.b,path);
        case 'scale': return p.vector.map(v=>v*p.factor);
        case 'dot': return p.a.reduce((sum,v,i)=>sum+v*p.b[i],0);
        case 'cross': return cross(p.a,p.b);
        case 'axis_angle': {
            const half=p.degrees*Math.PI/360;
            return [...unit(p.axis,path).map(v=>v*Math.sin(half)),Math.cos(half)];
        }
        case 'compose_rotation': {
            const a=unit(p.then,path),b=unit(p.first,path);
            const xyz=cross(a,b).map((v,i)=>v+a[i]*b[3]+b[i]*a[3]);
            return unit([...xyz,a[3]*b[3]-a[0]*b[0]-a[1]*b[1]-a[2]*b[2]],path);
        }
        case 'slerp': {
            const a=unit(p.a,path),b=unit(p.b,path);
            const dot=a.reduce((s,x,i)=>s+x*b[i],0), sign=dot<0?-1:1;
            const angle=Math.acos(Math.min(1,Math.abs(dot)));
            const weight=f=>angle<1e-5?f:Math.sin(angle*f)/Math.sin(angle);
            return unit(a.map((x,i)=>weight(1-p.factor)*x+sign*weight(p.factor)*b[i]),path);
        }
        case 'trs': {
            const columns=p.scale.flatMap((s,j)=>{
                const vector=[0,0,0];
                vector[j]=s;
                return [...math('rotate',{vector,quaternion:p.rotation},path),0];
            });
            return [...columns,...p.translation,1];
        }
        case 'rotate': {
            const len=Math.hypot(...p.quaternion);
            const q=p.quaternion.map(v=>v/len);
            const u=cross(q,p.vector), v=cross(q,u);
            return p.vector.map((x,i)=>x+2*(q[3]*u[i]+v[i]));
        }
        case 'transform': {
            const out=[0,1,2,3].map(i=>[...p.point,1].reduce((sum,x,j)=>sum+x*p.matrix[i+4*j],0));
            check(Math.abs(out[3])>1e-10,'TRANSFORM',path,'Point at infinity');
            return out.slice(0,3).map(v=>v/out[3]);
        }
        default: throw new GraphError('OP',path,'Unknown operator');
    }
}
function cross(a,b) { return [0,1,2].map(i=>a[(i+1)%3]*b[(i+2)%3]-a[(i+2)%3]*b[(i+1)%3]); }
