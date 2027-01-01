import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile,createParticlePreview,previewCache,openPreviewCache,previewGraph,comparePreviews,
    graphDiagnostics,sourceTarget,scenePreset,editEventTrack} from '../sdk.mjs';
import {camera,view,editHandles,draggedValue,projectSplat,sceneObjects,pick,drawScene} from '../gizmo.mjs';
import {renderReview,activeTime,fitCamera,pan,zoom,hitTest} from '../review-view.mjs';

const read=file=>readFileSync(new URL('../'+file,import.meta.url),'utf8');
const project=name=>JSON.parse(read('examples/'+name+'.lfxgraph'));
const steps=JSON.parse(read('examples/steps.preview.json'));
function capture(name='cascade',options=steps) {
    const {effect,assets}=compile(project(name));
    return previewCache(createParticlePreview(effect,assets,options),options.times,options);
}
function close(a,b) {assert.ok(Math.abs(a-b)<1e-8,a+' != '+b);}
test('recorded samples support exact and reverse lookup, contacts preserve the bouncing trajectory',()=>{
    const raw=capture(),cache=openPreviewCache(JSON.parse(JSON.stringify(raw)));
    assert.deepEqual(cache.summary.scene,{blocks:3,entities:1,triangles:0});
    assert.equal(cache.at(.9,'exact').time,.9);
    assert.equal(cache.at(.85,'previous').time,.5);
    assert.equal(cache.at(.85).time,.9);
    assert.equal(cache.at(.85,'exact'),null);
    assert.equal(cache.at(-1,'previous'),null);
    assert.equal(cache.at(10,'nearest').time,2);
    assert.equal(cache.summary.rows,raw.frames.reduce((n,f)=>n+f.rows.length,0));
    assert.ok(cache.contacts.length<raw.contacts.length);
    assert.ok(cache.events.some(e=>e.depth===3));
    const path=cache.segments('rain:R2')[0];
    assert.ok(path.some(p=>p.contact?.collider==='block:1'));
    assert.deepEqual(cache.lookup(1,'rain:R2'),raw.frames[1].rows.find(r=>r.id==='rain:R2'));
    const frame=raw.frames[2];
    frame.rows=frame.rows.filter(r=>r.id!=='rain:R2');
    const omitted=openPreviewCache(raw);
    assert.equal(omitted.summary.omitted,1);
    assert.equal(omitted.segments('rain:R2').length,2);
    assert.throws(()=>previewGraph(omitted,{track:'rain:R2',time:.5}),/contiguous/);
    const report=comparePreviews(cache,omitted);
    assert.equal(report.onlyA,1);
    assert.equal(report.status,'partial');
});

test('frame, track and scene extraction use existing graph nodes and carry no cache metadata',()=>{
    const c=openPreviewCache(capture());
    const graph=previewGraph(c,{track:'rain:R2',time:.5});
    assert.deepEqual(graph.nodes.map(n=>n.op),['path_points','splat_cloud']);
    assert.deepEqual(graph.nodes[0].in.vertices,c.segments('rain:R2')[0].flatMap(p=>p.position));
    assert.ok(compile(graph).effect.splats.length>1);
    assert.throws(()=>previewGraph(c,{time:.35}),/recorded/);
    assert.throws(()=>previewGraph(c,{time:.5,anchors:true,track:'rain:R2'}),/one of/);
    const path=[[0,1,.2,-2],[1,2,1,-3]];
    const moving=openPreviewCache(capture('facets',{path,times:[1]}));
    const f=moving.at(1),out=compile(previewGraph(moving,{time:1,relative:true})).effect;
    assert.equal(out.splats.length,f.rows.length);
    assert.deepEqual(out.splats[0].position,f.rows[0].position.map((x,i)=>x-f.host[i]));
    assert.deepEqual(out.splats[0].color,f.rows[0].color);
    const src=project('facets');
    src.nodes.push({op:'decal',id:'Decal'},{op:'volume',id:'Volume'});
    const {effect}=compile(src),raw=previewCache(createParticlePreview(effect),[0]);
    raw.anchors[0].private='not in the exported project';
    const result=previewGraph(openPreviewCache(raw),{time:0,anchors:true});
    assert.ok(!JSON.stringify(result).includes('private'));
    const roundtrip=compile(result).effect;
    for(const field of ['lights','decals','volumes','splats'])assert.deepEqual(roundtrip[field],effect[field]);
    const large=openPreviewCache(capture('smoke',{times:[2],limit:256}));
    assert.throws(()=>previewGraph(large,{time:2}),/1–64/);
    const staticScene=openPreviewCache(capture('helix',{times:[0]}));
    assert.equal(compile(previewGraph(staticScene,{time:0,anchors:true})).effect.splats.length,64);
});

test('marker extraction replays each observed trigger or contact at its recorded offset',()=>{
    const raw=capture('cascade',{...steps,times:[.5,1,1.5,2]}),cache=openPreviewCache(raw);
    for(const mode of ['events','contacts'])for(const emitter of [undefined,mode==='events'?'splash':'rain']) {
        const times=cache[mode].filter(m=>!emitter||(m.emitter??m.id.split(':')[0])===emitter)
            .map(m=>m.time-cache.summary.start);
        assert.ok(times.length>0);
        const graph=previewGraph(cache,{mode,emitter});
        assert.equal(graph.nodes[0].op,'event_keys');
        const {effect}=compile(graph),e=effect.emitters[0],playback=createParticlePreview(effect);
        assert.deepEqual(e.bursts.flatMap(b=>Array(b.count).fill(b.time)),times);
        for(const b of e.bursts) {
            assert.equal(b.probability,1);
            assert.equal(playback(b.time).filter(r=>r.track.born===b.time).length,b.count);
        }
        const partial=openPreviewCache({...raw,[mode+'Incomplete']:true});
        assert.throws(()=>previewGraph(partial,{mode}),/Incomplete marker/);
    }
    assert.throws(()=>previewGraph(cache,{mode:'events',emitter:'missing'}),/distinct marker/);
    const crowded={...raw,events:Array.from({length:257},(_,i)=>({...raw.events[0],time:.51+i/200,id:'child:'+i}))};
    crowded.eventCount=crowded.events.length;
    assert.throws(()=>previewGraph(openPreviewCache(crowded),{mode:'events'}),/distinct marker/);
});

test('event track edits preserve independently weighted simultaneous bursts and the selected marker',()=>{
    const original=[1,2,.75,0,3,1];
    const copy=editEventTrack(original,2,{time:0,count:4,probability:.1});
    assert.deepEqual(copy,{keys:[0,3,1,0,4,.1,1,2,.75],index:1});
    const moved=editEventTrack(copy.keys,copy.index,{time:1.12,count:6,probability:.5});
    assert.deepEqual(moved,{keys:[0,3,1,1,2,.75,1.12,6,.5],index:2});
    assert.deepEqual(editEventTrack(moved.keys,2,null),{keys:[0,3,1,1,2,.75],index:1});
    assert.deepEqual(original,[1,2,.75,0,3,1]);
    const graph=previewGraph(openPreviewCache(capture()),{mode:'events'});
    graph.nodes.find(n=>n.op==='event_keys').in.keys=copy.keys;
    assert.deepEqual(compile(graph).effect.emitters[0].bursts.map(b=>b.probability),[1,.1,.75]);
    for(const keys of [[0,1,1],Array.from({length:256},()=>[0,1,1]).flat()]) {
        assert.throws(()=>editEventTrack(keys,0,{time:.1,count:1.5,probability:1}),/integer/);
        assert.throws(()=>editEventTrack(keys,-1,null),/out of range/);
    }
    assert.throws(()=>editEventTrack([0,1,1],0,null),/at least one/);
    assert.throws(()=>editEventTrack(Array.from({length:256},()=>[0,1,1]).flat(),256,{time:0,count:1,probability:.5}),/256/);
});

test('appearance recovers a fixed aspect ratio size curve and HDR gradient through the particle sampler',()=>{
    const raw=capture('chime',{times:[.1,.25,.5,.75,1],limit:128});
    const track=raw.frames[0].rows[0].id,time=.1;
    for(const f of raw.frames)f.rows.find(r=>r.id===track).color[0]*=4;
    const c=openPreviewCache(raw),options={mode:'appearance',track,time};
    const graph=previewGraph(c,options);
    assert.ok(graph.nodes.some(n=>n.op==='gradient'));
    const sample=createParticlePreview(compile(graph).effect);
    for(const [index,f] of c.frames.entries()) {
        const r=c.lookup(index,track),p=sample(f.time-time)[0].state;
        close(p.width,r.width);close(p.height,r.height);
        for(const [i,v] of r.color.entries())close(p.color[i],v);
    }
    raw.frames[1].rows.find(r=>r.id===track).width*=2;
    assert.throws(()=>previewGraph(openPreviewCache(raw),options),/aspect ratio/);
});

test('diff uses stable identities, one-to-one frame matching and marker clocks, not array order',()=>{
    const raw=capture(),c=openPreviewCache(raw);
    const other=structuredClone(raw);
    const row=other.frames[2].rows[0],id=row.id;
    row.position[0]+=3;row.position[1]+=4;
    row.rotation+=2*Math.PI;
    row.custom=[7];
    other.frames[2].rows.reverse();
    other.contacts[0].time-=.001;
    other.contacts[0].position[2]+=2;
    other.events[0].time-=.002;
    const d=comparePreviews(c,openPreviewCache(other));
    assert.equal(d.status,'aligned');
    assert.equal(d.matched,c.summary.rows);
    assert.deepEqual(d.metrics.position.worst,{time:.9,id});
    close(d.metrics.position.rms,5/Math.sqrt(d.matched));
    close(d.metrics.contactTime.max,.001);close(d.metrics.contactPosition.max,2);
    close(d.metrics.rotation.max,0);close(d.metrics.eventTime.max,.002);
    assert.equal(d.customShapeChanges,1);
    other.frames.splice(0,2);
    assert.equal(comparePreviews(c,openPreviewCache(other)).unmatchedFramesA,2);
    const empty=comparePreviews(c,openPreviewCache(capture('chord',{times:[.33,.66]})));
    assert.equal(empty.matched,0);assert.equal(empty.metrics.position.max,null);
    assert.equal(empty.status,'no-matching-rows');
    const q=[0,0,0,0,0,1,0,1,2,3];
    const p=capture('cascade',{path:[[0,...q]],times:[1]});
    const neg=structuredClone(p);
    neg.frames[0].pose.rotation=neg.frames[0].pose.rotation.map(x=>-x);
    close(comparePreviews(openPreviewCache(p),openPreviewCache(neg)).metrics.hostAngle.max,0);
});

test('cache reader rejects inconsistent IDs, oversized or malformed records and nonfinite scene geometry',()=>{
    const original=capture();
    for(const breakIt of [
        c=>c.version=72,c=>c.source='gpu',c=>c.frames[1].time=0,c=>c.frames[0].sampled=513,
        c=>c.frames[1].rows[0].position[0]=Infinity,c=>c.frames[1].rows[0].id=c.frames[1].rows[1].id,
        c=>c.frames[1].rows[0].life*=2,c=>c.frames[1].rows[0].age=4,c=>c.contacts[0].normal=[0,0,0],
        c=>c.events[1]=c.events[0],c=>c.options.scene.boxes[0][0]=NaN,c=>c.options.path=[[1,1,2,0],[0,1,1,1]],
        c=>c.anchors=[{kind:'light',position:[1,2,3]}],c=>c.frames=Array.from({length:602},()=>c.frames[0])
    ]) {
        const raw=structuredClone(original);
        breakIt(raw);
        assert.throws(()=>openPreviewCache(raw),e=>e.code==='PREVIEW_CACHE'&&!!e.path);
    }
});

test('offline review camera, clip looping, pick and recorded scene replay produce finite drawing commands',()=>{
    const cam=camera(),raw=capture('facets',{times:[.5,.7,1.2],scene:scenePreset('lift')});
    const c=openPreviewCache(raw),other=openPreviewCache(capture());
    fitCamera(cam,[c,other],760,345);
    const target=cam.target.slice();
    pan(cam,-17,22);
    const [x,y]=view(cam).project(target);
    close(x,380-17);close(y,345/2+22);
    zoom(cam,60,x,y);
    const [u,v]=view(cam).project(target);close(u,x);close(v,y);
    close(activeTime(c,.51,-.02),1.19);close(activeTime(c,1.15,.1),.55);
    const commands=[];
    const ctx=Object.fromEntries(['save','restore','moveTo','lineTo','beginPath','setLineDash','arc','fill','stroke','ellipse']
        .map(method=>[method,(...args)=>{assert.ok(args.flat().every(Number.isFinite));commands.push(method);}]));
    const points=renderReview(ctx,cam,[{cache:c,index:0},{cache:other,index:1}],{selected:'rain:R2'});
    assert.equal(points.length,c.frames[0].rows.length+other.frames[1].rows.length);
    assert.ok(commands.includes('lineTo'));
    assert.equal(hitTest(points,points.at(-1).x,points.at(-1).y).row,points.at(-1).row);
    assert.equal(hitTest(points,1e6,1e6),undefined);
});

test('oriented splats survive rotation-ring and local-scale edits, compilation, capture and anchor comparison',()=>{
    const src={version:1,id:'demo:rotate',nodes:[{id:'leaf',op:'splat',in:{scale:[3,1,.25]}},
        {id:'lamp',op:'light',in:{position:[0,0,0]}},{id:'fog',op:'volume'},{id:'stamp',op:'decal'}]};
    const v=view({...camera(),yaw:0,pitch:0,center:[0,0],scale:100});
    const before=compile(src).effect;
    const [leaf,light,volume,decal]=sceneObjects(src.nodes,before);
    assert.deepEqual(projectSplat(v,leaf),{major:300,minor:100,angle:0});
    const rings=editHandles(v,leaf,'rotation');
    assert.deepEqual(rings.map(h=>h.axis),[2]);
    assert.equal(pick(rings,[73,0]),rings[0]);
    assert.equal(pick(rings,[0,0]),undefined);
    const q=draggedValue(leaf,'rotation',rings[0],[77,0],[3,-77],true);
    close(q[2],Math.SQRT1_2);close(q[3],Math.SQRT1_2);
    src.nodes[0].in.rotation=q;
    const next={...leaf,rotation:q};
    const ellipse=projectSplat(v,next);
    close(ellipse.major,300);close(ellipse.minor,100);close(Math.abs(ellipse.angle),Math.PI/2);
    const local=editHandles(v,next,'scale').find(h=>h.axis===0);
    close(local.ux,0);close(local.uy,-1);
    src.nodes[0].in.scale=draggedValue(next,'scale',local,[0,0],[0,-48],true);
    const radius=editHandles(v,light,'radius')[0];
    src.nodes[1].in.radius=draggedValue(light,'radius',radius,[0,0],[25,0],true);
    assert.equal(draggedValue(light,'radius',radius,[0,0],[-600,0]),.25);
    src.nodes[2].in={size:draggedValue(volume,'size',editHandles(v,volume,'size')[1],[0,0],[0,-25])};
    src.nodes[3].in={size:draggedValue(decal,'size',editHandles(v,decal,'size')[0],[0,0],[100,0])};
    const after=compile(src).effect;
    assert.deepEqual(after.splats[0].scale,[3.5,1,.25]);
    assert.deepEqual(after.volumes[0].size,[1,1.25,1]);
    assert.deepEqual(after.decals[0].size,[2,1,1]);
    assert.equal(after.lights[0].radius,3.25);
    const record=e=>openPreviewCache(previewCache(createParticlePreview(e),[0]));
    const a=record(before),b=record(after),delta=comparePreviews(a,b);
    close(b.summary.bounds.max[1],3.5);
    close(b.summary.bounds.min[1],-3.5);
    assert.deepEqual(delta.anchors,{matched:4,onlyA:0,onlyB:0});
    close(delta.metrics.anchorAngle.max,Math.PI/2);
    close(delta.metrics.anchorSize.max,1);
    close(delta.metrics.lightRadius.max,.25);
    const ctx=Object.fromEntries(['save','restore','moveTo','lineTo','beginPath','setLineDash','arc','ellipse','fill','stroke','fillText']
        .map(method=>[method,(...args)=>assert.ok(args.flat().every(v=>typeof v==='string'||Number.isFinite(v)))]));
    drawScene(ctx,v,[next],next,2,'rotation');
    renderReview(ctx,camera(),[{cache:a,index:0},{cache:b,index:0}]);
    assert.deepEqual(compile(previewGraph(b,{time:0,anchors:true})).effect.splats,after.splats);
});

test('linked radius and quaternion edits stay read-only without locking unrelated axes',()=>{
    const nodes=[{id:'rot',op:'axis_angle'},{id:'leaf',op:'splat',in:{rotation:{ref:'rot'}}},
        {id:'lamp',op:'light',in:{radius:{param:'size'}}}];
    const {effect}=compile({id:'test:linked',version:1,nodes,parameters:{size:{default:1}}});
    const [leaf,lamp]=sceneObjects(nodes,effect),v=view(camera());
    assert.equal(editHandles(v,lamp,'radius').length,0);
    assert.equal(editHandles(v,leaf,'rotation').length,0);
    assert.equal(editHandles(v,leaf,'position').length,3);
    assert.equal(editHandles(v,lamp,'scale').length,0);
});

test('external event sources do not alias a local emitter or start descendants without a host',()=>{
    const {effect}=compile(project('cascade'));
    const route=effect.emitters.find(e=>e.name==='splash').gpu_physics.on_event;
    route.external=true;
    const frame=createParticlePreview(effect,[],steps);
    assert.ok(frame(1).length>0);
    assert.ok(frame(1).every(r=>r.track.emitter==='rain'));
    assert.deepEqual(frame.cues,[]);
    const cache=openPreviewCache(previewCache(frame,[1,2]));
    assert.deepEqual(cache.summary.unboundEmitters,['splash']);
    assert.equal(comparePreviews(cache,cache).status,'partial');
});

test('an external-only death listener compiles but remains unbound during capture',()=>{
    const src=project('cascade');
    const keep=new Set(['pool','flash','spark','impact','halo','splash']);
    src.nodes=src.nodes.filter(n=>keep.has(n.id));
    const node=src.nodes.find(n=>n.id==='impact');
    node.op='on_port';node.in.port='lfx_study:retired';node.in.type='death';delete node.in.parent;
    const {effect,report}=compile(src);
    assert.ok(report.coverage.stages.includes('particle_death'));
    const cache=openPreviewCache(previewCache(createParticlePreview(effect),[0,.5,1]));
    assert.equal(cache.summary.rows,0);
    assert.deepEqual(cache.summary.unboundEmitters,['splash']);
});

test('source links retain the calling instance and deep member port, including library diagnostics',()=>{
    const graph=project('chord');
    const expected={root:'rhythm',members:[{module:'Phrase',id:'score'},{module:'Rhythm',id:'accent'}],port:'seconds'};
    for(const path of ['instance.rhythm.Phrase.score.accent.in.seconds','modules.Rhythm.nodes.accent.in.seconds',
        'nodes[0].score.accent.in.seconds'])assert.deepEqual(sourceTarget(graph,path),expected);
    assert.equal(sourceTarget(graph,'nodes[500].in.speed'),null);
    assert.deepEqual(sourceTarget(graph,'nodes[1].in.rate'),{root:'hatch',members:[],port:'rate'});
    graph.nodes.push({id:'dormant',op:'axis_angle'});
    const {report}=compile(graph);
    report.budget.emitters=2;
    const list=graphDiagnostics(graph,report);
    assert.ok(list.some(d=>d.code==='UNUSED'&&d.target.root==='dormant'));
    assert.ok(list.some(d=>d.code==='PRESSURE'&&d.used===2&&d.limit===2));
    graph.modules.Rhythm.nodes[1].in.seconds=-1;
    assert.throws(()=>compile(graph),e=>{assert.deepEqual(sourceTarget(graph,e.path),expected);return true;});
});

test('every editor, trace and review import and sample can be served by the local CLI allowlist',()=>{
    const cli=read('cli.mjs'),block=cli.slice(cli.indexOf('const files=new Map'),cli.indexOf('const server=createServer'));
    const names=new Set([...block.matchAll(/'([^']+)'/g)].map(m=>m[1]));
    const seen=new Set();
    function visit(file) {
        if(seen.has(file))return;
        seen.add(file);
        assert.ok(names.has(file),'Missing static asset '+file);
        const content=read(file);
        const regex=file.endsWith('.html')?/(?:href|src)="\.\/([^"]+)"/g:/\b(?:from|import)\s*['"]\.\/([^'"]+)['"]/g;
        if(!file.endsWith('.css'))for(const m of content.matchAll(regex))visit(m[1]);
    }
    visit('index.html');
    assert.ok(seen.has('medium-tables.mjs')&&seen.has('review-view.mjs'));
    const select=read('index.html').split('<select id="samples"')[1].split('</select>')[0];
    for(const m of select.matchAll(/<option value="([^"]+)"/g)) {
        assert.ok(names.has(m[1]),'Missing example '+m[1]);
        assert.equal(project(m[1]).version,1);
    }
    for(const [page,files] of [['review.html',['review.mjs']],['index.html',['editor.mjs','preview.mjs']]]) {
        const ids=[...read(page).matchAll(/\bid="([^"]+)"/g)].map(m=>m[1]);
        assert.equal(new Set(ids).size,ids.length);
        for(const f of files)for(const ref of read(f).matchAll(/\$\('([^']+)'\)/g))
            assert.ok(ids.includes(ref[1])||ref[1]==='definition',f+' references missing #'+ref[1]);
    }
});
