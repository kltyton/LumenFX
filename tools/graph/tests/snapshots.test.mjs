import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile,registry,schema} from '../sdk.mjs';

const facets=()=>JSON.parse(readFileSync(new URL('../examples/facets.lfxgraph',import.meta.url)));
const sample=(op,input={},key='position')=>{
    const out=key==='position'||key==='color'?'splat':'vector';
    const nodes=[{id:'data',op,in:input},{id:'item',op:out,in:{[key]:{ref:'data'}}}];
    if(out==='vector')nodes.push({id:'marker',op:'splat',in:{position:{ref:'item'}}});
    const splat=compile({version:1,id:'sample:point',nodes}).effect.splats[0];
    return out==='vector'?splat.position[0]:splat[key];
};
const number=(op,p)=>sample(op,p,'x');
const error=code=>e=>e.code===code&&e.path.startsWith('nodes[');

test('surface samples are repeatable, skip degenerate faces, respect area and reference clean native data',()=>{
    const project=facets(),a=compile(project),b=compile(project);
    assert.equal(a.effect.splats.length,48);
    assert.equal(a.effect.lights.length,1);
    assert.equal(a.report.plan.snapshotValues,74);
    assert.deepEqual(a.effect,b.effect);
    assert(!JSON.stringify(a.effect).includes('palette'));
    const xyz=a.effect.splats[12].position;
    assert.deepEqual(a.effect.lights[0].position,[xyz[0],xyz[1]+.1,xyz[2]]);
    project.nodes[0].in.vertices=[0,0,0,1,0,0,0,1,0, 10,0,0,13,0,0,10,3,0];
    project.nodes[0].in.indices=[0,0,0,0,1,2,3,4,5];
    const [mesh]=project.nodes;
    const result=compile({...project,nodes:[mesh,{id:'cloud',op:'splat_cloud',in:{points:{ref:'crystal'}}}]});
    const larger=result.effect.splats.filter(s=>s.position[0]>=10);
    assert(larger.length>=36&&larger.length<48);
    for(const {position:[x,y,z]} of larger)assert(z===0&&y>=0&&x+y<=13);
});

test('linear texture, clamped texel centres, nearest and signed trilinear distance',()=>{
    const tex={width:2,height:2,pixels:[1,0,0,1, 0,1,0,1, 0,0,1,1, 1,1,1,0]};
    assert.deepEqual(sample('sample_texture',tex,'color'),[.5,.5,.5,.75]);
    assert.deepEqual(sample('sample_texture',{...tex,filter:'nearest'},'color'),[1,1,1,0]);
    assert.deepEqual(sample('sample_texture',{...tex,u:0,v:1},'color'),[0,0,1,1]);
    const sdf={size:[2,2,2],step:[2,4,6],origin:[-1,-2,-3],distances:[-7,-5,-3,-1,1,3,5,7]};
    assert.equal(number('sample_sdf',sdf),0);
    assert.equal(number('sample_sdf',{...sdf,point:[-1,2,-3]}),-3);
    assert.throws(()=>number('sample_sdf',{...sdf,point:[1.01,2,3]}),error('BOUNDS'));
});

test('Minecraft capture lookup uses floor, block-major light tuples and nearest entity within the radius',()=>{
    const cell={size:[2,1,2],origin:[-2,0,-2],point:[-.01,.3,-1.8]};
    assert.equal(number('sample_block',{...cell,palette_indices:[4,5,6,7]}),5);
    const weather_light=[0,0,0,0, .1,.2,.3,.4, 1,1,0,0, 1,1,1,1];
    assert.equal(number('sample_environment',{...cell,weather_light,channel:'sky'}),.3);
    assert.deepEqual(sample('sample_entity',{positions:[3,0,0,-1,0,0,1,0,0],radius:1}),[-1,0,0]);
    assert.throws(()=>sample('sample_entity',{positions:[2,0,0],radius:1}),error('ENTITY'));
    assert.throws(()=>number('sample_block',{palette_indices:[.5]}),error('GRID'));
    assert.throws(()=>number('sample_environment',{weather_light:[0,1,2,0]}),error('GRID'));
    assert.throws(()=>number('sample_block',{point:[-.01,0,0]}),error('BOUNDS'));
});

test('finite lists, valid joints, lanes, seeds and explicit capture budget',()=>{
    const bad=(values,code)=>{const x=facets();Object.assign(x.nodes[0].in,values);assert.throws(()=>compile(x),error(code));};
    bad({indices:[0,1,20]},'MESH');
    bad({indices:[2,2,2]},'MESH');
    bad({vertices:[Infinity,0,0]},'TYPE');
    bad({vertices:new Array(65537).fill(0)},'TYPE');
    assert.throws(()=>sample('sample_bone',{joint:1}),error('BONE'));
    assert.throws(()=>sample('sample_texture',{pixels:[0,1]},'color'),error('GRID'));
    assert.equal(number('component',{vector:[1,2,3],axis:'y'}),2);
    assert.equal(number('seeded_random',{seed:1}),1015568748/4294967296);
    const x=facets(), data=Array(65536).fill(0);
    for(let i=0;i<4;i++)x.nodes.push({id:'s'+i,op:'sample_texture',in:{width:128,height:128,pixels:data}},
        {id:'d'+i,op:'splat',in:{color:{ref:'s'+i}}});
    assert.throws(()=>compile(x),error('SAMPLE_BUDGET'));
    assert.equal(registry.sample_texture.ports.pixels.type,'samples');
    assert.equal(schema().properties.nodes.items.oneOf.find(n=>n.properties.op.const==='sample_texture')
        .properties.in.properties.pixels.maxItems,65536);
});
