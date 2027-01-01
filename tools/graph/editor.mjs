import {compile, registry, stages, compatible} from './compiler.mjs';
import {capabilities,families} from './registry.mjs';
import {showMaterial} from './material-view.mjs';
import {materialSlots} from './material-nodes.mjs';
import {texturePanel} from './texture-panel.mjs';
import {show,selectObject,frameSnapshot,rangeSnapshot} from './preview.mjs';
import {extract,insert,librarySpecs,importDefinition,exportDefinition,collapse,expand,rewireDefinition} from './modules.mjs';
import {editKeys,editEventKeys} from './keys.mjs';
import {formulaFunctions} from './formula.mjs';
import {zip} from './zip.mjs';
import {schema} from './schema.mjs';
import {sourceTarget,graphDiagnostics,materialSource} from './diagnostics.mjs';
const $ = id => document.getElementById(id);
const showFiles=texturePanel($('material-files'),download);
const create=(tag,text,container)=>{
    const e=document.createElement(tag);
    e.textContent=text;
    container.append(e);
    return e;
};
const cardMap=new Map(), undo=[], redo=[];
let doc=await (await fetch('./examples/boids.lfxgraph')).json();
let selected=new Set(['flight']), pending, clipboard, scale=1;
const definitions=new Map(), editing=new Map();
const specOf=n=>n.op==='subgraph'?(definitions.get(n.module)??registry.subgraph):registry[n.op];
const nodes=()=>doc.nodes.filter(n=>selected.has(n.id));
const snapshot=()=>JSON.stringify(doc);
const checkpoint=()=>({source:snapshot(),selection:[...selected]});
function remember(state) {
    undo.push(state);
    if(undo.length>50)undo.shift();
    redo.length=0;
}
const point=e=>{
    const r=$('plane').getBoundingClientRect();
    return [(e.clientX-r.left)/scale,(e.clientY-r.top)/scale];
};
const idFor=op=>{
    let i=1;
    op=op.slice(0,58);
    while(doc.nodes.some(n=>n.id===op+i)) i++;
    return op+i;
};
function commit(action,keepTrack=false) {
    remember(checkpoint());
    action();
    refresh(keepTrack);
}
$('add-light').onclick=()=>commit(()=>{
    const n={id:idFor('light'),op:'light',in:{},at:[32,335]};
    while(n.at[1]<2930&&doc.nodes.some(m=>Math.abs(m.at[0]-n.at[0])<205&&Math.abs(m.at[1]-n.at[1])<180))n.at[1]+=190;
    doc.nodes.push(n);
    selected=new Set([n.id]);
    const viewport=$('viewport');
    if(viewport.scrollLeft>n.at[0]*scale||viewport.scrollTop>n.at[1]*scale||
        viewport.scrollTop+viewport.clientHeight<(n.at[1]+180)*scale)
        viewport.scrollTo(0,Math.max(0,n.at[1]*scale-60));
});
$('scene').onchange=e=>{
    selected=new Set([e.target.value]);
    inspector();
    cardMap.get(e.target.value)?.scrollIntoView({block:'nearest',inline:'nearest'});
};
function moveObject(id,value,key) {
    const node=doc.nodes.find(n=>n.id===id);
    if(!node||!Object.hasOwn(registry[node.op]?.ports??{},key)||node.in?.[key]?.ref||node.in?.[key]?.param)return;
    // Moving a scene anchor cannot change the tracked emitter's schedule.
    commit(()=>{node.in??={};node.in[key]=value;},!['shape','field_source'].includes(node.op));
}
function history(from,to) {
    if(!from.length) return;
    to.push(checkpoint());
    const state=from.pop();
    doc=JSON.parse(state.source);
    selected=new Set(state.selection);
    refresh();
}
$('undo').onclick=()=>history(undo,redo);
$('redo').onclick=()=>history(redo,undo);
$('samples').onchange=async e=>{
    const item=e.target.value;
    if(!item)return;
    e.target.value='';
    e.target.disabled=true;
    try {
        const response=await fetch('./examples/'+item+'.lfxgraph');
        if(!response.ok)throw new Error('无法打开示例');
        const sample=await response.json();
        commit(()=>{doc=sample;selected.clear();clipboard=null;});
        $('viewport').scrollTo(0,0);
    } catch(error){alert(error.message);}
    finally {e.target.disabled=false;}
};
function download(file,value) {
    const a=document.createElement('a');
    a.href=URL.createObjectURL(value instanceof Blob?value:new Blob([JSON.stringify(value,null,2)],{type:'application/json'}));
    a.download=file;
    a.click();
    setTimeout(()=>URL.revokeObjectURL(a.href),5000);
}
$('open').onclick=()=>$('file').click();
async function connectSelection(fragment) {
    const dialog=$('boundary'), inputs=$('boundary-inputs');
    const ports=Object.entries(fragment.inputs??{});
    if(!ports.length)return {};
    if(ports.length>2048)throw new Error('边界输入过多');
    inputs.replaceChildren();
    const selectors=new Map();
    // Populate only the opened control. A graph can expose thousands of wires.
    for(const [key,type] of ports) {
        const label=create('label',key+' · '+type,inputs);
        const select=create('select','',label);
        select.add(new Option('暂不连接',''));
        selectors.set(key,select);
        const populate=()=>{
            select.onpointerdown=select.onfocus=null;
            for(const n of doc.nodes) {
                const spec=specOf(n);
                if(compatible(spec.output,type))select.add(new Option(n.id,JSON.stringify({ref:n.id})));
                for(const [port,desc] of Object.entries(spec.exports??{}))if(compatible(desc.output,type))
                    select.add(new Option(n.id+'.'+port,JSON.stringify({ref:n.id,port})));
            }
        };
        select.onpointerdown=select.onfocus=populate;
    }
    dialog.returnValue='';
    const closed=new Promise(resolve=>dialog.addEventListener('close',resolve,{once:true}));
    dialog.showModal();
    await closed;
    if(dialog.returnValue!=='insert')return null;
    return Object.fromEntries([...selectors].filter(([,s])=>s.value).map(([k,s])=>[k,JSON.parse(s.value)]));
}
$('file').onchange=async e=>{
    const file=e.target.files[0];
    if(!file) return;
    e.target.value='';
    try {
        if(file.size>4194304) throw new Error('工程超过 4 MiB');
        const next=JSON.parse(await file.text());
        if(next.kind==='module') {
            if(next.output!==undefined) {
                const name=freeName(file.name.split('.')[0]);
                const {spec,modules}=importDefinition(doc,next,name);
                addNode('subgraph',spec,name,modules);
                return;
            }
            const bindings=await connectSelection(next);
            if(!bindings)return;
            const result=insert(doc,next,{bindings});
            commit(()=>{doc=result.project;selected=new Set(result.added);});
            return;
        }
        if(next.version!==1||!Array.isArray(next.nodes)||next.nodes.length>2048||
            next.nodes.some(n=>!n||typeof n.id!=='string'||!Object.hasOwn(registry,n.op)||
            (n.in!=null&&(typeof n.in!=='object'||Array.isArray(n.in)))||
            (n.at!==undefined&&(!Array.isArray(n.at)||n.at.length!==2||!n.at.every(Number.isFinite))))) throw new Error('无法读取该工程');
        if(next.modules!==undefined) {
            if(!next.modules||Array.isArray(next.modules)||typeof next.modules!=='object')throw new Error('无法读取子图库');
            librarySpecs(next.modules);
        }
        commit(()=>{doc=next; selected.clear();clipboard=null;});
    } catch(err) { alert(err.message); }
};
$('save').onclick=()=>download(String(doc.id).split(/[:/]/).pop()+'.lfxgraph',doc);
$('registry').onclick=()=>download('lumenfx-nodes.v1.json',registry);
$('capabilities').onclick=()=>download('lumenfx-capabilities.v1.json',capabilities());
$('schema').onclick=()=>download('lumenfx-graph.v1.schema.json',schema());
$('capture-frame').onclick=()=>download('frame.preview.json',{id:doc.id,...frameSnapshot()});
// A one-shot, same-origin handoff. The cache is never placed in a URL,
// localStorage, the project or the HTTP server.
let releaseReview;
$('review-range').onclick=()=>{
    const note=$('cache-note');
    try {
        const data=rangeSnapshot();
        if(!data)return;
        releaseReview?.();
        const token=crypto.randomUUID(),channel=new BroadcastChannel('lfx-review-'+token);
        const expiry=setTimeout(()=>{
            releaseReview();
            note.textContent='审阅页未接收。可先保存区间，再到场景缓存审阅页打开。';
        },20000);
        releaseReview=()=>{clearTimeout(expiry);channel.onmessage=null;channel.close();releaseReview=null;};
        const id=doc.id;
        channel.onmessage=event=>{
            if(event.data==='ready')channel.postMessage({id,...data});
            else if(event.data==='received') {
                releaseReview();
                note.textContent='已发送 '+data.frames.length+' 帧至本地审阅页。';
            }
        };
        note.textContent='正在打开本地审阅页…';
        window.open('./review.html#'+token,'_blank','noopener');
    } catch(error) {note.textContent=error.message;}
};
$('capture-range').onclick=()=>{
    $('cache-note').textContent='';
    try {
        const data=rangeSnapshot();
        if(!data)return;
        download('range.preview.json',{id:doc.id,...data});
        $('cache-note').textContent=data.frames.length+' 帧 · '+data.frames.reduce((n,f)=>n+f.rows.length,0)+' 条粒子记录';
    } catch(error) {$('cache-note').textContent=error.message;}
};
$('module').onclick=()=>{
    const list=nodes();
    try {
        if(list.length===1&&list[0].op==='subgraph')download(list[0].module+'.lfxmodule',exportDefinition(doc,list[0].module));
        else download('selection.lfxmodule',extract(doc,selected));
    }
    catch(e) { alert(e.message); }
};
function freeName(base) {
    if(!/^[a-zA-Z][a-zA-Z0-9_]{0,55}$/.test(base)||Object.hasOwn(Object.prototype,base))base='Branch';
    let name=base;
    for(let i=2;Object.hasOwn(doc.modules??{},name);i++)name=base+i;
    return name;
}
function applySelection(result) {
    commit(()=>{doc=result.project;selected=new Set(result.added);});
}
function notify(error) {
    $('action-status').textContent=error.message;
}
function pathPicker(instances) {
    const panel=$('leaf-tools'), list=$('leaf-members');
    panel.hidden=!instances?.length;
    panel.ontoggle=null;
    if(panel.hidden){list.replaceChildren();return;}
    if(!panel.open) {
        panel.ontoggle=()=>{if(panel.open)pathPicker(instances);};
        return;
    }
    const prior=new Set(Array.from(list.selectedOptions,o=>o.value));
    list.replaceChildren();
    const add=path=>{
        const option=new Option(path,path,false,prior.has(path));
        option.title=path;
        list.add(option);
    };
    for(const n of doc.nodes)add(n.id);
    for(const call of instances)for(const path of Object.keys(call.nodes))add(call.id+'.'+path);
}
$('save-leaves').onclick=()=>{
    try {
        const paths=Array.from($('leaf-members').selectedOptions,o=>o.value);
        download('branches.lfxmodule',extract(doc,paths));
    } catch(error){notify(error);}
};
function dispatchPanel(plan) {
    const select=$('dispatch-pass');
    const analysis=plan?.analysis;
    $('dispatch-tools').hidden=!plan?.dispatches?.length||!analysis;
    if($('dispatch-tools').hidden) {
        select.replaceChildren();
        select.onchange=null;
        $('dispatch-note').textContent='';
        return;
    }
    const previous=Math.max(0,select.selectedIndex);
    select.replaceChildren(...plan.dispatches.map((pass,i)=>new Option(
        '#'+i+' · '+pass.kernel+(pass.pass===undefined?'':' / '+pass.pass)+
        (pass.targets?' · L'+pass.depth+' '+pass.phase:'')+' · '+pass.groups+' 组',i)));
    select.selectedIndex=Math.min(previous,select.length-1);
    select.onchange=()=>{
        const index=select.selectedIndex,pass=plan.dispatches[index];
        const costs=analysis.kernels.find(k=>k.kernel===pass.kernel);
        const lines=['同核合计 '+costs.passes+' 次 · '+costs.groups+' 组',
            '读 '+pass.reads.join(' / '),'写 '+pass.writes.join(' / ')];
        if(pass.targets)lines.unshift('第 '+pass.depth+' 层 · '+({all:'全部事件',retire:'死亡与碰撞',spawn:'出生'})[pass.phase],
            '并行目标 '+pass.targets.join(' / '));
        for(const h of analysis.hazards)if(h.to===index)lines.push('#'+h.from+' → #'+index+' · '+h.kind+' · '+h.name);
        lines.push('缓冲区首末使用');
        for(const r of analysis.resources)if(pass.reads.includes(r.name)||pass.writes.includes(r.name))
            lines.push(r.name+' #'+r.first+'–#'+r.last+(r.externalInput?' · 外部输入':''));
        lines.push('仅分析已声明的整缓冲区访问。');
        $('dispatch-note').textContent=lines.join('\n');
    };
    select.onchange();
}
$('collapse').onclick=()=>{
    try {applySelection(collapse(doc,selected,$('branch-name').value.trim()||freeName('Branch')));}
    catch(error){notify(error);}
};
$('detach').onclick=()=>{
    try {
        const result=expand(doc,{only:nodes()[0].id});
        applySelection({project:result.project,added:Object.values(result.instances[0].nodes)});
    } catch(error){notify(error);}
};
$('zoom').oninput=()=>{
    scale=Number($('zoom').value)/100;
    $('plane').style.transform='scale('+scale+')';
    links();
};
$('fit').onclick=event=>{
    const list=event.shiftKey&&selected.size?nodes():doc.nodes;
    if(!list.length)return;
    const v=$('viewport');
    const x=Math.min(...list.map(n=>n.at[0])), y=Math.min(...list.map(n=>n.at[1]));
    const right=Math.max(...list.map(n=>n.at[0]+cardMap.get(n.id).offsetWidth));
    const bottom=Math.max(...list.map(n=>n.at[1]+cardMap.get(n.id).offsetHeight));
    $('zoom').value=Math.floor(100*Math.min((v.clientWidth-36)/(right-x),(v.clientHeight-36)/(bottom-y)));
    $('zoom').oninput();
    v.scrollTo(Math.max(0,x*scale-18),Math.max(0,y*scale-18));
};
function addNode(op,spec,module,imported,initial={}) {
    if(doc.nodes.length>=2048){notify(new Error('最多 2048 个节点'));return;}
    commit(()=>{
        const end=nodes().at(-1);
        const v=$('viewport');
        const at=end?[end.at[0]+240,end.at[1]]:[v.scrollLeft/scale+25,v.scrollTop/scale+25];
        at[0]=Math.min(4250,at[0]);
        while(doc.nodes.some(n=>Math.abs(n.at[0]-at[0])<205&&Math.abs(n.at[1]-at[1])<125)) at[1]+=150;
        const n={id:idFor(module??op),op,at,in:{...initial},...(module?{module}:{})};
        if(imported)doc.modules=imported;
        for(const src of imported?[]:nodes()) {
            const port=Object.keys(spec.ports).find(k=>!spec.ports[k].argument&&!n.in[k]&&compatible(specOf(src).output,spec.ports[k].type));
            if(port)n.in[port]={ref:src.id};
        }
        doc.nodes.push(n);selected=new Set([n.id]);
    });
    cardMap.get(nodes()[0]?.id)?.scrollIntoView({block:'nearest',inline:'nearest'});
}
function palette() {
    $('palette').replaceChildren();
    const q=$('search').value.toLowerCase();
    const domain=families[$('domain').value];
    if(definitions.size)create('h3','共享子图',$('palette'));
    for(const [name,spec] of definitions) {
        const results=[spec.output,...Object.entries(spec.exports??{}).map(([k,out])=>k+' · '+out.output)].join(' / ');
        if(!(name+' '+results).toLowerCase().includes(q))continue;
        const button=create('button','＋ '+name,$('palette'));
        button.className='branch-button';
        button.title=results+' · '+Object.keys(spec.ports).join(', ');
        button.onclick=()=>addNode('subgraph',spec,name);
    }
    for(const stage of stages) {
        const death=stage==='particle_death';
        const options=Object.entries(registry).filter(([op,s])=>(s.stage===stage||death&&['on_event','on_port'].includes(op))&&
            (!domain||domain.ops.includes(op))&&(stage+' '+op+' '+s.output).includes(q));
        if(options.length) create('h3',stage,$('palette'));
        for(const [op,spec] of options)create('button','＋ '+op+(death?' · death':''),$('palette')).onclick=()=>
            addNode(op,spec,undefined,undefined,death?{type:'death'}:{});
    }
}
$('search').oninput=palette;
for(const [id,domain] of Object.entries(families))create('option',domain.label,$('domain')).value=id;
$('domain').onchange=palette;
function links() {
    $('links').replaceChildren();
    const origin=$('plane').getBoundingClientRect();
    for(const n of doc.nodes) for(const port of cardMap.get(n.id)?.querySelectorAll('[data-port]')??[]) {
        const binding=n.in?.[port.dataset.port];
        const output=[...cardMap.get(binding?.ref)?.querySelectorAll('.out')??[]].find(b=>b.dataset.output===(binding.port??''));
        if(!output) continue;
        const a=output.getBoundingClientRect(), b=port.getBoundingClientRect();
        const x=(a.right-origin.left)/scale, y=(a.top+a.height/2-origin.top)/scale;
        const u=(b.left-origin.left)/scale, v=(b.top+b.height/2-origin.top)/scale;
        const d=Math.max(25,Math.abs(u-x)*.45);
        const p=document.createElementNS('http://www.w3.org/2000/svg','path');
        p.setAttribute('d','M'+[x,y]+' C'+[x+d,y,u-d,v,u,v]);
        $('links').append(p);
    }
}
function input(container,key,value,port,save) {
    const label=create('label',key,container);
    label.dataset.field=key;
    if(value?.ref) {
        create('button',value.ref+(value.port?'.'+value.port:'')+' ×',label).onclick=()=>save(undefined);
        return;
    }
    if(port.wire) {
        create('small','待连接 · '+port.type,label);
        return;
    }
    if(port.type==='samplers'&&value&&typeof value==='object'&&!Array.isArray(value)) {
        const slot=create('select','',label);
        for(const name of materialSlots.slice(1))slot.add(new Option(name+(value[name]?' ✓':''),name));
        slot.value=Object.keys(value)[0]??'Sampler1';
        const image=create('input','',container);
        image.placeholder='namespace:textures/normal.png';
        image.setAttribute('aria-label','贴图资源 ID');
        slot.onchange=()=>image.value=value[slot.value]??'';
        slot.onchange();
        const row=create('div','',container);
        row.className='line';
        create('button','绑定此槽',row).onclick=()=>save({...value,[slot.value]:image.value.trim()});
        create('button','移除绑定',row).onclick=()=>{
            const next={...value};
            delete next[slot.value];
            save(next);
        };
    }
    const area=['json','samples','phases','volume_lamps','curve','gradient','formula','samplers'].includes(port.type);
    if(port.type==='curve'||port.type==='gradient')editKeys(container,port.type,value,save,
        [doc.id,$('selection').textContent,$('definition')?.querySelector('select')?.value,key].join('/'));
    if(port===registry.event_keys.ports.keys)editEventKeys(container,value,save,
        [doc.id,$('selection').textContent,...[...editing.entries()].flat(),key,'events'].join('/'));
    const e=create(area?'textarea':port.options?'select':'input','',area?container:label);
    e.dataset.field=key;
    if(area)e.setAttribute('aria-label',key);
    if(port.type==='formula') {
        e.maxLength=512;
        const help=create('details','',container);
        create('summary','公式 · a, b, c, d, pi 和四则运算',help);
        create('small',Object.entries(formulaFunctions).map(([name,n])=>name+'('+'abcd'.slice(0,n).split('').join(', ')+')').join(' · '),help);
    }
    if(port.options) for(const item of port.options) create('option',item,e);
    if(port.type==='boolean') {e.type='checkbox';e.checked=value;}
    else e.value=typeof value==='string'?value:JSON.stringify(value,null,area&&port.type!=='samples'?2:0)??'';
    e.onchange=()=>{
        try {
            const val=e.type==='checkbox'?e.checked:port.options||['texture','formula','resource'].includes(port.type)?e.value:
                !e.value.trim()?undefined:JSON.parse(e.value);
            save(val);
        } catch(err) { e.setCustomValidity(err.message); e.reportValidity(); }
    };
    e.oninput=()=>e.setCustomValidity('');
}
function connectionEditor(container,module,member) {
    const def=doc.modules[module], ports=specOf(member).ports;
    if(!Object.keys(ports).length)return;
    const panel=create('details','',container);
    create('summary','改接定义内部连线',panel);
    const target=create('select','',panel), source=create('select','',panel);
    target.setAttribute('aria-label','改接输入');source.setAttribute('aria-label','选择来源');
    const apply=create('button','应用至所有实例',panel);
    const status=create('small','',panel);
    status.setAttribute('role','status');
    for(const [key,p] of Object.entries(ports))target.add(new Option(key+' · '+p.type,key));
    target.onchange=()=>{
        const p=ports[target.value], current=member.in?.[target.value];
        source.replaceChildren();
        const option=(label,v)=>source.add(new Option(label,JSON.stringify(v),
            false,current?.ref?current.ref===v?.ref&&current.port===v.port:current?.param&&current.param===v?.param));
        if(p.value!==undefined)option('恢复默认值',null);
        if(!p.argument) {
            for(const [id,type] of Object.entries(def.inputs))
                if(compatible(type,p.type))option('子图输入 · '+id,{ref:id});
            for(const n of def.nodes)if(n!==member) {
                const spec=specOf(n);
                if(compatible(spec.output,p.type))option(n.id,{ref:n.id});
                for(const [port,desc] of Object.entries(spec.exports??{}))
                    if(compatible(desc.output,p.type))option(n.id+'.'+port,{ref:n.id,port});
            }
        }
        if(!p.wire&&['scalar','number','integer','fragment','compute'].includes(p.type))
            for(const key of Object.keys(def.parameters))option('@'+key,{param:key});
        status.textContent=source.length?'':'没有类型匹配的来源。';
        apply.disabled=!source.length;
    };
    panel.ontoggle=()=>{if(panel.open)target.onchange();};
    apply.onclick=()=>{
        try {
            const next=rewireDefinition(doc,module,member.id,target.value,JSON.parse(source.value)??undefined);
            compile(next);
            commit(()=>{doc=next;});
        } catch(error){status.textContent=[error.path,error.message].filter(Boolean).join(' · ');}
    };
}
function sharedProperties(n,container=$('properties'),depth=0) {
    const def=doc.modules?.[n.module];
    if(!def?.nodes?.length)return;
    const panel=create('section','',container);
    if(!depth)panel.id='definition';
    const count=[...doc.nodes,...Object.values(doc.modules).flatMap(def=>def.nodes)].filter(m=>m.op==='subgraph'&&m.module===n.module).length;
    create('h3','共享定义 · '+n.module+' × '+count,panel);
    create('small','下方修改会同步到所有实例。独立修改请先展开。',panel);
    const select=create('select','',panel);
    select.setAttribute('aria-label','编辑子图内部节点');
    for(const m of def.nodes)create('option',m.id+' · '+m.op,select).value=m.id;
    select.value=editing.get(n.module)??def.output;
    if(!select.value)select.value=def.output;
    const fields=create('div','',panel);
    const exportMembers=create('details','',panel);
    create('summary','提取内部选区',exportMembers);
    const members=create('select','',exportMembers);
    members.setAttribute('aria-label','选择要导出的内部成员');
    members.multiple=true;
    for(const m of def.nodes)members.add(new Option(m.id+' · '+m.op,m.id));
    const save=create('button','保存为独立模块',exportMembers);
    save.onclick=()=>{
        try {
            const ids=Array.from(members.selectedOptions,option=>option.value);
            download(n.module+'-selection.lfxmodule',extract(doc,ids,{module:n.module}));
        } catch(error){notify(error);}
    };
    const draw=()=>{
        const m=def.nodes.find(m=>m.id===select.value);
        fields.replaceChildren();
        if(!m)return;
        editing.set(n.module,m.id);
        for(const [k,p] of Object.entries(specOf(m).ports)) {
            const value=m.in?.[k]??p.value;
            if(value?.ref||value?.param) {
                create('small',k+' ← '+(value.ref??'@'+value.param)+(value.port?'.'+value.port:''),fields).dataset.field=k;
                continue;
            }
            input(fields,k,value,p,val=>{
                const copy=structuredClone(def), item=copy.nodes.find(x=>x.id===m.id);
                item.in??={};
                if(val===undefined)delete item.in[k];else item.in[k]=val;
                try {librarySpecs({...doc.modules,[n.module]:copy});}
                catch(error){notify(error);draw();return;}
                commit(()=>doc.modules[n.module]=copy);
            });
        }
        connectionEditor(fields,n.module,m);
        if(m.op==='subgraph'&&depth<15)sharedProperties(m,fields,depth+1);
    };
    select.onchange=draw;
    draw();
}
function inspector() {
    $('module').disabled=!nodes().length;
    for (const [id,card] of cardMap) card.classList.toggle('selected',selected.has(id));
    $('properties').replaceChildren();
    const list=nodes();
    const n=list[0];
    const instance=list.length===1&&n.op==='subgraph';
    $('collapse').disabled=!list.length||list.some(m=>specOf(m).output==='output');
    $('branch-name').placeholder=freeName('Branch');
    $('detach').disabled=!instance;
    $('module').textContent=instance?'保存子图定义':'保存选区为模块';
    $('action-status').textContent='';
    selectObject(list.length===1?n.id:null);
    $('selection').textContent=list.length===1?n.id+' · '+n.op:list.length+' 个节点';
    if(list.length!==1) return;
    for(const [key,port] of Object.entries(specOf(n).ports)) {
        input($('properties'),key,n.in?.[key]??port.value,port,val=>commit(()=>{
            n.in??={};
            if(val===undefined) delete n.in[key]; else n.in[key]=val;
        }));
    }
    if(instance)sharedProperties(n);
}
function drag(e,move,end) {
    const target=e.currentTarget;
    target.setPointerCapture(e.pointerId);
    target.onpointermove=move;
    target.onlostpointercapture=()=>{
        target.onpointermove=null;
        target.onlostpointercapture=null;
        end();
    };
}
function position(node) {
    Object.assign(cardMap.get(node.id).style,{left:node.at[0]+'px',top:node.at[1]+'px'});
}
function card(n,i) {
    n.at??=[20+(i%6)*245,20+Math.floor(i/6)*590];
    const el=create('div','',$('nodes'));
    el.className='card';
    cardMap.set(n.id,el);
    position(n);
    const title=create('h4',n.id,el);
    create('i',n.module??n.op,title);
    if(n.op==='subgraph')el.classList.add('branch');
    title.onpointerdown=e=>{
        if(e.shiftKey&&selected.has(n.id)) {selected.delete(n.id);inspector();return;}
        if(!e.shiftKey&&!selected.has(n.id)) selected.clear();
        selected.add(n.id);
        inspector();
        const start=checkpoint(), initial=nodes().map(m=>[m,m.at]);
        drag(e,event=>{
            for(const [m,at] of initial) {
                m.at=[Math.max(0,at[0]+(event.clientX-e.clientX)/scale), Math.max(0,at[1]+(event.clientY-e.clientY)/scale)];
                position(m);
            }
            links();
        },()=>{
            if(snapshot()!==start.source) {remember(start); refresh();}
        });
    };
    const spec=specOf(n);
    const extra=[];
    for(const [k,p] of Object.entries(spec.ports)) {
        const v=n.in?.[k]??p.value;
        const b=create('button','○ '+k,el);
        b.dataset.port=k;
        b.title=k+' · '+p.type;
        create('em',p.type==='samples'&&Array.isArray(v)?v.length+' 项':v?.port?v.ref+'.'+v.port:v?.ref??v?.param??JSON.stringify(v)??p.type,b);
        if(v?.ref)b.classList.add('connected');
        if(n.op==='physics'&&!Object.hasOwn(n.in??{},k)&&!['source','solver','resolution'].includes(k)) {
            extra.push(b);
            b.style.display='none';
        }
        b.onclick=()=>{
            if(!pending){selected=new Set([n.id]);inspector();return;}
            if(p.argument||!compatible(pending.output,p.type)) {b.title='端口类型不匹配';return;}
            commit(()=>{n.in??={};n.in[k]=pending.wire;});
        };
    }
    if(extra.length) {
        const label='＋ 展开 '+extra.length+' 个默认端口';
        const more=create('button',label,el);
        more.onclick=()=>{
            const open=extra[0].style.display==='none';
            for(const b of extra)b.style.display=open?'':'none';
            more.textContent=open?'－ 收起默认端口':label;
            links();
        };
    }
    if(spec.output!=='output'||n.op==='render') {
        for(const [port,{output}] of [['',spec],...Object.entries(spec.exports??{})]) {
            const out=create('button',(port?port+' · ':'')+output+' ◉',el);
            out.className='out';
            out.dataset.output=port;
            out.onclick=()=>{
                for(const el of document.querySelectorAll('.pending')) el.classList.remove('pending');
                pending=pending?.button===out?null:{button:out,output,wire:port?{ref:n.id,port}:{ref:n.id}};
                out.classList.toggle('pending',!!pending);
            };
        }
    }
}
$('plane').onpointerdown=e=>{
    if(e.target.closest('.card')) return;
    pending=null;
    for(const item of document.querySelectorAll('.pending')) item.classList.remove('pending');
    const box=create('div','',$('plane'));
    box.id='box';
    const [x,y]=point(e), old=e.shiftKey?[...selected]:[];
    selected=new Set(old); inspector();
    drag(e,ev=>{
        const [u,v]=point(ev);
        Object.assign(box.style,{left:Math.min(x,u)+'px',top:Math.min(y,v)+'px',width:Math.abs(u-x)+'px',height:Math.abs(v-y)+'px'});
        selected=new Set(old);
        const r=box.getBoundingClientRect();
        for(const [id,el] of cardMap) {
            const t=el.getBoundingClientRect();
            if(t.left<=r.right&&t.right>=r.left&&t.top<=r.bottom&&t.bottom>=r.top) selected.add(id);
        }
        inspector();
    },()=>box.remove());
};
document.onkeydown=e=>{
    if($('boundary').open)return;
    if(e.target.matches('input,textarea,select')) return;
    if(e.key==='Delete'&&selected.size) commit(()=>{
        doc.nodes=doc.nodes.filter(n=>!selected.has(n.id));
        for(const n of doc.nodes) for(const [k,v] of Object.entries(n.in??{})) if(selected.has(v?.ref)) delete n.in[k];
        selected.clear();
    });
    if(!(e.ctrlKey||e.metaKey))return;
    const key=e.key.toLowerCase();
    if(key==='z'||key==='y') {e.preventDefault(); $(key==='z'&&!e.shiftKey?'undo':'redo').click();}
    if(key==='a') {e.preventDefault(); selected=new Set(doc.nodes.map(n=>n.id));inspector();}
    if(key==='g') {e.preventDefault(); $('collapse').click();}
    if(key==='c'||key==='d') {
        e.preventDefault();
        clipboard={nodes:structuredClone(nodes()),id:doc.id};
    }
    if(!['v','d'].includes(key)||!clipboard?.nodes.length)return;
    e.preventDefault();
    if(clipboard.id!==doc.id||clipboard.nodes.some(n=>n.op==='subgraph'&&!definitions.has(n.module))) {
        notify(new Error('跨工程请保存并导入模块'));return;
    }
    if(clipboard.nodes.length+doc.nodes.length>2048){notify(new Error('最多 2048 个节点'));return;}
    commit(()=>{
        const map=new Map(), pasted=structuredClone(clipboard.nodes);
        for(const n of pasted) {
            const id=idFor(n.op);
            map.set(n.id,id);
            n.id=id; n.at=n.at.map(v=>v+45);
            doc.nodes.push(n);
        }
        for(const n of pasted) for(const v of Object.values(n.in??{})) if(map.has(v?.ref))v.ref=map.get(v.ref);
        selected=new Set(map.values());
    });
};
function diagnosticPanel(items) {
    const select=$('issue'),locate=$('locate-issue');
    $('issues').hidden=!items.length;
    select.replaceChildren(...items.map((item,i)=>new Option(item.label,String(i))));
    select.onchange=()=>{locate.disabled=!items[select.selectedIndex]?.target;};
    select.onchange();
    locate.onclick=()=>{
        const target=items[select.selectedIndex]?.target;
        if(!target)return;
        for(const entry of target.members)editing.set(entry.module,entry.id);
        selected=new Set([target.root]);
        inspector();
        const card=cardMap.get(target.root);
        card?.scrollIntoView({block:'center',inline:'center'});
        const fields=[...$('properties').querySelectorAll('[data-field]')];
        const field=fields.findLast(el=>el.dataset.field===target.port)??$('definition')?.querySelector('select');
        const focus=field??card;
        if(!focus)return;
        focus.classList.add('diagnostic');
        focus.scrollIntoView({block:'center',inline:'nearest'});
        focus.focus({preventScroll:true});
        setTimeout(()=>focus.classList.remove('diagnostic'),2200);
    };
}
function refresh(keepTrack=false) {
    pending=null;
    definitions.clear();
    try {for(const [name,spec] of librarySpecs(doc.modules))definitions.set(name,spec);}
    catch(error){ /* compile() reports the source path below. */ }
    palette();
    const existing=new Set(doc.nodes.map(n=>n.id));
    selected=new Set([...selected].filter(id=>existing.has(id)));
    if(!selected.size&&doc.nodes.length)selected.add(doc.nodes[0].id);
    $('undo').disabled=!undo.length;
    $('redo').disabled=!redo.length;
    $('nodes').replaceChildren();
    cardMap.clear();
    doc.nodes.forEach(card);
    links(); inspector();
    $('project').replaceChildren();
    input($('project'),'资源 ID',doc.id,{type:'texture'},val=>commit(()=>doc.id=val));
    const groups=new Map();
    for(const [name,p] of Object.entries(doc.parameters??{})) {
        if(!Number.isFinite(p?.default))continue;
        const group=p.group||'公开参数';
        if(!groups.has(group)) {
            const field=create('fieldset','',$('project'));
            field.className='parameters';
            create('legend',group,field);
            groups.set(group,field);
        }
        const field=create('input','',create('label',name,groups.get(group)));
        field.type='number';field.step='any';field.value=p.default;
        if(Number.isFinite(p.min))field.min=p.min;
        if(Number.isFinite(p.max))field.max=p.max;
        field.required=true;
        field.onchange=()=>{
            if(field.reportValidity())commit(()=>{p.default=field.valueAsNumber;});
        };
    }
    input($('project'),'参数',doc.parameters??{},{type:'json'},val=>commit(()=>doc.parameters=val));
    input($('project'),'预算',doc.budget??{},{type:'json'},val=>commit(()=>doc.budget=val));
    $('pack').hidden=true;
    $('pack').onclick=null;
    try {
        const result=compile(doc);
        showFiles(result);
        showMaterial(result,(id,material,line)=>{
            const target=materialSource(doc,result,material,line);
            if(target){id=target.root; for(const entry of target.members)editing.set(entry.module,entry.id);}
            if(!cardMap.has(id))return;
            selected=new Set([id]); inspector();
            cardMap.get(id).scrollIntoView({block:'center',inline:'center'});
        });
        const {effect,kernel,reference,report,path,arrows,surface,post}=result;
        diagnosticPanel(graphDiagnostics(doc,report));
        pathPicker(report.instances);
        dispatchPanel(report.plan);
        if(effect&&!arrows) {
            $('pack').hidden=false;
            $('pack').onclick=()=>download(path.split('/').pop().slice(0,-5)+'.zip',new Blob([zip(result)],{type:'application/zip'}));
        }
        show(effect,reference,doc.nodes,selected.size===1?[...selected][0]:null,moveObject,keepTrack,arrows,result.assets,surface,post,kernel,result.handles);
        $('surface-pack').onclick=null;
        if(post) {
            $('preview-note').textContent='拖动分界线对照单个组件。使用固定颗粒种子和 sRGB 图像，实际 HDR 与多组件叠加以游戏为准。参考图仅供本地预览。';
            $('json').textContent=JSON.stringify({...report,post},null,2);
            $('report').className='';
            $('report').textContent='Java 组件模板　权重 '+post.BlendWeight+'　优先级 '+post.Priority+'　覆盖 '+report.plan.overrides.length+' 项';
            $('compile').disabled=false;
            $('compile').textContent='导出组件 JSON';
            $('compile').onclick=()=>download(report.id.split(/[:/]/).pop()+'.post.json',post);
            return;
        }
        if(surface) {
            $('preview-note').textContent='用预设的干态参数与湿态目标作线性对照。实际纹理、受水源与光照响应以游戏为准。';
            $('json').textContent=JSON.stringify({path,...report,surface},null,2);
            $('report').className='';
            $('report').textContent=report.plan.entity+'　'+surface.resolution+'²　'+report.plan.maps.length+' 张显式贴图　'+report.unused.length+' 个未使用节点';
            $('compile').disabled=false;
            $('compile').textContent='导出表面 JSON';
            $('compile').onclick=()=>download(path.split('/').pop(),surface);
            $('surface-pack').onclick=()=>download(path.split('/').pop().slice(0,-5)+'.zip',new Blob([zip(result)],{type:'application/zip'}));
            return;
        }
        $('preview-note').textContent=arrows?'箭头为首个力场的水平中切面。预览按 60 Hz 采样烘焙力场，不含世界碰撞。':kernel?.grid?'点击切片选取单元，切换平面和分量查看状态。橙为负，青为正，颜色按当前切片峰值缩放。':kernel?'默认显示 CPU 参考，可导入同一计算图的 OpenGL 缓存。纵轴使用 tanh，表中为原始状态。':'拖动旋转，Shift 平移，滚轮缩放。单击粒子跟踪。拖动轴移动对象，Ctrl 吸附 ¼ 格。线框仅示意范围，物理与材质以游戏为准。';
        $('json').textContent=JSON.stringify(report,null,2)+'\n'+(kernel?.opengl??Object.values(effect.materials).map(m=>m.custom_glsl).join('\n\n'));
        $('report').className='';
        const t=report.plan.totals;
        $('report').textContent=(kernel?kernel.count+' 个元素 × '+kernel.steps+' 步　':t.emitters+' 个发射器　'+t.particles+' 粒子上限　')+t.stateBytes/1024+' KiB 基础状态　'+t.groups+' 个工作组　'+report.unused.length+' 个未使用节点';
        if(report.plan.media) {
            const b=report.plan.buffers;
            $('report').textContent+='　重建与带状几何 '+(b.sharedGeometryBytes/1048576).toFixed(2)+' / 128 MiB　密度场 '+(b.mediumScratchBytes/1024).toFixed(1)+' KiB';
            $('preview-note').textContent='仅预览发射与基本运动。重建网格、光线步进及求解器由游戏 GPU 执行。';
        }
        if(effect?.emitters.some(e=>e.distance_spacing))$('preview-note').textContent+=' 展开「宿主移动与事件预览」，选择运动路径查看按距离发射。';
        if(effect?.emitters.some(e=>e.gpu_physics?.on_event))$('preview-note').textContent+=' 可跟踪事件链、定位接触和加载三维碰撞场景。';
        if(effect?.emitters.some(e=>e.gpu_physics?.on_event?.external))$('preview-note').textContent+=' 外部事件端口需要宿主，离线预览不会用同名本地发射器触发。';
        $('compile').disabled=false;
        if(arrows) {
            $('report').textContent+='　力场 '+(report.plan.buffers.vectorFieldBytes/1024).toFixed(1)+' KiB';
            $('compile').textContent='导出资源包 ZIP';
            $('compile').onclick=()=>download(path.split('/').pop().slice(0,-5)+'.zip',new Blob([zip(result)],{type:'application/zip'}));
            return;
        }
        $('compile').textContent=kernel?'导出计算内核':'导出效果 JSON';
        $('compile').onclick=()=>download(kernel?kernel.name+'.lfxkernel':path.split('/').pop(),kernel??effect);
    } catch(e) {
        showFiles(null);
        showMaterial(null);
        pathPicker(null);
        dispatchPanel(null);
        show(null);
        $('report').className='error';
        $('report').textContent=[e.code,e.path,e.message].join(' · ');
        const target=sourceTarget(doc,e.path);
        diagnosticPanel(target?[{label:'错误 · '+e.path,target}]:[]);
        $('json').textContent='';
        $('compile').disabled=true;
        $('compile').onclick=null;
    }
}
$('zoom').value=Math.min(84,Math.floor(($('viewport').clientWidth-28)/15));
$('zoom').oninput();
refresh();
