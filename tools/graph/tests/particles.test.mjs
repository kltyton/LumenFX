import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,registry,schema,createParticlePreview} from '../sdk.mjs';

const raw=JSON.parse(readFileSync(new URL('../examples/boids.lfxgraph',import.meta.url)));
const example=compile(raw).effect;
const frame=overrides=>createParticlePreview({emitters:[{...example.emitters[0],...overrides}]});

test('identity and state survive new births, arbitrary scrubbing and independent previews',()=>{
    const sample=frame({});
    const tracked=sample(1).at(-1).track;
    const find=t=>sample(t).find(p=>p.track.id===tracked.id).state;
    const state=find(2);
    assert.deepEqual(state,tracked.at(2));
    assert.deepEqual(find(.5),tracked.at(.5));
    assert.deepEqual(find(2),state);
    assert.deepEqual(frame({})(2).at(-1).state,state);
    assert.equal(tracked.at(0),null);
    assert.equal(tracked.at(tracked.death),null);
    assert.equal(tracked.path().length,33);
});

test('declining rates stop creating new samples without removing living particles',()=>{
    const sample=frame({loop:false,delay:1,duration:2,rate:{keys:[
        {time:0,value:20,interpolation:'constant'},{time:.5,value:0}
    ]}});
    assert.equal(sample(.98).length,0);
    assert.equal(sample(1.5).length,10);
    assert.equal(sample(2.5).length,20);
    assert.equal(sample(3.5).length,20);
    assert.equal(sample(7).length,0);
});

test('looped bursts have distinct identities and respect probability, capacity and bounds',()=>{
    const sample=frame({rate:0,delay:.2,duration:1,loop:true,max_particles:5,
        bursts:[{time:.3,count:3,probability:1},{time:.4,count:3,probability:0}]});
    assert.equal(sample(.45).length,0);
    assert.equal(sample(1.4).length,3);
    const ids=sample(1.5).map(p=>p.track.id);
    assert.equal(new Set(ids).size,5);
    assert.ok(ids.some(id=>id.includes('B0.1.')));
    assert.ok(ids.every(id=>!id.includes('B1.')));
    assert.equal(frame({max_particles:65536,rate:1e6})(5).length,512);
    assert.throws(()=>sample(11),RangeError);
});

test('analytic tracking exposes acceleration, size and independent birth windows',()=>{
    const sample=frame({rate:1,shape:{type:'point'},acceleration:[1,-2,0],start_speed:2,
        width:.25,size_over_life:{keys:[{time:0,value:1},{time:1,value:3}]}});
    const {track}=sample(1)[0];
    const state=track.at(3);
    assert.deepEqual(state.position,[2,0,0]);
    assert.deepEqual(state.velocity,[2,-2,0]);
    assert.equal(state.width,.5);
    assert.equal(state.fraction,.5);
});

test('registry and schema CLI exports round-trip and expose every SDK operation and port',()=>{
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    const read=command=>JSON.parse(execFileSync(process.execPath,[cli,command],{encoding:'utf8'}));
    const nodes=read('registry'),format=read('schema');
    assert.deepEqual(nodes,JSON.parse(JSON.stringify(registry)));
    assert.deepEqual(format,JSON.parse(JSON.stringify(schema())));
    const variants=format.properties.nodes.items.oneOf;
    assert.equal(variants.length,Object.keys(nodes).length);
    for(const variant of variants) {
        const op=variant.properties.op.const;
        assert.deepEqual(Object.keys(variant.properties.in.properties),Object.keys(nodes[op].ports));
    }
});
