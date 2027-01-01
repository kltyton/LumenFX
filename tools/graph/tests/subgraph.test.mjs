import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,collapse,expand,describe,smoothKeys,sample,createCompiler} from '../sdk.mjs';
const file=name=>fileURLToPath(new URL('../examples/'+name+'.lfxgraph',import.meta.url));
const load=(name='duet')=>JSON.parse(readFileSync(file(name)));
const get=(doc,id)=>doc.nodes.find(n=>n.id===id);

test('linked modules share a definition while keeping overrides independent and source immutable',()=>{
    const doc=load(),original=structuredClone(doc),cache=createCompiler();
    const result=cache.compile(doc,{overrides:{pace:2}});
    const [lead,echo]=result.effect.emitters;
    assert.equal(lead.bursts.at(-1).time,1);
    assert.equal(echo.bursts.at(-1).time,1.25);
    assert.equal(result.report.instances.length,2);
    assert.equal(describe(doc,doc.nodes[0]).output,'emitter');
    assert.deepEqual(doc,original);
    assert.ok(!JSON.stringify(result.effect).includes('Chorus'));
    get(doc.modules.Chorus,'beat').in.repeat=3;
    assert.deepEqual(cache.compile(doc).effect.emitters.map(e=>e.bursts.length),[3,3]);
    const detached=expand(doc,{only:'low'}).project;
    get(detached.modules.Chorus,'beat').in.repeat=2;
    assert.deepEqual(compile(detached).effect.emitters.map(e=>e.bursts.length),[2,3]);
    assert.equal(get(detached,'low_rhythm').in.speed,1.6);
    assert.equal(get(detached,'low').in.source.ref,'echo');
});

test('collapse and re-expand preserve shader, solver, force field, collision route and native profile outputs',()=>{
    for(const [name,selection] of [
        ['boids',['flock','glow','shine']],['signal',['tempo','phase','pulse']],
        ['whorl',['wind','rise','blend','flow']],['impact',['gravity','free','hit']],
        ['bronze',[load('bronze').nodes[0].id]],['dusk',[load('dusk').nodes[0].id]]
    ]) {
        const doc=load(name), initial=compile(doc);
        const linked=collapse(doc,selection,'Branch').project;
        for(const result of [compile(linked),compile(expand(linked).project)]) {
            for(const key of ['effect','surface','post','assets'])assert.deepEqual(result[key],initial[key],name+' '+key);
        }
    }
    const doc=load();
    doc.nodes.push({id:'high_beat',op:'number'});
    const {instances}=compile(doc).report;
    assert.equal(instances[0].nodes.beat,'high_beat_2');
});
test('boundary validation prevents capture, recursion and excessive inlining and retains source diagnostics',()=>{
    const fails=(code,fn,path)=>{
        const doc=load();fn(doc,doc.modules.Chorus);
        assert.throws(()=>compile(doc),err=>err.code===code&&(!path||path.test(err.path)));
    };
    fails('MODULE',(d,m)=>m.nodes[0].op='subgraph');
    fails('MODULE',(d,m)=>m.output='beat');
    fails('PORT',d=>get(d,'low').in.launch.ref='soft');
    fails('PORT',d=>delete get(d,'low').in.launch);
    fails('TYPE',d=>get(d,'low').in['@speed']=3);
    fails('MODULE',d=>get(d,'low').in.other=4);
    fails('CYCLE',d=>{get(d,'low').in.launch.ref='high';get(d,'high').in.launch.ref='low';});
    fails('TIME',(d,m)=>get(m,'beat').in.repeat=8,/^instance[.]high[.]Chorus[.]fire/);
    fails('SIZE',d=>{for(let i=0;i<700;i++)d.nodes.push({...d.nodes[0],id:'n'+i});});
    assert.throws(()=>collapse(load('boids'),['drift','shine'],'wrong'),{code:'MODULE'});
    assert.throws(()=>collapse(load('boids'),['fireflies'],'root'),{code:'MODULE'});
    const d=load();d.parameters.pace.max=3;
    assert.throws(()=>compile(d,{overrides:{pace:2.5}}),{code:'TYPE'});
});

test('CLI expansion is an ordinary graph and keeps host parameters',()=>{
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    const flat=JSON.parse(execFileSync(process.execPath,[cli,'expand',file('duet')]));
    assert.ok(!flat.modules&&!flat.nodes.some(n=>n.op==='subgraph'));
    assert.deepEqual(compile(flat,{overrides:{pace:1.75}}).effect,compile(load(),{overrides:{pace:1.75}}).effect);
});

test('nonuniform Hermite smoothing preserves each key and stays within monotone segment bounds',()=>{
    const keys=[0,2,2,-1,1].map((value,i)=>({value,time:[0,.2,.3,.7,1][i]}));
    const smooth=smoothKeys(keys);
    assert.ok(keys.every(k=>!k.interpolation));
    assert.equal(smooth[3].arrive,0);
    for(const [i,k] of keys.entries()) {
        assert.equal(sample(smooth,k.time),k.value);
        if(!i)continue;
        const prev=keys[i-1];
        for(let j=1;j<100;j++) {
            const v=sample(smooth,prev.time+(k.time-prev.time)*j/100);
            assert.ok(v>=Math.min(prev.value,k.value)-1e-10&&v<=Math.max(prev.value,k.value)+1e-10);
        }
    }
});
