import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,collapse,expand,describe,exportDefinition,importDefinition,librarySpecs,schema,rewireDefinition,
    createParticlePreview,previewCache,analyzeDispatches} from '../sdk.mjs';
const file=name=>fileURLToPath(new URL('../examples/'+name+'.lfxgraph',import.meta.url));
const read=name=>JSON.parse(readFileSync(file(name)));
const get=(d,id)=>d.nodes.find(n=>n.id===id);
const close=(actual,expected,eps=1e-8)=>assert.ok(Math.abs(actual-expected)<eps,actual+' vs '+expected);
const ref=(ref,port)=>port?{ref,port}:{ref};

test('atomic shared rewiring changes only the dependent branch and rejects cycles without mutation',()=>{
    const d=read('chord'), original=structuredClone(d);
    const before=compile(d).effect;
    const recabled=rewireDefinition(d,'Phrase','echo','events',ref('score'));
    const after=compile(recabled).effect;
    assert.deepEqual(after.emitters[0],before.emitters[0]);
    assert.notDeepEqual(after.emitters[1],before.emitters[1]);
    assert.throws(()=>rewireDefinition(d,'Phrase','swing','events',ref('lead')),{code:'CYCLE'});
    assert.throws(()=>rewireDefinition(d,'Phrase','echo','events',ref('score','unused')),{code:'PORT'});
    assert.deepEqual(d,original);
});

test('Hermite excursions between uniform samples still trigger both rising and falling markers',()=>{
    const d=read('chord'),rhythm=d.modules.Rhythm;
    get(rhythm,'gain').in={keys:[{time:0,value:0,interpolation:'cubic',leave:12},{time:1,value:0,arrive:0}]};
    Object.assign(get(rhythm,'accent').in,{level:1.7,samples:2,seconds:1});
    const pulse=compile(d).effect.emitters[1].bursts;
    assert.equal(pulse.length,2);
    for(const event of pulse) {
        const u=event.time-.07;
        assert.ok(u>0&&u<.5);
        close(12*u*(1-u)**2,1.7);
    }
});

test('four levels of forwarding, mixed primary types, detached and imported calls preserve both event channels',()=>{
    const d=read('chord'),base=compile(d,{overrides:{pace:1.5}}).effect;
    const group=collapse(d,['rhythm','first'],'Part').project;
    assert.deepEqual(group.modules.Part.forwards,{echo:ref('rhythm','echo')});
    assert.deepEqual(get(group,'second').in.events,ref('first','echo'));
    const linked=collapse(group,['first'],'Outer').project;
    assert.deepEqual(linked.modules.Outer.forwards,{echo:ref('first','echo')});
    assert.equal(describe(linked,get(linked,'first')).exports.echo.output,'events');
    assert.equal(describe(linked,get(linked,'first')).output,'emitter');
    const detached=expand(linked,{only:'first'}).project;
    assert.equal(detached.nodes.some(n=>n.op==='subgraph'),false);
    const bundle=exportDefinition(linked,'Outer');
    assert.deepEqual(Object.keys(bundle.modules).sort(),['Part','Phrase','Rhythm']);
    const imported=structuredClone(linked);
    imported.modules=importDefinition(linked,bundle,'New').modules;
    get(imported,'first').module='New';
    assert.equal(imported.modules.New.nodes[0].module,'Part_2');
    for(const current of [group,linked,detached,imported,expand(imported).project])
        assert.deepEqual(compile(current,{overrides:{pace:1.5}}).effect,base);
    assert.deepEqual(schema().properties.modules.additionalProperties.properties.forwards.additionalProperties.required,['ref','port']);
});

test('aliases avoid member collisions and detect malformed, duplicated, missing, recursive and unbundled ports',()=>{
    const d=read('chord');
    get(d,'first').id='echo';
    get(d,'spark').in.source.ref='echo';
    const linked=collapse(d,['rhythm','echo'],'Part').project;
    assert.deepEqual(linked.modules.Part.forwards,{echo_2:ref('rhythm','echo')});
    assert.deepEqual(compile(linked).effect,compile(d).effect);
    const bad=(update,code)=>{
        const modules=structuredClone(linked.modules);
        update(modules.Part);
        assert.throws(()=>librarySpecs(modules),{code});
    };
    bad(m=>m.forwards.other=ref('rhythm','echo'),'PORT');
    bad(m=>m.forwards.other=ref('rhythm','invalid'),'PORT');
    bad(m=>m.forwards.echo=ref('rhythm','echo'),'MODULE');
    bad(m=>m.forwards.other=ref('rhythm'),'MODULE');
    bad(m=>get(m,'rhythm').module='Part','CYCLE');
    const bundle=exportDefinition(linked,'Part');
    delete bundle.modules.Phrase;
    assert.throws(()=>importDefinition(linked,bundle,'Clone'),{code:'MODULE'});
});

test('rotation composition, slerp, chained TRS, arc length resampling and reproducible point jitter lower to splats',()=>{
    const d={version:1,id:'graph:path',nodes:[
        {id:'line',op:'path_points',in:{vertices:[0,0,0,1,0,0,4,0,0],count:3}},
        {id:'shuffle',op:'scatter_points',in:{points:ref('line'),radius:[0,0,0]}},
        {id:'turn',op:'axis_angle',in:{axis:[0,0,2],degrees:90}},
        {id:'twice',op:'compose_rotation',in:{first:ref('turn'),then:ref('turn')}},
        {id:'half',op:'slerp',in:{b:ref('twice'),factor:.5}},
        {id:'world',op:'trs',in:{translation:[1,2,3],scale:[2,1,1],rotation:ref('half')}},
        {id:'points',op:'transform_points',in:{points:ref('shuffle'),matrix:ref('world')}},
        {id:'show',op:'splat_cloud',in:{points:ref('points')}}
    ]};
    const {splats}=compile(d).effect;
    assert.equal(splats.length,3);
    for(const [i,s] of splats.entries()) {
        close(s.position[0],1);close(s.position[1],2+4*i);close(s.position[2],3);
    }
    get(d,'shuffle').in.radius=[.5,.2,.75];
    const jitter=compile(d).effect;
    assert.deepEqual(jitter,compile(d).effect);
    get(d,'shuffle').in.seed=4;
    assert.notDeepEqual(jitter,compile(d).effect);
    get(d,'line').in.vertices=[1,2,3];
    assert.throws(()=>compile(d));
});

test('shared gradients and curves drive folded tint, speed and time-warped size',()=>{
    const d=read('chime');
    d.nodes.push(
        {id:'ramp',op:'curve_keys'},
        {id:'combined',op:'blend_curves',in:{a:ref('ramp'),factor:.5,samples:4}},
        {id:'pace',op:'sample_curve',in:{keys:ref('combined'),time:.5}},
        {id:'backwards',op:'remap_curve',in:{keys:ref('combined'),samples:4,clock:[{time:0,value:1},{time:1,value:0}]}},
        {id:'colors',op:'gradient_stops'},
        {id:'mixed',op:'blend_gradients',in:{a:ref('colors'),factor:.5}},
        {id:'accent',op:'sample_gradient',in:{stops:ref('mixed'),time:.5}});
    get(d,'born').in.speed=ref('pace');
    get(d,'born').in.tint=ref('accent');
    get(d,'life').in.size=ref('backwards');
    get(d,'fade').in.stops=ref('mixed');
    const e=compile(d).effect.emitters[0];
    close(e.start_speed,.75);
    assert.deepEqual(e.size_over_life.keys.map(k=>k.value),[.5,.625,.75,.375,0]);
    assert.deepEqual(e.color.stops[1].color,[.1,.2,.5,.5]);
    [.3,.25,.325,.75].forEach((n,i)=>close(e.start_color[i],n));
});

function model(changes={},route={}) {
    const d=compile(read('impact')).effect;
    const [parent,child]=d.emitters;
    Object.assign(parent,{shape:{type:'point'},start_speed:0,acceleration:[0,-10,0],
        rate:0,loop:false,duration:5,lifetime:3,bursts:[{time:0,count:1}]},changes);
    Object.assign(parent.gpu_physics,{restitution:.6,friction:.25});
    Object.assign(child.gpu_physics.on_event,{min_speed:.1,inherit_velocity:.5},route);
    return d;
}
test('ballistic contacts have analytic times, unique child identities, per-hit friction, inheritance and reverse seeks',()=>{
    const d=model({start_speed:2,start_direction:[1,0,0]});
    const frame=createParticlePreview(d);
    const t=Math.sqrt(.2), second=t*2.2, [a,b]=frame.cues;
    close(a.time,t);close(b.time,second);
    assert.equal(a.impact,1);assert.equal(b.impact,2);
    assert.equal(new Set(frame.cues.map(c=>c.id)).size,frame.cues.length);
    const parent=frame(0)[0].track;
    close(parent.at(t-1e-6).velocity[1],-10*(t-1e-6));
    close(parent.at(t).velocity[1],6*t);
    close(parent.at(second).velocity[0],1.125);
    assert.ok(parent.at(second-1e-6).position[1]>-1);
    assert.ok(parent.at(2).position[1]>=-1);
    const child=frame(second).find(r=>r.track.id===b.id);
    close(child.track.event.inherit[0],1.125*.5);
    close(child.track.event.inherit[1],t*10*.6*.6*.5);
    close(child.state.position[1],-1);
    const late=frame(1.4).map(r=>r.state);
    frame(.1);
    assert.deepEqual(frame(1.4).map(r=>r.state),late);
    const none=createParticlePreview(d,[],{floor:null});
    assert.equal(none.cues.length,0);
    assert.ok(none(1)[0].state.position[1]<-1);
    const cache=previewCache(frame,[t,second]);
    assert.equal(cache.frames[1].rows.find(r=>r.id===b.id).event.impact,2);
    assert.equal(cache.eventsIncomplete,false);
});

test('a sub-step dip is detected even with both endpoints above the plane, drag and changing forces continue after impact',()=>{
    const fast=model({start_speed:1,start_direction:[0,-1,0],acceleration:[0,100,0],drag:.01});
    const frame=createParticlePreview(fast,[],{floor:-.001});
    assert.equal(frame.cues.length,1);
    assert.ok(frame.cues[0].time>0&&frame.cues[0].time<.002);
    assert.ok(frame(1/60)[0].state.position[1]>0);
    const varying=model({drag:.2,force_over_life:[0,{keys:[{time:0,value:0},{time:.5,value:0},{time:.55,value:15}]},0]});
    const f=createParticlePreview(varying);
    assert.ok(f.cues.length>2);
    assert.ok(f(2.9)[0].state.velocity[1]>5);
    const earlier=f(.6)[0].state;
    f(2.8);
    assert.deepEqual(f(.6)[0].state,earlier);
});

test('rest, independent world contacts, truncated infinite bounces and bounded route fan-out',()=>{
    const resting=model();
    const supported=createParticlePreview(resting,[],{floor:0});
    assert.equal(supported.cues.length,0);
    assert.equal(supported(1.5)[0].state.position[1],0);
    resting.emitters.pop();
    const single=createParticlePreview(resting);
    assert.ok(single(1)[0].track.impacts.length>1);
    const limited=model({bursts:[{time:0,count:4}]},{limit:2});
    const burst=createParticlePreview(limited);
    assert.equal(burst.cues.filter(c=>c.impact===1).length,2);
    const many=model({start_speed:1,start_direction:[0,-1,0],acceleration:[0,-100,0]},{min_speed:0});
    many.emitters[0].gpu_physics.restitution=1;
    const bounded=createParticlePreview(many,[],{floor:0});
    assert.ok(bounded.truncated);
    assert.equal(bounded.cues.length,32);
    assert.equal(previewCache(bounded,[.5]).eventsIncomplete,true);
});

test('movement spacing skips teleports, local-space tracks follow hosts and timeline caches have explicit bounds',()=>{
    const e=model().emitters[0];
    Object.assign(e,{bursts:[],distance_spacing:.25,movement_threshold:.8,acceleration:[0,0,0]});
    delete e.gpu_physics;
    const path=[[0,0,0,0],[1,1,0,0],[1+1/60,12,0,0],[2,12,0,0]];
    const frame=createParticlePreview({emitters:[e]},[],{path});
    assert.equal(frame(1.5).length,4);
    close(frame(1.5)[0].state.position[0],1);
    const local=createParticlePreview({emitters:[{...e,local_space:true}]},[],{path});
    close(local(1.5)[0].state.position[0],12);
    assert.throws(()=>previewCache(local,[1,.5]),RangeError);
    assert.throws(()=>previewCache(local,Array.from({length:33},(_,i)=>i/60),{limit:512}),RangeError);
});

test('bounded burst searches report incomplete events even when all trials miss and detached tracks retain contact points',()=>{
    const sparse=model({duration:.001,loop:true,bursts:[{time:0,count:1,probability:0}]});
    const missed=createParticlePreview(sparse);
    assert.equal(missed.cues.length,0);
    assert.equal(previewCache(missed,[1]).eventsIncomplete,true);
    const {path,impacts}=createParticlePreview(model())(0)[0].track;
    assert.ok(impacts.length>1);
    assert.equal(path().length,33+impacts.length);
});

test('whole-buffer hazards include RAW, WAW and WAR without self-dependencies; preview CLI emits usable events',()=>{
    const plan=analyzeDispatches([['a',['x'],['y']],['a',['y'],['z']],['b',['y','z'],['y','x']]]
        .map(([kernel,reads,writes])=>({kernel,reads,writes,groups:2})));
    assert.deepEqual(new Set(plan.hazards.map(h=>h.kind)),new Set(['RAW','WAR','WAW']));
    assert.ok(plan.hazards.every(h=>h.from<h.to));
    assert.equal(plan.resources.find(r=>r.name==='x').externalInput,true);
    assert.deepEqual(plan.kernels[0],{kernel:'a',passes:2,groups:4});
    const result=JSON.parse(execFileSync(process.execPath,[fileURLToPath(new URL('../cli.mjs',import.meta.url)),'preview',file('impact')]));
    assert.equal(result.id,'lumenfx_graph:impact');
    assert.equal(result.events[0].impact,1);
    assert.ok(result.frames[1].rows.some(r=>r.event?.type==='collision'));
});
