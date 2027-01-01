import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile} from '../sdk.mjs';
import {estimate} from '../dispatch.mjs';

const load=name=>JSON.parse(readFileSync(new URL('../examples/'+name+'.lfxgraph',import.meta.url)));
const input=(doc,id)=>doc.nodes.find(node=>node.id===id).in;
const error=(doc,code)=>assert.throws(()=>compile(doc),{code});
const passes=plan=>plan.dispatches.filter(d=>d.kernel.endsWith('Medium')||d.kernel.endsWith('Volume')).map(d=>d.pass);

test('a standalone host input compiles without a local emitter or a dummy producer',()=>{
    const doc=load('impact');
    doc.nodes=doc.nodes.filter(n=>!['drops','origin','fall','solid','stream'].includes(n.id));
    const hit=doc.nodes.find(n=>n.id==='hit');
    hit.op='on_port';
    delete hit.in.parent;
    hit.in.port='demo:source';
    for(const type of ['spawn','collision','death']) {
        hit.in.type=type;
        const {effect,report:{plan}}=compile(doc);
        assert.equal(effect.emitters.length,1);
        const route=effect.emitters[0].gpu_physics.on_event;
        assert.deepEqual(route,{external:true,source:'demo:source',type,limit:32,inherit_velocity:.18,min_speed:1.2});
        assert.equal(plan.dispatches.filter(d=>d.kernel==='LumenFXJsonEvents').length,1);
    }
});
