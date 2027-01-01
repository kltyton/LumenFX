import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,capabilities,createParticlePreview,registry} from '../sdk.mjs';
const load=name=>JSON.parse(readFileSync(new URL('../examples/'+name+'.lfxgraph',import.meta.url)));
const input=(d,id)=>d.nodes.find(n=>n.id===id).in;

test('all domain entry points compile and all 14 stage variants map to active typed nodes',()=>{
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    const info=JSON.parse(execFileSync(process.execPath,[cli,'capabilities']));
    assert.deepEqual(info,capabilities());
    assert.equal(Object.keys(info.families).length,11);
    const covered=new Set();
    for(const [name,domain] of Object.entries(info.families)) {
        assert.ok(domain.ops.every(op=>Object.hasOwn(registry,op)));
        const compiled=compile(load(domain.example));
        assert.ok(compiled.report.coverage.families.includes(name),name);
        const key=({host_component:'post',host_kernel:'kernel'})[domain.output]??domain.output;
        assert.ok(compiled[key],key);
        compiled.report.coverage.stages.forEach(s=>covered.add(s));
    }
    const event=load('impact');
    input(event,'hit').type='death';
    const result=compile(event);
    assert.equal(result.effect.emitters[1].gpu_physics.on_event.type,'death');
    assert.ok(!result.report.coverage.stages.includes('event'));
    assert.ok(result.report.coverage.stages.includes('particle_death'));
    result.report.coverage.stages.forEach(s=>covered.add(s));
    assert.equal(covered.size,14);
    assert.deepEqual(new Set(info.stages.map(s=>s.stage)),covered);
    assert.ok(info.stages.every(s=>s.ops.length));
});

test('shared timing lowers to independently sampled native rates and preview births',()=>{
    const doc=load('loom');
    const {effect}=compile(doc);
    const [a,b]=effect.emitters;
    assert.deepEqual([a.duration,b.duration,a.delay,b.delay],[2,2,.25,.25]);
    assert.equal(a.distance_spacing,.125);
    assert.equal(a.movement_threshold,4);
    assert.equal(a.gpu_physics.iterations,3);
    assert.equal(a.gpu_physics.world_radius,2);
    assert.equal(a.gpu_physics.friction,.4);
    assert.equal(a.gpu_physics.bend,.2);
    assert.ok(a.gpu_physics.pin_end);
    assert.deepEqual(a.rate.multiply,[12,{keys:input(doc,'rise').keys}]);
    assert.deepEqual(b.rate.multiply,[6,{keys:input(doc,'rise').keys}]);
    const frame=createParticlePreview(effect);
    assert.equal(frame(.24).length,0);
    assert.equal(frame(1.25).length,9);
    assert.equal(frame(2.25).length,18);
    assert.deepEqual(compile(doc,{overrides:{period:4}}).effect.emitters.map(e=>e.duration),[4,4]);
});

test('only legal solver combinations compile and event children cannot emit by distance',()=>{
    const fails=(change,code)=>{
        const d=load('loom');
        change(d);
        assert.throws(()=>compile(d),{code});
    };
    fails(d=>input(d,'source').local=true,'SPACE');
    fails(d=>input(d,'rope').solver='boids','LATTICE');
    fails(d=>input(d,'pins').volume=.8,'LATTICE');
    fails(d=>input(d,'rope').friction=.25,'DUPLICATE_WRITE');
    fails(d=>input(d,'rope').world_radius=0,'DUPLICATE_WRITE');
    fails(d=>input(d,'step').distance_spacing=0,'TYPE');
    fails(d=>input(d,'walls').source.ref='born','SOLVER');
    const event=load('impact');
    event.nodes.push({id:'spacing',op:'distance_emit',in:{source:{ref:'pool'}}});
    input(event,'mist').source.ref='spacing';
    assert.throws(()=>compile(event),{code:'EVENT_TARGET'});
});

test('clock and death branches keep actual route semantics after subgraph expansion',async()=>{
    const {collapse,describe}=await import('../sdk.mjs');
    const event=load('impact');
    input(event,'hit').type='death';
    const routed=collapse(event,['gravity','free','hit'],'DeathPool').project;
    assert.equal(describe(routed,routed.nodes.find(n=>n.id==='hit')).stage,'particle_death');
    assert.deepEqual(compile(routed).effect,compile(event).effect);
    const clock=load('loom');
    const shared=collapse(clock,['clock','rise','envelope'],'SystemPulse').project;
    assert.deepEqual(compile(shared,{overrides:{period:3}}).effect,compile(clock,{overrides:{period:3}}).effect);
    assert.ok(compile(shared).report.coverage.stages.includes('system_update'));
});
