// Analytic authoring preview. Birth identities never depend on the visible row index.
// This deliberately avoids advancing world physics or reading back GPU state.
import {math} from './values.mjs';
import {fieldSampler} from './fields.mjs';
import {sample} from './keys.mjs';
import {atlasCell} from './tracks.mjs';
import {planeTrace} from './plane.mjs';
import {eventChain} from './event-chain.mjs';
import {collisionScene} from './scene.mjs';

function value(x,f,r) {
    if(typeof x==='number') return x;
    if(x.add) return x.add.reduce((a,b)=>a+value(b,f,r),0);
    if(x.multiply) return x.multiply.reduce((a,b)=>a*value(b,f,r),1);
    if(x.keys) return sample(x.keys,f);
    return x.min+(x.max-x.min)*r;
}

function seedFor(text) {
    let hash=2166136261;
    for(const ch of text)hash=Math.imul(hash^ch.charCodeAt(0),16777619);
    return hash>>>0;
}

// Integrate a variable rate at 60 Hz once per compiled emitter, then invert
// the cumulative table. Computing count from the current rate made particles
// disappear as the emission curve fell, even before the end of their lives.
function schedule(e) {
    const limit=e.loop?10:Math.min(10,e.duration);
    const rate=f=>Math.min(1e6,Math.max(0,value(e.rate,f,.5)));
    if(typeof e.rate==='number') {
        const r=rate(0);
        return {count:t=>Math.floor(Math.min(limit,t)*r+1e-9),born:i=>i/r};
    }
    const sums=[0];
    for(let i=0;i<Math.ceil(limit*60);i++) {
        const a=i/60,b=Math.min((i+1)/60,limit);
        const f=((a+b)*.5%e.duration)/e.duration;
        sums.push(sums[i]+(b-a)*rate(f));
    }
    return {
        count(t) {
            if(t>=limit)return Math.floor(sums.at(-1)+1e-9);
            const i=Math.floor(t*60);
            const f=(t-i/60)/(Math.min(limit,(i+1)/60)-i/60);
            return Math.floor(sums[i]+f*(sums[i+1]-sums[i])+1e-9);
        },
        born(i) {
            let lo=0,hi=sums.length-1;
            while(hi-lo>1) {
                const mid=(hi+lo)>>>1;
                if(sums[mid]+1e-9>=i)hi=mid;
                else lo=mid;
            }
            return lo/60+(Math.min(limit,hi/60)-lo/60)*Math.min(1,(i-sums[lo])/(sums[hi]-sums[lo]));
        }
    };
}

// The host path belongs to the authoring session. It is sampled in seconds and
// blocks and never appears in the exported effect.
export function hostDirection({rotation,scale},vector) {
    return math('rotate',{quaternion:rotation,vector:vector.map((x,i)=>x*scale[i])},'host');
}

export function hostPath(keys=[]) {
    if(!Array.isArray(keys)||keys.length>601||keys.some((k,i)=>!Array.isArray(k)||![4,8,11].includes(k.length)||
        Array.from(k).some(x=>!Number.isFinite(x)||Math.abs(x)>1e4)||k[0]<0||k[0]>10||i>0&&k[0]<=keys[i-1][0]))
        throw new RangeError('Expected ≤601 increasing [seconds, x, y, z, optional quaternion XYZW, optional scale XYZ] keys over 0–10 seconds');
    const path=(keys.length?keys:[[0,0,0,0]]).map(k=>{
        const rotation=k.length>=8?k.slice(4,8):[0,0,0,1],m=Math.hypot(...rotation);
        if(m<=1e-8)throw new RangeError('Host rotation requires a nonzero quaternion');
        return {time:k[0],position:k.slice(1,4),rotation:rotation.map(x=>x/m),scale:k.length===11?k.slice(8):[1,1,1]};
    });
    function sample(t,full) {
        let lo=0,hi=path.length-1;
        while(hi-lo>1) {
            const m=(lo+hi)>>>1;
            if(path[m].time<=t)lo=m;else hi=m;
        }
        const a=path[lo],b=path[hi],u=lo===hi?0:Math.max(0,Math.min(1,(t-a.time)/(b.time-a.time)));
        const mix=(x,y)=>x.map((s,k)=>s+u*(y[k]-s));
        const position=mix(a.position,b.position);
        return full?{position,rotation:math('slerp',{a:a.rotation,b:b.rotation,factor:u},'host'),scale:mix(a.scale,b.scale)}:position;
    }
    const host=t=>sample(t,false);
    host.pose=t=>sample(t,true);
    host.oriented=keys.some(k=>k.length>4);
    return host;
}

// Store intervals, not individual births. A small spacing or a fast path can
// generate many more births than the 512 slots displayed by the inspector.
function distanceSchedule(e,host) {
    const spans=[], spacing=e.distance_spacing;
    if(!(spacing>0))return spans;
    let a=host(e.delay), carry=0, offset=0;
    const end=Math.min(10-e.delay,e.loop?10:e.duration);
    for(let i=1;i<=Math.ceil(end*60);i++) {
        const t=Math.min(end,i/60),b=host(e.delay+t),d=Math.hypot(...b.map((x,j)=>x-a[j]));
        if(d>(e.movement_threshold??Infinity))carry=0;
        else if(d>0) {
            const count=Math.floor((d+carry)/spacing+1e-9);
            const interval=spacing*(t-offset)/d;
            if(count)spans.push({first:offset+(1-carry/spacing)*interval,interval,count,i});
            carry=Math.max(0,d+carry-count*spacing);
        }
        a=b;
        offset=t;
    }
    return spans;
}

function candidates(e,clock,age,max,budget) {
    const births=[];
    for(let n=clock.count(age);n>0&&births.length<max;n--)
        births.push({offset:clock.born(n),ordinal:'R'+n});
    let movable=max;
    for(let i=clock.spans.length-1;i>=0&&movable;i--) {
        const span=clock.spans[i];
        if(age+1e-9<span.first)continue;
        const last=Math.min(span.count-1,Math.floor((age-span.first+1e-9)/span.interval));
        for(let j=last;j>=0&&movable;j--,movable--)
            births.push({offset:span.first+j*span.interval,ordinal:'D'+span.i+'.'+j});
    }
    const bursts=e.bursts??[];
    if(!bursts.length&&!clock.spans.length)return births;
    // Bound rejected probability trials too, even for a one-millisecond loop.
    let examined=0,remaining=max;
    const last=bursts.length?(e.loop?Math.floor(age/e.duration):0):-1;
    outer:for(let loop=last;loop>=0;loop--) {
        for(const {time,count,probability,index} of bursts) {
            if(!remaining)break outer;
            if(++examined>1024) {
                if(budget)budget.truncated=true;
                break outer;
            }
            const offset=loop*e.duration+time;
            const key='B'+index+'.'+loop;
            if(offset>age+1e-9||seedFor(e.name+':'+key)/4294967296>=(probability??1))continue;
            for(let i=0;i<count&&remaining;i++,remaining--)births.push({offset,ordinal:key+'.'+i});
        }
    }
    return births.sort((a,b)=>b.offset-a.offset).slice(0,max);
}

function motionForce(e,field,born,life,acceleration,r) {
    return (age,p,v,dt)=>{
        const f=Math.min(1,(age+.5*dt)/life), force=field?.(p,born+age,e.noise);
        const drag=Math.max(0,value(e.drag??0,f,r));
        const loss=drag>1e-5?-Math.expm1(-dt*drag)/dt:drag;
        const gain=drag>1e-5?loss/drag:1;
        return acceleration.map((a,k)=>
            (a+(force?.[k]??0)+value(e.force_over_life?.[k]??0,f,r))*gain-v[k]*loss);
    };
}

function trajectory(born,life,origin,velocity,force) {
    // Cache a uniform prefix for reverse scrubbing. Use interpolation for display,
    // never integrate a fraction back into the canonical sequence.
    const steps=Math.ceil(60*Math.min(10-born,life));
    const frames=new Float32Array((steps+1)*6);
    frames.set(origin);frames.set(velocity,3);
    let last=0;
    return age=>{
        const sample=Math.min(steps,age*60),end=Math.ceil(sample);
        while(last<end) {
            const at=last*6, dt=1/60;
            const a=force(last*dt,frames.subarray(at,at+3),frames.subarray(at+3,at+6),dt);
            for(let k=0;k<3;k++) {
                const v=frames[at+3+k];
                const next=v+a[k]*dt;
                frames[at+6+k]=frames[at+k]+(v+next)*.5*dt;
                frames[at+9+k]=next;
            }
            last++;
        }
        const i=Math.floor(sample),u=sample-i;
        const get=k=>frames[i*6+k]*(1-u)+u*frames[end*6+k];
        return {position:[get(0),get(1),get(2)],velocity:[get(3),get(4),get(5)]};
    };
}

// Match the analytic emitter's nine domains and outgoing directions, with a
// deterministic preview generator independent from device allocation order.
function shapeSample(shape,dir,random) {
    if(!shape||shape.type==='point')return {origin:[0,0,0],dir};
    const [x,y,z]=shape.size, rnd=()=>2*random()-1;
    if(shape.type==='edge')return {origin:[rnd()*x,0,0],dir};
    if(shape.type==='box'||shape.type==='box_edge') {
        const edge=shape.type==='box_edge',axis=Math.floor(random()*3);
        const origin=shape.size.map((s,i)=>{
            const fixed=edge?i!==axis:shape.surface&&i===axis;
            return s*(fixed?(random()<.5?-1:1):rnd());
        });
        return {origin,dir};
    }
    const a=random()*Math.PI*2, c=Math.cos(a),s=Math.sin(a);
    if(shape.type==='sphere'||shape.type==='hemisphere') {
        const h=shape.type==='hemisphere'?Math.abs(rnd()):rnd();
        const radial=Math.sqrt(Math.max(0,1-h*h)),r=shape.surface?1:Math.cbrt(random());
        dir=[c*radial,h,s*radial];
        return {origin:dir.map((v,k)=>v*r*shape.size[k]),dir};
    }
    const r=shape.surface?1:Math.sqrt(random());
    if(shape.type==='cone') {
        const h=random()*y,angle=shape.angle??0,width=r*(x+h*Math.tan(angle));
        return {origin:[c*width,h,s*width],dir:[c*Math.sin(angle),Math.cos(angle),s*Math.sin(angle)]};
    }
    return {origin:[c*x*r,shape.type==='cylinder'?rnd()*y:0,s*z*r],dir:[c,0,s]};
}

function particle(e,{offset,ordinal,event},field,host,contacts) {
    const id=e.name+':'+ordinal;
    let seed=seedFor(id);
    const random=()=>((seed=(Math.imul(seed,1664525)+1013904223)>>>0)/4294967296);
    const phase=e.loop?(offset%e.duration)/e.duration:Math.min(1,offset/e.duration);
    const life=Math.max(.0001,value(e.lifetime??1,phase,random())),speed=value(e.start_speed??0,phase,random());
    const shape=shapeSample(e.shape,e.start_direction??[0,1,0],random);
    const acceleration=e.acceleration??[0,0,0];
    const born=e.delay+offset;
    const pose=!e.local_space&&host.oriented?host.pose(born):null;
    const launch=v=>pose?hostDirection(pose,v):v;
    const origin=launch(shape.origin);
    const base=event?.position??(e.local_space?[0,0,0]:pose?.position??host(born));
    for(let j=0;j<3;j++)origin[j]+=base[j];
    const velocity=launch(shape.dir.map((x,k)=>{
        const lo=e.velocity_min?.[k]??0,hi=e.velocity_max?.[k]??lo;
        return x*speed+lo+(hi===lo?0:random()*(hi-lo));
    }));
    // Event velocities have already been transformed by the parent.
    if(event)for(let j=0;j<3;j++)velocity[j]+=event.inherit[j];
    const width=value(e.width??.1,phase,random()),height=value(e.height??width,phase,random());
    const angle=value(e.rotation??0,phase,random()),sizeSeed=random();
    const angles=[angle];
    const rotation=age=>{
        const spin=e.angular_velocity??0;
        if(typeof spin==='number')return angle+spin*age;
        const k=Math.min(600,age*60),i=Math.floor(k);
        while(angles.length<=Math.ceil(k)) {
            const f=Math.min(1,(angles.length-.5)/(60*life));
            angles.push(angles.at(-1)+value(spin,f,sizeSeed)/60);
        }
        return angles[i]+(angles[Math.ceil(k)]-angles[i])*(k-i);
    };
    let cached;
    const variable=!!(field||e.drag||e.force_over_life?.some(Boolean));
    const force=variable?motionForce(e,field,born,life,acceleration,random()):()=>acceleration;
    function integrate(age) {
        if(variable) {
            cached??=trajectory(born,life,origin,velocity,force);
            return cached(age);
        }
        return {position:origin.map((x,j)=>x+age*velocity[j]+.5*age*age*acceleration[j]),
            velocity:velocity.map((v,j)=>v+age*acceleration[j])};
    }
    function motion(age) {
        const trace=contacts?.get(id);
        if(trace)return trace.at(age);
        const state=integrate(age);
        if(e.local_space) {
            const pose=host.oriented?host.pose(born+age):null;
            const pivot=pose?.position??host(born+age);
            if(pose) {
                state.position=hostDirection(pose,state.position);
                state.velocity=hostDirection(pose,state.velocity);
            }
            state.position=state.position.map((v,j)=>v+pivot[j]);
        }
        return state;
    }
    function position(age) {
        return motion(age).position;
    }
    const impacts=contacts?.get(id)?.hits??[];
    return {
        id,born,life,emitter:e.name,ordinal,death:born+life,motion,...(event?{event}:{}),
        trace(floor,budget,scene) {
            return planeTrace(origin,velocity,Math.max(0,Math.min(life,10-born)),floor,e.gpu_physics,force,variable,budget,scene,born);
        },
        impacts,
        at(time) {
            const age=time-born;
            if(age< -1e-9||age>=life||!(life>0))return null;
            const fraction=Math.max(0,age/life);
            const color=[0,1,2,3].map(j=>[e.start_color,e.color].reduce((p,k,i)=>
                p*(k?.stops?sample(k.stops,i?fraction:phase,s=>s.color[j]):k?.[j]??1),1));
            const atlas=e.atlas_columns?atlasCell(e,value(e.atlas_frame,fraction,sizeSeed)):null;
            const size=value(e.size_over_life??1,fraction,sizeSeed);
            return {age:Math.max(0,age),fraction,...motion(Math.max(0,age)),color,...(atlas?{atlas}:{}),
                width:width*size,height:height*size,rotation:rotation(Math.max(0,age)),
                ...(e.custom_data?{custom:e.custom_data.map(v=>value(v,fraction,sizeSeed))}:{})};
        },
        path() {
            const span=Math.max(0,Math.min(life,10-born));
            const times=Array.from({length:33},(_,i)=>span*i/32);
            for(const hit of impacts)times.push(hit.age);
            return times.sort((a,b)=>a-b).map(position);
        }
    };
}

// Proxy geometry is supplied by the author. The game samples live geometry and
// allocates free slots. Bound work for all emitters, including event fan-out.
function eventIndex(sources,host,floor,scene) {
    const contacts=new Map(), cues=[];
    const budget={steps:131072,queries:2000000,truncated:false};
    let remaining=4096, edges=16384;
    const routes=new Map();
    for(const target of sources) {
        const route=target.e.gpu_physics?.on_event;
        // External ports require an actual host. Never let a local emitter
        // with the same name stand in for a missing upstream system.
        if(!route||route.external)continue;
        const list=routes.get(route.source)??[];
        list.push({target,route});
        routes.set(route.source,list);
    }
    const {levels}=eventChain(sources.map(s=>s.e));
    const byEmitter=new Map(sources.map(s=>[s.e,s]));
    for(const [depth,level] of levels.entries())for(const e of level??[]) {
        if(e.gpu_physics?.on_event?.external)continue;
        const {clock,field,events}=byEmitter.get(e);
        const children=routes.get(e.name)??[];
        const plane=floor!==null&&!e.local_space&&e.gpu_physics?.world_radius>0;
        const solid=scene?.enabled(e);
        // Resolve each parent's per-step admission before generating descendants.
        // Rejected events never trigger downstream particles or consume their slots.
        if(depth>0) {
            const route=e.gpu_physics.on_event;
            let last=-1,used=0,n=0;
            events.sort((a,b)=>a.offset-b.offset);
            for(const birth of events) {
                const time=e.delay+birth.offset,bucket=Math.floor(time*60+1e-9);
                if(last!==bucket) {last=bucket;used=0;}
                if(++used>Math.min(route.limit,e.max_particles,256))continue;
                events[n++]=birth;
                const {parent,impact,collider,normal}=birth.event;
                cues.push({time,emitter:e.name,parent,type:route.type,depth,id:e.name+':'+birth.ordinal,
                    ...(impact?{impact,collider,normal}:{})});
            }
            events.length=n;
        }
        if(!children.length&&!plane&&!solid||e.delay>10)continue;
        const births=depth?events:candidates(e,clock,10-e.delay,remaining+1,budget).reverse();
        for(const birth of births) {
            if(!remaining||budget.steps<=0||edges<=0||budget.queries<=0) {budget.truncated=true;break;}
            remaining--;
            const parent=particle(e,birth,field,host,contacts);
            if(!(parent.life>0))continue;
            const trace=plane||solid?parent.trace(plane?floor:null,budget,solid?scene:null):null;
            if(trace)contacts.set(parent.id,{...trace,born:parent.born});
            for(const {target,route} of children)for(const hit of route.type==='collision'?trace?.hits??[]:[null]) {
                if(--edges<0) {budget.truncated=true;break;}
                const age=route.type==='spawn'?0:route.type==='death'?parent.life:hit?.age;
                if(age===undefined)continue;
                const time=parent.born+age, offset=time-target.e.delay;
                if(time>10||offset<0||!target.e.loop&&offset>=target.e.duration)continue;
                if(!trace&&age>0&&(field||e.drag||e.force_over_life?.some(Boolean))&&route.type==='death')
                    budget.steps-=Math.ceil(age*60);
                const state=route.type==='collision'?hit:parent.motion(age);
                const speed=state.speed??Math.hypot(...state.velocity);
                if(speed<route.min_speed||route.type==='collision'&&speed<=0)continue;
                const event={parent:parent.id,type:route.type,depth:depth+1,position:state.position,speed,
                    ...(hit?{impact:hit.impact,collider:hit.collider,normal:hit.normal}:{}),
                    inherit:state.velocity.map(x=>x*route.inherit_velocity)};
                target.events.push({offset,ordinal:'E'+parent.ordinal+(hit?'.'+hit.impact:''),event});
            }
        }
    }
    cues.sort((a,b)=>a.time-b.time);
    return {contacts,cues,truncated:budget.truncated||budget.steps<0||budget.queries<0};
}

function latestEvents(events,age,count) {
    let lo=0,hi=events.length;
    while(lo<hi) {
        const m=(lo+hi)>>>1;
        if(events[m].offset<=age+1e-9)lo=m+1;else hi=m;
    }
    return events.slice(Math.max(0,lo-count),lo).reverse();
}

/** Supply the effect returned by compile(). Each sample retains its own immutable birth values. */
export function createParticlePreview(effect,assets=[],{path=[],floor=-1,scene:input}={}) {
    const host=hostPath(path);
    const scene=input==null?null:collisionScene(input);
    if(floor!==null&&!Number.isFinite(floor))throw new RangeError('Expected a finite preview floor or null');
    const grids=new Map(assets.map(a=>[a.path,fieldSampler(a.bytes)]));
    let previous=new Map();
    const sources=effect.emitters.map(source=>{
        const e={...source,bursts:source.bursts?.map((burst,index)=>({...burst,index})).sort((a,b)=>b.time-a.time)};
        let field;
        if(e.noise?.mode==='vector_field') {
            const [ns,key]=e.noise.field.split(':');
            field=grids.get('assets/'+ns+'/lumenfx/vector_fields/'+key+'.lfvf');
            if(!field)throw new RangeError('Preview needs the compiled assets for '+e.noise.field);
        }
        const clock=schedule(e);
        clock.spans=path.length?distanceSchedule(e,host):[];
        return {e,field,clock,events:[]};
    });
    const {contacts,cues,truncated}=eventIndex(sources,host,floor,scene);
    function frame(seconds) {
        if(!(Number.isFinite(seconds)&&seconds>=0&&seconds<=10))throw new RangeError('Preview time must be 0–10 seconds');
        const result=[];
        let remaining=512;
        const current=new Map();
        for(const {e,field,clock,events} of sources) {
            const age=seconds-e.delay;
            if(age<0)continue;
            const count=Math.min(remaining,e.max_particles);
            const births=e.gpu_physics?.on_event?latestEvents(events,age,count):candidates(e,clock,age,count);
            for(const birth of births) {
                const track=previous.get(e.name+':'+birth.ordinal)??particle(e,birth,field,host,contacts);
                const state=track.at(seconds);
                if((field||e.drag||e.force_over_life?.some(Boolean))&&state)current.set(track.id,track);
                if(state)result.push({track,state});
                remaining--;
            }
            if(!remaining)break;
        }
        previous=current;
        return result;
    }
    function contactCache() {
        const rows=[];
        let total=0;
        for(const [id,{born,hits}] of contacts) {
            total+=hits.length;
            for(const hit of hits) {
                if(rows.length===1024)break;
                rows.push({id,time:born+hit.age,...hit});
            }
        }
        rows.sort((a,b)=>a.time-b.time);
        return {contacts:structuredClone(rows),contactCount:total,contactsIncomplete:truncated||total>rows.length};
    }
    // Only the scene fields understood by graph outputs belong in preview
    // captures. Do not serialize materials, project paths or source graphs.
    const anchors=['light','volume','decal','splat'].flatMap(kind=>(effect[kind+'s']??[]).map(o=>({
        kind,position:o.position,color:o.color,...(kind==='light'?{radius:o.radius,intensity:o.intensity}:
            kind==='splat'?{scale:o.scale,rotation:o.rotation}:kind==='volume'?{size:o.size,density:o.density}:{size:o.size})
    })));
    const external=effect.emitters.filter(e=>e.gpu_physics?.on_event?.external).map(e=>e.name);
    return Object.assign(frame,{host,cues,truncated,scene,contactCache,anchors,external,
        options:{path:structuredClone(path),floor,...(scene?{scene:scene.data}:{})}});
}

// A portable inspection cache, independent of the JS closures retained for
// interactive scrubbing. Never serialize animation state into runtime assets.
export function previewCache(frame,times,{limit=128}={}) {
    if(!Array.isArray(times)||!times.length||times.length>601||
        times.some((t,i)=>!Number.isFinite(t)||t<0||t>10||i&&times[i-1]>=t))
        throw new RangeError('Expected 1–601 increasing sample times from 0 to 10 seconds');
    if(!Number.isInteger(limit)||limit<1||limit>512||times.length*limit>16384)
        throw new RangeError('Expected 1–512 rows per sample and at most 16384 rows total');
    const frames=times.map(time=>{
        const rows=frame(time);
        return {time,host:frame.host(time),...(frame.host.oriented?{pose:frame.host.pose(time)}:{}),sampled:rows.length,rows:rows.slice(0,limit).map(({track,state})=>({
            id:track.id,emitter:track.emitter,born:track.born,life:track.life,...state,
            ...(track.event?{event:structuredClone(track.event)}:{})
        }))};
    });
    return {format:'lumenfx.preview',version:1,source:'analytic',frames,options:structuredClone(frame.options),...frame.contactCache(),
        ...(frame.anchors?.length?{anchors:structuredClone(frame.anchors)}:{}),
        ...(frame.external?.length?{unboundEmitters:frame.external.slice()}:{}),
        events:structuredClone(frame.cues.slice(0,1024)),eventCount:frame.cues.length,
        eventsIncomplete:frame.truncated||frame.cues.length>1024};
}
