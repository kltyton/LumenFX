import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile,graphDiagnostics,schema} from '../sdk.mjs';

function project(policy='default',physics,clock=false) {
    const emitter={id:'src',op:clock?'clocked_emitter':'emitter',in:{
        capacity:128,simulation_policy:policy,...(clock?{clock:{ref:'clock'}}:{})}};
    return {version:1,id:'study:routes',nodes:[
        ...(clock?[{id:'clock',op:'system_clock'}]:[]),emitter,
        ...(physics?[{id:'solve',op:'physics',in:{source:{ref:'src'},...physics}}]:[]),
        {id:'scene',op:'scene_color'},
        {id:'glass',op:'material',in:{base:{ref:'scene'}}},
        {id:'draw',op:'render',in:{source:{ref:physics?'solve':'src'},material:{ref:'glass'}}}
    ]};
}

test('scene-color AUTO preserves compatible simulation and GPU requests opt in for both emitter types',()=>{
    const possible=['default','auto','gpu_preferred','gpu_required','cpu_compatible'];
    const variants=schema().properties.nodes.items.oneOf;
    for(const clock of [false,true]) {
        const op=clock?'clocked_emitter':'emitter';
        const spec=variants.find(x=>x.properties.op.const===op).properties.in.properties.simulation_policy;
        assert.deepEqual(spec.oneOf[0].enum,possible);
        for(const policy of possible) {
            const doc=project(policy,null,clock),result=compile(doc);
            const plan=result.report.plan,gpu=policy.startsWith('gpu_');
            assert.equal(result.effect.emitters[0].simulation_policy,policy==='default'?undefined:policy);
            assert.deepEqual(plan.separate,gpu?[]:['draw']);
            assert.equal(plan.totals.groups,gpu?4:0);
            assert.equal(plan.buffers.vertexBytes,gpu?128*48*4:0);
            assert.equal(plan.routes[0].simulation,gpu?'gpu_candidate':'compatible');
            assert.equal(plan.routes[0].required,policy==='gpu_required');
            const note=graphDiagnostics(doc,result.report).find(x=>x.code==='SCENE_AUTO');
            assert.equal(note?.target.root,['auto','default'].includes(policy)?'draw':undefined);
        }
    }
    const lens=JSON.parse(readFileSync(new URL('../examples/lens.lfxgraph',import.meta.url)));
    const result=compile(lens);
    assert.equal(result.effect.emitters[0].simulation_policy,'gpu_preferred');
    assert.equal(result.report.plan.routes[0].simulation,'gpu_candidate');
});

test('GPU physics always requires GPU, including scene-color liquid and emitters sharing a material',()=>{
    for(const physics of [{solver:'ballistic'},{solver:'liquid',resolution:8,surface_steps:5}]) {
        const doc=project('auto',physics);
        doc.nodes.push({id:'secondary',op:'emitter'},
            {id:'other',op:'render',in:{source:{ref:'secondary'},material:{ref:'glass'}}});
        const result=compile(doc),plan=result.report.plan;
        assert.deepEqual(plan.separate,['other']);
        assert.deepEqual(plan.routes.map(r=>r.required),[true,false]);
        assert.ok(plan.dispatches.some(d=>d.kernel==='LumenFXJsonPhysics'));
        assert.equal(plan.dispatches.some(d=>d.kernel==='LumenFXJsonMedium'),physics.solver==='liquid');
    }
    assert.throws(()=>compile(project('cpu_compatible',{solver:'ballistic'})),{code:'SIMULATION_POLICY',path:'nodes[1].in.source'});
    const doc=project('gpu_required');
    doc.nodes.at(-1).in.kind='beam';
    assert.throws(()=>compile(doc),{code:'SIMULATION_POLICY',path:'nodes[3].in.kind'});
    doc.nodes.at(-1).in.kind='ribbon';
    doc.nodes[0].in.capacity=257;
    assert.throws(()=>compile(doc),{code:'SIMULATION_POLICY'});
    doc.nodes[0].in.capacity=256;
    assert.equal(compile(doc).report.plan.routes[0].simulation,'gpu_candidate');
    doc.nodes[0].in.simulation_policy='unknown';
    assert.throws(()=>compile(doc),{code:'TYPE',path:'nodes[0].in.simulation_policy'});
});
