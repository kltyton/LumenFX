import test from 'node:test';
import assert from 'node:assert/strict';
import {camera,view,axes,pick,translate,sceneObjects,measure} from '../gizmo.mjs';
import {compile} from '../compiler.mjs';

test('Orthographic camera preserves the original preview and ignores view-aligned axes',()=>{
    const cam=camera();
    assert.deepEqual(view(cam).project([0,0,0]),[320,268]);
    cam.target=[42,-6,17];
    cam.center=[310,180];
    for(const [yaw,pitch,indices] of [[0,0,[0,1]],[0,Math.PI/2,[0,2]],[Math.PI/2,0,[1,2]]]) {
        const v=view({...cam,yaw,pitch});
        assert.deepEqual(v.project(cam.target),cam.center);
        assert.deepEqual(axes(v,cam.target).map(h=>h.axis),indices);
    }
});

test('Projected movement yields the same local displacement after orbit, pan and zoom',()=>{
    const initial=[2,1,0];
    for(const [yaw,pitch,scale] of [[.7,.28,95],[-1.2,-.8,240],[2.8,.5,10]]) {
        const v=view({...camera(),yaw,pitch,scale,center:[140,190]});
        const handles=axes(v,initial);
        assert.equal(handles.length,3);
        assert.equal(pick(handles,v.project(initial)),undefined);
        for(const h of handles) {
            const start=h.tip;
            assert.equal(pick(handles,start),h);
            const end=start.map((x,i)=>x-v.basis[h.axis][i]*.62);
            const expected=initial.slice();
            expected[h.axis]-=.62;
            assert.deepEqual(translate(h,initial,start,end),expected);
            expected[h.axis]=initial[h.axis]-.5;
            assert.deepEqual(translate(h,initial,start,end,true),expected);
        }
    }
    assert.deepEqual(initial,[2,1,0]);
});

test('Linked positions remain read-only and are resolved in the correct compiled scene',()=>{
    const nodes=[
        {id:'lamp',op:'light',in:{position:{ref:'offset'}}},
        {id:'mark',op:'decal'}, {id:'fog',op:'volume'}, {id:'spot',op:'splat'},
        {id:'rim',op:'light',in:{position:[3,4,5]}},
        {id:'offset',op:'vector',in:{x:3,y:1,z:-2}}
    ];
    const project={id:'demo:scene',version:1,nodes};
    const {effect}=compile(project);
    const scene=sceneObjects(nodes,effect);
    assert.deepEqual(scene.map(o=>o.id),['lamp','mark','fog','spot','rim']);
    assert.deepEqual(scene[0].position,[3,1,-2]);
    assert.equal(scene[0].locked,'offset');
    assert.equal(scene[4].locked,undefined);
    assert.deepEqual(scene[4].position,[3,4,5]);
    assert.equal(Object.hasOwn(effect.lights[0],'locked'),false);
});

test('Measurement includes the radius boundary and never treats volumes as point lights',()=>{
    const light={kind:'light',position:[1,2,3],radius:5};
    assert.deepEqual(measure(light,[4,2,-1]),{inside:true,distance:5});
    assert.equal(measure(light,[4,2,-1.01]).inside,false);
    assert.equal(measure({...light,kind:'volume'},[1,2,3]).inside,undefined);
});
