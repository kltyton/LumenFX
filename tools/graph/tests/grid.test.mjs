import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {centerCell,compile,stepKernel} from '../sdk.mjs';
import {section,pickCell,cellIndex,pointAt,drawSection} from '../grid-view.mjs';

const sample=name=>JSON.parse(readFileSync(new URL('../examples/'+name+'.lfxgraph',import.meta.url)));
function four(reads,options={}) {
    const input={count:30,rows:3,layers:2,...options};
    const nodes=reads.map(([op,args],i)=>{
        const id='sample'+i;
        input['xyzw'[i]]={ref:id};
        return {op,id,in:args};
    });
    return compile({version:1,id:'test:cells',nodes:[...nodes,{id:'grid',op:'kernel',in:input}]});
}
function edges(delta,extent) {
    return four(['clamp','wrap','zero','mirror'].map(edge=>['grid_read',{edge,...delta}]),extent);
}
const state=Float32Array.from({length:120},(_,i)=>1+Math.floor(i/4));
const values=(r,id=0,s=state)=>Array.from(stepKernel(r.reference,s).subarray(4*id,4*id+4));

test('different boundary operators survive CSE, and never cross a row or a layer',()=>{
    const adjacent=edges({dx:-1});
    assert.deepEqual(values(adjacent,5),[6,10,0,6]);
    assert.deepEqual(values(edges({dx:1}),9),[10,6,0,10]);
    assert.deepEqual(values(edges({dy:-2}),15),[16,21,0,21]);
    assert.deepEqual(values(edges({dz:1}),29),[30,15,0,30]);
    assert.deepEqual(values(edges({dx:-16,dy:16,dz:-16})),[11,10,0,10]);
    assert.deepEqual(values(edges({dx:-2,dy:-1,dz:-1})),[1,29,0,2]);
    assert.deepEqual(values(edges({dy:16,dz:-16},{rows:1,layers:1}),1),[2,2,0,2]);
    assert.deepEqual(values(four(['x','y','z','w'].map(slot=>['grid_read',{slot,dx:1}])),0,
        Float32Array.from({length:120},(_,i)=>i)),[4,5,6,7]);
    assert.deepEqual(values(four([['read',{slot:'x',offset:-1}]]),5),[5,0,0,0]);
    assert.equal(adjacent.report.plan.totals.stateBytes,30*32);
    assert.deepEqual(adjacent.report.plan.grid,[5,3,2]);
    assert.match(adjacent.kernel.vulkan,/lfx_mirror/);
    assert.equal(compile(sample('wave')).kernel.grid,undefined);
});

test('coordinates, dimensions, axis limits and shape validation',()=>{
    const read=(...names)=>names.map(slot=>['read',{slot}]);
    assert.deepEqual(values(four(read('cell_x','cell_y','cell_z','index')),28),[3,2,1,28]);
    assert.deepEqual(values(four(read('width','height','depth','count'))),[5,3,2,30]);
    assert.throws(()=>edges({dx:17}),{code:'TYPE'});
    assert.throws(()=>edges({dy:-17}),{code:'TYPE'});
    assert.throws(()=>edges({dz:1.5}),{code:'TYPE'});
    assert.throws(()=>edges({},{count:31}),{code:'GRID'});
    assert.throws(()=>edges({},{count:65537}),{code:'TYPE'});
    assert.throws(()=>edges({},{layers:0}),{code:'TYPE'});
    assert.throws(()=>stepKernel({...edges({}).reference,grid:[2,3,4]},state),{code:'GRID'});
    const max=edges({},{count:65536,rows:32,layers:32});
    assert.deepEqual(max.kernel.grid,[64,32,32]);
});

test('3D heat conserves the pulse, reaches six neighbors and starts in the middle of each axis',()=>{
    const {kernel,reference}=compile(sample('diffusion'));
    assert.equal(centerCell(kernel),228);
    const impulse=new Float32Array(kernel.count*4);
    impulse[228*4]=1;
    let data=stepKernel(reference,impulse);
    assert.deepEqual(Array.from({length:kernel.count},(_,i)=>i).filter(i=>data[4*i]>0),
        [164,220,227,228,229,236,292]);
    assert.equal(data[228*4+2],3);
    assert.equal(data[228*4+3],Math.fround(3.5/6));
    for(let i=1;i<60;i++)data=stepKernel(reference,data);
    assert.ok(Math.abs(data.reduce((sum,v,i)=>i%4?sum:sum+v,0)-1)<1e-5);
    assert.equal(impulse[228*4],1);
});
test('2D ripple is symmetric, with two independent substeps and immutable input',()=>{
    const {kernel,reference}=compile(sample('pool'));
    assert.deepEqual(kernel.grid,[21,21,1]);
    const input=new Float32Array(kernel.count*4);
    input[220*4]=1;
    const next=stepKernel(reference,input);
    for(const offset of [1,2,21,42]) {
        assert.equal(next[4*(220-offset)],next[4*(220+offset)]);
        assert.ok(next[4*(220-offset)]>0);
    }
    assert.equal(next[4*223],0);
    assert.equal(input[4*220],1);
});

test('orthogonal picking agrees with GPU strides on nonsquare planes and rejects margins',()=>{
    const grid=[5,3,2],cursor=[3,1,1];
    for(const plane of ['xy','xz','yz']) {
        const view=section(grid,cursor,plane);
        const {w,h,u,v,dx,dy,base,du,dv}=view;
        for(let j=0;j<h;j++)for(let i=0;i<w;i++) {
            const hit=pickCell(view,cursor,[16+(i+.5)*dx,372-(j+.5)*dy]);
            assert.equal(cellIndex(grid,hit),base+du*i+dv*j);
            assert.equal(hit[u],i);
            assert.equal(hit[v],j);
        }
        for(const point of [[15,46],[344,46],[80,372],[80,43]])assert.equal(pickCell(view,cursor,point),null);
        assert.deepEqual(cursor,[3,1,1]);
    }
});

test('a large replay slice preserves narrow positive and negative peaks and exact cursor selection',()=>{
    const grid=[65536,1,1],buf=new Float32Array(65536*4);
    buf[0]=1;buf[4*240]=-1;
    const rects=[];
    const ctx={
        fillRect(x,y,w,h){if(h===328)rects.push([x,y,w,h,this.fillStyle]);},
        save(){},restore(){},strokeRect(){},fillText(){}
    };
    assert.deepEqual(pointAt(grid,65535),[65535,0,0]);
    assert.equal(drawSection(ctx,buf,grid,pointAt(grid,65535),'xy',0),65535);
    assert.equal(rects.length,328);
    assert.deepEqual(rects[0],[16,44,1,328,'rgb(62,226,222)']);
    assert.deepEqual(rects[1],[17,44,1,328,'rgb(255,148,73)']);
    for(const id of [0,4,5,14,15,29])assert.equal(cellIndex([5,3,2],pointAt([5,3,2],id)),id);
});

test('instruction interning includes edge policy and all three integer offsets',()=>{
    const nodes=[],input={count:30,rows:3,layers:2};
    for(const [out,edge,dx,dy] of [['x','zero',-1,0],['y','wrap',-1,0],
                                  ['z','wrap',0,-1],['w','wrap',0,-1]]) {
        nodes.push({id:'load'+out,op:'grid_read',in:{edge,dx,dy}});
        nodes.push({id:'sum'+out,op:'compute',in:{formula:'a + 10',a:{ref:'load'+out}}});
        input[out]={ref:'sum'+out};
    }
    nodes.push({id:'out',op:'kernel',in:input});
    const result=compile({version:1,id:'test:reuse',nodes});
    assert.equal(result.report.plan.instructions,3);
    assert.deepEqual(values(result),[10,15,21,21]);
});
