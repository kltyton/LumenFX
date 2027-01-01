// Static, trusted graphs for the offscreen GL probe. No project-supplied GLSL.
import {readFileSync} from 'node:fs';
import {compile,swatch,materialNodes} from '../sdk.mjs';

const width=32,height=24,tests=[],coverage=new Set();
const image={width:3,height:2,pixels:[.02,.2,.7,.6, .82,.7,.1,.9, .5,.5,1,.3,
    .03,.04045,.5,.22, .0031308,.5,.9,1, 1,.62,0,.7]};
const options={time:1.25,uv1:[.13,.37],position:[-.18,.64,.35],particle:[.25,.32,.5,.8],
    color:[.8,.9,.6,.55],custom:[.18,.73,.43,.65],texture:image};
const ref=ref=>({ref});
const node=(id,op,input)=>({id,op,in:input});
const only=process.argv.slice(2);
const sample=(name,project,frame=options)=>{
    if(only.length&&!only.includes(name))return;
    const result=compile(project);
    for(const program of Object.values(result.materialPrograms))for(const step of program.ir)coverage.add(step.op);
    const material=Object.values(result.effect.materials)[0];
    tests.push({name,material,options:frame,expected:Array.from(swatch(result,frame,width,height).pixels)});
};
function add(name,inputs,nodes) {
    sample(name,{version:1,id:'studio:test',nodes:[
        node('emitter','emitter',{}),...nodes,node('mat','material',{base_mode:'replace',mask:'texture',...inputs}),
        node('draw','render',{source:ref('emitter'),material:ref('mat')})]});
}
for(const x of ['repeat','clamp','mirror'])for(const y of ['repeat','clamp','mirror']) {
    if(x===y)continue;
    for(const filter of ['nearest','linear'])add('axis-'+x+'-'+y+'-'+filter,{base:ref('lookup')},[
        node('uv','uv'),node('offset','uv_transform',{uv:ref('uv'),tile:[2.31,3.27],offset:[-.413,.283]}),
        node('lookup','tex2d',{uv:ref('offset'),wrap:x,wrap_y:y,filter,decode:'srgb'})]);
}
add('ramps',{base:ref('gradient'),emission:ref('curve')},[
    node('u','channel',{slot:'u'}),node('v','channel',{slot:'v'}),
    node('keys','curve_keys',{keys:[{time:.1,value:.3,interpolation:'constant'},{time:.35,value:.8,interpolation:'cubic',leave:-1.7},
        {time:.8,value:.25,arrive:.6},{time:.88,value:.6}]}),
    node('curve','curve_at',{keys:ref('keys'),t:ref('u')}),
    node('gradient','gradient_at',{t:ref('v'),stops:[{time:.1,color:[.7,.1,.3,.65]},{time:.31,color:[.1,.3,.5,.7]},{time:.89,color:[1,.4,.6,.2]}]})
]);
sample('pearl',JSON.parse(readFileSync(new URL('../examples/pearl.lfxgraph',import.meta.url))));
add('rgba-premultiply',{base:ref('packed'),gain:1.7,blend:'premultiplied',pulse:1.2},[
    node('custom','vertex_data',{slot:'custom'}),node('particle','vertex_data',{slot:'particle'}),
    node('red','split_color',{color:ref('custom'),axis:'r'}),node('green','split_color',{color:ref('particle'),axis:'g'}),
    node('blue','split_color',{color:ref('custom'),axis:'b'}),node('alpha','split_color',{color:ref('particle'),axis:'a'}),
    node('color','float3',{x:ref('red'),y:ref('green'),z:ref('blue')}),
    node('packed','color_rgba',{rgb:ref('color'),alpha:ref('alpha')})
]);
add('uv1-projection',{base:ref('sample'),emission:ref('luma'),base_mode:'multiply',alpha:.5},[
    node('uv1','uv',{set:'uv1'}),node('y','split_uv',{uv:ref('uv1'),axis:'y'}),
    node('pos','world_position',{}),node('xy','uv_project',{position:ref('pos'),plane:'xz'}),
    node('x','split_uv',{uv:ref('xy'),axis:'x'}),node('uv','float2',{x:ref('x'),y:ref('y')}),
    node('sample','tex2d',{uv:ref('uv'),filter:'nearest',wrap:'repeat'}),
    node('luma','luminance',{color:ref('sample')})
]);
for(const filter of ['linear','nearest'])for(const wrap of ['clamp','repeat','mirror']) {
    add(wrap+'-'+filter,{base:ref('mixed'),alpha:ref('factor'),blue:ref('metric')},[
        node('uv','uv',{}),node('offset','uv_transform',{uv:ref('uv'),tile:[2.13,-1.72],degrees:33,offset:[.15,-.32]}),
        node('sample','tex2d',{uv:ref('offset'),filter,wrap,decode:'srgb'}),node('raw','tex2d',{uv:ref('offset'),wrap}),
        node('normal','unpack_normal',{color:ref('raw'),encoding:filter==='linear'?'rg':'rgb',flip_y:true,strength:.72}),
        node('out','vector_op',{mode:'reflect',a:[0,0,-1],b:ref('normal')}),
        node('metric','vector_metric',{mode:'distance',a:ref('out'),b:[0,.1,-.1]}),
        node('factor','facing',{mode:'rim',normal:ref('normal'),direction:[.5,.3,1],power:1.3}),
        node('encoded','transfer',{color:ref('sample'),convert:'linear_to_srgb'}),
        node('decoded','transfer',{color:ref('encoded')}),
        node('mixed','color_mix',{mode:'over',bottom:ref('decoded'),top:ref('raw'),weight:.44})
    ]);
}
for(const [i,kind] of ['stripe','wave','ring','checker','noise','dot','grid'].entries()) {
    add(kind,{base:ref('mixed'),alpha:ref('p'),red:ref('axis'),mask:'ring'},[
        node('uv','uv',{}),node('p','pattern',{kind,uv:ref('uv'),repeat:[5.12,2.8],phase:.033}),
        node('color','vertex_data',{slot:'color'}),node('rgb','color_rgb',{color:ref('color')}),
        node('rot','vector_op',{mode:['scale','add','cross','subtract','mix','normalize','multiply'][i],a:ref('rgb'),b:[.45,.1,.5]}),
        node('axis','split_vector',{vector:ref('rot'),axis:'x'}),
        node('mixed','color_mix',{mode:['minimum','maximum','multiply','screen','mix','add','over'][i],
            bottom:[.22,.3,.41,.6],top:ref('color'),weight:ref('p')})
    ]);
}
const lens=JSON.parse(readFileSync(new URL('../examples/lens.lfxgraph',import.meta.url)));
const frame={...options,...JSON.parse(readFileSync(new URL('../examples/lens-sample.json',import.meta.url)))};
delete frame.texture;
sample('lens',lens,frame);
sample('lens-rotated',lens,{...frame,cameraRight:[0,1,0],cameraUp:[-1,0,0],exposure:.35,flipY:true});
sample('lens-capture',lens,{...frame,scene:{...frame.scene,encoding:'capture'},exposure:.125,position:[0,0,-1]});
const graph=(nodes,input)=>({version:1,id:'studio:layer',nodes:[node('pool','emitter'),...nodes,
    node('paint','material',{mask:'texture',base_mode:'replace',...input}),
    node('draw','render',{source:ref('pool'),material:ref('paint')})]});
sample('layer-gaps',graph([
    node('uv','uv'),node('first','tex2d',{uv:ref('uv'),sampler:'Sampler15',decode:'srgb'}),
    node('second','tex2d',{uv:ref('uv'),sampler:'Sampler2',filter:'nearest'}),
    node('mixed','color_mix',{bottom:ref('first'),top:ref('second'),weight:.38})
],{base:ref('mixed'),base_mode:'multiply',blend:'premultiplied',gain:1.8,
    samplers:{Sampler2:'studio:two.png',Sampler15:'studio:fifteen.png'}}),
{...options,textures:{Sampler2:frame.textures.Sampler1,Sampler15:frame.textures.Sampler0}});
sample('scene-clamp',graph([node('tap','scene_color',{offset:[.4,-.82]})],{base:ref('tap')}),
    {...options,scene:frame.scene,flipY:true});
sample('light-world',graph([
    node('eye','view_direction',{space:'world'}),
    node('lamp','surface_light',{normal:[.2,-.3,1],view:ref('eye'),light:[.31,.45,.86],
        albedo:[.93,.8,.61,.5],roughness:.26,metallic:.94})
],{base:ref('lamp')}),{...options,position:[-.23,.3,-.65]});
sample('light-camera',graph([
    node('eye','view_direction',{}),
    node('lamp','surface_light',{normal:[.31,-.23,1],view:ref('eye'),light:[.4,-.5,.7],
        albedo:[.92,.54,.21,.78],roughness:.42,metallic:.3})
],{base:ref('lamp')}),{...options,position:[-.23,-.3,-.65],cameraRight:[0,1,0],cameraUp:[-1,0,0]});
if(!only.length)for(const key of Object.keys(materialNodes))if(!coverage.has(key))throw new Error('Missing '+key);
const selected=only.length?tests.filter(test=>only.includes(test.name)):tests;
if(!selected.length||only.some(name=>!selected.some(t=>t.name===name)))throw new Error('Unknown fixture');
process.stdout.write(JSON.stringify({width,height,tests:selected}));
