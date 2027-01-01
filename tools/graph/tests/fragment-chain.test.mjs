import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {execFileSync} from 'node:child_process';
import {fileURLToPath} from 'node:url';
import {compile,extract,insert,eventChain,createParticlePreview,previewCache} from '../sdk.mjs';

const path=name=>fileURLToPath(new URL('../examples/'+name+'.lfxgraph',import.meta.url));
const read=name=>JSON.parse(readFileSync(path(name)));
const node=(graph,name)=>graph.nodes.find(n=>n.id===name);
const passes=result=>result.report.plan.dispatches.filter(p=>p.kernel==='LumenFXJsonEvents');

test('mixed selection captures just its library closure, shares the nested call and rebinds both outputs',()=>{
    const graph=read('chord'),before=structuredClone(graph);
    const ids=['rhythm','first','second','spark','gold','green','amber'];
    const fragment=extract(graph,ids);
    assert.deepEqual(Object.keys(fragment.modules).sort(),['Phrase','Rhythm']);
    assert.deepEqual(Object.keys(fragment.inputs).sort(),['hatch','heading','soft']);
    assert.deepEqual(Object.keys(fragment.parameters),['pace']);
    const target={...graph,nodes:graph.nodes.filter(n=>!ids.includes(n.id))};
    const {project}=insert(target,fragment,{bindings:{hatch:'hatch',heading:'heading',soft:'soft'}});
    assert.equal(node(project,'rhythm').module,'Phrase_2');
    assert.equal(node(project.modules.Phrase_2,'score').module,'Rhythm_2');
    assert.deepEqual(node(project,'second').in.events,{ref:'rhythm',port:'echo'});
    const options={overrides:{pace:1.5}};
    assert.deepEqual(compile(project,options).effect,compile(graph,options).effect);
    delete fragment.modules.Rhythm;
    assert.throws(()=>insert(target,fragment),{code:'MODULE'});
    assert.deepEqual(graph,before);
});

test('external named ports, explicit arguments, owner boundaries and CLI extraction preserve their types',()=>{
    const graph=read('chord'),fragment=extract(graph,['first','second']);
    assert.deepEqual(fragment.inputs,{hatch:'emitter',rhythm:'events',rhythm_echo:'events'});
    const bindings={hatch:'hatch',rhythm:'rhythm',rhythm_echo:{ref:'rhythm',port:'echo'}};
    const {project}=insert(graph,fragment,{bindings});
    assert.deepEqual(node(project,'second_2').in.events,bindings.rhythm_echo);
    assert.throws(()=>insert(graph,fragment,{bindings:{rhythm_echo:'hatch'}}),{code:'PORT'});
    assert.throws(()=>insert(graph,fragment,{bindings:{typo:'hatch'}}),{code:'PORT'});
    const options={module:'Phrase'};
    const member=extract(graph,['echo'],options);
    assert.deepEqual(member.inputs,{score_accent:'events'});
    assert.equal(member.parameters.speed.default,1);
    assert.equal(member.modules,undefined);
    const deeper=extract(graph,['score','echo'],options);
    assert.deepEqual(Object.keys(deeper.modules),['Rhythm']);
    assert.deepEqual(deeper.inputs,{});
    const cli=fileURLToPath(new URL('../cli.mjs',import.meta.url));
    assert.deepEqual(JSON.parse(execFileSync(process.execPath,[cli,'extract',path('chord'),'score,echo','Phrase'])),deeper);
    assert.deepEqual(extract(read('duet'),['fire'],{module:'Chorus'}).inputs,{launch:'emitter',rhythm:'events'});
    assert.throws(()=>extract(graph,['echo'],{module:'missing'}),{code:'MODULE'});
});

test('cross-layer paths distinguish sibling arguments and capture wires through two instance boundaries',()=>{
    const duet=read('duet'),before=structuredClone(duet);
    const voices=extract(duet,['high.rhythm','low.rhythm','low.fire','tail']);
    const speeds=voices.nodes.filter(n=>n.op==='remap_events').map(n=>n.in.speed);
    assert.deepEqual(speeds,[{param:'pace'},1.6]);
    assert.deepEqual(voices.parameters,duet.parameters);
    assert.deepEqual(voices.inputs,{high_beat:'events',low_beat:'events',echo:'emitter'});
    assert.equal(node(voices,'tail').in.source.ref,'low');
    assert.equal(node(voices,'low').in.events.ref,'low_rhythm');
    assert.deepEqual(duet,before);
    const chord=read('chord');
    chord.nodes.push({id:'rhythm_score_accent',op:'number'});
    const segment=extract(chord,['rhythm.score.accent','rhythm.echo','second']);
    const accent=segment.nodes.find(n=>n.op==='curve_events');
    assert.equal(accent.id,'rhythm_score_accent_2');
    assert.equal(node(segment,'rhythm_echo').in.events.ref,accent.id);
    assert.equal(node(segment,'second').in.events.ref,'rhythm_echo');
    assert.deepEqual(segment.inputs,{rhythm_score_gain:'curve',hatch:'emitter'});
    assert.throws(()=>extract(chord,['rhythm','rhythm.echo']),{code:'MODULE'});
    assert.throws(()=>extract(chord,['rhythm.score.typo']),{code:'MODULE'});
});

test('layered kernels retire deep to shallow then spawn shallow to deep and skip empty levels',()=>{
    const route=(name,source,type)=>({name,gpu_physics:{on_event:{source,type}}});
    const root={name:'a'},b=route('b','a','spawn'),c=route('c','a','death'),d=route('d','b','spawn');
    const e=route('e','b','collision'),f=route('f','c','death');
    assert.deepEqual(eventChain([b,c,root]).passes,[{depth:1,phase:'all',names:['b','c']}]);
    assert.deepEqual(eventChain([d,e,f,c,b,root]).passes,[
        {depth:2,phase:'retire',names:['e','f']},{depth:1,phase:'retire',names:['c']},
        {depth:1,phase:'spawn',names:['b']},{depth:2,phase:'spawn',names:['d']}]);
    assert.throws(()=>eventChain([b,route('a','b','spawn')]),{code:'CYCLE'});
    assert.throws(()=>eventChain([b]),{code:'EVENT_SOURCE'});
    assert.throws(()=>eventChain([root,root]),{code:'ID'});
    const result=compile(read('cascade'));
    assert.deepEqual(passes(result).map(p=>[p.depth,p.phase,...p.targets,p.groups]),
        [[2,'retire','mist',1],[1,'retire','splash',1],[3,'spawn','flare',1]]);
    assert.equal(result.report.plan.buffers.eventBytes,96);
    const {dispatches,analysis}=result.report.plan;
    for(const pass of passes(result).slice(1))assert.ok(analysis.hazards.some(h=>
        h.from===pass.after&&h.to===dispatches.indexOf(pass)&&h.kind==='RAW'&&h.name==='ParticlesBuffer'));
});

test('eight edge limit applies independently of declaration order and survives lowering through render outputs',()=>{
    const graph=read('cascade');
    function add(depth) {
        const name='extra'+depth;
        graph.nodes.push({id:'route'+depth,op:'on_event',in:{source:{ref:'ember'},type:'spawn',
            parent:{ref:depth===4?'flare':'extra'+(depth-1)}}},
            {id:name,op:'render',in:{source:{ref:'route'+depth},material:{ref:'halo'}}});
    }
    for(let n=4;n<=8;n++)add(n);
    graph.nodes.reverse();
    const result=compile(graph);
    assert.equal(passes(result).at(-1).depth,8);
    assert.equal(eventChain(result.effect.emitters.slice().reverse()).depths.get('extra8'),8);
    add(9);
    assert.throws(()=>compile(graph),{code:'EVENT_DEPTH'});
});

test('rejected siblings never forward descendants and admitted chains retain parent IDs through a reverse seek',()=>{
    const effect=compile(read('cascade')).effect;
    const [root,child]=effect.emitters;
    Object.assign(root,{shape:{type:'point'},rate:0,loop:false,bursts:[{time:0,count:3}],lifetime:1,
        start_speed:0,acceleration:[0,-10,0]});
    root.gpu_physics.restitution=0;
    child.gpu_physics.on_event.limit=1;
    effect.emitters.reverse();
    const frame=createParticlePreview(effect);
    assert.deepEqual(frame.cues.map(c=>[c.depth,c.type]),[[1,'collision'],[2,'death'],[3,'spawn']]);
    const [a,b,c]=frame.cues;
    assert.equal(b.parent,a.id);assert.equal(c.parent,b.id);
    assert.equal(b.time,c.time);
    const forward=previewCache(frame,[.75]);
    frame(0);
    assert.deepEqual(previewCache(frame,[.75]),forward);
    assert.equal(forward.frames[0].rows.find(r=>r.id===c.id).event.depth,3);
    assert.equal(forward.eventsIncomplete,false);
});
