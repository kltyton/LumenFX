import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile,registry} from '../compiler.mjs';
import {extract,insert} from '../modules.mjs';
import {sample} from '../keys.mjs';

const example=(file='boids')=>JSON.parse(readFileSync(new URL('../examples/'+file+'.lfxgraph',import.meta.url)));
const node=(d,id)=>d.nodes.find(n=>n.id===id);

test('a reusable module remaps internal wires and exposes only boundary inputs',()=>{
    const d=example();
    const fragment=extract(d,['flock','shine','glow']);
    assert.deepEqual(fragment.inputs,{hatch:'emitter'});
    assert.deepEqual(Object.keys(fragment.parameters),['turn']);
    const {project,added}=insert(d,fragment,{bindings:{hatch:'hatch'}});
    assert.deepEqual(added,['flock_2','glow_2','shine_2']);
    assert.equal(node(project,'shine_2').in.color.ref,'glow_2');
    assert.equal(node(project,'flock_2').in.source.ref,'hatch');
    assert.equal(node(project,'flock_2').in.strength.param,'turn');
    assert.equal(node(insert(d,fragment).project,'flock_2').in.source,undefined);
    assert.throws(()=>insert(d,fragment,{bindings:{hatch:'glow'}}),{code:'PORT'});
    node(project,'fireflies').in.source.ref='shine_2';
    assert.equal(compile(project).effect.emitters[0].gpu_physics.solver,'boids');
    fragment.parameters.turn.default=6;
    const independent=insert(d,fragment);
    assert.equal(independent.project.parameters.turn_2.default,6);
    assert.equal(d.parameters.turn.default,2);
});

test('fragment common subexpressions are emitted once, acyclic diamonds stay bounded',()=>{
    const d=example('signal');
    const {effect}=compile(d);
    const source=effect.materials.halo.custom_glsl;
    assert.equal(source.match(/float lfxValue/g).length,2);
    assert.match(source,/effectParticle.y/);
    assert.match(source,/fragColor.rgb \*= fragColor.a/);
    let ref='pulse';
    for(let i=0;i<65;i++) {
        const id='square'+i;
        d.nodes.push({id,op:'expression',in:{a:{ref},b:{ref}}});
        ref=id;
    }
    node(d,'halo').in.alpha={ref};
    assert.throws(()=>compile(d),{code:'SHADER'});
});

test('remaining scene targets have explicit fallback and resource costs',()=>{
    const d=example();
    for(const op of ['light','volume','decal','splat'])d.nodes.push({id:op,op});
    const {effect,report:{plan}}=compile(d);
    assert.equal(effect.volumes[0].density,.6);
    assert.deepEqual(plan.separate,['lights','volumes','decals','splats']);
    assert.equal(plan.totals.particles,128+48+12);
    assert.equal(plan.totals.emitters,5);
    for(let i=0;i<64;i++)d.nodes.push({id:'s'+i,op:'splat'});
    assert.throws(()=>compile(d),{code:'BUDGET'});
});

test('compile every solver with entity collision bounds, conditional passes and no missing barriers',()=>{
    for(const solver of registry.physics.ports.solver.options) {
        const d=example();
        Object.assign(node(d,'flock').in,{solver,world_radius:1,entity_collisions:true});
        const {report:{plan}}=compile(d);
        assert.equal(plan.buffers.parameterBytesMax,112+544*32);
        assert.equal(plan.dispatches.some(x=>x.pass===2),['contact','boids','liquid','granular'].includes(solver));
        assert.equal(plan.dispatches.some(x=>x.pass===3),!['ballistic','contact','boids','granular'].includes(solver));
        assert.ok(plan.dispatches.slice(1).every((s,i)=>s.after===i));
    }
});

test('curves clamp, hold steps and respect cubic tangents',()=>{
    const keys=[{time:.25,value:0},{time:.75,value:2}];
    assert.equal(sample(keys,.05),0);
    assert.equal(sample(keys,.5),1);
    assert.equal(sample(keys,.9),2);
    keys[0].interpolation='constant';
    assert.equal(sample(keys,.5),0);
    assert.equal(sample(keys,.75),2);
    keys[0].interpolation='cubic';
    keys[0].leave=4;
    assert.equal(sample(keys,.5),1.25);
});
