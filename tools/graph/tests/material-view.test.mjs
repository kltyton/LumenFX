import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile} from '../sdk.mjs';

test('offline material controls draw pixels, trace a source, invalidate stale frames and recover from invalid input',async t=>{
    const read=file=>readFileSync(new URL('../'+file,import.meta.url),'utf8');
    const html=read('index.html'),source=read('material-view.mjs');
    for(const [,id] of source.matchAll(/\$\('([^']+)'\)/g))assert.ok(html.includes('id="'+id+'"'),id);
    const frames=[],queue=[];
    class Field {
        style={};children=[];value='';textContent='';width=8;height=8;
        getBoundingClientRect(){return {left:0,top:0,width:16,height:16};}
        append(child){this.children.push(child);}
        replaceChildren(...options){this.children=options;this.value=options[0]?.value??'';}
        getContext(){
            return {createImageData:(w,h)=>({data:new Uint8ClampedArray(4*w*h)}),putImageData:p=>frames.push(p.data),clearRect:()=>{}};
        }
    }
    const fields=new Map();
    const get=id=>{
        if(!fields.has(id))fields.set(id,new Field());
        return fields.get(id);
    };
    globalThis.document={getElementById:get,createElement:()=>new Field()};
    globalThis.Option=class{constructor(label,value){this.value=value;}};
    globalThis.requestAnimationFrame=fn=>queue.push(fn);
    t.after(()=>{delete globalThis.document;delete globalThis.Option;delete globalThis.requestAnimationFrame;});
    const flush=()=>{while(queue.length)queue.shift()();};
    const {showMaterial}=await import('../material-view.mjs');
    const result=compile(JSON.parse(read('examples/pearl.lfxgraph')));
    get('material-tools').open=true;
    let picked;
    showMaterial(result,id=>{picked=id;});
    assert.equal(get('mat-name').value,'pearl');
    flush();
    assert.equal(frames.length,1);
    assert.ok(frames[0].some((v,i)=>i%4!==3&&v!==0));
    const color=get('mat-color').textContent;
    get('mat-canvas').onclick({clientX:2,clientY:12});
    assert.notEqual(get('mat-color').textContent,color);
    get('mat-trace').children.find(x=>x.textContent.includes('image')).onclick();
    assert.equal(picked,'image');
    get('clock').value='2';
    get('mat-sync').onclick();
    get('mat-mode').value='alpha';
    get('mat-mode').onchange();
    flush();
    assert.equal(frames.length,2);
    assert.ok(frames[1].every((v,i)=>i%4===3||v===frames[1][i-i%4]));
    assert.equal(get('mat-seconds').textContent,'2.00 s');
    get('mat-inputs').value='{"color":"bad"}';
    get('mat-inputs').onchange();
    assert.match(get('mat-error').textContent,/color/);
    get('mat-inputs').value='{}';
    get('mat-inputs').onchange();
    assert.equal(get('mat-error').textContent,'');
    showMaterial(null);
    flush();
    assert.equal(frames.length,2);
    assert.equal(get('material-tools').hidden,true);
});
