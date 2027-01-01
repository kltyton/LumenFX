import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile} from '../sdk.mjs';
import {bitmapBytes} from '../bitmap.mjs';
import {createShader,previewBytes} from '../shade.mjs';

const lens=compile(JSON.parse(readFileSync(new URL('../examples/lens.lfxgraph',import.meta.url))));
const linear=x=>x<=.04045?x/12.92:((x+.055)/1.055)**2.4;
test('preview byte maps match raw float textures and linear scene inputs across exposure and time',()=>{
    const rgba=Uint8ClampedArray.of(31,156,210,0,255,0,8,1,1,128,64,85,96,16,17,255);
    const texture=previewBytes(2,2,rgba);
    const asFloat=scene=>({width:2,height:2,pixels:Float32Array.from(rgba,(v,i)=>
        scene&&i%4!==3?linear(v/255):v/255)});
    const scene=asFloat(true),tex=asFloat(false);
    rgba.fill(0);
    for(const exposure of [.01,1,5])for(const time of [0,1.37]) {
        const common={time,exposure};
        const a=createShader(lens,{...common,scene:texture,textures:{Sampler0:texture,Sampler1:texture}});
        const b=createShader(lens,{...common,scene,textures:{Sampler0:tex,Sampler1:tex}});
        for(const uv of [[.25,.25],[.75,.75],[.63,.48],[.5,.5],[0,1]]) {
            assert.deepEqual(a.at(uv,true),b.at(uv,true));
        }
    }
    assert.throws(()=>previewBytes(1,2,rgba),{code:'SHADE'});
    assert.throws(()=>previewBytes(1,1,new Float32Array(4)),{code:'SHADE'});
    assert.throws(()=>createShader(lens,{scene:{...texture}}),{code:'SHADE'});
    assert.throws(()=>createShader(lens,{scene,texture:{width:1,height:1,pixels:[0,0,NaN,1]}}),{code:'SHADE'});
});
test('fallback identifies transparency without claiming lossless canvas reads',t=>{
    const data=Uint8ClampedArray.of(200,42,17,0);
    globalThis.document={createElement:()=>({getContext:k=>k==='2d'?{
        drawImage(){},getImageData:()=>({data})}:null})};
    t.after(()=>delete globalThis.document);
    assert.equal(bitmapBytes({width:1,height:1}).approximate,true);
    data[3]=255;
    assert.equal(bitmapBytes({width:1,height:1}).approximate,false);
});
