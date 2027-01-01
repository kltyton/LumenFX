import {materialLimits} from './material-nodes.mjs';

// Translate compiler paths back to the original document. A shared module
// may be called along many paths. Pick its first reachable call, never
// expand a diamond-shaped library merely to present an error.
export function sourceTarget(doc,path) {
    if(typeof path!=='string'||!Array.isArray(doc?.nodes))return null;
    const index=/^nodes\[(\d+)\](?:\.|$)/.exec(path);
    const parts=path.split('.');
    const find=(list,name)=>list?.find?.(n=>n?.id===name);
    const members=[];
    let root,rest;
    if(index) {
        root=doc.nodes[Number(index[1])];
        rest=parts.slice(1);
    } else if(parts[0]==='instance') {
        root=find(doc.nodes,parts[1]);
        if(!root||root.module!==parts[2])return null;
        rest=parts.slice(3);
    } else if(parts[0]==='modules') {
        const visited=new Set();
        function walk(calls,depth) {
            if(depth===16||!Array.isArray(calls))return;
            for(const n of calls) {
                if(n?.op!=='subgraph'||visited.has(n.module))continue;
                if(n.module===parts[1])return [n];
                visited.add(n.module);
                const found=walk(doc.modules?.[n.module]?.nodes,depth+1);
                if(found)return [n,...found];
            }
        }
        const chain=walk(doc.nodes,0);
        if(!chain)return null;
        root=chain[0];
        rest=chain.slice(1).map(n=>n.id).concat(parts[2]==='nodes'?parts.slice(3):[]);
    } else if(parts[1]==='in') {
        root=find(doc.nodes,parts[0]);rest=parts.slice(1);
    }
    if(!root)return null;
    let node=root;
    // "in" is also a legal member ID. A real final port wins when the
    // remaining suffix consists only of the port name.
    while(node.op==='subgraph'&&rest.length&&members.length<16) {
        if(rest[0]==='in'&&rest.length===2)break;
        const member=find(doc.modules?.[node.module]?.nodes,rest[0]);
        if(!member)break;
        members.push({module:node.module,id:member.id});
        node=member;rest.shift();
    }
    return {root:root.id,members,...(rest[0]==='in'&&rest[1]?{port:rest[1]}:{})};
}

export function graphDiagnostics(doc,report) {
    const entries=[],origins=new Map();
    for(const instance of report.instances??[])for(const [member,id] of Object.entries(instance.nodes))
        origins.set(id,'instance.'+instance.id+'.'+instance.module+'.'+member);
    const roots=new Map(doc.nodes.map((node,i)=>[node.id,'nodes['+i+']']));
    for(const id of report.unused) {
        const path=origins.get(id)??roots.get(id);
        entries.push({code:'UNUSED',path,label:'未连接输出 · '+(origins.has(id)?path.slice(9):id),target:sourceTarget(doc,path)});
    }
    for(const [key,used] of Object.entries(report.plan.totals??{})) {
        const limit=report.budget?.[key];
        if(limit>0&&used>=.8*limit)entries.push({code:'PRESSURE',path:'budget.'+key,
            label:'预算占用 · '+key+' '+used+' / '+limit,used,limit});
    }
    for(const route of report.plan.routes??[])if(route.reason==='scene_auto') {
        const path=(origins.get(route.emitter)??roots.get(route.emitter))+'.in.source';
        entries.push({code:'SCENE_AUTO',path,label:'场景色使用兼容模拟 · '+route.emitter+
            ' · 可在发射器选择 gpu_preferred',target:sourceTarget(doc,path)});
    }
    for(const [material,summary] of Object.entries(report.plan.materials??{})) {
        const path=origins.get(material)??roots.get(material);
        for(const slot of summary.unusedSamplers??[])entries.push({code:'UNUSED_SAMPLER',path:path+'.in.samplers',
            label:'未读取的贴图槽 · '+material+' · '+slot,target:sourceTarget(doc,path+'.in.samplers')});
        for(const name of ['instructions','textureReads','sourceBytes','samplerCount']) {
            const used=summary[name],limit=materialLimits[name];
            if(used>=limit*.8)entries.push({code:'MATERIAL_PRESSURE',path,
                label:'材质预算 · '+material+' · '+name+' '+used+' / '+limit,used,limit,target:sourceTarget(doc,path)});
        }
    }
    return entries;
}

// Lines are one-based within the exported custom_glsl body. Only typed
// programs have exact line spans. The epilogue belongs to the material node.
export function materialSource(doc,result,material,line) {
    if(!Number.isInteger(line)||line<1||!Object.hasOwn(result.materialPrograms??{},material))return null;
    const {info,ir}=result.materialPrograms[material];
    if(!info.typed||line>result.effect.materials[material].custom_glsl.split('\n').length)return null;
    const step=ir.find(s=>s.line<=line&&line<=s.lastLine);
    const id=step?.node??material;
    for(const instance of result.report.instances??[]) {
        const member=Object.keys(instance.nodes).find(k=>instance.nodes[k]===id);
        if(member)return sourceTarget(doc,'instance.'+instance.id+'.'+instance.module+'.'+member);
    }
    return sourceTarget(doc,'nodes['+doc.nodes.findIndex(n=>n.id===id)+']');
}
