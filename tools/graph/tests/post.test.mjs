import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,postResponse,previewPost} from '../sdk.mjs';
import {zip} from '../zip.mjs';
const example=fileURLToPath(new URL('../examples/dusk.lfxgraph',import.meta.url));
const load=()=>JSON.parse(readFileSync(example));

test('post graph emits a host component with manager blending and separate pass weighting',()=>{
    const {post,report}=compile(load());
    assert.equal(report.plan.factory,'/Script/Engine.PostProcessComponent');
    assert.equal(report.plan.overrides.length,5);
    const s=postResponse(post);
    assert.ok(Math.abs(s.gamma[0]-1.2625)<1e-7);
    assert.ok(Math.abs(s.vignette-.7375*.75)<1e-7);
    assert.equal(s.fringe,6.75);
    assert.equal(s.grain,.3375);
    assert.equal(s.texel,1.75);
    const pixels=Uint8ClampedArray.from({length:16*10*4},(_,i)=>i%4===3?146:128);
    const processed=previewPost(post,pixels,16,10);
    assert.ok(processed[0]>processed[2]);
    assert.equal(processed[3],146);
    assert.ok(processed[0]<processed[352]);
    const off=compile(load(),{overrides:{blend:0}});
    assert.deepEqual(previewPost(off.post,pixels,16,10),pixels);
    assert.throws(()=>previewPost(post,pixels,8,10),RangeError);
    assert.throws(()=>zip(off),TypeError);
});

test('post graphs reject duplicate overrides, bad gamma, mixed outputs and automatic packaging',()=>{
    const d=load();
    d.nodes[1].in.gamma[1]=0;
    assert.throws(()=>compile(d),{code:'GAMMA'});
    d.nodes[1].in.gamma[1]=1;
    d.nodes.push({id:'extra',op:'optics',in:{source:{ref:'lens'}}});
    d.nodes[2].in.source={ref:'extra'};
    assert.throws(()=>compile(d),{code:'DUPLICATE_WRITE'});
    d.nodes.push({id:'point',op:'light'});
    assert.throws(()=>compile(d),{code:'OUTPUT'});
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    const rejected=spawnSync(process.execPath,[cli,'resources',example],{encoding:'utf8'});
    assert.equal(JSON.parse(rejected.stderr).code,'TARGET');
    assert.notEqual(rejected.status,0);
});
