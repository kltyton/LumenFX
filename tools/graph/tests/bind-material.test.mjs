import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {bindMaterials} from '../sdk.mjs';

const graph=JSON.parse(readFileSync(new URL('../examples/lens.lfxgraph',import.meta.url)));
const base={format_version:1,materials:{
    efk_mat_0:{fragment_shader:'lumenfx:core/effect',textures:{Sampler0:'demo:textures/cloud.png'},
        depth_test:false,depth_write:false,cull:true,blend:'alpha'},
    efk_mat_1:{fragment_shader:'lumenfx:core/color',blend:'alpha'}
},emitters:[{material:'efk_mat_0',renderer:'sprite',delay:.75},{material:'efk_mat_1',renderer:'ribbon'}],
effekseer_metadata:{default_random_seed:23}};
const binding={efk_mat_0:{from:'lens',textures:{Sampler0:'Sampler0'}}};
test('keep emitter timing, author textures, depth state, unbound materials and metadata',()=>{
    const out=bindMaterials(base,graph,binding);
    const m=out.materials.efk_mat_0;
    assert.equal(m.textures.Sampler0,'demo:textures/cloud.png');
    assert.match(m.textures.Sampler1,/flat_normal/);
    assert.equal(m.depth_test,false);
    assert.equal(m.cull,true);
    assert.equal(m.scene_color,true);
    assert.match(m.custom_glsl,/LfxSceneColor/);
    assert.ok(!('fragment_shader' in m));
    assert.deepEqual({...out,materials:{...out.materials,efk_mat_0:base.materials.efk_mat_0}},base);
    out.emitters[0].delay=1;
    assert.equal(base.emitters[0].delay,.75);
});
test('v2 can target multiple slots without shared texture maps',()=>{
    const out=bindMaterials({...base,format_version:2},graph,{...binding,efk_mat_1:{from:'lens'}});
    assert.match(out.materials.efk_mat_1.textures.Sampler0,/white/);
    assert.notEqual(out.materials.efk_mat_1.textures,out.materials.efk_mat_0.textures);
});
test('reject broken bindings atomically and identify the affected slot',()=>{
    const before=structuredClone(base);
    for(const change of [{from:'lens',textures:{Sampler1:'Sampler0'}},{from:'lens',textures:null},
        {from:'lens',texture:{}},{from:'constructor'}]){
        assert.throws(()=>bindMaterials(base,graph,{...binding,efk_mat_1:change}),
            e=>e.path.startsWith('slots.efk_mat_1'));
    }
    assert.deepEqual(base,before);
});
test('reject incompatible pipelines and unused slots',()=>{
    for(const delta of [{depth_write:true},{blend:'additive'},{soft_particles:true},{lit:true},
        {vertex_shader:'demo:warp'},{custom_glsl:'x'},{velocity_buffer:true}]){
        const input=structuredClone(base);
        Object.assign(input.materials.efk_mat_0,delta);
        assert.throws(()=>bindMaterials(input,graph,binding),{code:'STATE'});
    }
    for(const emitters of [[],[...base.emitters,{renderer:'mesh',material:'efk_mat_0'}]])
        assert.throws(()=>bindMaterials({...base,emitters},graph,binding),{code:'BIND'});
});
