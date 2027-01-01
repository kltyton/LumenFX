// Portable analytic preview reader. Replay never invokes the emitter solver:
// only recorded labels, particles, host poses and collision geometry are used.
import {check,finite,record,resourceOk} from './values.mjs';
import {hostPath} from './particles.mjs';
import {splatAxes} from './gizmo.mjs';
import {collisionScene} from './scene.mjs';
import {compile} from './compiler.mjs';

export const maxPreviewBytes=32*1024*1024;
const valid=(ok,path,message)=>check(ok,'PREVIEW_CACHE',path,message);
const vec=(v,n=3)=>Array.isArray(v)&&v.length===n&&v.every(finite);
const count=(n,max)=>Number.isInteger(n)&&n>=0&&n<=max;
const label=x=>typeof x==='string'&&x.length>0&&x.length<=256&&!/[\x00-\x1f]/.test(x);
const distance=(a,b)=>Math.hypot(...a.map((x,i)=>x-b[i]));
const sameTime=(a,b)=>Math.abs(a-b)<=1e-9;
function angleBetween(a,b) {
    const l=Math.hypot(...a),r=Math.hypot(...b);
    const sign=a.reduce((s,v,i)=>s+v*b[i],0)<0?-1:1;
    return 4*Math.asin(Math.min(1,distance(a.map(v=>v/l),b.map(v=>sign*v/r))*.5));
}

// Lower bound with a deterministic tie break for non-uniform sampling.
function lowerBound(frames,t) {
    let lo=0,hi=frames.length;
    while(lo<hi) {
        const m=(lo+hi)>>>1;
        if(frames[m].time<t)lo=m+1;else hi=m;
    }
    return lo;
}
function validateMarker(m,path,hit) {
    valid(record(m)&&finite(m.time)&&m.time>=0&&m.time<=10+1e-8&&label(m.id),path,'Invalid marker');
    if(hit) {
        valid(count(m.impact,32)&&m.impact>0&&finite(m.speed)&&m.speed>=0&&finite(m.age)&&m.age>=0&&
            vec(m.position)&&vec(m.velocity)&&vec(m.normal)&&Math.abs(Math.hypot(...m.normal)-1)<1e-5&&
            label(m.collider),path,'Invalid contact');
    } else {
        valid(label(m.emitter)&&label(m.parent)&&['spawn','death','collision'].includes(m.type)&&
            (m.depth===undefined||count(m.depth,8)&&m.depth>0),path,'Invalid event');
        if(m.normal!==undefined)valid(vec(m.normal),path+'.normal','Invalid normal');
    }
}
function readAnchors(input=[]) {
    valid(Array.isArray(input)&&input.length<=2048,'anchors','Expected ≤2048 scene objects');
    for(const [i,a] of input.entries()) {
        valid(record(a)&&['splat','light','volume','decal'].includes(a.kind)&&vec(a.position)&&
            vec(a.color,['light','volume'].includes(a.kind)?3:4)&&
            (a.kind==='light'?finite(a.radius)&&a.radius>0&&finite(a.intensity):
                a.kind==='splat'?vec(a.scale)&&vec(a.rotation,4)&&Math.hypot(...a.rotation)>1e-10:
                vec(a.size)&&(a.kind!=='volume'||finite(a.density))),
            'anchors['+i+']','Invalid scene object');
    }
    return input;
}
function readOptions(options) {
    valid(record(options)&&(options.floor==null||finite(options.floor)),'options','Invalid scene options');
    try {
        const host=hostPath(options.path);
        const scene=options.scene==null?null:collisionScene(options.scene);
        return {host,scene};
    } catch(error) {valid(false,'options',error.message);}
}

export function openPreviewCache(input) {
    valid(record(input)&&input.format==='lumenfx.preview'&&input.version===1&&input.source==='analytic',
        'format','Expected lumenfx.preview v1 analytic cache');
    valid(input.id===undefined||resourceOk(input.id),'id','Invalid project resource ID');
    valid(Array.isArray(input.frames)&&input.frames.length>0&&input.frames.length<=601,
        'frames','Expected 1–601 frames');
    const {host,scene}=readOptions(input.options??{});
    const anchors=readAnchors(input.anchors);
    const unboundEmitters=input.unboundEmitters??[];
    valid(Array.isArray(unboundEmitters)&&unboundEmitters.length<=2048&&unboundEmitters.every(label),
        'unboundEmitters','Invalid unbound emitter names');
    const frames=input.frames,tracks=new Map(),emitters=new Map(),indexes=[];
    let total=0,omitted=0,peak=0;
    const min=[Infinity,Infinity,Infinity],max=min.map(x=>-x);
    function include(p) {
        for(let i=0;i<3;i++) {min[i]=Math.min(p[i],min[i]);max[i]=Math.max(p[i],max[i]);}
    }
    for(const a of anchors) {
        const basis=a.kind==='splat'?splatAxes(a):null;
        const extent=a.kind==='light'?[a.radius,a.radius,a.radius]:
            basis?[0,1,2].map(i=>Math.hypot(...basis.map(col=>col[i]))):a.size.map(x=>x/2);
        for(const sign of [-1,1])include(a.position.map((v,i)=>v+sign*extent[i]));
    }
    for(const [index,f] of frames.entries()) {
        const path='frames['+index+']';
        valid(record(f)&&finite(f.time)&&f.time>=0&&f.time<=10&&(!index||f.time>frames[index-1].time),
            path+'.time','Expected increasing times within 0–10 seconds');
        valid(vec(f.host),path+'.host','Expected XYZ');
        if(f.pose!==undefined)valid(record(f.pose)&&vec(f.pose.position)&&vec(f.pose.scale)&&vec(f.pose.rotation,4)&&
            distance(f.pose.position,f.host)<1e-6&&Math.abs(Math.hypot(...f.pose.rotation)-1)<1e-5,
            path+'.pose','Invalid host pose');
        valid(Array.isArray(f.rows)&&count(f.sampled,512)&&f.rows.length<=f.sampled,
            path+'.rows','Expected sampled count from rows.length through 512');
        total+=f.rows.length;
        valid(total<=16384,path+'.rows','Cache exceeds 16384 rows');
        omitted+=f.sampled-f.rows.length;
        peak=Math.max(peak,f.sampled);
        const ids=new Map();
        indexes.push(ids);
        include(f.host);
        for(const [j,r] of f.rows.entries()) {
            const at=path+'.rows['+j+']';
            valid(record(r)&&label(r.id)&&label(r.emitter)&&!ids.has(r.id),at,'Invalid or duplicate particle ID');
            valid([r.born,r.life,r.age,r.fraction,r.width,r.height,r.rotation].every(finite)&&r.life>0&&r.age>=0&&
                r.fraction>=0&&r.fraction<=1&&Math.abs(r.born+r.age-f.time)<=1e-6&&vec(r.position)&&vec(r.velocity)&&vec(r.color,4),
                at,'Invalid particle state or birth clock');
            if(r.custom!==undefined)valid(Array.isArray(r.custom)&&r.custom.length<=64&&r.custom.every(finite),at+'.custom','Invalid channels');
            if(r.atlas!==undefined)valid(record(r.atlas)&&[r.atlas.index,r.atlas.row,r.atlas.column].every(x=>count(x,0x7fffffff)),
                at+'.atlas','Invalid atlas cell');
            if(r.event!==undefined)valid(record(r.event)&&label(r.event.parent)&&['spawn','collision','death'].includes(r.event.type),
                at+'.event','Invalid parent event');
            const track=tracks.get(r.id)??{emitter:r.emitter,born:r.born,life:r.life,samples:[],hits:[]};
            valid(track.emitter===r.emitter&&sameTime(track.born,r.born)&&sameTime(track.life,r.life),at+'.id','Particle identity changed');
            if(!tracks.has(r.id)) {
                tracks.set(r.id,track);
                emitters.set(r.emitter,(emitters.get(r.emitter)??0)+1);
            }
            track.samples.push({index,time:f.time,row:r});
            ids.set(r.id,r);
            include(r.position);
        }
    }
    const start=frames[0].time,end=frames.at(-1).time;
    function markers(key,name) {
        const list=input[key]??[],reported=input[name+'Count']??list.length;
        valid(Array.isArray(list)&&list.length<=1024&&count(reported,0x7fffffff)&&reported>=list.length,
            key,'Invalid marker count');
        const seen=new Set();
        for(const [i,m] of list.entries()) {
            const path=key+'['+i+']';
            validateMarker(m,path,key==='contacts');
            const identifier=key==='contacts'?m.id+'#'+m.impact:m.id;
            valid(!seen.has(identifier)&&(!i||m.time>=list[i-1].time),path,'Duplicate or out-of-order marker');
            seen.add(identifier);
        }
        const range=list.filter(m=>m.time>=start&&m.time<=end);
        return {range,reported,incomplete:!!input[key+'Incomplete']||reported>list.length};
    }
    const contacts=markers('contacts','contact'),events=markers('events','event');
    for(const hit of contacts.range) {
        tracks.get(hit.id)?.hits.push(hit);
        include(hit.position);
    }
    for(const time of [start,end])for(const line of scene?.outlines(time)??[])for(const point of line.points)include(point);
    const summary={id:input.id,source:input.source,frames:frames.length,start,end,rows:total,omitted,peak,
        tracks:tracks.size,emitters:Object.fromEntries(emitters),anchors:anchors.length,unboundEmitters,
        contacts:contacts.range.length,events:events.range.length,
        contactsIncomplete:contacts.incomplete,eventsIncomplete:events.incomplete,
        bounds:{min,max},scene:{blocks:scene?.blocks??0,entities:scene?.entities??0,triangles:scene?.triangles??0}};
    function indexAt(t,mode='nearest') {
        valid(Number.isFinite(t)&&['nearest','previous','exact'].includes(mode),'time','Use a finite time and nearest, previous or exact');
        const i=lowerBound(frames,t);
        if(i<frames.length&&frames[i].time===t)return i;
        const nearest=i===0?0:i===frames.length||t-frames[i-1].time<=frames[i].time-t?i-1:i;
        if(mode==='exact')return sameTime(frames[nearest].time,t)?nearest:-1;
        return mode==='previous'?i-1:nearest;
    }
    // Missing rows split paths. Insert recorded contacts between neighboring
    // samples rather than drawing a straight line through a bouncing surface.
    function segments(id) {
        const track=tracks.get(id),out=[];
        if(!track)return out;
        let prev,hit=0;
        for(const sample of track.samples) {
            const contiguous=prev&&prev.index+1===sample.index;
            if(!contiguous)out.push([]);
            const segment=out.at(-1);
            while(hit<track.hits.length&&track.hits[hit].time<=sample.time) {
                const contact=track.hits[hit++];
                if(contiguous&&contact.time>prev.time&&contact.time<sample.time)
                    segment.push({time:contact.time,position:contact.position,contact});
            }
            segment.push({time:sample.time,position:sample.row.position,index:sample.index});
            prev=sample;
        }
        return out;
    }
    return {summary,frames,host,scene,anchors,tracks,contacts:contacts.range,events:events.range,indexAt,segments,
        floor:input.options?.floor??null,at:(time,mode)=>frames[indexAt(time,mode)]??null,
        lookup:(i,id)=>indexes[i]?.get(id)??null};
}

// Pair only coincident observed frames and identical emitter/ordinal IDs.
// No interpolation, retiming or nearest-neighbor particle assignment in metrics.
export function comparePreviews(a,b) {
    const metrics={};
    for(const key of ['position','velocity','color','size','rotation','birth','lifetime','host','hostScale','hostAngle','custom',
        'anchorPosition','anchorColor','anchorSize','anchorAngle','lightRadius','lightIntensity','volumeDensity',
        'contactTime','contactPosition','contactVelocity','contactNormal','eventTime'])metrics[key]={count:0,max:null,rms:null,sum:0};
    const measure=(key,error,time,id)=>{
        const metric=metrics[key];
        metric.count++;
        metric.sum+=error*error;
        if(metric.max===null||error>metric.max)Object.assign(metric,{max:error,worst:{time,id}});
    };
    // Scene outputs have no authored IDs in the runtime JSON. Pair only
    // by category and ordinal, separately from stable particle identities.
    const anchors={matched:0,onlyA:0,onlyB:0};
    for(const kind of ['splat','light','volume','decal']) {
        const [left,right]=[a,b].map(c=>c.anchors.filter(obj=>obj.kind===kind));
        const n=Math.min(left.length,right.length);
        anchors.matched+=n;anchors.onlyA+=left.length-n;anchors.onlyB+=right.length-n;
        for(let i=0;i<n;i++) {
            const x=left[i],y=right[i],id=kind+'#'+i;
            measure('anchorPosition',distance(x.position,y.position),null,id);
            measure('anchorColor',distance(x.color,y.color),null,id);
            if(kind==='light') {
                measure('lightRadius',Math.abs(x.radius-y.radius),null,id);
                measure('lightIntensity',Math.abs(x.intensity-y.intensity),null,id);
            } else {
                measure('anchorSize',kind==='splat'?distance(x.scale,y.scale):distance(x.size,y.size),null,id);
                if(kind==='splat')measure('anchorAngle',angleBetween(x.rotation,y.rotation),null,id);
                if(kind==='volume')measure('volumeDensity',Math.abs(x.density-y.density),null,id);
            }
        }
    }
    let i=0,j=0,matched=0,onlyA=0,onlyB=0,atlasChanges=0,customShapeChanges=0;
    const pairs=[];
    while(i<a.frames.length&&j<b.frames.length) {
        const x=a.frames[i],y=b.frames[j],time=x.time;
        if(!sameTime(time,y.time)) {if(time<y.time)i++;else j++;continue;}
        const pair={a:i,b:j,time,rows:0,maxPosition:null};
        pairs.push(pair);
        measure('host',distance(x.host,y.host),time);
        const qa=x.pose??a.host.pose(time),qb=y.pose??b.host.pose(y.time);
        measure('hostScale',distance(qa.scale,qb.scale),time);
        measure('hostAngle',angleBetween(qa.rotation,qb.rotation),time);
        for(const r of x.rows) {
            const s=b.lookup(j,r.id);
            if(!s||s.emitter!==r.emitter)continue;
            matched++;pair.rows++;
            const error=distance(r.position,s.position);
            if(pair.maxPosition===null||error>pair.maxPosition)Object.assign(pair,{maxPosition:error,id:r.id});
            measure('position',error,time,r.id);
            for(const key of ['velocity','color'])measure(key,distance(r[key],s[key]),time,r.id);
            measure('size',Math.hypot(r.width-s.width,r.height-s.height),time,r.id);
            measure('rotation',Math.abs(Math.atan2(Math.sin(r.rotation-s.rotation),Math.cos(r.rotation-s.rotation))),time,r.id);
            measure('birth',Math.abs(r.born-s.born),time,r.id);
            measure('lifetime',Math.abs(r.life-s.life),time,r.id);
            if(r.atlas?.index!==s.atlas?.index||r.atlas?.row!==s.atlas?.row||r.atlas?.column!==s.atlas?.column)atlasChanges++;
            if((r.custom?.length??0)!==(s.custom?.length??0))customShapeChanges++;
            else if(r.custom?.length)measure('custom',distance(r.custom,s.custom),time,r.id);
        }
        onlyA+=x.rows.length-pair.rows;onlyB+=y.rows.length-pair.rows;
        i++;j++;
    }
    const start=Math.max(a.summary.start,b.summary.start),end=Math.min(a.summary.end,b.summary.end);
    function matchMarkers(name,key) {
        const inRange=m=>m.time>=start&&m.time<=end;
        const sa=a[name].filter(inRange),sb=b[name].filter(inRange);
        const indexes=new Map(sb.map(m=>[key(m),m]));
        let matched=0,changed=0;
        for(const x of sa) {
            const y=indexes.get(key(x));
            if(!y)continue;
            matched++;
            if(x.collider!==y.collider)changed++;
            if(name==='contacts') {
                for(const k of ['position','velocity','normal'])measure('contact'+k[0].toUpperCase()+k.slice(1),
                    distance(x[k],y[k]),x.time,x.id);
            }
            measure(name==='events'?'eventTime':'contactTime',Math.abs(x.time-y.time),x.time,x.id);
        }
        return {matched,onlyA:sa.length-matched,onlyB:sb.length-matched,colliderChanges:changed};
    }
    const contacts=matchMarkers('contacts',m=>m.id+'#'+m.impact);
    const events=matchMarkers('events',m=>[m.id,m.parent,m.type,m.depth??1].join('\0'));
    for(const metric of Object.values(metrics)) {
        if(metric.count)metric.rms=Math.sqrt(metric.sum/metric.count);
        delete metric.sum;
    }
    const partial=[a,b].some(c=>c.summary.omitted||c.summary.contactsIncomplete||c.summary.eventsIncomplete||c.summary.unboundEmitters.length);
    return {source:'analytic',a:a.summary,b:b.summary,commonFrames:pairs.length,
        unmatchedFramesA:a.frames.length-pairs.length,unmatchedFramesB:b.frames.length-pairs.length,
        status:!matched?'no-matching-rows':partial||onlyA||onlyB||pairs.length!==a.frames.length||pairs.length!==b.frames.length?'partial':'aligned',
        matched,onlyA,onlyB,atlasChanges,customShapeChanges,contacts,events,anchors,metrics,pairs};
}

// Re-bake marker clocks through the same bounded event inputs as handwritten
// projects. A contact is an observation, not necessarily a child trigger.
function eventNodes(cache,channel,emitter) {
    valid(!cache.summary[channel+'Incomplete'],channel,'Incomplete marker index. Reduce the simulated workload first');
    const groups=new Map();
    let count=0;
    for(const m of cache[channel]) {
        if(emitter!==undefined&&(m.emitter??m.id.split(':')[0])!==emitter)continue;
        const time=m.time-cache.summary.start;
        groups.set(time,(groups.get(time)??0)+1);
        count++;
    }
    valid(groups.size>0&&groups.size<=256,channel,'Expected 1–256 distinct marker times. Select an emitter or reduce the interval');
    const duration=cache.summary.end-cache.summary.start+1/60;
    return [
        {id:'pulses',op:'event_keys',at:[15,20],in:{keys:[...groups].flatMap(([t,n])=>[t,n,1])}},
        {id:'pool',op:'emitter',at:[15,310],in:{duration,rate:0,capacity:count,loop:false}},
        {id:'play',op:'trigger',at:[260,130],in:{source:{ref:'pool'},events:{ref:'pulses'}}},
        {id:'flash',op:'initialize',at:[510,130],in:{source:{ref:'play'},speed:1,lifetime:.25,width:.08,height:.08}},
        {id:'glow',op:'material',at:[755,335]},
        {id:'markers',op:'render',at:[1000,130],in:{source:{ref:'flash'},material:{ref:'glow'}}}
    ];
}

// Native size_over_life is scalar. Reject changing aspect ratios rather than
// silently dropping the height channel or distorting an authored animation.
function appearanceNodes(cache,segment,track) {
    const samples=segment.filter(s=>s.index!==undefined);
    valid(samples.length>=2&&samples.length<=256,'track','Appearance needs 2–256 contiguous recorded frames');
    const first=samples[0].time,life=samples.at(-1).time-first+1/60;
    const rows=samples.map(s=>cache.lookup(s.index,track));
    const extent=r=>Math.hypot(r.width,r.height);
    const basis=rows.reduce((a,b)=>extent(b)>extent(a)?b:a);
    const size=extent(basis);
    const width=size?basis.width:1,height=size?basis.height:1;
    const keys=[],stops=[];
    for(const [i,row] of rows.entries()) {
        const time=(samples[i].time-first)/life;
        const value=(row.width*width+row.height*height)/(width*width+height*height);
        valid(Math.hypot(row.width-width*value,row.height-height*value)<=1e-7*Math.max(1,size),
            'track','Size animation needs a fixed aspect ratio');
        keys.push({time,value});
        stops.push({time,color:row.color.slice()});
    }
    return [
        {id:'pool',op:'emitter',at:[15,20],in:{duration:life,rate:0,capacity:1,loop:false}},
        {id:'launch',op:'burst',at:[260,20],in:{source:{ref:'pool'},count:1}},
        {id:'still',op:'initialize',at:[505,20],in:{source:{ref:'launch'},speed:0,lifetime:life,width,height}},
        {id:'size',op:'curve',at:[505,385],in:{keys}},
        {id:'tint',op:'gradient',at:[505,580],in:{stops}},
        {id:'life',op:'animate',at:[750,245],in:{source:{ref:'still'},size:{ref:'size'},color:{ref:'tint'}}},
        {id:'disc',op:'material',at:[750,490]},
        {id:'sample',op:'render',at:[995,245],in:{source:{ref:'life'},material:{ref:'disc'}}}
    ];
}

// Extract editable studies, never executable scripts or runtime caches.
export function previewGraph(cache,{time,emitter,track,id='lfx_study:frame',relative=false,anchors=false,mode='geometry'}={}) {
    valid(['geometry','appearance','events','contacts'].includes(mode),'mode','Unknown extraction mode');
    if(mode==='events'||mode==='contacts') {
        valid(track===undefined&&!relative&&!anchors&&time===undefined,'selection','Marker extraction uses an interval and optional emitter');
        const graph={version:1,id,nodes:eventNodes(cache,mode,emitter)};
        compile(graph);
        return graph;
    }
    valid(mode!=='appearance'||track!==undefined&&!relative,'track','Appearance needs a track and no position offset');
    const f=cache.at(time,'exact');
    valid(f,'time','Choose a recorded frame');
    valid(typeof relative==='boolean','relative','Expected a boolean');
    valid(typeof anchors==='boolean'&&Number(anchors)+Number(track!==undefined)+Number(emitter!==undefined)<=1,
        'selection','Select one of anchors, track or emitter');
    const point=p=>p.map((x,j)=>relative?x-f.host[j]:x);
    const nodes=[];
    if(anchors) {
        valid(cache.anchors.length,'anchors','No recorded scene objects');
        for(const [i,a] of cache.anchors.entries()) {
            const input={position:point(a.position),color:a.color.slice()};
            // Explicit field selection keeps unrecognized cache metadata out of projects.
            for(const k of ({light:['radius','intensity'],splat:['scale','rotation'],decal:['size'],volume:['size','density']})[a.kind])
                input[k]=structuredClone(a[k]);
            nodes.push({id:a.kind+(i+1),op:a.kind,at:[14+(i%10)*235,20+Math.floor(i/10)*207],in:input});
        }
    } else if(track!==undefined) {
        const segment=cache.segments(track).find(points=>points.some(p=>p.index!==undefined&&sameTime(p.time,f.time)));
        valid(segment&&segment.length>1,'track','Choose a track with at least two contiguous samples around this frame');
        if(mode==='appearance')nodes.push(...appearanceNodes(cache,segment,track));
        else nodes.push({id:'trajectory',op:'path_points',at:[15,20],in:{vertices:segment.flatMap(s=>point(s.position)),count:Math.min(64,segment.length)}},
            {id:'marks',op:'splat_cloud',at:[315,20],in:{points:{ref:'trajectory'},scale:[.04,.04,.04]}});
    } else {
        const rows=f.rows.filter(r=>emitter===undefined||r.emitter===emitter);
        valid(rows.length>0&&rows.length<=64,'rows','Select 1–64 particles. Filter by emitter or lower the capture limit');
        for(const [i,r] of rows.entries()) {
            const w=Math.abs(r.width)/2,h=Math.abs(r.height)/2;
            nodes.push({id:'particle'+(i+1),op:'splat',at:[14+(i%8)*238,20+Math.floor(i/8)*223],in:{
                position:point(r.position),scale:[w,h,w],rotation:[0,0,Math.sin(r.rotation/2),Math.cos(r.rotation/2)],color:r.color.slice()}});
        }
    }
    const graph={version:1,id,nodes};
    compile(graph);
    return graph;
}
