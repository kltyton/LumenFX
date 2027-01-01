import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,createCompiler,markers,atlasCell,createParticlePreview,surfaceResponse,registry} from '../sdk.mjs';
import {zip} from '../zip.mjs';
const path=name=>fileURLToPath(new URL('../examples/'+name+'.lfxgraph',import.meta.url));
const load=name=>JSON.parse(readFileSync(path(name)));
const find=(doc,id)=>doc.nodes.find(n=>n.id===id).in;
const fail=(doc,code)=>assert.throws(()=>compile(doc),e=>e.code===code&&!!e.path);
const ref=ref=>({ref});
const near=(a,b)=>assert.ok(Math.abs(a-b)<1e-8,a+' ≈ '+b);

test('compile time event tracks drive native bursts and preserve overlapping moments',()=>{
    const d=load('chime'),cache=createCompiler();
    const {effect}=cache.compile(d,{overrides:{rhythm:2}});
    const e=effect.emitters[0];
    assert.equal(e.bursts.length,10);
    assert.deepEqual(e.bursts.map(b=>b.count),[16,16,10,10,5,5,10,10,16,16]);
    near(e.bursts[1].time,.075);
    near(e.bursts[1].probability,.65);
    near(markers(effect).at(-1).time,1.075);
    const sample=createParticlePreview(effect);
    assert.equal(sample(0).length,16);
    const track=sample(0)[0].track;
    near(track.at(track.life/4).width,.14*.56);
    find(d,'echo').offset=0;
    find(d,'source').delay=.3;
    const pair=markers(cache.compile(d).effect).slice(0,2);
    assert.deepEqual(pair.map(b=>b.time),[.3,.3]);
    assert.deepEqual(pair.map(b=>b.probability),[1,.65]);
    assert.equal(cache.stats().misses,2);
});

test('event expansion, phase range and animation sampling fail at the node that owns them',()=>{
    const d=load('chime');
    find(d,'beat').repeat=129;
    fail(d,'EVENT_BUDGET');
    find(d,'beat').repeat=7;
    fail(d,'TIME');
    find(d,'beat').repeat=2;
    find(d,'echo').offset=-.3;
    fail(d,'TYPE');
    find(d,'echo').offset=.2;
    find(d,'breathe').samples=6;
    fail(d,'SAMPLING');
    find(d,'breathe').samples=12;
    find(d,'breathe').wave='pulse';
    const e=compile(d).effect.emitters[0];
    assert.equal(e.size_over_life.keys[3].interpolation,'constant');
    near(e.size_over_life.keys[3].value,.56);
});

test('flipbook row and signed frame selection match the engine and appear in particle samples',()=>{
    const d=load('chime');
    d.nodes.push({id:'atlas',op:'flipbook',in:{source:ref('life'),frame:-1,columns:4,rows:3,row:1}});
    find(d,'notes').source=ref('atlas');
    const {effect}=compile(d);
    const e=effect.emitters[0];
    assert.deepEqual(atlasCell(e,-1),{column:3,row:1,index:7});
    assert.deepEqual(createParticlePreview(effect)(0)[0].state.atlas,{column:3,row:1,index:7});
    assert.deepEqual(atlasCell({...e,atlas_row:-1},-1),{column:3,row:2,index:11});
    find(d,'atlas').row=3;
    fail(d,'ATLAS');
    Object.assign(find(d,'atlas'),{row:-1,columns:256,rows:257});
    fail(d,'ATLAS');
    find(d,'atlas').rows=256;
    find(d,'notes').kind='beam';
    fail(d,'ATLAS');
});

test('analytic preview integrates non-field motion at fixed steps, including reverse scrubs',()=>{
    const d=load('chime');
    d.nodes.push({id:'flow',op:'motion',in:{source:ref('life'),drag:0,x:2}});
    find(d,'notes').source=ref('flow');
    const track=createParticlePreview(compile(d).effect)(0)[0].track;
    // The spherical shell launches along its sampled radius. Test the
    // acceleration independently of that nonzero initial velocity.
    const start=track.at(0);
    const late=track.at(1);
    assert.ok(Math.abs(Math.hypot(...start.velocity)-1.3)<1e-5);
    assert.ok(Math.abs(late.position[0]-start.position[0]-start.velocity[0]-1)<1e-5);
    assert.ok(Math.abs(track.at(.5).velocity[0]-start.velocity[0]-1)<1e-5);
    assert.deepEqual(track.at(1),late);
});

test('procedural point clouds lower to bounded scene splats with sampled tints and transforms',()=>{
    const d=load('helix');
    const {effect,report}=compile(d);
    assert.equal(effect.splats.length,64);
    assert.equal(report.plan.totals.emitters,64);
    assert.deepEqual(effect.splats[0].color,[.08,.52,1,.95]);
    assert.deepEqual(effect.splats[63].color,[1,.85,.35,1]);
    for(let i=0;i<32;i++) {
        const [x,y,z]=effect.splats[i].position;
        const p=effect.splats[32+i].position;
        near(x,-p[0]);near(y,p[1]);near(z,-p[2]);
    }
    d.nodes.push({id:'dot',op:'splat',in:{position:[5,4,3]}});
    fail(d,'BUDGET');
    find(d,'spiral').count=16;
    assert.deepEqual(compile(d).effect.splats[0].position,[5,4,3]);
    for(const kind of ['sphere','ring','line']) {
        find(d,'spiral').kind=kind;
        assert.equal(compile(d).effect.splats.length,33);
    }
    find(d,'opposite').matrix[15]=0;
    fail(d,'TRANSFORM');
});

test('surface profile export is separate from effects and resolves profile map dependencies',()=>{
    const d=load('bronze');
    const {surface,path,report,effect}=compile(d,{overrides:{beads:2}});
    assert.equal(effect,undefined);
    assert.equal(path,'assets/lfx_lab/lumenfx/entity_surfaces/bronze.json');
    assert.equal(report.plan.pixels,512*512);
    assert.equal(surface.block_merge.scope,'same_bone');
    near(surfaceResponse(surface,0).smoothness,.6);
    near(surfaceResponse(surface,.5).smoothness,.73);
    near(surfaceResponse(surface,.5).droplets,1);
    const bytes=Buffer.from(zip({surface,path,report}));
    assert.ok(bytes.includes(Buffer.from(path))&&bytes.includes(Buffer.from(JSON.stringify(surface))));
    const texture='lfx_lab:textures/copper_n.png';
    d.nodes.push({id:'map',op:'surface_map',in:{source:ref('seams'),slot:'connected_normal',texture}});
    find(d,'water').source=ref('map');
    assert.deepEqual(compile(d).report.dependencies,[texture]);
    find(d,'seams').smooth_connected_normals=false;
    fail(d,'MERGE');
    find(d,'map').slot='normal';
    find(d,'profile').resolution=500;
    fail(d,'RESOLUTION');
    find(d,'profile').resolution=512;
    find(d,'profile').entity='../../escape';
    fail(d,'TYPE');
    find(d,'profile').entity='minecraft:slime';
    find(d,'profile').source=ref('copper');
    const dry=compile(d).surface;
    assert.equal(dry.wetness.enabled,false);
    assert.equal(surfaceResponse(dry,1).darkening,0);
    for(const preset of registry.surface_base.ports.preset.options)
        assert.ok(Number.isFinite(surfaceResponse({...dry,material:{preset}},.2).smoothness));
    d.nodes.push({id:'point',op:'light'});
    fail(d,'OUTPUT');
});

test('CLI emits native payloads and separates entity profiles from effects in the SDK bridge',()=>{
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    const run=(op,name)=>JSON.parse(execFileSync(process.execPath,[cli,op,path(name)],{encoding:'utf8',stdio:'pipe'}));
    assert.deepEqual(run('emit','bronze'),compile(load('bronze')).surface);
    assert.deepEqual(run('resources','chime').effect,compile(load('chime')).effect);
    assert.deepEqual(run('resources','bronze'),{surface:compile(load('bronze')).surface,assets:{}});
});

test('liquid reconstruction follows simulation and event draws and reuses one density buffer',()=>{
    const doc=load('medium');
    const plan=compile(doc).report.plan;
    assert.equal(plan.buffers.mediumBytes,3*24**3*236);
    assert.equal(plan.buffers.mediumScratchBytes,24**3*8);
    assert.equal(plan.buffers.vertexBytes,plan.buffers.mediumBytes);
    assert.equal(plan.buffers.parameterBytesMax,128);
    assert.deepEqual(plan.dispatches.slice(-3).map(d=>[d.kernel,d.pass,d.groups]),[
        ['LumenFXJsonMedium',0,216],['LumenFXJsonMedium',1,8],['LumenFXJsonMedium',2,216]]);
    assert.ok(!plan.dispatches.some(d=>d.kernel.endsWith('EmitSprites')));
    doc.nodes.push({id:'fine',op:'physics',in:{source:ref('start'),solver:'liquid',resolution:48}},
        {id:'second',op:'render',in:{source:ref('fine'),material:ref('clear')}},
        {id:'ribbonMat',op:'material'},
        {id:'trail',op:'render',in:{source:ref('pool'),material:ref('ribbonMat'),kind:'ribbon'}});
    find(doc,'seed').capacity=128;
    const both=compile(doc).report.plan;
    assert.equal(both.buffers.mediumScratchBytes,4*48**3);
    assert.equal(both.buffers.sharedGeometryBytes,236*(2*17556+128));
    assert.equal(both.dispatches.at(-7).kernel,'LumenFXJsonEmitRibbons');
    assert.equal(both.dispatches.at(-1).after,both.dispatches.length-2);
    assert.throws(()=>compile(doc,{limits:{groups:2048}}),{code:'BUDGET'});
    find(doc,'fluid').resolution=48;
    assert.equal(compile(doc).report.plan.dispatches.at(-1).groups,1728);
    find(doc,'fluid').iso=find(doc,'fine').iso=.001;
    fail(doc,'BUDGET');
});

test('only reconstructed alpha liquid may write depth; phase fraction drives material color',()=>{
    const doc=load('medium');
    const mat=compile(doc).effect.materials.clear;
    assert.equal(mat.depth_write,true);
    assert.match(mat.custom_glsl,/vUv\.x/);
    find(doc,'clear').blend='additive';
    fail(doc,'DEPTH_WRITE');
    find(doc,'clear').blend='alpha';
    find(doc,'fluid').resolution=0;
    fail(doc,'DEPTH_WRITE');
    find(doc,'clear').depth_write=false;
    assert.equal(compile(doc).effect.materials.clear.depth_write,false);
});

test('gas ray march uses a square grid; phase and local-space constraints reject invalid routes',()=>{
    const doc=load('boids');
    const p=find(doc,'flock');
    for(const [solver,pass] of [['smoke',3],['fire',4]]) {
        Object.assign(p,{solver,resolution:127,extinction:4,anisotropy:-.8});
        const {report:{plan}}=compile(doc);
        assert.equal(plan.buffers.mediumBytes,16132*236);
        assert.equal(plan.buffers.mediumScratchBytes,0);
        assert.equal(plan.buffers.densityBindingBytes,16);
        assert.equal(plan.dispatches.at(-1).pass,pass);
        assert.equal(plan.dispatches.at(-1).groups,253);
    }
    p.phase_fraction=.3;
    fail(doc,'MEDIUM');
    p.phase_fraction=0;
    for(const [solver,resolution] of [['boids',24],['liquid',49],['liquid',1],['fire',7]]) {
        Object.assign(p,{solver,resolution});
        fail(doc,'MEDIUM');
    }
    Object.assign(p,{solver:'liquid',resolution:8});
    find(doc,'flight').local=true;
    fail(doc,'SPACE');
    find(doc,'flight').local=false;
    find(doc,'fireflies').kind='ribbon';
    fail(doc,'RENDERER');
});
