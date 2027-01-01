import test from 'node:test';
import assert from 'node:assert/strict';
import {compareKernelCache,readKernelCache} from '../kernel-cache.mjs';
import {compile} from '../compiler.mjs';
import {stepKernel} from '../kernel.mjs';
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';

const digest=data=>createHash('sha256').update(data).digest();
const {kernel,reference}=compile(JSON.parse(readFileSync(new URL('../examples/wave.lfxgraph',import.meta.url))));
function seal(data) {
    data.set(digest(data.subarray(0,-32)),data.length-32);
    return data;
}
function fixture() {
    const count=kernel.count;
    const data=Buffer.alloc(88+3*16*count+1).subarray(1);
    [0x434b464c,1,count,kernel.steps,2,60].forEach((x,i)=>data.writeUInt32LE(x,i*4));
    data.set(digest(kernel.opengl),24);
    let state=new Float32Array(count*4);
    state[4*Math.floor(count/2)]=1;
    for(let f=0;f<3;f++) {
        state.forEach((x,i)=>data.writeFloatLE(x,56+f*count*16+4*i));
        state=stepKernel(reference,state,{time:f/60,delta:1/60/kernel.steps});
    }
    return seal(data);
}
test('offline frame cache preserves intermediates and detects a recovered transient',async()=>{
    const bytes=fixture();
    const states=await readKernelCache(bytes,kernel);
    assert.equal(compareKernelCache(reference,states).maxError,0);
    states[1][0]=0.25;
    const report=compareKernelCache(reference,states);
    assert.equal(report.worstFrame,1);
    assert.equal(report.maxError,0.25);
});
test('reject damaged or incompatible input before replacing the current timeline',async()=>{
    const data=fixture();
    await assert.rejects(readKernelCache(data,{...kernel,opengl:'changed'}),/不匹配/);
    await assert.rejects(readKernelCache(data.subarray(1),kernel));
    data[85]^=1;
    await assert.rejects(readKernelCache(data,kernel),/损坏/);
    await assert.rejects(readKernelCache(seal(data),kernel),/初始/);
    const nonfinite=fixture();
    nonfinite.writeFloatLE(Infinity,56+kernel.count*16);
    await assert.rejects(readKernelCache(seal(nonfinite),kernel),/数值/);
});
