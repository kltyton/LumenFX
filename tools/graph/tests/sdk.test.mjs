import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createCompiler} from '../sdk.mjs';
import {archive} from '../archive.mjs';
test('cache separates parameters and insulates cached results from later edits',()=>{
    const d=JSON.parse(readFileSync(new URL('../examples/boids.lfxgraph',import.meta.url)));
    const c=createCompiler(1);
    const original=c.compile(d);
    const zip=archive(original,{pack:{description:'example'}});
    original.effect.emitters[0].rate=777;
    assert.deepEqual(archive(c.compile(d),{pack:{description:'example'}}),zip);
    assert.equal(c.compile(d,{overrides:{rate:65}}).effect.emitters[0].rate,65);
    assert.deepEqual(c.stats(),{size:1,hits:1,misses:2});
    assert.equal(c.compile(d).effect.emitters[0].rate,24);
    c.clear();
    assert.equal(c.stats().size,0);
});
