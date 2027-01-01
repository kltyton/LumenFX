import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile} from '../sdk.mjs';
import {estimate} from '../dispatch.mjs';

const load=name=>JSON.parse(readFileSync(new URL('../examples/'+name+'.lfxgraph',import.meta.url)));
const input=(doc,id)=>doc.nodes.find(node=>node.id===id).in;
const error=(doc,code)=>assert.throws(()=>compile(doc),{code});
const passes=plan=>plan.dispatches.filter(d=>d.kernel.endsWith('Medium')||d.kernel.endsWith('Volume')).map(d=>d.pass);

test('oriented shared volumes allocate one history and resolve once, with bounded scene masks',()=>{
    const doc=load('smoke');
    const grid=input(doc,'grid');
    Object.assign(grid,{interaction_group:8,orient_grid:true,open_faces:8,scatter_steps:2,scatter_orders:3,
        shadow_steps:7,history:.75,edge_sensitivity:2,world_radius:2});
    doc.nodes.push({id:'second',op:'physics',in:{...grid,solver:'fire'}},
        {id:'flame',op:'render',in:{source:{ref:'second'},material:{ref:'mist'}}});
    const {report:{plan},effect}=compile(doc);
    assert.equal(effect.emitters[0].gpu_physics.open_faces,8);
    assert.equal(plan.buffers.volumeHistoryBytes,32*64*64);
    assert.equal(plan.buffers.parameterBytesMax,2*(112+512*32+16));
    assert.deepEqual(passes(plan),[5,6]);
    assert.equal(plan.dispatches.at(-1).kernel,'LumenFXJsonVolume');
    assert.equal(plan.analysis.resources.find(x=>x.name==='VolumeHistory').writes,1);
    grid.history=.2;
    error(doc,'GPU_GROUP');
    grid.scatter_steps=0;
    error(doc,'MEDIUM');
});

test('cloth geometry uses complete cells and reserves both tear vectors',()=>{
    const doc=load('medium');
    doc.nodes.find(n=>n.id==='fluid').in={source:{ref:'start'},solver:'cloth',columns:8,cloth_surface:true,tear_ratio:1.4};
    const {report:{plan}}=compile(doc);
    assert.deepEqual(passes(plan),[7]);
    assert.equal(plan.dispatches.at(-1).groups,7);
    assert.equal(plan.buffers.mediumBytes,884*236);
    assert.equal(plan.buffers.parameterBytesMax,144);
    input(doc,'seed').capacity=511;
    error(doc,'LATTICE');
    input(doc,'fluid').cloth_surface=false;
    input(doc,'fluid').tear_ratio=.9;
    error(doc,'LATTICE');
});

test('mixed contacts keep the liquid contour and accumulate both liquid sources',()=>{
    const doc=load('medium');
    const fluid=input(doc,'fluid');
    Object.assign(fluid,{interaction_group:6,surface_steps:10,vorticity:1});
    doc.nodes.push({id:'more',op:'physics',in:{...fluid}},{id:'body2',op:'render',in:{source:{ref:'more'},material:{ref:'clear'}}},
        {id:'grain',op:'physics',in:{solver:'granular',source:{ref:'start'},iterations:1,interaction_group:6}},
        {id:'dust',op:'material'},{id:'soil',op:'render',in:{source:{ref:'grain'},material:{ref:'dust'}}});
    const plan=compile(doc).report.plan;
    assert.deepEqual(passes(plan),[0,1,1,2]);
    assert.equal(plan.buffers.parameterBytesMax,112*3+16*(6+4));
    input(doc,'grain').iterations=2;
    error(doc,'GPU_GROUP');
});

test('the shared plume stages transfer before pressure and the graph budget includes material tables',()=>{
    const effect=JSON.parse(readFileSync(new URL('../../../examples/gpu-physics-pack/assets/lfx_lab/lumenfx/effects/shared_plume.json',import.meta.url)));
    const plan=estimate(effect,{particles:65536,emitters:256,lights:64,groups:65536,stateBytes:64*65536});
    const physics=plan.dispatches.filter(d=>d.kernel==='LumenFXJsonPhysics').map(d=>d.pass);
    assert.deepEqual(physics.slice(physics.indexOf(9),physics.indexOf(9)+3),[9,10,5]);
    assert.ok(plan.buffers.volumeHistoryBytes>0);
});

test('a temperature parameter and a graph edge lower to a named, lit gas sink',()=>{
    const doc=load('evaporation');
    const {effect,report:{plan}}=compile(doc,{overrides:{temperature:90}});
    const src=effect.emitters.find(e=>e.name==='water').gpu_physics;
    const liquid=effect.emitters.find(e=>e.name==='water'), vapor=effect.emitters.find(e=>e.name==='steam');
    assert.deepEqual(src.phases[0].tint,liquid.start_color.slice(0,3));
    assert.match(effect.materials[liquid.material].custom_glsl,/smoothstep/);
    assert.doesNotMatch(effect.materials[vapor.material].custom_glsl,/smoothstep/);
    assert.equal(src.ambient_temperature,90);
    assert.deepEqual(src.vapor,{target:'steam',phase:1,density:.2});
    assert.equal(effect.emitters.find(e=>e.name===src.vapor.target).gpu_physics.lights.length,2);
    assert.deepEqual(passes(plan),[5,6]);
    assert.equal(plan.buffers.parameterBytesMax,112*2+16*(3+8+2+2)+512*32);
    input(doc,'transfer').phase=2;
    error(doc,'PHASE');
    input(doc,'transfer').phase=1;
    input(doc,'heat').phases[0].heat_to=0;
    error(doc,'PHASE');
    input(doc,'heat').phases[0].heat_to=1;
    input(doc,'sky').lights[0].position=[0,0,0];
    error(doc,'TABLE');
    input(doc,'sky').lights[0].radius=1;
    input(doc,'heat').phases[0].fraction=.7;
    error(doc,'PHASE');
});
