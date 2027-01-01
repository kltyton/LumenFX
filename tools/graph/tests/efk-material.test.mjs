import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readEfkm,compileEfkm,bindEfkm,bindEfkmPack} from '../sdk.mjs';

const node=(GUID,Type,...Props)=>({GUID,Type,Props});
const link=(InputGUID,InputPin,OutputGUID,OutputPin='Output')=>({InputGUID,InputPin,OutputGUID,OutputPin});
const graph={Project:'EffekseerMaterial',Nodes:[node(1,'Output',{Value:1}),
    node(2,'SampleTexture',{Value:''},{Value:0}),node(3,'TextureObjectParameter',{Value:'Ink'}),
    node(4,'Multiply',{Value1:0},{Value1:0}),node(5,'Parameter3',{Value:'Gain'},{Value:0},{Value1:1,Value2:1,Value3:1}),
    node(6,'Comment')],Links:[link(1,'Emissive',4),link(1,'Opacity',2,'A'),link(2,'Texture',3),
        link(4,'Value1',5),link(4,'Value2',2,'RGB')]};
const binding={textures:{Ink:'demo:ink.png'},parameters:{Gain:[1,2,3]}};
function encode(doc) {
    const chunk=(id,data)=>{
        const header=Buffer.alloc(8);
        header.write(id);
        header.writeUInt32LE(data.length,4);
        return Buffer.concat([header,data]);
    };
    const prefix=Buffer.alloc(16);
    prefix.write('EFKM');
    prefix.writeInt32LE(3,4);
    return Buffer.concat([prefix,chunk('GENE',Buffer.from('injected_code')),
        chunk('DATA',Buffer.from(JSON.stringify(doc)+'\0'))]);
}
test('bind editable graph, reuse a sample with multiple output pins, ignore GENE and orphan nodes',()=>{
    const effect={format_version:1,materials:{ink:{blend:'additive',fragment_shader:'lumenfx:core/color'}},
        emitters:[{renderer:'sprite',material:'ink'}]};
    const out=bindEfkm(effect,encode(graph),{target:'ink',...binding}).materials.ink;
    assert.equal(out.blend,'additive');
    assert.equal(out.textures.Sampler0,'demo:ink.png');
    assert.ok(!out.custom_glsl.includes('injected_code'));
    assert.equal(out.custom_glsl.match(/texelFetch/g).length,4);
    assert.match(out.custom_glsl,/3\.00000000e\+0/);
    assert.match(out.custom_glsl,/\.a,/);
    assert.ok(!effect.materials.ink.custom_glsl);
});
test('reject unsupported outputs, cycles, dangling links, missing resources and numeric expression injection',()=>{
    const rejects=(mutate)=>{
        const d=structuredClone(graph);
        mutate(d);
        assert.throws(()=>compileEfkm(d,binding),{code:'EFKM'});
    };
    rejects(d=>d.Links[0].InputPin='WorldPositionOffset');
    rejects(d=>d.Links[3].OutputGUID=4);
    rejects(d=>d.Links[3].OutputGUID=77);
    rejects(d=>d.Links.push(d.Links[0]));
    rejects(d=>d.Nodes[0].Props[0].Value=0);
    rejects(d=>d.Nodes[1].Type='Script');
    rejects(d=>d.Nodes[1].Props[1].Value=3);
    for(const bad of [{}, {...binding,parameters:{Gain:[0,0,'gl_FragDepth']}},
        {...binding,textures:{Ink:'demo:../outside.png'}},{...binding,parameters:{Other:1}}])
        assert.throws(()=>compileEfkm(graph,bad),{code:'EFKM'});
});
test('reject corrupt lengths, duplicate graph chunks, absent DATA, unknown layout',()=>{
    const src=encode(graph);
    const unknown=Buffer.from(src);
    unknown.writeUInt32LE(0xffffffff,4);
    for(const bytes of [unknown,src.subarray(0,-1),src.subarray(0,16),Buffer.concat([src,src.subarray(16)])])
        assert.throws(()=>readEfkm(bytes),{code:'EFKM'});
});
test('custom data never substitutes an unrelated per-particle stream',()=>{
    const d=structuredClone(graph);
    d.Nodes[4]=node(5,'CustomData1',...[true,true,true,false].map(Value=>({Value})));
    assert.throws(()=>compileEfkm(d,{textures:binding.textures}),{path:'Nodes.5.CustomData1'});
    const m=compileEfkm(d,{textures:binding.textures,customData1:'effectCustom'});
    assert.match(m.custom_glsl,/\(effectCustom\)\.xyz/);
});

const efkRoot=(nodes,links,mode=1)=>({Project:'EffekseerMaterial',
    Nodes:[node(1,'Output',{Value:mode}),...nodes],Links:links});
const effect={format_version:1,materials:{ink:{blend:'alpha',fragment_shader:'lumenfx:core/color'}},
    emitters:[{renderer:'sprite',material:'ink',simulation_policy:'gpu_preferred'}]};
const vertex={id:'demo:effects/ink/wave',maximumDisplacement:1.5};

test('extended: gradient accepts separate stops and rejects reversed, oversized and non-finite keys',()=>{
    const d=efkRoot([node(2,'TextureCoordinate',{Value:0}),node(3,'SampleGradient'),
        node(4,'GradientParameter',{Value:'Glow'},{Value:1},{Alphas:[],Colors:[]})],
        [link(1,'Emissive',3,'RGBA'),link(1,'Opacity',3,'A'),link(3,'Alpha',2),link(3,'Gradient',4)]);
    const opts=(...times)=>({gradients:{Glow:{Alphas:times.map(Position=>({Position,Alpha:1})),
        Colors:[{Position:0,Intensity:2,R:1,G:1,B:1}]}}});
    assert.match(compileEfkm(d,opts(0,.4,1)).custom_glsl,/mix\(mix\(/);
    for(const times of [[.2,.1],[0,0],[1,1+1e-8],[0,Infinity],[.1,.10000000001],Array(9).fill(1)])
        assert.throws(()=>compileEfkm(d,opts(...times)),{code:'EFKM'});
});
test('extended: boolean and color conversions validate input types and output pin names',()=>{
    const d=efkRoot([node(2,'IsFrontFace'),node(3,'Branch',{Value1:1},{Value1:0}),node(4,'RgbToHsv'),
        node(5,'HsvToRgb'),node(6,'VertexColor')],[link(1,'Emissive',3),link(3,'Condition',2),
        link(3,'True',5,'RGB'),link(5,'HSV',4,'HSV'),link(4,'RGB',6,'RGB')]);
    assert.match(compileEfkm(d).custom_glsl,/gl_FrontFacing/);
    d.Links[3].OutputPin='RGB';
    assert.throws(()=>compileEfkm(d),{path:'Nodes.4.RgbToHsv'});
    d.Links[0]=link(1,'Emissive',2);
    assert.throws(()=>compileEfkm(d),{path:'Output.Emissive'});
});
test('extended: native noise, refraction, light and depth carry explicit resource contracts',()=>{
    const noise=efkRoot([node(2,'WhiteNoise')],[link(1,'Emissive',2,'Value')]);
    assert.throws(()=>compileEfkm(noise),{path:'Nodes.2.WhiteNoise'});
    assert.match(compileEfkm(noise,{noise:'native'}).custom_glsl,/lfxHash/);
    const d=efkRoot([node(2,'Constant1',{Value1:1.5}),node(3,'DepthFade',{Value1:.8})],
        [link(1,'Refraction',2),link(1,'Opacity',3,'Opacity')],0);
    const light={Direction:[0,0,1],Color:[1,1,1],AmbientColor:[.2,.2,.2]};
    assert.throws(()=>compileEfkm(d),{path:'light'});
    assert.throws(()=>compileEfkm(d,{light}),{path:'refractionDepth'});
    const options={light,refractionDepth:.04,target:'ink'};
    const m=bindEfkm(effect,encode(d),options).materials.ink;
    assert.ok(m.scene_color&&m.depth_projection&&m.scene_depth);
    assert.match(m.custom_glsl,/SceneDepthSampler/);
    const hard=structuredClone(effect);
    hard.emitters[0].simulation_policy='gpu_required';
    assert.throws(()=>bindEfkm(hard,encode(d),options),{path:'target'});
});
test('extended: a vertex module requires a bounded named file and separates vertex-only values',()=>{
    const d=efkRoot([node(2,'VertexNormalWS'),node(3,'Constant1',{Value1:.25})],
        [link(1,'WorldPositionOffset',2),link(1,'Emissive',3)]);
    const options={target:'ink',vertex};
    for(const v of [undefined,{...vertex,id:'demo:../wrong'},{...vertex,maximumDisplacement:0}])
        assert.throws(()=>bindEfkmPack(effect,encode(d),{...options,vertex:v}),{path:'Output.WorldPositionOffset'});
    assert.throws(()=>bindEfkm(effect,encode(d),options),{path:'Output.WorldPositionOffset'});
    const out=bindEfkmPack(effect,encode(d),options);
    assert.equal(out.assets[0].path,'assets/demo/shaders/effects/ink/wave.vsh');
    assert.match(out.assets[0].source,/lfxVertexMaterialNormal.xzy/);
    assert.ok(!out.effect.materials.ink.custom_glsl.includes('lfxVertexNormal'));
    assert.equal(out.effect.materials.ink.vertex_material,vertex.id);
    assert.ok(!effect.materials.ink.vertex_material);
    d.Nodes[1].Type='Fresnel';
    assert.throws(()=>bindEfkmPack(effect,encode(d),options),{path:'Nodes.2.Fresnel'});
});
test('extended: particle time requires ordinary sprite stream and is distinct from scene time',()=>{
    const d=efkRoot([node(2,'ParticleTime'),node(3,'AppendVector')],[link(1,'Emissive',3),
        link(3,'Value1',2,'Seconds'),link(3,'Value2',2,'Normalized')]);
    assert.match(compileEfkm(d).custom_glsl,/effectParticle.x\*effectParticle.z/);
    const ribbon=structuredClone(effect);
    ribbon.emitters[0].renderer='ribbon';
    assert.throws(()=>bindEfkm(ribbon,encode(d),{target:'ink'}),{path:'target'});
});
test('extended: mapped lighting may only replace a lit source when all light inputs are supplied',()=>{
    const d=efkRoot([node(2,'Constant3',{Value1:1,Value2:1,Value3:1})],[link(1,'BaseColor',2)],0);
    const settings={target:'ink',light:{Direction:[0,0,1],Color:[1,1,1],AmbientColor:[.2,.2,.2]}};
    const lit=structuredClone(effect);
    lit.materials.ink.lit=true;
    assert.match(bindEfkm(lit,encode(d),settings).materials.ink.custom_glsl,/lfxLitDirect/);
    const unlit=efkRoot([],[]);
    assert.throws(()=>bindEfkm(lit,encode(unlit),{target:'ink'}),{code:'STATE'});
    assert.throws(()=>bindEfkm(lit,encode(d),{...settings,light:{Direction:[0,0,1]}}),{path:'light.Color'});
});

test('contract: unused scalar, stream, light and vertex options identify mistakes before emission',()=>{
    for(const [path,value] of Object.entries({time:0,customData1:'effectCustom',scale:1,noise:'native',
        cameraPosition:[1,2,3],objectScale:[1,1,1],refractionDepth:.01,light:null}))
        assert.throws(()=>compileEfkm(graph,{...binding,[path]:value}),{code:'EFKM',path});
    const d=efkRoot([node(2,'ObjectScale'),node(3,'LocalTime')],[link(1,'WorldPositionOffset',2,'XYZ'),link(1,'Emissive',3)]);
    const options={target:'ink',objectScale:[1,1,1],time:0,vertex};
    assert.throws(()=>bindEfkmPack(effect,encode(d),{...options,vertex:{...vertex,extra:2}}),{path:'Output.WorldPositionOffset'});
    assert.equal(bindEfkmPack(effect,encode(d),options).assets.length,1);
});
test('contract: lighting permission is tied to a translated shader, never its slot name',async()=>{
    const {applyMaterials}=await import('../bind-material.mjs');
    const input=structuredClone(effect);
    input.materials.ink.lit=true;
    const replacement={blend:'alpha',custom_glsl:'void main(){}'};
    const invoke=litMaterials=>applyMaterials(input,{imported:replacement},{ink:{from:'imported'}},{litMaterials});
    assert.throws(()=>invoke(new Set([{...replacement}])),{code:'STATE'});
    assert.equal(invoke(new Set([replacement])).materials.ink.custom_glsl,replacement.custom_glsl);
});
