import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,registry,materialSlots,materialSource,graphDiagnostics,shade,swatch,collapse} from '../sdk.mjs';
const file=path=>fileURLToPath(new URL('../'+path,import.meta.url));
const read=path=>JSON.parse(readFileSync(file('examples/'+path)));
const lens=()=>read('lens.lfxgraph'),sample=()=>read('lens-sample.json');
const ref=ref=>({ref});
const n=(id,op,input={})=>({id,op,in:input});
const graph=(nodes,input)=>({version:1,id:'study:multi',nodes:[n('src','emitter'),...nodes,
    n('mat','material',{mask:'texture',base_mode:'replace',...input}),n('draw','render',{source:ref('src'),material:ref('mat')})]});
const image=(...pixels)=>({width:pixels.length/4,height:1,pixels});
const white='lumenfx:textures/misc/white.png',normal='lumenfx:textures/misc/flat_normal.png';
const near=(a,b,e=1e-6)=>a.forEach((x,i)=>assert.ok(Math.abs(x-b[i])<=e,x+' ≠ '+b[i]));

test('CLI schema and registry expose the same typed texture slots, scene, view and light ports',()=>{
    const cli=cmd=>JSON.parse(execFileSync(process.execPath,[file('cli.mjs'),cmd],{maxBuffer:4*1024*1024}));
    const variants=cli('schema').properties.nodes.items.oneOf;
    const documented=op=>variants.find(x=>x.properties.op.const===op).properties.in;
    const table=cli('registry');
    assert.deepEqual(table.tex2d.ports.sampler.options,materialSlots);
    assert.deepEqual(documented('tex2d').properties.sampler.oneOf[0].enum,materialSlots);
    const slots=documented('material').properties.samplers;
    assert.equal(slots.additionalProperties,false);
    assert.deepEqual(Object.keys(slots.properties),materialSlots.slice(1));
    for(const op of ['scene_color','view_direction','refraction_offset','surface_light']) {
        assert.deepEqual(table[op],JSON.parse(JSON.stringify(registry[op])));
        assert.deepEqual(Object.keys(documented(op).properties),Object.keys(registry[op].ports));
    }
    assert.deepEqual(documented('surface_light').required,['view','light']);
});

test('unused bindings are pruned, legacy single-sampler snippets remain intact and shared taps cost once',()=>{
    const nodes=[n('v','uv'),n('a','tex2d',{uv:ref('v')}),n('b','tex2d',{uv:ref('v'),sampler:'Sampler0'}),
        n('mix','color_mix',{bottom:ref('a'),top:ref('b')})];
    const d=graph(nodes,{base:ref('mix'),samplers:{Sampler15:'study:textures/unread.png'}});
    const result=compile(d),m=result.effect.materials.mat;
    assert.deepEqual(m.textures,{Sampler0:white});
    assert.doesNotMatch(m.custom_glsl,/#version|uniform |Sampler15|void main/);
    assert.equal(m.scene_color,undefined);
    assert.deepEqual(result.report.dependencies,[white]);
    assert.equal(result.report.plan.materials.mat.textureReads,4);
    const issue=graphDiagnostics(d,result.report).find(x=>x.code==='UNUSED_SAMPLER');
    assert.equal(issue.target.root,'mat');
    assert.equal(issue.target.port,'samplers');
    d.nodes.find(e=>e.id==='b').in.sampler='Sampler15';
    const live=compile(d);
    assert.deepEqual(live.report.dependencies,[white,'study:textures/unread.png']);
    assert.equal(live.report.plan.materials.mat.textureReads,8);
    assert.match(live.effect.materials.mat.custom_glsl,/^#version 330\nuniform sampler2D Sampler0;\nuniform sampler2D Sampler15;/);
    assert.doesNotMatch(live.effect.materials.mat.custom_glsl,/MaterialView|EffectView|LfxSceneColor/);
    assert.throws(()=>shade(live),{code:'SHADE',path:'textures.Sampler15'});
    near(shade(live,{textures:{Sampler15:image(0,.4,1,.6)}}).color,[.5,.7,1,.8]);
});

test('material defaults, dependencies, line numbers, nested graph extraction and full shader flags agree',()=>{
    const d=lens(),r=compile(d),summary=r.report.plan.materials.lens;
    assert.deepEqual(r.effect.materials.lens.textures,{Sampler0:white,Sampler1:normal});
    assert.equal(summary.samplerCount,3);
    assert.equal(summary.textureReads,12);
    assert.equal(r.effect.materials.lens.scene_color,true);
    const ir=r.materialPrograms.lens.ir;
    const src=r.effect.materials.lens.custom_glsl.split('\n');
    for(const step of ir) {
        assert.equal(materialSource(d,r,'lens',step.line).root,step.node);
        assert.equal(materialSource(d,r,'lens',step.lastLine).root,step.node);
        assert.match(src[step.lastLine-1],/^(vec[234]|float) lfxM\d+ = /);
    }
    const grouped=collapse(d,['offset','background'],'LensPass').project;
    const nested=compile(grouped),step=nested.materialPrograms.lens.ir.find(x=>x.op==='scene_color');
    assert.deepEqual(nested.effect,r.effect);
    assert.deepEqual(materialSource(grouped,nested,'lens',step.line).members,[{module:'LensPass',id:'background'}]);
    const one=sample(),two=sample();
    delete two.textures;
    assert.notDeepEqual(shade(r,one).color,shade(r,two).color);
    assert.notDeepEqual(swatch(r,one,9,6).pixels,swatch(compile(d,{overrides:{ior:1}}),one,9,6).pixels);
});

test('invalid slot names, missing images and type errors identify the affected field',()=>{
    const d=lens(),material=d.nodes.find(x=>x.id==='lens').in;
    const bump=d.nodes.findIndex(x=>x.id==='bump');
    for(const name of ['Sampler0','Sampler16','Scene','LfxSceneColor','sampler1']) {
        material.samplers={[name]:normal};
        assert.throws(()=>compile(d),{code:'SAMPLER'});
    }
    material.samplers={Sampler1:'example:textures/../oops.png'};
    assert.throws(()=>compile(d),{code:'TYPE'});
    material.samplers={};
    assert.throws(()=>compile(d),{code:'SAMPLER',path:'nodes['+bump+'].in.sampler'});
    d.nodes[bump].in.sampler='Sampler1;discard;';
    assert.throws(()=>compile(d),{code:'TYPE'});
    const r=compile(lens()),o=sample();
    assert.throws(()=>shade(r),{code:'SHADE',path:'scene'});
    assert.throws(()=>shade(r,{...o,cameraRight:[0,1,0]}),{code:'SHADE',path:'cameraRight'});
    assert.throws(()=>shade(r,{...o,texture:o.textures.Sampler0}),{code:'SHADE',path:'texture'});
    assert.throws(()=>shade(r,{...o,textures:{Sampler7:image(1,1,1,1)}}),{code:'SHADE',path:'textures'});
    assert.throws(()=>shade(r,{...o,screen:[1]}),{code:'SHADE',path:'screen'});
    assert.throws(()=>shade(r,{...o,exposure:0}),{code:'SHADE',path:'exposure'});
    assert.throws(()=>shade(r,{...o,scene:{...o.scene,encoding:'unknown'}}),{code:'SHADE',path:'scene.encoding'});
    assert.throws(()=>shade(r,{...o,scene:image(1,NaN,0,1)}),{code:'SHADE',path:'scene'});
});

test('scene coordinates ignore local UV when screen is supplied and use host orientation and encoded filtering',()=>{
    const uv=compile(graph([n('scene','scene_color',{offset:[0,.3]})],{base:ref('scene')}));
    const scene={width:1,height:2,encoding:'capture',pixels:[.4,.2,.1,.6, .6,.8,.15,1]};
    const args={scene,exposure:.5,screen:[.5,.5]};
    const up=shade(uv,args).color;
    near(up,[5*.6**4,5*.8**4,5*.15**4,1]);
    near(shade(uv,{...args,uv:[0,1]}).color,up);
    near(shade(uv,{...args,flipY:true}).color,[5*.4**4,5*.2**4,5*.1**4,.6]);
    near(shade(uv,{...args,screen:[.3,.2]}).color,[5*.5**4,5*.5**4,5*.125**4,.8]);
    const lensGraph=lens(),sampleOptions=sample();
    const flat=shade(compile(lensGraph,{overrides:{ior:1}}),sampleOptions);
    near(flat.steps.find(x=>x.op==='refraction_offset').value,[0,0]);
});

test('the scene sampler is charged to the shared slot budget and every active view reference is bounded',()=>{
    const taps=[],samplers={};
    for(let i=1;i<=15;i++) {
        const name='Sampler'+i;
        samplers[name]=white;
        taps.push(n('tap'+i,'tex2d',{sampler:name,uv:[.5,.5],filter:'nearest'}));
        if(i>1)taps.push(n('blend'+i,'color_mix',{bottom:ref(i===2?'tap1':'blend'+(i-1)),top:ref('tap'+i)}));
    }
    const full=graph(taps,{base:ref('blend15'),samplers}),r=compile(full);
    assert.equal(r.report.plan.materials.mat.samplerCount,16);
    assert.ok(graphDiagnostics(full,r.report).some(x=>x.code==='MATERIAL_PRESSURE'&&x.used===16));
    const over=graph([...taps,n('scene','scene_color'),n('mix','color_mix',{bottom:ref('blend15'),top:ref('scene')})],
        {base:ref('mix'),samplers});
    assert.throws(()=>compile(over),{code:'SAMPLER_BUDGET'});
    const light=graph([n('lamp','surface_light',{view:[0,0,1]})],{base:ref('lamp')});
    assert.throws(()=>compile(light),{code:'TYPE',path:'nodes[1].in.light'});
    light.nodes[1].in.light=[0,0,-1];
    near(shade(compile(light)).color,[.06,.06,.06,1]);
});
