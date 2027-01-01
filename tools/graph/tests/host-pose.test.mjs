import test from 'node:test';
import assert from 'node:assert/strict';
import {hostPath,hostDirection,createParticlePreview,previewCache} from '../sdk.mjs';

const assertVector=(actual,expected)=>expected.forEach((x,i)=>assert.ok(Math.abs(actual[i]-x)<1e-7,actual+' vs '+expected));
const path=[[0,0,0,0,0,0,0,1,1,1,1],[2,4,0,0,0,2,0,0,1,1,3]];
const emitter={name:'probe',rate:0,delay:0,max_particles:8,duration:4,loop:false,
    bursts:[{time:0,count:1}],shape:{type:'point'},lifetime:3,start_speed:1,start_direction:[0,0,1]};

test('host pose uses quaternion short arcs, preserves old paths and protects its keys',()=>{
    const track=hostPath(path),mid=track.pose(1);
    assert.deepEqual(track(1),[2,0,0]);
    assertVector(hostDirection(mid,[0,0,1]),[2,0,0]);
    mid.scale.fill(0);
    assert.deepEqual(track.pose(1).scale,[1,1,2]);
    const q=hostPath([[0,0,0,0,0,0,0,1],[2,0,0,0,0,0,0,-1]]);
    assertVector(hostDirection(q.pose(1),[1,2,3]),[1,2,3]);
    assert.deepEqual(hostPath([[0,1,2,3]])(1),[1,2,3]);
    for(const key of [[0,0,0,0,0,0,0,0],[0,0,0,0,1],[0,0,0,0,0,0,0,1,1,1,Infinity]])
        assert.throws(()=>hostPath([key]),RangeError);
});

test('world launches at the birth pose, local tracks follow rotation and scale during reverse scrub',()=>{
    const local=createParticlePreview({emitters:[{...emitter,local_space:true}]},[],{path});
    const r=local(1)[0];
    assertVector(r.state.position,[4,0,0]);
    assertVector(r.state.velocity,[2,0,0]);
    assertVector(local(2)[0].state.position,[4,0,-6]);
    assert.deepEqual(local(1)[0].state,r.state);
    const world=createParticlePreview({emitters:[{...emitter,delay:1}]},[],{path});
    assertVector(world(2)[0].state.position,[4,0,0]);
    assertVector(world(2)[0].state.velocity,[2,0,0]);
    const cache=previewCache(local,[1,2]);
    assert.deepEqual(cache.frames[0].pose,local.host.pose(1));
    assert.deepEqual(cache.frames[1].host,[4,0,0]);
});

test('pose-aware impact and the child inherit the world velocity exactly once',()=>{
    const parent={...emitter,velocity_min:[1,0,0],velocity_max:[1,0,0],
        gpu_physics:{solver:'ballistic',world_radius:3,restitution:1,friction:0}};
    const child={...emitter,name:'child',bursts:[],gpu_physics:{solver:'ballistic',
        on_event:{type:'collision',source:'probe',inherit_velocity:.5,limit:8,min_speed:0}}};
    const frame=createParticlePreview({emitters:[parent,child]},[],{path:[[0,0,0,0,1,0,0,1,2,1,2]],floor:-1});
    assert.ok(Math.abs(frame.cues[0].time-.5)<1e-8);
    const row=frame(.5).find(r=>r.track.emitter==='child');
    assertVector(row.state.position,[1,-1,0]);
    assertVector(row.state.velocity,[1,-1,0]);
});
