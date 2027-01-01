import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile} from '../sdk.mjs';

test('camera and scene fixture controls keep independent images, reject missing backgrounds and restore individual slots',async t=>{
    const read=file=>readFileSync(new URL('../'+file,import.meta.url),'utf8');
    const fields=new Map(),frames=[],queue=[];
    const html=read('index.html');
    const file=name=>({type:'image/png',size:100,name});
    class Field {
        width=12;height=10;children=[];style={};value='';textContent='';
        append(x){this.children.push(x);}
        replaceChildren(...items){this.children=items;this.value=items[0]?.value??'';}
        getContext(){
            return {createImageData:(w,h)=>({data:new Uint8ClampedArray(w*h*4)}),putImageData:p=>frames.push(p.data),
                clearRect(){},drawImage(){},getImageData:()=>({data:new Uint8Array([31,156,210,255])})};
        }
    }
    const get=id=>{
        assert.ok(html.includes('id="'+id+'"'),id);
        if(!fields.has(id))fields.set(id,new Field());
        return fields.get(id);
    };
    const flush=()=>{while(queue.length)queue.shift()();return frames.at(-1);};
    const load=name=>get('mat-image').onchange({target:{files:[file(name)]}});
    const pick=name=>{get('mat-slot').value=name;get('mat-slot').onchange();};
    globalThis.document={getElementById:get,createElement:()=>new Field()};
    globalThis.Option=class{constructor(label,value){this.value=value;}};
    globalThis.requestAnimationFrame=fn=>queue.push(fn);
    globalThis.createImageBitmap=async()=>({width:1,height:1,close(){}});
    t.after(()=>{for(const name of ['document','Option','requestAnimationFrame','createImageBitmap'])delete globalThis[name];});
    const {showMaterial}=await import('../material-view.mjs');
    const d=JSON.parse(read('examples/lens.lfxgraph'));
    get('material-tools').open=true;
    showMaterial(compile(d),()=>{});
    assert.deepEqual(get('mat-slot').children.map(x=>x.value),['Scene','Sampler0','Sampler1']);
    assert.match(get('mat-error').textContent,/背景/);
    assert.equal(frames.length,0);
    get('mat-demo').onclick();
    const first=flush();
    assert.ok(first.some(x=>x>0));
    assert.match(get('mat-binding').textContent,/示意背景/);
    pick('Sampler1');
    await load('normal.png');
    assert.notDeepEqual(flush(),first);
    assert.match(get('mat-binding').textContent,/normal.png/);
    get('mat-clear').onclick();
    assert.deepEqual(flush(),first);
    const late=load('discard.png');
    pick('Sampler0');
    await late;
    pick('Sampler1');
    assert.doesNotMatch(get('mat-binding').textContent,/discard/);
    get('mat-inputs').value='{"cameraRight":[0,1,0],"cameraUp":[-1,0,0],"position":[0.3,0.2,-1]}';
    get('mat-inputs').onchange();
    assert.notDeepEqual(flush(),first);
    pick('Scene');
    await load('window.png');
    assert.match(get('mat-binding').textContent,/window.png/);
    assert.notDeepEqual(flush(),first);
    get('mat-clear').onclick();
    assert.match(get('mat-error').textContent,/背景/);
    showMaterial(null);
    assert.equal(get('material-tools').hidden,true);
    const cli=read('cli.mjs');
    assert.ok(cli.includes("'lens'")&&cli.includes("'material-interface.mjs'"));
    assert.ok(html.includes('value="lens"'));
});
