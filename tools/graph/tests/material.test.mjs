import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import {execFileSync} from 'node:child_process';
import {compile,createCompiler,registry,schema,capabilities,materialNodes,materialLimits,shade,swatch,
    createShader,materialSource,graphDiagnostics,collapse,expand,compatible} from '../sdk.mjs';

const ref=ref=>({ref});
const node=(id,op,input={})=>({id,op,in:input});
const make=(inputs,...nodes)=>({version:1,id:'study:surface',nodes:[
    node('pool','emitter'),...nodes,node('paint','material',{base_mode:'replace',mask:'texture',...inputs}),
    node('draw','render',{source:ref('pool'),material:ref('paint')})]});
const example=()=>JSON.parse(readFileSync(new URL('../examples/pearl.lfxgraph',import.meta.url)));
const close=(values,expected,eps=1e-6)=>{
    assert.equal(values.length,expected.length);
    values.forEach((v,i)=>assert.ok(Math.abs(v-expected[i])<eps,v+' vs '+expected[i]));
};

test('typed ports, schema and CLI agree on the authoring/runtime boundary',()=>{
    const variants=schema().properties.nodes.items.oneOf;
    for(const [op,spec] of Object.entries(materialNodes)) {
        assert.equal(registry[op],spec);
        assert.ok(capabilities().families.material.ops.includes(op));
        const inputs=variants.find(n=>n.properties.op.const===op).properties.in;
        for(const [k,p] of Object.entries(spec.ports))if(/^fragment[234]$/.test(p.type))
            assert.equal(inputs.properties[k].oneOf[0].minItems,Number(p.type.at(-1)));
    }
    assert.equal(compatible('vec3','fragment3'),true);
    assert.equal(compatible('rgba','fragment4'),true);
    assert.equal(compatible('color','fragment4'),false);
    assert.equal(compatible('fragment2','fragment3'),false);
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    const file=fileURLToPath(new URL('../examples/pearl.lfxgraph',import.meta.url));
    const run=cmd=>JSON.parse(execFileSync(process.execPath,[cli,cmd,file]));
    const result=compile(example());
    assert.deepEqual(run('shade'),JSON.parse(JSON.stringify(shade(result))));
    const emitted=run('emit');
    assert.deepEqual(emitted,result.effect);
    assert.equal(emitted.materialPrograms,undefined);
    assert.match(emitted.materials.pearl.custom_glsl,/texelFetch\(uTex/);
    assert.doesNotMatch(emitted.materials.pearl.custom_glsl,/Sampler1|#version|uniform |void main/);
    assert.equal(result.report.plan.materials.pearl.textureReads,4);
    assert.equal(result.report.plan.materials.pearl.sourceBytes,emitted.materials.pearl.custom_glsl.length);
});
test('dead vector operands do not sample a texture and explicit base selection keeps legacy samplers separate',()=>{
    const doc=make({base:ref('packed')},
        node('tap','tex2d',{uv:[0,.5]}),node('rgb','color_rgb',{color:ref('tap')}),
        node('v','vector_op',{mode:'normalize',a:[0,2,0],b:ref('rgb')}),
        node('packed','color_rgba',{rgb:ref('v')}));
    const result=compile(doc);
    close(shade(result).color,[0,1,0,1]);
    assert.equal(result.report.plan.materials.paint.textureReads,0);
    assert.doesNotMatch(result.effect.materials.paint.custom_glsl,/texelFetch/);
    const twins=make({});
    twins.nodes[1].in={};
    twins.nodes.push(node('twin','material',{base:[1,1,1,1]}),
        node('draw2','render',{source:ref('pool'),material:ref('twin')}));
    const {effect}=compile(twins);
    assert.match(effect.materials.paint.custom_glsl,/texture\(uTex, vUv\)/);
    assert.match(effect.materials.twin.custom_glsl,/texelFetch/);
    assert.deepEqual(effect.emitters.map(e=>e.material),['paint','twin']);
});

test('separate texture axes preserve inherited wrap and isolate edge taps',()=>{
    const texture={width:2,height:2,pixels:[0,0,1,.2, 1,0,.5,.4, 0,1,.25,.6, 1,1,0,.8]};
    const graph=(mode)=>compile(make({base:ref('tap')},node('uv','uv'),
        node('tap','tex2d',{uv:ref('uv'),...mode})));
    const point=(uv,wrap,wrap_y)=>shade(graph({wrap,wrap_y,filter:'nearest'}),{uv,texture}).color;
    close(point([1.1,1.1],'repeat','clamp'),[0,1,.25,.6]);
    close(point([1.1,1.1],'mirror','repeat'),[1,0,.5,.4]);
    close(point([-.1,-.1],'mirror','inherit'),[0,0,1,.2]);
    close(shade(graph({wrap:'repeat',wrap_y:'clamp'}),{uv:[0,0],texture}).color,[.5,0,.75,.3]);
    close(shade(graph({wrap:'clamp',wrap_y:'repeat'}),{uv:[0,0],texture}).color,[0,.5,.625,.4]);
    assert.throws(()=>graph({wrap_y:'invalid'}),{code:'TYPE'});
});

test('sRGB transfer precedes filtering, alpha stays linear, wrap and axis order are explicit',()=>{
    const texture={width:2,height:2,pixels:[0,0,1,.2, 1,0,.5,.4, 0,1,.25,.6, 1,1,0,.8]};
    const graph=(config={})=>compile(make({base:ref('lookup')},node('uv','uv'),
        node('lookup','tex2d',{uv:ref('uv'),decode:'srgb',...config})));
    const center=shade(graph(),{texture});
    close(center.color,[.5,.5,(1+.21404114+.05087609)/4,.5]);
    const point=(uv,wrap)=>shade(graph({wrap,filter:'nearest',decode:'raw'}),{uv,texture}).color;
    close(point([1.1,.9],'repeat'),[0,1,.25,.6]);
    close(point([1.1,.9],'clamp'),[1,1,0,.8]);
    close(point([-.1,.1],'mirror'),[0,0,1,.2]);
    close(point([-.1,.1],'repeat'),[1,0,.5,.4]);
    const transfer=compile(make({base:ref('encoded')},
        node('linear','transfer',{color:[.015,.26,.95,.123]}),
        node('encoded','transfer',{color:ref('linear'),convert:'linear_to_srgb'})));
    close(shade(transfer).color,[.015,.26,.95,.123]);
    assert.throws(()=>shade(graph(),{texture:{...texture,pixels:[1]}}),{code:'SHADE',path:'texture'});
    assert.throws(()=>shade(graph(),{time:Infinity}),{code:'SHADE',path:'time'});
});

test('straight source-over, gain and premultiplication apply once, raw alpha never receives gain',()=>{
    const result=compile(make({base:ref('col'),gain:2,alpha:.5,blend:'premultiplied'},
        node('col','color_mix',{bottom:[1,0,0,.5],top:[0,0,1,.5],weight:1,mode:'over'})));
    close(shade(result).color,[.25,0,.5,.375]);
    const empty=compile(make({base:ref('col')},node('col','color_mix',{bottom:[1,0,0,0],top:[0,0,1,0],mode:'over'})));
    close(shade(empty).color,[0,0,0,0]);
    const literals=compile(make({base:ref('c'),base_mode:'multiply'},node('c','rgba',{r:.25,g:.8,b:.3,a:.5})));
    close(shade(literals,{color:[.5,.2,1,.4],texture:{width:1,height:1,pixels:[1,1,.5,.5]}}).color,[.125,.16,.15,.1]);
    assert.equal(literals.report.plan.materials.paint.textureReads,4);
});

test('tangent normals are finite at zero, recover positive Z and flip green before the dot product',()=>{
    const normal=(color,flip_y=false)=>compile(make({base:ref('color'),alpha:ref('strength')},
        node('n','unpack_normal',{encoding:'rg',color,flip_y}),node('color','color_rgba',{rgb:ref('n')}),
        node('strength','facing',{normal:ref('n'),direction:[0,1,0]})));
    close(shade(normal([.5,.8,.99,1])).color,[0,.6,.8,.6]);
    close(shade(normal([.5,.8,.99,1],true)).color,[0,-.6,.8,0]);
    const zero=compile(make({base:ref('color')},node('n','vector_op',{a:[0,0,0],mode:'normalize'}),
        node('color','color_rgba',{rgb:ref('n')})));
    close(shade(zero).color,[0,0,1,1]);
});

test('fragment curves reuse gradient, constant and cubic editor data and locate precision collisions',()=>{
    const keys=[{time:0,value:0,interpolation:'constant'},{time:.5,value:.5,leave:2,interpolation:'cubic'},{time:1,value:1}];
    const graph=make({base:ref('gradient'),alpha:ref('ramp')},node('time','channel'),
        node('keys','curve_keys',{keys}),node('ramp','curve_at',{keys:ref('keys'),t:ref('time')}),
        node('stops','gradient_stops',{stops:[{time:0,color:[0,1,0,.5]},{time:1,color:[1,0,1,.5]}]}),
        node('gradient','gradient_at',{t:ref('time'),stops:ref('stops')}));
    const result=compile(graph);
    close(shade(result,{time:.25}).color,[.25,.75,.25,0]);
    close(shade(result,{time:.5}).color,[.5,.5,.5,.25]);
    close(shade(result,{time:.75}).color,[.75,.25,.75,.4375]);
    keys[2].time=.5000000001;
    assert.throws(()=>compile(graph),{code:'MATERIAL_KEYS',path:'nodes[3].in.keys'});
    graph.nodes[2].in.keys=Array.from({length:33},(_,i)=>({time:i/32,value:i}));
    assert.throws(()=>compile(graph),{code:'MATERIAL_KEYS'});
});

test('source map, subgraphs, parameter overrides, time, cache and linear floating swatches stay coherent',()=>{
    const d=example(),c=createCompiler();
    const collapsed=collapse(d,['refract','image'],'Lookup').project;
    const result=c.compile(collapsed);
    assert.deepEqual(result.effect,c.compile(expand(collapsed).project).effect);
    const step=shade(result).steps.find(s=>s.op==='tex2d');
    const target=materialSource(collapsed,result,'pearl',step.lastLine);
    assert.deepEqual(target.members,[{module:'Lookup',id:'image'}]);
    assert.equal(materialSource(collapsed,result,'pearl',50000),null);
    const sample=swatch(result,{time:1},6,5);
    assert.equal(sample.pixels.length,120);
    assert.ok(sample.pixels.every(Number.isFinite));
    const changed=c.compile(collapsed,{overrides:{spin:110}});
    assert.notDeepEqual(sample.pixels,swatch(changed,{time:1},6,5).pixels);
    assert.notDeepEqual(sample.pixels,swatch(result,{time:2},6,5).pixels);
    result.materialPrograms.pearl.ir.length=0;
    assert.deepEqual(swatch(c.compile(collapsed),{time:1},6,5),sample);
    assert.equal(c.stats().hits,1);
});

test('invalid graph inputs and excess material reads fail at a source location, shared taps cost once',()=>{
    const bad=make({base:ref('v')},node('v','uv'));
    assert.throws(()=>compile(bad),{code:'PORT',path:'nodes[2].in.base'});
    assert.throws(()=>compile(make({base:[1,1,1]})),{code:'TYPE',path:'nodes[1].in.base'});
    assert.throws(()=>compile(make({base:ref('col')},node('col','tex2d',{uv:[0,1],wrap:'x);discard;'}))),{code:'TYPE'});
    const stack=n=>{
        const nodes=[];
        for(let i=0;i<n;i++) {
            nodes.push(node('tap'+i,'tex2d',{uv:[i/10,.5]}));
            if(i)nodes.push(node('mix'+i,'color_mix',{bottom:ref(i===1?'tap0':'mix'+(i-1)),top:ref('tap'+i)}));
        }
        return make({base:ref('mix'+(n-1))},...nodes);
    };
    const d=stack(8),result=compile(d);
    assert.equal(result.report.plan.materials.paint.textureReads,materialLimits.textureReads);
    assert.ok(graphDiagnostics(d,result.report).some(issue=>issue.code==='MATERIAL_PRESSURE'&&issue.target.root==='paint'));
    assert.throws(()=>compile(stack(9)),{code:'TEXTURE_BUDGET'});
    d.nodes.find(n=>n.id==='paint').in.base_mode='multiply';
    assert.throws(()=>compile(d),{code:'TEXTURE_BUDGET'});
    const shared=stack(9);
    shared.nodes.find(n=>n.id==='tap8').in.uv=[0,.5];
    assert.equal(compile(shared).report.plan.materials.paint.textureReads,32);
    const fallback=compile(make({base:ref('lookup'),texture:'example:textures/mock.png'},node('lookup','tex2d',{uv:[.2,.4]})));
    assert.equal(createShader(fallback).fallback,true);
});
