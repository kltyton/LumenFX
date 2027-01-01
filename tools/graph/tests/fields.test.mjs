import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile,createCompiler,fieldSampler,createParticlePreview} from '../sdk.mjs';
import {half} from '../fields.mjs';
import {zip} from '../zip.mjs';
import {archive} from '../archive.mjs';
const example=()=>JSON.parse(readFileSync(new URL('../examples/whorl.lfxgraph',import.meta.url)));
const inputs=(doc,id)=>doc.nodes.find(n=>n.id===id).in;

test('native LFVF v1, cell centres, bounds, speed and cache isolation',()=>{
    const c=createCompiler(),d=example(),result=c.compile(d),[asset]=result.assets;
    const buf=new DataView(asset.bytes.buffer);
    assert.equal(asset.path,'assets/lumenfx_graph/lumenfx/vector_fields/whorl/flow.lfvf');
    assert.equal(buf.getUint32(0,true),0x4656464c);
    assert.deepEqual([4,8,12,16,44].map(i=>buf.getUint32(i,true)),[1,17,13,17,8]);
    assert.deepEqual([20,24,28,32,36,40].map(i=>buf.getFloat32(i,true)),[-2,-2,-2,2,2,2]);
    const offset=(x,y,z)=>48+8*(x+17*(y+13*z));
    assert.equal(buf.getUint16(offset(8,6,8)+2,true),half(.8));
    assert.equal(buf.getUint16(offset(8,6,8),true),0);
    assert.ok(buf.getUint16(offset(9,6,8)+4,true)>0x8000);
    assert.equal(buf.getUint16(offset(0,0,0)+2,true),0);
    assert.equal(result.effect.emitters[0].noise.field,'lumenfx_graph:whorl/flow');
    assert.equal(result.report.plan.buffers.vectorFieldBytes,17*13*17*16);
    const compressed=archive(result),stored=zip(result);
    for(const file of [stored,compressed])assert.equal(new DataView(file.buffer,file.byteOffset,file.byteLength).getUint16(file.length-12,true),3);
    asset.bytes.fill(0);
    assert.deepEqual(archive(c.compile(d)),compressed);
    assert.notDeepEqual(archive(c.compile(d,{overrides:{spin:-2}})),compressed);
});

test('binary16 tie breaking, signed underflow and overflow',()=>{
    assert.deepEqual([0,-1,2**-25,3*2**-25,2**-14,1+2**-11,1+3*2**-11,65504].map(x=>half(x)),
        [0,0xbc00,0,2,1024,15360,15362,31743]);
    for(const x of [Infinity,NaN,-65505])assert.throws(()=>half(x),e=>e.code==='FIELD');
});

test('grid, composition and exclusive field sampling diagnose the source',()=>{
    for(const [id,patch,code] of [['flow',{width:128,height:128,depth:17},'BUDGET'],
        ['flow',{min:[1e8,0,0],max:[1e8+1,1,1]},'FIELD'],['rise',{axis:[0,0,0]},'FIELD'],
        ['blend',{a:{ref:'flow'}},'CYCLE'],['sample',{grid:{ref:'wind'}},'PORT']]) {
        const d=example();
        Object.assign(inputs(d,id),patch);
        assert.throws(()=>compile(d),e=>e.code===code && e.path.startsWith('nodes['));
    }
    const d=example();
    d.nodes.push({op:'noise',id:'displace',in:{source:{ref:'sample'}}});
    inputs(d,'drag').source={ref:'displace'};
    assert.throws(()=>compile(d),e=>e.code==='DUPLICATE_WRITE');
});

test('field sources are reused, unused grids are stripped, axes are normalized',()=>{
    const d=example();
    d.nodes.push({id:'unused',op:'field_grid',in:{field:{ref:'blend'}}});
    inputs(d,'blend').a={ref:'rise'};
    inputs(d,'rise').axis=[0,0,50];
    const {assets,arrows,report}=compile(d);
    assert.deepEqual(report.unused.sort(),['unused','wind']);
    assert.equal(assets.length,1);
    assert.ok(arrows.some(({force})=>force[2]>.5));
    assert.ok(arrows.every(({force})=>force[0]===0&&force[1]===0));
});

test('grid axis order, interpolation, wrapping, field cache and reverse seek',()=>{
    const {effect,assets}=compile(example());
    const sample=fieldSampler(assets[0].bytes),e=effect.emitters[0],noise=e.noise;
    const mid=sample([0,0,0],0,noise),right=sample([4/17,0,0],0,noise);
    assert.deepEqual(mid,[0,.7998046875,0]);
    assert.ok(right[2]<-2 && Math.abs(right[0])<1e-8);
    const u=sample([2/17,0,0],0,noise);
    for(let i=0;i<3;i++)assert.ok(Math.abs(u[i]-(mid[i]+right[i])/2)<1e-8);
    assert.deepEqual(sample([-4,0,0],0,{...noise,tile_x:true}),mid);
    assert.throws(()=>createParticlePreview(effect),/compiled assets/);
    const show=createParticlePreview(effect,assets);
    const track=show(1).at(-1).track;
    const at=t=>show(t).find(p=>p.track.id===track.id).state;
    const state=at(2);
    assert.deepEqual(at(.3),track.at(.3));
    assert.deepEqual(at(2),state);
    assert.ok(state.velocity[1]>.05);
    assert.deepEqual(state,createParticlePreview(effect,assets)(2).at(-1).state);
    assert.equal(track.path().length,33);
});
