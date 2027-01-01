import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {compile,collisionScene,scenePreset,createParticlePreview,previewCache} from '../sdk.mjs';

const close=(v,expected,eps=1e-7)=>assert.ok(Math.abs(v-expected)<eps,v+' vs '+expected);
const read=name=>JSON.parse(readFileSync(new URL('../examples/'+name,import.meta.url)));
const zero=[0,0,0],right=[1,-1,-1,0,1.002,1,1,0],left=[-1.002,-1,-1,0,-1,1,1,0];
const tri={previous:[0,0,0,1,0,0,0,0,1],indices:[0,1,2]};
function preview(scene,changes={},physics={},floor=null) {
    const effect=compile(read('impact.lfxgraph')).effect;
    const e=effect.emitters[0];
    Object.assign(e,{shape:{type:'point'},rate:0,loop:false,bursts:[{time:0,count:1}],lifetime:1,
        start_speed:10,start_direction:[1,0,0],acceleration:zero},changes);
    Object.assign(e.gpu_physics,{radius:.1,friction:0,restitution:1},physics);
    return createParticlePreview(effect,[],{scene,floor});
}

test('thin opposite walls select earliest radius-expanded contacts and cache exact normals through scrubbing',()=>{
    const scene={boxes:[left,right]},frame=preview(scene);
    const cache=previewCache(frame,[.09,.27,.5]);
    assert.equal(cache.contactCount,6);
    assert.equal(cache.eventsIncomplete,false);
    assert.equal(cache.contactsIncomplete,false);
    const [a,b]=cache.contacts;
    assert.equal(a.collider,'block:1');
    assert.equal(b.collider,'block:0');
    close(a.time,.09);close(b.time,.27);
    close(a.position[0],.9);close(b.position[0],-.9);
    close(a.velocity[0],-10);close(b.velocity[0],10);
    assert.deepEqual(a.normal,[-1,0,0]);
    assert.deepEqual(cache.events[0].normal,a.normal);
    assert.equal(cache.frames[1].rows.find(r=>r.id===cache.events[1].id).event.collider,b.collider);
    assert.equal(frame.scene.outlines(.27).length,12);
    assert.deepEqual(cache.options.scene,scene);
    cache.options.scene.boxes[0][0]=-4;
    assert.equal(frame.options.scene.boxes[0][0],-1.002);
    frame(0);
    assert.deepEqual(previewCache(frame,[.5]).frames[0],cache.frames[2]);
});

test('entity, local-space and window gates, floor precedence, grazing support and initial overlaps',()=>{
    const boxes=[[.5,-1,-1,1,.51,1,1,1],right];
    assert.equal(preview({boxes}).cues[0].collider,'block:1');
    assert.equal(preview({boxes},{},{entity_collisions:true}).cues[0].collider,'entity:0');
    assert.equal(preview({boxes},{},{world_radius:0}).cues.length,0);
    assert.equal(preview({boxes},{local_space:true}).cues.length,0);
    const gravity={start_speed:0,acceleration:[0,-10,0]};
    const shelf={boxes:[[-1,-1,-1,0,1,-.5,1,0]]};
    assert.equal(preview(shelf,gravity,{},-.2).cues[0].collider,'plane');
    const supported=preview(shelf,gravity,{restitution:0},-1);
    assert.equal(supported.cues[0].collider,'block:0');
    close(supported(.99)[0].state.position[1],-.4);
    const clipped=preview({boxes:[[-1,-1,-1,0,1,-.05,1,0]]},gravity);
    assert.equal(clipped.cues.length,0);
    close(clipped(.8)[0].state.position[1],.05);
    assert.equal(clipped.truncated,false);
});

test('double-sided triangles solve face, edge, cap and accelerated near misses without tunnelling',()=>{
    const scene=collisionScene({mesh:tri});
    const hit=(p,v=[0,-2,0],a=zero)=>scene.first(p,v,a,1,{radius:.1},0,{queries:500});
    const face=hit([.3,1,.3]);
    assert.equal(face.collider,'triangle:0');close(face.t,.45);
    close(hit([.3,-1,.3],[0,2,0]).normal[1],-1);
    const edge=hit([-.06,1,.4]);
    close(edge.t,.46);close(edge.normal[0],-.6);close(edge.normal[1],.8);
    close(hit([-.06,1,0]).t,.46);
    close(hit([-.06,1,.4],zero,[0,-4,0]).t,Math.sqrt(.46));
    assert.equal(hit([-.11,1,.4]),undefined);
    close(hit([.3,.2,.3],[0,-100,0],[0,10000,0]).t,(100-Math.sqrt(8000))/1e4);
});

test('translating and deforming poses use relative surface velocity and the same geometry as preview lines',()=>{
    const lift=collisionScene({mesh:{...tri,current:[0,1,0,1,1,0,0,1,1]}});
    const hit=lift.first([.3,.6,.3],zero,zero,1,{radius:.1},0,{queries:20});
    close(hit.t,.5);close(hit.surface[1],1);
    close(lift.outlines(.5)[0].points[1][1],.5);
    close(lift.outlines(2)[0].points[1][1],1);
    const ramp=collisionScene({mesh:{...tri,current:[0,0,0,1,1,0,0,0,1]}});
    const budget={queries:500};
    const contact=ramp.first([.35,.25,.2],zero,zero,1,{radius:.05},0,budget);
    close((.25-.35*contact.t)/Math.hypot(1,contact.t),.05);
    assert.ok(contact.surface[1]>.35);
    assert.equal(!!budget.truncated,false);
    const platform={mesh:{...tri,origin:[-.3,-.6,-.3],current:[0,1,0,1,1,0,0,1,1]}};
    const frame=preview(platform,{start_speed:0},{world_radius:0});
    const first=frame.contactCache().contacts[0];
    close(first.time,.5);close(first.speed,1);close(first.velocity[1],2);
    close(frame(.75)[0].state.position[1],.5);
});

test('preview scene and cache inputs are bounded independently of graph compilation',()=>{
    assert.deepEqual(scenePreset('steps'),read('steps.preview.json').scene);
    assert.equal(collisionScene(scenePreset('slope')).triangles,2);
    assert.equal(collisionScene(scenePreset('lift')).step(.245,1),.25-.245);
    for(const scene of [{},{boxes:[right],extra:true},{boxes:[[-1,0,0,0,1,1,1,1]]},
        {boxes:Array(513).fill(right)},{boxes:Array(33).fill([-1,0,0,1,1,1,1,1])},
        {mesh:{...tri,indices:[0,1,3]}},{mesh:{...tri,current:[1,2,3]}},{mesh:{...tri,times:[1,1]}},
        {mesh:{...tri,indices:Array(6147).fill(0)}}])
        assert.throws(()=>collisionScene(scene),RangeError);
    assert.throws(()=>scenePreset('missing'),RangeError);
});
