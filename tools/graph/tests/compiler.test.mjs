import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync, mkdtempSync, statSync, writeFileSync} from 'node:fs';
import {join} from 'node:path';
import {tmpdir} from 'node:os';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,GraphError,registry} from '../compiler.mjs';
import {schema} from '../schema.mjs';

const read=name=>JSON.parse(readFileSync(new URL('../examples/'+name,import.meta.url)));
const example=()=>read('boids.lfxgraph');
const target=(doc,id)=>doc.nodes.find(n=>n.id===id).in;
const fail=(code,mutation,options={})=>{
    const doc=example();
    mutation(doc);
    assert.throws(()=>compile(doc,options),err=>err instanceof GraphError && err.code===code && !!err.path);
};

test('golden output and dependency order are independent of canvas layout',()=>{
    const doc=example();
    doc.nodes.reverse();
    doc.nodes[0].at=[-20,40];
    const original=structuredClone(doc);
    const {effect,path,report}=compile(doc);
    assert.deepEqual(doc,original);
    assert.equal(path,'assets/lumenfx_graph/lumenfx/effects/boids.json');
    assert.deepEqual(effect,read('boids.json'));
    assert.deepEqual(report.plan.totals,{particles:128,groups:12,lights:0,emitters:1,stateBytes:8192});
    assert.equal(report.plan.buffers.solverBytes,128*96);
    assert.deepEqual(report.plan.dispatches.map(d=>d.pass),[0,undefined,1,2,4,undefined]);
    assert.equal(report.plan.dispatches.at(-1).after,4);
    assert.deepEqual(report.dependencies,['lumenfx:textures/misc/white.png']);
    assert.equal(report.order.at(-1).id,'fireflies');
    assert.equal(schema().properties.nodes.items.oneOf.length,Object.keys(registry).length);
});

test('parameter overrides, physics bounds and solver variants',()=>{
    for(const solver of registry.physics.ports.solver.options) {
        const doc=example();
        target(doc,'flock').solver=solver;
        const e=compile(doc,{overrides:{turn:3,rate:42}}).effect.emitters[0];
        assert.equal(e.rate,42);
        assert.equal(e.gpu_physics.strength,3);
        assert.equal(e.gpu_physics.solver,solver);
    }
    fail('TYPE',()=>{},{overrides:{turn:100}});
    fail('UNKNOWN',()=>{},{overrides:{missing:3}});
    fail('SPACE',d=>{target(d,'flight').local=true;target(d,'flock').world_radius=2;});
    fail('COLUMNS',d=>{target(d,'flight').capacity=129;target(d,'flock').solver='fire';});
    fail('RENDERER',d=>{target(d,'fireflies').kind='ribbon';target(d,'flock').solver='soft_body';});
    fail('RANGE',d=>target(d,'flock').radius=.5);
    fail('RENDERER',d=>target(d,'fireflies').kind='beam');
    fail('RENDERER',d=>{target(d,'flight').capacity=257;target(d,'fireflies').kind='ribbon';});
    fail('SPACE',d=>target(d,'flock').entity_collisions=true);
    fail('TYPE',d=>target(d,'flock').iterations=1.2);
    fail('TYPE',d=>target(d,'flock').neighbors=65);
});

test('graph validation covers dormant branches, wrong ports, cycles and later writes',()=>{
    fail('REFERENCE',d=>target(d,'flock').source.ref='missing');
    fail('CYCLE',d=>target(d,'flock').source.ref='shine');
    fail('PORT',d=>target(d,'fireflies').source.ref='glow');
    fail('STAGE',d=>{target(d,'hatch').source.ref='flight';target(d,'cloud').source.ref='hatch';});
    fail('CYCLE',d=>d.nodes.push({id:'unused',op:'add',in:{a:{ref:'unused'}}}));
    fail('TYPE',d=>target(d,'glow').stops[1].time=0);
    fail('TYPE',d=>delete target(d,'fireflies').material);
    fail('ID',d=>d.nodes.push({op:'vector',id:'flight'}));
    fail('UNKNOWN',d=>target(d,'lens').raw='shader');
});

test('budget enforcement, output paths and shader literals',()=>{
    fail('BUDGET',d=>d.budget={particles:127});
    fail('BUDGET',d=>d.budget={groups:99999},{limits:{groups:3}});
    for(const id of ['ns:../../effect','ns:C:/windows','bad:con.txt','ns:x//y']) fail('RESOURCE',d=>d.id=id);
    fail('TYPE',d=>target(d,'lens').pulse='0.0);discard;');
    fail('TYPE',d=>target(d,'lens').texture='ns:../file.png');
    fail('TYPE',d=>target(d,'lens').pulse=Infinity);
});

test('fold, reuse, remove dead nodes, preserve independent branches and merge force stack',()=>{
    const d=example();
    d.nodes.push(
        {id:'x',op:'number',in:{value:2}},{id:'y',op:'number',in:{value:2}},
        {id:'sum',op:'add',in:{a:{ref:'x'},b:{ref:'y'}}},
        {id:'unused',op:'vector'},
        {id:'up',op:'force',in:{source:{ref:'shine'},acceleration:[1,2,3]}},
        {id:'down',op:'force',in:{source:{ref:'up'},acceleration:[-1,-2,-3]}},
        {id:'copy',op:'material',in:structuredClone(target(d,'lens'))},
        {id:'more',op:'render',in:{source:{ref:'down'},material:{ref:'copy'}}}
    );
    target(d,'flight').rate={ref:'sum'};
    const {effect,report}=compile(d);
    assert.equal(effect.emitters[0].rate,4);
    assert.equal(effect.emitters[0].acceleration,undefined);
    assert.deepEqual(effect.emitters[1].acceleration,[0,0,0]);
    assert.equal(effect.emitters[1].material,effect.emitters[0].material);
    assert.equal(report.merged,2);
    assert.equal(report.folded,2);
    assert.deepEqual(report.unused,['unused']);
});

test('quaternion, matrix, curve and light lowering',()=>{
    const d=example();
    d.nodes.push({id:'spin',op:'rotate',in:{quaternion:[0,0,1,0]}},
        {id:'point',op:'transform',in:{point:{ref:'spin'},matrix:[1,0,0,0,0,1,0,0,0,0,1,0,5,2,1,1]}},
        {id:'sun',op:'light',in:{position:{ref:'point'}}},
        {id:'elapsed',op:'age'},{id:'fade',op:'multiply',in:{a:{ref:'elapsed'},b:2}});
    target(d,'shine').size={ref:'fade'};
    const {effect}=compile(d);
    assert.deepEqual(effect.lights[0].position,[5,1,1]);
    assert.equal(effect.emitters[0].size_over_life.multiply[0].keys[1].time,1);
});

test('pack build preserves existing metadata, reuses outputs and rebuilds changed parameters',()=>{
    const folder=mkdtempSync(join(tmpdir(),'lfx-graph-'));
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    const file=fileURLToPath(new URL('../examples/boids.lfxgraph',import.meta.url));
    const run=(...args)=>JSON.parse(execFileSync(process.execPath,[cli,'build',file,folder,...args]));
    const first=run();
    assert.equal(first.status,'written');
    const modified=statSync(first.file).mtimeMs;
    const meta=join(folder,'pack.mcmeta');
    writeFileSync(meta,'{"custom":true}');
    assert.equal(run().status,'unchanged');
    assert.equal(statSync(first.file).mtimeMs,modified);
    assert.equal(readFileSync(meta,'utf8'),'{"custom":true}');
    const patch=join(folder,'preset.json');
    writeFileSync(patch,'{"turn":4}');
    assert.equal(run(patch).status,'written');
    assert.equal(JSON.parse(readFileSync(first.file)).emitters[0].gpu_physics.strength,4);
});

test('world snapshots and gas pressure pairs agree with the runtime barrier plan',()=>{
    const doc=example();
    Object.assign(target(doc,'flock'),{solver:'fire',iterations:3,environment:1});
    const {report:{plan}}=compile(doc);
    assert.deepEqual(plan.dispatches.slice(-9,-1).map(d=>d.pass),[5,6,7,6,7,6,7,8]);
    assert.deepEqual(plan.dispatches.at(-2).writes,['ParticlesBuffer']);
    assert.equal(plan.buffers.parameterBytesMax,112+16+16+24*48);
    fail('SPACE',d=>target(d,'flock').wave_drive=2);
    fail('SPACE',d=>{target(d,'flight').local=true;target(d,'flock').environment=1;});
});

test('collision fan-out consumes the source render and precedes geometry',()=>{
    const doc=read('impact.lfxgraph');
    doc.nodes.reverse();
    const {effect,report:{plan}}=compile(doc);
    assert.deepEqual(effect.emitters[1].gpu_physics.on_event,
        {source:'stream',type:'collision',limit:32,inherit_velocity:0.18,min_speed:1.2});
    assert.equal(plan.buffers.eventBytes,32);
    assert.equal(plan.dispatches.at(-2).kernel,'LumenFXJsonEvents');
    assert.equal(plan.dispatches.at(-1).after,plan.dispatches.length-2);
    target(doc,'solid').world_radius=0;
    assert.throws(()=>compile(doc),e=>e.code==='EVENT_SOURCE');
    target(doc,'hit').type='death';
    assert.equal(compile(doc).effect.emitters[1].gpu_physics.on_event.type,'death');
    target(doc,'pool').rate=1;
    assert.throws(()=>compile(doc),e=>e.code==='EVENT_TARGET');
    target(doc,'pool').rate=0;
    target(doc,'splash').kind='ribbon';
    assert.throws(()=>compile(doc),e=>e.code==='EVENT_TARGET');
});

test('optional lattice metadata schedules self collisions and rejects mismatched solvers',()=>{
    const doc=example();
    const p=target(doc,'flock');
    p.solver='cloth';
    const plain=compile(doc).report.plan;
    Object.assign(p,{bend:.3,pin_end:true,self_collision:true});
    const extended=compile(doc).report.plan;
    assert.ok(extended.dispatches.some(d=>d.pass===2));
    assert.ok(!plain.dispatches.some(d=>d.pass===2));
    assert.equal(extended.buffers.parameterBytesMax,plain.buffers.parameterBytesMax+16);
    p.volume=.7;
    assert.throws(()=>compile(doc),e=>e.code==='LATTICE');
    Object.assign(p,{solver:'soft_body',bend:0,pin_end:false});
    assert.equal(compile(doc).effect.emitters[0].gpu_physics.volume,.7);
});
