import {registry, stages, compatible, defaults,referenceTypes,operationStage,families} from './registry.mjs';
import {check, finite, literal, nameOk, record, resourceOk} from './values.mjs';
import {sampleSnapshot} from './snapshots.mjs';
import {materialNodes} from './material-nodes.mjs';
import {materialProgram} from './material.mjs';
import {lower} from './lower.mjs';
import {estimate,analyzeDispatches} from './dispatch.mjs';
import {fieldSource,fieldMix,newFields} from './fields.mjs';
import {kernel} from './kernel.mjs';
import {postTemplate} from './post.mjs';
import {expand} from './modules.mjs';
export {registry, stages, compatible, defaults};
export {GraphError} from './values.mjs';

function fields(o,allowed,path) {
    check(record(o),'OBJECT',path,'Expected object');
    for (const k of Object.keys(o)) check(allowed.includes(k),'UNKNOWN',path+'.'+k,'Unknown field');
}

function parameters(doc, overrides) {
    const inputs=doc.parameters??{};
    check(record(inputs),'PARAMETERS','parameters','Expected parameter object');
    fields(overrides,Object.keys(inputs),'overrides');
    const values=new Map();
    for (const [id,p] of Object.entries(inputs)) {
        const path='parameters.'+id;
        fields(p,['group','default','min','max'],path);
        check(nameOk(id) && (p.group===undefined||typeof p.group==='string'),'PARAMETER',path,'Invalid name or group');
        for (const k of ['min','max']) if (Object.hasOwn(p,k)) check(finite(p[k]),'PARAMETER',path+'.'+k,'Expected number');
        const spec={type:'number',min:p.min,max:p.max};
        literal(p.default,spec,path+'.default');
        values.set(id,Object.hasOwn(overrides,id)?literal(overrides[id],spec,'overrides.'+id):p.default);
    }
    return values;
}

function schedule(nodes) {
    const all=new Map(), order=[], visiting=new Set(), done=new Set(), roots=[];
    for (const [i,node] of nodes.entries()) {
        const path='nodes['+i+']';
        fields(node,['id','op','in','at'],path);
        check(nameOk(node.id) && !all.has(node.id),'ID',path+'.id','Invalid or duplicate node id');
        check(typeof node.op==='string'&&Object.hasOwn(registry,node.op),'OP',path+'.op','Unknown node type');
        if (node.at!==undefined) check(Array.isArray(node.at)&&node.at.length===2&&node.at.every(finite),'POSITION',path+'.at','Expected [x,y]');
        const spec=(node.op==='on_event'||node.op==='on_port')?{...registry[node.op],stage:operationStage(node)}:registry[node.op];
        fields(node.in??{},Object.keys(spec.ports),path+'.in');
        all.set(node.id,{node,spec,path});
        if(spec.output==='output') roots.push(node.id);
    }
    function visit(id,from) {
        if(done.has(id)) return;
        check(all.has(id),'REFERENCE',from,'Missing node '+id);
        check(!visiting.has(id),'CYCLE',from,'Feedback through '+id+' requires explicit state');
        check(visiting.size<96,'DEPTH',from,'Path exceeds 96 nodes');
        visiting.add(id);
        const entry=all.get(id);
        for (const [key,v] of Object.entries(entry.node.in??{})) if(record(v)&&Object.hasOwn(v,'ref')) {
            const path=entry.path+'.in.'+key;
            fields(v,['ref'],path);
            check(nameOk(v.ref),'REFERENCE',path,'Expected node id');
            visit(v.ref,path);
            const src=all.get(v.ref).spec, dest=entry.spec.ports[key].type;
            check(compatible(src.output,dest),'PORT',path,'Cannot connect '+src.output+' to '+dest);
            // Routes refer to a named emitter. No render result is sampled during simulation.
            const parent=((entry.node.op==='on_event'&&key==='parent')||
                (entry.node.op==='vaporize'&&key==='grid'))&&all.get(v.ref).node.op==='render';
            check(parent||stages.indexOf(src.stage)<=stages.indexOf(entry.spec.stage),'STAGE',path,'Cannot read from a later stage');
        }
        visiting.delete(id);
        done.add(id);
        order.push(entry);
    }
    roots.forEach(id=>visit(id,'nodes'));
    const live=order.length;
    // Diagnose disconnects and cycles even on unused branches without emitting them.
    for(const id of all.keys()) visit(id,'nodes');
    check(roots.length,'OUTPUT','nodes','Connect a render, scene or kernel output');
    check(roots.length===1||roots.every(id=>all.get(id).node.op!=='kernel'),'OUTPUT','nodes','A compute graph must have one kernel as its only output');
    check(roots.length===1||roots.every(id=>all.get(id).node.op!=='entity_surface'),'OUTPUT','nodes','A surface graph must have one profile as its only output');
    check(roots.length===1||roots.every(id=>all.get(id).node.op!=='post_process'),'OUTPUT','nodes','A post-process graph must have one host template as its only output');
    return {order:order.slice(0,live),unused:order.slice(live).map(e=>e.node.id)};
}

export function compile(doc, {overrides={},limits={}}={}) {
    fields(doc,['version','id','parameters','nodes','budget','modules'],'project');
    check(doc.version===1,'VERSION','version','Expected graph version 1');
    check(resourceOk(doc.id),'RESOURCE','id','Expected namespace:path');
    check(Array.isArray(doc.nodes)&&doc.nodes.length>0&&doc.nodes.length<=2048,'SIZE','nodes','Expected 1–2048 nodes');
    const params=parameters(doc,overrides);
    if(Object.hasOwn(doc,'modules')||doc.nodes.some(node=>node?.op==='subgraph')) {
        check(doc.modules!==null,'MODULE','modules','Expected a module library');
        const expanded=expand(doc,{overrides});
        try {
            const result=compile(expanded.project,{overrides,limits});
            result.report.instances=expanded.instances;
            return result;
        } catch(error) {
            const match=/^nodes\[(\d+)\](.*)$/.exec(error.path??'');
            if(match) {
                const index=Number(match[1]);
                const origin=expanded.instances.find(it=>index>=it.start&&index<it.start+Object.keys(it.nodes).length);
                if(origin)error.path='instance.'+origin.id+'.'+origin.module+'.'+Object.keys(origin.nodes)[index-origin.start]+match[2];
                else error.path='nodes['+doc.nodes.findIndex(n=>n.id===expanded.project.nodes[index]?.id)+']'+match[2];
            }
            throw error;
        }
    }
    const budget={...defaults};
    for(const spec of [limits,doc.budget??{}]) {
        fields(spec,Object.keys(defaults),'budget');
        for(const [k,v] of Object.entries(spec)) budget[k]=Math.min(budget[k],literal(v,{type:'integer',min:0},'budget.'+k));
    }
    const {order,unused}=schedule(doc.nodes);
    const values=new Map(), shared=new Map(), aliases=new Map(), stagesByNode=[];
    const active=new Set(order.map(entry=>entry.node.op));
    const coverage={families:Object.entries(families).filter(([key,family])=>family.ops.some(op=>
        active.has(op)&&(key!=='volume'||op!=='physics'||order.some(({node})=>
            node.op==='physics'&&['smoke','fire'].includes(node.in?.solver))))).map(([key])=>key),
        stages:stages.slice(1).filter(stage=>order.some(entry=>entry.spec.stage===stage))};
    const fieldsOut=newFields(doc.id);
    const effect={format_version:2,materials:{},emitters:[]};
    const clouds=[],handles=[],materialPrograms={},materialReports={},origins=new WeakMap();
    let folded=0, merged=0, samples=0;
    for(const {node,spec,path} of order) {
        const p={};
        for(const [key,port] of Object.entries(spec.ports)) {
            const where=path+'.in.'+key;
            let v=Object.hasOwn(node.in??{},key)?node.in[key]:port.value;
            if(record(v)&&Object.hasOwn(v,'ref')) {
                const result=values.get(v.ref);
                if(referenceTypes.includes(port.type)||port.type.startsWith('fragment')||['color','scalar','fragment','compute'].includes(port.type)) { p[key]=result; continue; }
                v=result;
            } else if(record(v)&&Object.hasOwn(v,'param')) {
                fields(v,['param'],where);
                check(params.has(v.param),'PARAMETER',where,'Missing parameter');
                v=params.get(v.param);
            }
            if(port.type==='samples') {
                check(Array.isArray(v)&&(samples+=v.length)<=262144,'SAMPLE_BUDGET',where,
                    'Expected an array and at most 262144 live snapshot values per graph');
            }
            p[key]=literal(v,port,where);
        }
        if(node.op==='kernel') {
            const {graph,plan,reference}=kernel(node.id,p,path,budget);
            plan.analysis=analyzeDispatches(plan.dispatches);
            stagesByNode.push({id:node.id,stage:spec.stage,type:spec.output});
            return {kernel:graph,reference,report:{id:doc.id,coverage,parameters:Object.fromEntries(params),unused,
                folded,merged,order:stagesByNode,dependencies:[],budget,plan}};
        }
        // Keep authoring handles outside the runtime document. Use evaluated
        // inputs so positions can be inspected even when driven by another node.
        if(node.op==='field_source')handles.push({id:node.id,kind:node.op,position:p.position,
            radius:p.radius,axis:p.axis,color:[.3,.94,.87],locked:node.in?.position?.ref});
        if(node.op==='distribute')handles.push({id:node.id,kind:node.op,position:p.position,
            scale:p.extent.map(Math.abs),color:[.96,.7,.33],locked:node.in?.position?.ref});
        if(node.op==='shape'&&p.kind!=='point')handles.push({id:node.id,kind:node.op,position:[0,0,0],
            domain:p.kind,size:p.size,angle:p.angle,color:[.53,.76,1],locked:node.in?.size?.ref});
        const pure=spec.stage==='value'||node.op==='material'||spec.output.startsWith('fragment')||spec.output==='compute';
        // Never serialize a reconvergent shader DAG as an expanded tree.
        // Assign aliases by canonical upstream id before interning the next operation.
        const signature=pure?JSON.stringify([node.op,node.op==='material'&&Object.hasOwn(node.in??{},'base'),Object.entries(p).map(([key,val])=>{
            if((spec.ports[key].type.startsWith('fragment')||spec.ports[key].type==='compute') && record(val)) {
                const id=node.in[key].ref;
                return [key,{ref:aliases.get(id)??id}];
            }
            return [key,val];
        })]):null;
        if(pure&&shared.has(signature)) {
            const id=shared.get(signature);
            aliases.set(node.id,id);
            values.set(node.id,values.get(id));
            merged++;
            continue;
        }
        if (pure) shared.set(signature,node.id);
        const fragment=node.op==='material'?materialProgram(p,node,path,origins):null;
        const value=Object.hasOwn(materialNodes,node.op)?{op:node.op,input:p,id:node.id,path}
            :spec.stage==='value'?sampleSnapshot(node.op,p,path)
            :spec.stage==='post_process'?postTemplate(node.op,p,path)
            :node.op==='field_source'?fieldSource(p,path)
            :node.op==='field_mix'?fieldMix(p,path)
            :node.op==='field_grid'?fieldsOut.bake(node,p,path)
            :lower(node,p,p.source,path,fragment?.reference.info.typed?fragment.body:undefined);
        if(spec.output==='fragment'&&record(value)&&!origins.has(value))origins.set(value,{id:node.id,path});
        if(fragment) {
            const {samplers,sceneColor}=fragment.reference.info;
            if(samplers)value.textures={...samplers};
            if(sceneColor)value.scene_color=true;
            materialPrograms[node.id]=fragment.reference;
            if(fragment.reference.info.typed)materialReports[node.id]=fragment.summary;
        }
        if(spec.stage==='value' && (['number','vec3','rgba','quat','matrix'].includes(spec.output)||typeof value==='number')) {
            literal(value,{type:typeof value==='number'?'number':spec.output},path);
            folded++;
        }
        values.set(node.id,value);
        stagesByNode.push({id:node.id,stage:spec.stage,type:spec.output});
        if(node.op==='post_process') {
            const plan={target:'post_process',factory:'/Script/Engine.PostProcessComponent',
                weight:value.BlendWeight,priority:value.Priority,overrides:Object.keys(value.Settings).filter(k=>k.startsWith('bOverride_')&&value.Settings[k])};
            return {post:value,report:{id:doc.id,coverage,parameters:Object.fromEntries(params),unused,folded,merged,
                order:stagesByNode,dependencies:[],budget,plan}};
        }
        if(node.op==='render') {
            value.material=aliases.get(value.material)??value.material;
            effect.materials[value.material]=p.material;
            effect.emitters.push(value);
        }
        if(node.op==='entity_surface') {
            const [ns,key]=doc.id.split(':');
            const dependencies=[...new Set(Object.values(value.textures??{}))];
            const plan={target:'entity_surface',entity:value.targets.entities[0],resolution:value.resolution,
                maps:Object.keys(value.textures??{}),pixels:value.resolution**2};
            return {surface:value,path:'assets/'+ns+'/lumenfx/entity_surfaces/'+key+'.json',
                report:{id:doc.id,coverage,parameters:Object.fromEntries(params),unused,folded,merged,order:stagesByNode,dependencies,budget,plan}};
        }
        if(node.op==='splat_cloud') {
            check(clouds.length+value.length<=64,'BUDGET',path,'At most 64 splats per scene');
            clouds.push(...value);
        } else if(spec.output==='output'&&node.op!=='render') (effect[node.op+'s']??=[]).push(value);
    }
    // Keep direct scene nodes first so their indices remain stable for the editor's gizmo.
    if(clouds.length)(effect.splats??=[]).push(...clouds);
    // The legacy 2048-group default is smaller than even one full-resolution
    // liquid reconstruction. Keep explicit project and host ceilings binding.
    if(effect.emitters.some(e=>e.gpu_physics?.resolution))
        budget.groups=Math.min(65535,doc.budget?.groups??65535,limits.groups??65535);
    const plan=estimate(effect,budget);
    plan.analysis=analyzeDispatches(plan.dispatches);
    if(samples)plan.snapshotValues=samples;
    if(Object.keys(materialReports).length)plan.materials=materialReports;
    const dependencies=[...new Set(Object.values(effect.materials).flatMap(m=>Object.values(m.textures)))];
    const {assets,arrows}=fieldsOut;
    if(assets.length) {
        plan.buffers.vectorFieldBytes=assets.reduce((n,a)=>n+(a.bytes.length-48)*2,0);
        plan.vectorFields=assets.map(a=>({path:a.path,bytes:a.bytes.length}));
        for(const emitter of effect.emitters) {
            const id=emitter.noise?.field;
            if(id&&!dependencies.includes(id))dependencies.push(id);
        }
    }
    const [ns,key]=doc.id.split(':');
    return {path:'assets/'+ns+'/lumenfx/effects/'+key+'.json',effect,...(assets.length?{assets,arrows}:{}),
        ...(handles.length?{handles}:{}),
        ...(Object.keys(materialPrograms).length?{materialPrograms}:{}),
        report:{id:doc.id,coverage,parameters:Object.fromEntries(params),unused,folded,merged,order:stagesByNode,dependencies,budget,plan}};
}
