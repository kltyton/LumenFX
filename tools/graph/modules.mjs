import {registry, compatible, operationStage} from './registry.mjs';
import {check, finite, literal, nameOk, record} from './values.mjs';

// Reusable source fragments are flattened before the compiler. External wires become
// typed ports so importing a selection cannot accidentally bind same-named nodes.
function unique(base,used) {
    let id=base;
    for(let i=2;used.has(id);i++)id=base.slice(0,56)+'_'+i;
    used.add(id);
    return id;
}
// A portable selection can include calls, their consumers and terminal nodes.
// Capture only the referenced definitions, never other workspace content.
export function extract(project,selection,{module}={}) {
    const ids=Array.from(selection);
    if(ids.some(id=>typeof id==='string'&&id.includes('.'))) {
        check(module===undefined,'MODULE','module','Instance paths start at the graph root');
        return extractPaths(project,ids);
    }
    const specs=librarySpecs(project.modules);
    const owner=module===undefined?project:project.modules?.[module];
    check(owner&&(module===undefined||specs.has(module)),'MODULE','module','Unknown definition');
    const source=module===undefined?project:{...owner,modules:project.modules};
    const fragment=fragmentOf(source,ids,undefined,module===undefined?{}:owner.inputs);
    const modules=dependenciesOf(project,fragment.nodes);
    if(Object.keys(modules).length)fragment.modules=structuredClone(modules);
    return fragment;
}

// A single selection may straddle a call boundary. Resolve the selected
// occurrences against a temporary graph, keeping all other calls linked.
// Use the expansion map instead of guessing IDs from concatenated names.
function extractPaths(project,selection) {
    const roots=new Set(selection.filter(id=>typeof id==='string'&&id.includes('.')).map(id=>id.split('.')[0]));
    const {project:flat,instances}=expand(project,{only:[...roots]});
    const index=new Map(flat.nodes.map(n=>[n.id,n]));
    const paths=new Map(project.nodes.filter(n=>!roots.has(n.id)).map(n=>[n.id,n.id]));
    for(const call of instances)for(const [path,id] of Object.entries(call.nodes)) {
        check(index.has(id),'MODULE',path,'Unknown expanded node');
        paths.set(call.id+'.'+path,id);
    }
    const ids=selection.map(path=>{
        check(paths.has(path),'MODULE',String(path),'Choose either a whole instance or its individual leaves');
        return paths.get(path);
    });
    return extract(flat,ids);
}
function fragmentOf(project,selection,bindings,boundary={}) {
    const all=new Map(project.nodes.map(n=>[n.id,n]));
    const selected=new Set(selection);
    const nodes=structuredClone(project.nodes.filter(n=>selected.has(n.id)));
    check(nodes.length>0&&nodes.length===selected.size,'MODULE','selection','Select existing nodes');
    const inputs={}, parameters={};
    const aliases=new Map(), reserved=new Set([...all.keys(),...Object.keys(boundary)]);
    for(const n of nodes) for(const [key,v] of Object.entries(n.in??{})) {
        if(v?.ref&&!selected.has(v.ref)) {
            const source=all.get(v.ref);
            check(wire(v)&&(source||Object.hasOwn(boundary,v.ref)),'REFERENCE',n.id+'.'+key,'Missing module input');
            const type=source?outputType(describe(project,source),v):!v.port&&boundary[v.ref];
            check(type,'PORT',n.id+'.'+key,'Unknown module output');
            const stamp=v.ref+'.'+(v.port??'');
            if(!aliases.has(stamp))aliases.set(stamp,v.port?unique((v.ref+'_'+v.port).slice(0,64),reserved):v.ref);
            const id=aliases.get(stamp);
            inputs[id]=type;
            if(bindings)bindings[id]=v;
            n.in[key]={ref:id};
        }
        if(v?.param) {
            check(nameOk(v.param)&&Object.hasOwn(project.parameters??{},v.param),'PARAMETER',n.id+'.'+key,'Missing parameter');
            parameters[v.param]=structuredClone(project.parameters[v.param]);
        }
    }
    return {version:1,kind:'module',nodes,inputs,parameters};
}

export function insert(project,fragment,{bindings={},offset=[48,48]}={}) {
    check(fragment?.version===1&&fragment.kind==='module'&&Array.isArray(fragment.nodes)&&fragment.nodes.length&&
        fragment.nodes.length+project.nodes.length<=2048&&record(fragment.inputs)&&record(fragment.parameters),
        'MODULE','module','Expected module v1 within the node budget');
    check(record(bindings)&&validAt(offset)&&offset!==undefined,'MODULE','module','Expected wire bindings and XY offset');
    const {nodes,modules}=importMembers(project,fragment);
    const specs=librarySpecs(modules);
    const spec=n=>n.op==='subgraph'?specs.get(n.module):registry[n.op];
    for(const [name,type] of Object.entries(fragment.inputs))
        check(nameOk(name)&&outputs.has(type),'MODULE',name,'Invalid fragment boundary');
    for(const key of Object.keys(bindings))check(Object.hasOwn(fragment.inputs,key),'PORT',key,'Unknown module binding');
    const occupied=new Set(project.nodes.map(n=>n.id)), ids=new Map(), params=new Map();
    const parameters={...project.parameters}, names=new Set(Object.keys(parameters));
    for(const [name,value] of Object.entries(fragment.parameters)) {
        check(nameOk(name)&&record(value),'PARAMETER',name,'Invalid module parameter');
        const id=JSON.stringify(parameters[name])===JSON.stringify(value)?name:unique(name,names);
        params.set(name,id);
        parameters[id]=structuredClone(value);
    }
    for(const n of nodes) {
        check(nameOk(n?.id)&&!ids.has(n.id)&&!Object.hasOwn(fragment.inputs,n.id)&&Object.hasOwn(registry,n.op)&&(!n.in||record(n.in))&&
            spec(n)&&(!registry[n.op].dynamic||n.op==='subgraph')&&
            (!n.at||(Array.isArray(n.at)&&n.at.length===2&&n.at.every(Number.isFinite))),
            'MODULE','nodes','Invalid module node');
        ids.set(n.id,unique(n.id,occupied));
    }
    const internal=new Map(nodes.map(n=>[n.id,spec(n)]));
    for(const [i,n] of nodes.entries()) {
        n.id=ids.get(n.id);
        n.at=(n.at??[i*225,0]).map((x,k)=>x+offset[k]);
        for(const [key,v] of Object.entries(n.in??{})) {
            const port=spec(n).ports[key];
            check(Object.hasOwn(spec(n).ports,key),'MODULE',n.id+'.'+key,'Unknown input port');
            if(v?.ref) {
                check(wire(v)&&!port.argument,'PORT',n.id+'.'+key,'Invalid module wire');
                if(ids.has(v.ref)) {
                    check(compatible(outputType(internal.get(v.ref),v),port.type),'PORT',n.id+'.'+key,'Incompatible internal wire');
                    v.ref=ids.get(v.ref);
                } else {
                    check(Object.hasOwn(fragment.inputs,v.ref),'REFERENCE',n.id+'.'+key,'Missing module input declaration');
                    check(!v.port&&compatible(fragment.inputs[v.ref],port.type),'PORT',n.id+'.'+key,'Incompatible boundary wire');
                    if(!Object.hasOwn(bindings,v.ref)) {delete n.in[key];continue;}
                    const value=bindings[v.ref], binding=typeof value==='string'?{ref:value}:value;
                    const source=wire(binding)&&project.nodes.find(s=>s.id===binding.ref);
                    check(source&&compatible(outputType(spec(source),binding),fragment.inputs[v.ref]),'PORT',n.id+'.'+key,'Incompatible module input');
                    n.in[key]={...binding};
                }
            }
            if(v?.param) {
                check(params.has(v.param),'PARAMETER',n.id+'.'+key,'Undeclared module parameter');
                v.param=params.get(v.param);
            }
        }
    }
    return {project:{...project,...(Object.keys(modules).length?{modules}:{}),parameters,nodes:[...project.nodes,...nodes]},
        added:[...ids.values()],ids:Object.fromEntries(ids)};
}

// A definition may call other definitions, but cannot capture caller nodes.
// Resolve the complete library, including unused entries, before expanding calls.
const namesOnly=(v,keys)=>record(v)&&Object.keys(v).every(k=>keys.includes(k));
const outputs=new Set(Object.values(registry).filter(s=>!s.dynamic).map(s=>s.output));
const wire=v=>namesOnly(v,['ref','port'])&&nameOk(v.ref)&&(v.port===undefined||nameOk(v.port));
const outputType=(spec,v)=>v.port===undefined?spec?.output:spec?.exports?.[v.port]?.output;
const validAt=at=>at===undefined||(Array.isArray(at)&&at.length===2&&at.every(finite));
export function moduleSpec(def,path='module',resolve=()=>null) {
    check(namesOnly(def,['version','kind','nodes','inputs','parameters','output','exports','forwards'])&&def.kind==='module'&&def.version===1&&
        record(def.inputs)&&record(def.parameters)&&nameOk(def.output)&&Array.isArray(def.nodes)&&
        def.nodes.length>0&&def.nodes.length<=2048,'MODULE',path,'Expected a linked module v1');
    const extra=def.exports??[], forwards=def.forwards===undefined?{}:def.forwards;
    check(Array.isArray(extra)&&record(forwards)&&extra.length+Object.keys(forwards).length<=15&&extra.every(nameOk)&&
        new Set([def.output,...extra]).size===extra.length+1,'MODULE',path+'.exports','Expected up to 15 additional, distinct outputs');
    const nodes=new Map(), ports={}, specs=new Map();
    for(const n of def.nodes) {
        const call=n?.op==='subgraph';
        check(namesOnly(n,call?['id','op','module','at','in']:['id','op','at','in'])&&nameOk(n.id)&&
            !nodes.has(n.id)&&validAt(n.at)&&Object.hasOwn(registry,n.op)&&(!call||nameOk(n.module)),
            'MODULE',path+'.nodes','Invalid member');
        const spec=call?resolve(n.module):registry[n.op];
        check(spec&&spec.output!=='output'&&namesOnly(n.in??{},Object.keys(spec.ports)),
            'MODULE',path+'.nodes.'+n.id,'Unknown child, invalid port or terminal node');
        nodes.set(n.id,n);
        specs.set(n.id,spec);
    }
    for(const [id,type] of Object.entries(def.inputs)) {
        check(nameOk(id)&&!nodes.has(id)&&outputs.has(type),'MODULE',path+'.inputs.'+id,'Invalid boundary wire');
        ports[id]={type,wire:true};
    }
    for(const [id,p] of Object.entries(def.parameters)) {
        const at=path+'.parameters.'+id;
        check(nameOk(id)&&namesOnly(p,['group','min','max','default'])&&
            (p.group===undefined||typeof p.group==='string')&&[p.min,p.max].every(v=>v===undefined||finite(v)),
            'PARAMETER',at,'Invalid module parameter');
        const port={type:'number',value:p.default,min:p.min,max:p.max,argument:true};
        literal(p.default,port,at);
        ports['@'+id]=port;
    }
    const done=new Set(), visiting=new Set(), used=new Set();
    function visit(id) {
        if(done.has(id))return;
        const n=nodes.get(id), at=path+'.nodes.'+id;
        check(n,'REFERENCE',at,'Unknown module node');
        check(!visiting.has(id),'CYCLE',at,'Cycle inside module');
        check(visiting.size<96,'DEPTH',at,'Path exceeds 96 nodes');
        visiting.add(id);
        for(const [key,port] of Object.entries(specs.get(id).ports)) {
            const v=Object.hasOwn(n.in??{},key)?n.in[key]:port.value, where=at+'.in.'+key;
            if(wire(v)) {
                const internal=nodes.get(v.ref);
                if(internal)visit(v.ref);
                else used.add(v.ref);
                const type=internal?outputType(specs.get(v.ref),v):v.port===undefined?ports[v.ref]?.type:undefined;
                check(!port.argument&&type&&compatible(type,port.type),'PORT',where,'Missing or incompatible module wire');
            } else if(namesOnly(v,['param'])&&nameOk(v.param)) {
                check(!port.wire&&ports['@'+v.param],'PARAMETER',where,'Undeclared or incompatible module parameter');
                literal(ports['@'+v.param].value,port,where);
                used.add('@'+v.param);
            } else {
                check(!port.wire,'PORT',where,'Expected a connected wire');
                literal(v,port,where);
            }
        }
        visiting.delete(id);
        done.add(id);
    }
    visit(def.output);
    extra.forEach(visit);
    const forwarded=[], pairs=new Set();
    for(const [id,v] of Object.entries(forwards)) {
        const at=path+'.forwards.'+id;
        check(nameOk(id)&&!nodes.has(id)&&!Object.hasOwn(ports,id)&&wire(v)&&v.port!==undefined,
            'MODULE',at,'Expected a distinct alias of a nested named output');
        const output=specs.get(v.ref)?.exports?.[v.port], pair=v.ref+'.'+v.port;
        check(output&&!pairs.has(pair),'PORT',at,'Unknown or duplicate forwarded result');
        visit(v.ref);
        pairs.add(pair);
        forwarded.push([id,output]);
    }
    check(done.size===nodes.size&&used.size===Object.keys(ports).length,'MODULE',path,'Connect every node and declared input to the output');
    const result=id=>({stage:nodes.get(id).op==='subgraph'?specs.get(id).stage:operationStage(nodes.get(id)),
        output:specs.get(id).output});
    const results=extra.map(id=>[id,result(id)]).concat(forwarded);
    return {...result(def.output),ports,...(results.length?{exports:Object.fromEntries(results)}:{})};
}

export function librarySpecs(modules={}) {
    check(record(modules)&&Object.keys(modules).length<=128,'MODULE','modules','At most 128 definitions');
    const specs=new Map(), visiting=new Set(), depths=new Map();
    let total=0;
    function resolve(name) {
        if(specs.has(name))return specs.get(name);
        const path='modules.'+name;
        check(nameOk(name)&&Object.hasOwn(modules,name),'MODULE',path,'Missing module definition');
        check(!visiting.has(name),'CYCLE',path,'Recursive module call: '+[...visiting,name].join(' → '));
        check(visiting.size<16,'DEPTH',path,'Module nesting exceeds 16 levels');
        visiting.add(name);
        const def=modules[name];
        let depth=1;
        const spec=moduleSpec(def,path,child=>{
            const result=resolve(child);
            depth=Math.max(depth,1+depths.get(child));
            return result;
        });
        total+=def.nodes.length;
        check(total<=2048,'MODULE','modules','Library exceeds 2048 nodes');
        check(depth<=16,'DEPTH',path,'Module nesting exceeds 16 levels');
        visiting.delete(name);
        depths.set(name,depth);
        specs.set(name,spec);
        return spec;
    }
    Object.keys(modules).forEach(resolve);
    return specs;
}

export function describe(project,node) {
    return node.op==='subgraph'?librarySpecs(project.modules).get(node.module):registry[node.op];
}

// An edit to a shared definition must remain valid for every instance. Build
// on a copy so an invalid change cannot mutate a live document or its undo log.
export function rewireDefinition(project,module,member,port,source) {
    const def=project.modules?.[module];
    const at='modules.'+module+'.nodes.'+member+'.in.'+port;
    check(nameOk(module)&&nameOk(member)&&Array.isArray(def?.nodes),'MODULE',at,'Unknown module');
    const copy=structuredClone(def), node=copy.nodes.find(n=>n.id===member);
    check(node&&Object.hasOwn(describe(project,node)?.ports??{},port),'PORT',at,'Unknown input');
    check(source===undefined||wire(source)||namesOnly(source,['param'])&&nameOk(source.param),
        'PORT',at,'Expected a source reference, parameter or default');
    node.in??={};
    if(source===undefined)delete node.in[port];
    else node.in[port]=structuredClone(source);
    const modules={...project.modules,[module]:copy};
    librarySpecs(modules);
    return {...project,modules};
}

// Export the transitive closure, never the whole host library or its parameters.
function dependenciesOf(project,nodes) {
    const dependencies={};
    function collect(members) {
        for(const n of members)if(n.op==='subgraph'&&!Object.hasOwn(dependencies,n.module)) {
            check(nameOk(n.module)&&Object.hasOwn(project.modules??{},n.module),'MODULE',n.id,'Missing definition');
            dependencies[n.module]=project.modules[n.module];
            collect(dependencies[n.module].nodes);
        }
    }
    collect(nodes);
    return dependencies;
}
export function exportDefinition(project,name) {
    const specs=librarySpecs(project.modules);
    check(specs.has(name),'MODULE','module','Unknown definition');
    const def=project.modules[name];
    const dependencies=dependenciesOf(project,def.nodes);
    return structuredClone({...def,...(Object.keys(dependencies).length?{modules:dependencies}:{})});
}

// Resolve imports in isolation first. A missing dependency must never bind a
// same-named definition in the destination document.
function importMembers(project,bundle,name) {
    const {modules:children={},...root}=bundle;
    check(record(children),'MODULE','modules','Expected a dependency library');
    const used=new Set([...Object.keys(project.modules??{}),name]);
    librarySpecs(children);
    check(Array.isArray(root.nodes)&&root.nodes.every(record),'MODULE','module.nodes','Expected member nodes');
    const reachable=dependenciesOf({modules:children},root.nodes);
    check(Object.keys(reachable).length===Object.keys(children).length,'MODULE','modules','Unused bundled definition');
    const names=new Map(Object.keys(children).map(k=>{
        check(nameOk(k),'MODULE','modules','Invalid dependency name');
        return [k,unique(k,used)];
    }));
    function rebind(source) {
        const def=structuredClone(source);
        check(Array.isArray(def?.nodes),'MODULE','module.nodes','Expected member nodes');
        for(const n of def.nodes)if(n?.op==='subgraph') {
            check(names.has(n.module),'MODULE','module.'+n.id,'Missing bundled dependency');
            n.module=names.get(n.module);
        }
        return def;
    }
    const rebound=rebind(root),imported=name?{[name]:rebound}:{};
    for(const [id,other] of names)imported[other]=rebind(children[id]);
    const modules={...project.modules,...imported};
    return {modules,nodes:rebound.nodes};
}
export function importDefinition(project,bundle,name) {
    check(record(bundle)&&nameOk(name)&&!Object.hasOwn(project.modules??{},name),'MODULE','module','Choose an unused identifier');
    const {modules}=importMembers(project,bundle,name);
    const spec=librarySpecs(modules).get(name);
    return {modules,spec};
}

export function collapse(project,selection,name) {
    check(nameOk(name)&&!Object.hasOwn(project.modules??{},name),'MODULE','name','Choose an unused identifier');
    const selected=new Set(selection), inputs={};
    const def=fragmentOf(project,selected,inputs);
    const consumed=new Set(), outside=new Set(), links=new Map(def.nodes.map(n=>[n.id,new Set()]));
    const forwarded=new Map(), reserved=new Set([...links.keys(),...Object.keys(def.inputs)]);
    for(const n of project.nodes)for(const v of Object.values(n.in??{})) {
        if(!links.has(v?.ref))continue;
        if(selected.has(n.id)) {
            consumed.add(v.ref);
            links.get(n.id).add(v.ref);
            links.get(v.ref).add(n.id);
        } else if(v.port!==undefined) {
            check(wire(v),'PORT',n.id,'Invalid named output');
            const pair=v.ref+'.'+v.port;
            if(!forwarded.has(pair)) {
                const alias=unique(v.port,reserved);
                forwarded.set(pair,alias);
                (def.forwards??={})[alias]={ref:v.ref,port:v.port};
            }
        } else outside.add(v.ref);
    }
    const connected=new Set([def.nodes[0].id]);
    for(const id of connected)for(const neighbor of links.get(id))connected.add(neighbor);
    check(connected.size===def.nodes.length,'MODULE','selection','Select a single connected branch');
    const ends=def.nodes.filter(n=>!consumed.has(n.id)||outside.has(n.id));
    const output=ends.find(n=>!consumed.has(n.id))??ends[0];
    check(output&&ends.length+forwarded.size<=16,'MODULE','selection','Expected 1–16 exposed results');
    def.output=output.id;
    if(ends.length>1)def.exports=ends.filter(n=>n!==output).map(n=>n.id);
    const modules={...project.modules,[name]:def};
    librarySpecs(modules);
    for(const id of Object.keys(def.parameters))inputs['@'+id]={param:id};
    const call={id:output.id,op:'subgraph',module:name,in:inputs,at:output.at};
    const nodes=project.nodes.filter(n=>!selected.has(n.id)||n.id===output.id).map(n=>{
        if(n.id===output.id)return call;
        if(!n.in||(!def.exports&&!forwarded.size))return n;
        const input={...n.in};
        for(const [key,v] of Object.entries(input)) {
            const port=v?.port?forwarded.get(v.ref+'.'+v.port):def.exports?.includes(v?.ref)?v.ref:undefined;
            if(port)input[key]={ref:output.id,port};
        }
        return {...n,in:input};
    });
    return {project:{...project,modules,nodes},added:[call.id]};
}

// The host binds numeric arguments independently per use. Preserve host parameter
// references in expanded source so later overrides and detaching keep working.
export function expand(project,{only,overrides={}}={}) {
    const modules=project.modules??{}, specs=librarySpecs(modules), occupied=new Set(), instances=[], flat=[];
    const selected=only===undefined?null:new Set(Array.isArray(only)?only:[only]);
    const all=new Map(), aliases=new Map(), inlined=new Set();
    check(Array.isArray(project.nodes)&&project.nodes.length<=2048,'SIZE','nodes','At most 2048 nodes');
    for(const [i,n] of project.nodes.entries()) {
        check(record(n)&&nameOk(n.id)&&!occupied.has(n.id),'ID','nodes['+i+']','Invalid or duplicate id');
        occupied.add(n.id);
        if(n.op==='subgraph')check(specs.has(n.module),'MODULE','nodes['+i+'].module','Missing module definition');
        all.set(n.id,n.op==='subgraph'?specs.get(n.module):registry[n.op]);
    }
    const append=n=>{
        check(flat.length<2048,'SIZE','nodes','Expanded graph exceeds 2048 nodes');
        flat.push(n);
    };
    // Inlining is bounded by the expanded node limit and the library depth,
    // including diamonds whose definitions have exponentially many call sites.
    function inline(n,path,origin,prefix,reservedIds=new Map()) {
        const spec=specs.get(n.module), def=modules[n.module];
        check(namesOnly(n,['id','op','module','in','at'])&&validAt(n.at)&&namesOnly(n.in??{},Object.keys(spec.ports)),
            'MODULE',path,'Invalid module call or unknown port');
        check(flat.length+def.nodes.length<=2048,'SIZE',path,'Expanded graph exceeds 2048 nodes');
        const bindings={};
        for(const [key,p] of Object.entries(spec.ports)) {
            const v=Object.hasOwn(n.in??{},key)?n.in[key]:p.value;
            const where=path+'.in.'+key;
            if(p.wire) {
                // Nested types were checked against the closed library before renaming.
                check(wire(v)&&(prefix||compatible(outputType(all.get(v.ref),v),p.type)),'PORT',where,'Expected a connected '+p.type+' wire');
            } else if(namesOnly(v,['param'])&&nameOk(v.param)) {
                check(Object.hasOwn(project.parameters??{},v.param),'PARAMETER',where,'Missing host parameter');
                literal(Object.hasOwn(overrides,v.param)?overrides[v.param]:project.parameters[v.param]?.default,p,where);
            } else literal(v,p,where);
            bindings[key]=v;
        }
        // Primary nodes retain the caller id. Scope named bindings by the source
        // definition, since an inner primary call can share the same caller id.
        const ids=new Map(def.nodes.map(m=>[m.id,m.id===def.output?n.id:reservedIds.get(m.id)??unique((n.id+'_'+m.id).slice(0,64),occupied)]));
        const anchor=def.nodes.find(m=>m.id===def.output).at??[0,0];
        // Reserve the ids behind secondary wires before either branch emits.
        const named=new Map(), forwarded=new Map();
        for(const [alias,v] of Object.entries(def.forwards??{}))forwarded.set(v.ref+'.'+v.port,alias);
        for(const m of def.nodes)if(m.op==='subgraph') {
            const names=new Map();
            for(const id of Object.keys(specs.get(m.module).exports??{})) {
                const alias=forwarded.get(m.id+'.'+id);
                names.set(id,reservedIds.get(alias)??unique((ids.get(m.id)+'_'+id).slice(0,64),occupied));
            }
            named.set(m.id,names);
        }
        if(!prefix) {
            inlined.add(n.id);
            for(const id of def.exports??[])aliases.set(n.id+'.'+id,ids.get(id));
            for(const [alias,v] of Object.entries(def.forwards??{}))aliases.set(n.id+'.'+alias,named.get(v.ref).get(v.port));
        }
        for(const m of def.nodes) {
            const input={...m.in};
            for(const [k,v] of Object.entries(input)) {
                if(v?.ref)input[k]=ids.has(v.ref)?{ref:v.port?named.get(v.ref).get(v.port):ids.get(v.ref)}:bindings[v.ref];
                else if(v?.param)input[k]=bindings['@'+v.param];
            }
            const at=(m.at??[0,0]).map((x,j)=>Math.max(0,x-anchor[j]+(n.at?.[j]??anchor[j])));
            const item={id:ids.get(m.id),op:m.op,at,in:input};
            if(m.op==='subgraph') {
                inline({...item,module:m.module},path+'.'+m.id,origin,prefix+m.id+'.',named.get(m.id));
            } else {
                origin.nodes[prefix+m.id]=item.id;
                append(item);
            }
        }
    }
    for(const [i,n] of project.nodes.entries()) {
        if(n.op!=='subgraph'||selected&&!selected.has(n.id)) {append(n);continue;}
        const origin={module:n.module,id:n.id,start:flat.length,nodes:{}};
        inline(n,'nodes['+i+']',origin,'');
        instances.push(origin);
    }
    if(selected)check(instances.length&&instances.length===selected.size,'MODULE','only','Select existing subgraph instances');
    const nodes=flat.map(n=>{
        let input;
        for(const [key,v] of Object.entries(n.in??{}))if(record(v)&&Object.hasOwn(v,'port')) {
            const id=aliases.get(v.ref+'.'+v.port);
            check(wire(v)&&(id||!inlined.has(v.ref)&&outputType(all.get(v.ref),v)),'PORT',n.id+'.in.'+key,'Unknown named output');
            if(id) {
                input??={...n.in};
                input[key]={ref:id};
            }
        }
        return input?{...n,in:input}:n;
    });
    const {modules:ignored,...rest}=project;
    return {project:{...rest,...(only!==undefined?{modules}:{}),nodes},instances};
}
