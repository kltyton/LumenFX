import {test} from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {spawnSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,createCompiler,stepKernel,formulaFunctions} from '../sdk.mjs';

const example=file=>JSON.parse(readFileSync(new URL('../examples/'+file+'.lfxgraph',import.meta.url)));
const input=(d,id)=>d.nodes.find(n=>n.id===id).in;
const compute=(formula,a=0,b=0,c=0,d=0)=>({version:1,id:'sample:kernel',nodes:[
    {id:'formula',op:'compute',in:{formula,a,b,c,d}},
    {id:'test',op:'kernel',in:{count:1,x:{ref:'formula'}}}
]});
const value=(...args)=>stepKernel(compile(compute(...args)).reference,new Float32Array(4))[0];

test('safe parser handles precedence, unary negation and function arity, GLSL is generated from typed tokens',()=>{
    assert.equal(value('2 + 3 * 4 - 8 / 2'),10);
    assert.equal(value('a - b - c',9,2,3),4);
    assert.equal(value('-(2-5)/.5 - 1.0e-1 * 10'),5);
    assert.equal(value('mix(0, 1, saturate((a+b)/c))',2,3,10),.5);
    assert.equal(value('sign(-1) + clamp(1, 2, 0) + step(.1, 1)'),1);
    assert.equal(value('1/0 + sqrt(-9)'),0);
    for(const formula of ['pi;discard','1 +','hello(1)','sin(1,2)','sqrt()', '2a','a++','a.b',
        'state[0]', '#define a', '1e500','a'.repeat(65),'('.repeat(30)+'1'+')'.repeat(30)]) {
        assert.throws(()=>compile(compute(formula)),err=>err.code==='FORMULA' && err.path.startsWith('nodes[0].in.formula@'));
    }
    for(const [op,arity] of Object.entries(formulaFunctions)) {
        const expression=op+'('+'abcd'.slice(0,arity).split('').join(',')+')';
        assert.ok(Number.isFinite(value(expression,.25,.2,.3)));
        const graph=compute(expression,{ref:'clock'},.2,.3,.4);
        graph.nodes.push({op:'read',id:'clock',in:{slot:'time'}});
        const {reference,kernel}=compile(graph);
        assert.match(kernel.opengl,/frame\.x/);
        assert.doesNotMatch(kernel.opengl,/undefined/);
        const dynamic=stepKernel(reference,new Float32Array(4),{time:.25})[0];
        assert.ok(Math.abs(dynamic-value(expression,.25,.2,.3))<1e-6,op);
    }
});

test('compute graph clamps neighbors, ping-pongs, caches overrides and plans dependent dispatches',()=>{
    const graph=example('wave');
    const result=compile(graph);
    assert.equal(result.effect,undefined);
    const {kernel,reference,report:{plan}}=result;
    assert.equal(plan.totals.stateBytes,4096);
    assert.equal(plan.totals.groups,4);
    assert.equal(plan.output,'A');
    assert.equal(plan.dispatches[1].after,0);
    assert.equal(plan.dispatches[1].barrier,'storage');
    assert.deepEqual(kernel.bindings.map(b=>b.bytes),[16,2048,2048]);
    assert.match(kernel.opengl,/^#version 430 core/);
    assert.match(kernel.vulkan,/^#version 450/);
    assert.match(kernel.opengl,/previous\[clamp\(id/);
    assert.match(kernel.opengl,/id >= count/);
    const initial=new Float32Array(512);
    initial[0]=1;
    const state=stepKernel(reference,initial);
    assert.equal(initial[0],1);
    assert.ok(state[0]<1&&state[4]>0&&state[8]>0);
    assert.equal(state[12],0);
    assert.equal(state.at(-4),0);
    assert.ok(Math.abs(state[0]+state[4]+state[8]-1)<1e-6);
    assert.throws(()=>stepKernel(reference,initial.slice(4)),{code:'STATE'});
    const session=createCompiler();
    const slow=session.compile(graph,{overrides:{speed:.1}});
    assert.notEqual(slow.kernel.opengl,kernel.opengl);
    session.compile(graph,{overrides:{speed:.1}});
    assert.deepEqual(session.stats(),{hits:1,misses:1,size:1});
});

test('bounded state reads, exclusive targets, group limits and stage isolation',()=>{
    const graph=example('wave');
    assert.throws(()=>compile(graph,{limits:{groups:3}}),{code:'BUDGET'});
    assert.throws(()=>compile(graph,{limits:{stateBytes:4000}}),{code:'BUDGET'});
    input(graph,'left').offset=-17;
    assert.throws(()=>compile(graph),{code:'TYPE'});
    input(graph,'left').offset=-1;
    input(graph,'left').slot='time';
    assert.throws(()=>compile(graph),{code:'OFFSET'});
    input(graph,'left').slot='x';
    input(graph,'wave').steps=9;
    assert.throws(()=>compile(graph),{code:'TYPE'});
    input(graph,'wave').steps=3;
    assert.equal(compile(graph).report.plan.output,'B');
    graph.nodes.push({id:'lamp',op:'light'});
    assert.throws(()=>compile(graph),{code:'OUTPUT'});
    graph.nodes.pop();
    graph.nodes.push({id:'color',op:'channel'});
    input(graph,'wave').w={ref:'color'};
    assert.throws(()=>compile(graph),{code:'PORT'});
});

test('material scalar channels share formula results and reject untrusted input',()=>{
    const graph=example('iris');
    const {effect}=compile(graph);
    const source=effect.materials.rings.custom_glsl;
    assert.equal(source.match(/length\(vec2/g).length,1);
    assert.equal(source.match(/sin\(/g).length,1);
    assert.match(source,/max\(vec3\(0\.0\), vec3/);
    input(graph,'bands').formula='1); while(true){}';
    assert.throws(()=>compile(graph),{code:'FORMULA'});
    input(graph,'bands').formula='a'.repeat(513);
    assert.throws(()=>compile(graph),{code:'TYPE'});
});

test('kernel-only CLI cannot silently emit an empty effect pack',()=>{
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    const file=fileURLToPath(new URL('../examples/wave.lfxgraph',import.meta.url));
    const run=(...args)=>spawnSync(process.execPath,[cli,...args],{encoding:'utf8'});
    const emit=run('emit',file);
    assert.equal(emit.status,0);
    assert.deepEqual(JSON.parse(emit.stdout),compile(example('wave')).kernel);
    for(const [cmd,path] of [['build','test'],['bundle','test.zip']]) {
        const failure=run(cmd,file,path);
        assert.equal(failure.status,1);
        assert.equal(JSON.parse(failure.stderr).code,'TARGET');
    }
});
