import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile} from '../sdk.mjs';
import {estimate} from '../dispatch.mjs';

const load=name=>JSON.parse(readFileSync(new URL('../examples/'+name+'.lfxgraph',import.meta.url)));
const input=(doc,id)=>doc.nodes.find(node=>node.id===id).in;
const error=(doc,code)=>assert.throws(()=>compile(doc),{code});
const passes=plan=>plan.dispatches.filter(d=>d.kernel.endsWith('Medium')||d.kernel.endsWith('Volume')).map(d=>d.pass);

test('cold return debits old gas before forward commit, once per grid',()=>{
    const doc=load('condensation');
    const {effect,report:{plan}}=compile(doc);
    const p=effect.emitters.find(e=>e.name==='water').gpu_physics;
    assert.deepEqual(p.vapor.condense,{phase:0,below:82,reserve:.012});
    assert.deepEqual(plan.dispatches.filter(s=>s.pass>=9).map(s=>s.pass),[9,11,10]);
    assert.equal(plan.buffers.parameterBytesMax,112*2+16*(3+8+3+2)+512*32);
    const edge=input(doc,'transfer');
    edge.below=100;
    error(doc,'PHASE');
    edge.below=65; edge.reserve=3.99;
    error(doc,'PHASE');
    edge.reserve=0; edge.condense_phase=1;
    error(doc,'PHASE');
    edge.condense_phase=-1;
    assert.ok(!compile(doc).report.plan.dispatches.some(d=>d.pass===11));
});

test('shared return routes use one dispatch and bounded metadata',()=>{
    const {effect,report:{plan}}=compile(load('condensation'));
    const source=effect.emitters.find(e=>e.name==='water');
    const budget={particles:1e7,emitters:256,lights:64,groups:1e7,stateBytes:1e9};
    for(let k=1;k<=3;k++) {
        effect.emitters.push({...source,name:'return'+k});
        const route=estimate(effect,budget);
        assert.deepEqual(route.dispatches.filter(s=>s.pass>=9).map(s=>s.pass),[9,11,10]);
        assert.equal(route.buffers.parameterBytesMax,plan.buffers.parameterBytesMax+k*(112+16*(3+8+4)));
    }
    effect.emitters.push({...source,name:'overflow'});
    assert.throws(()=>estimate(effect,budget),{code:'PHASE'});
});
