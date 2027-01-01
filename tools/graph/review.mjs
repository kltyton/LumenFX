import {camera} from './gizmo.mjs';
import {openPreviewCache,comparePreviews,maxPreviewBytes,previewGraph} from './scene-cache.mjs';
import {activeTime,fitCamera,hitTest,pan,renderReview,visibleRows,zoom} from './review-view.mjs';

const $=id=>document.getElementById(id);
const canvas=$('world'),timeline=$('timeline'),cam=camera();
const n=x=>Number.isFinite(x)?String(+x.toPrecision(5)):'—';
const vector=v=>v.map(n).join('  ');
const status=(text,error=false)=>{
    $('notice').classList.toggle('error',error);
    $('notice').textContent=text;
};
const message=e=>status([e.path,e.message].filter(Boolean).join(' · '),true);
let caches=[null,null],index=0,selected='',pairs=new Map(),report,markers=[],targets=[];
let playing=false,now=0,last=0,drag,generation=0;

function context(el) {
    const ratio=Math.min(2,window.devicePixelRatio||1);
    const w=el.clientWidth,h=el.clientHeight;
    if(el.width!==Math.round(w*ratio)||el.height!==Math.round(h*ratio)) {
        el.width=Math.round(w*ratio);el.height=Math.round(h*ratio);
    }
    const ctx=el.getContext('2d');
    ctx.setTransform(ratio,0,0,ratio,0,0);
    ctx.clearRect(0,0,w,h);
    return ctx;
}

function layers() {
    const pair=pairs.get(index);
    return caches.map((cache,i)=>cache&&(!i||pair)?{cache,index:i?pair.b:index}:null);
}
function rows() {
    const filter=$('filter').value.trim().toLowerCase();
    const entries=new Map();
    for(const layer of layers())if(layer)for(const row of visibleRows(layer.cache,layer.index,$('emitter').value)) {
        if(!filter||row.id.toLowerCase().includes(filter))entries.set(row.id,row);
    }
    return entries;
}
function details() {
    const entries=rows();
    const list=$('rows');
    const buttons=new Map([...list.children].map(el=>[el.dataset.id,el]));
    // Retain DOM elements for long lived particles and keep scroll position.
    for(const [id,button] of buttons)if(!entries.has(id))button.remove();
    for(const [id,row] of entries) {
        let button=buttons.get(id);
        if(!button) {
            button=document.createElement('button');
            button.dataset.id=id;
            list.append(button);
        }
        button.textContent=id+'   '+vector(row.position);
        button.setAttribute('aria-pressed',selected===id);
    }
    $('picked').textContent=selected||'未选中粒子';
    $('unpin').disabled=!selected;
    const lines=[];
    let visible=false;
    if(selected)for(const [i,layer] of layers().entries()) {
        if(!layer)continue;
        const row=layer.cache.lookup(layer.index,selected);
        lines.push(i?'B':'A');
        if(!row) {lines.push('这一帧没有记录');continue;}
        visible=true;
        lines.push('位置  '+vector(row.position),'速度  '+vector(row.velocity),'色值  '+vector(row.color),
            '年龄  '+n(row.age)+' / '+n(row.life)+' s','尺寸  '+n(row.width)+' × '+n(row.height),'角度  '+n(row.rotation)+' rad');
        if(row.atlas)lines.push('图集  '+row.atlas.index);
        if(row.custom)lines.push('通道  '+vector(row.custom));
        if(row.event)lines.push(row.event.type+' ← '+row.event.parent);
        const hits=layer.cache.tracks.get(selected)?.hits??[];
        for(const h of hits)lines.push('接触 #'+h.impact+' · '+n(h.time)+' s · '+h.collider+' · '+n(h.speed)+' 格/s');
    }
    $('attributes').textContent=lines.join('\n');
    $('focus').disabled=!visible;
    $('trail').disabled=!selected||!caches[0]?.lookup(index,selected);
    $('appearance').disabled=$('trail').disabled;
    $('events').disabled=!caches[0]?.events.length;
    $('contacts').disabled=!caches[0]?.contacts.length;
    $('anchors').disabled=!caches[0]?.anchors.length;
    const size=visibleRows(caches[0],index,$('emitter').value).length;
    $('bake').textContent='定格成图 · '+size;
    $('bake').disabled=!size||size>64;
    $('bake').title=size>64?'请按发射器筛选，最多 64 个粒子':'按当前发射器导出，ID 搜索仅筛选列表';
}
function plot() {
    const ctx=context(timeline),w=timeline.clientWidth,h=timeline.clientHeight,cache=caches[0];
    if(!cache)return;
    const {start,end,peak}=cache.summary;
    const x=t=>end===start?w/2:Math.min(w-1,(t-start)/(end-start)*w);
    ctx.fillStyle='#0d151e';ctx.fillRect(0,0,w,h);
    ctx.strokeStyle='#58eac1';ctx.beginPath();
    for(const f of cache.frames) {
        const u=x(f.time),height=f.sampled/Math.max(1,peak)*(h-16);
        ctx.moveTo(u,h);ctx.lineTo(u,h-height);
    }
    ctx.stroke();
    for(const [list,y,color] of [[cache.contacts,1,'#9e97e7'],[cache.events,8,'#edc986']]) {
        ctx.fillStyle=color;
        for(const marker of list)ctx.fillRect(x(marker.time),y,2,5);
    }
    const max=report?.metrics.position.max;
    if(max) {
        ctx.fillStyle='#ffb869';
        for(const pair of report.pairs)if(pair.maxPosition!==null)
            ctx.fillRect(x(pair.time)-1,h-2-(h-18)*pair.maxPosition/max,3,3);
    }
    ctx.fillStyle='#fff';ctx.fillRect(x(cache.frames[index].time),0,2,h);
}
function paint() {
    const ctx=context(canvas);
    cam.center=[canvas.clientWidth/2,canvas.clientHeight/2];
    if(!caches[0])return;
    targets=renderReview(ctx,cam,layers(),{emitter:$('emitter').value,selected,
        scene:$('scene').checked,track:$('track').checked,hits:$('hits').checked,delta:$('delta').checked});
}
function update() {
    $('empty').hidden=!!caches[0];
    const f=caches[0]?.frames[index],pair=pairs.get(index);
    $('seek').max=String((caches[0]?.frames.length??1)-1);
    $('seek').value=String(index);
    $('clock').textContent=f?'#'+(index+1)+' / '+caches[0].frames.length+'　'+n(f.time)+' s':'—';
    $('caption').textContent=f?'A  '+f.rows.length+' / '+f.sampled+
        (caches[1]?(pair?'　B  '+caches[1].frames[pair.b].rows.length+'　共同 ID '+pair.rows+'　最大偏差 '+n(pair.maxPosition):'　B 未采样'):''):'';
    for(const name of ['seek','play','next','back','speed'])$(name).disabled=!(caches[0]?.frames.length>1);
    details();paint();plot();
}
function stop() {
    playing=false;
    $('play').textContent='播放';
}
function go(i,id=selected) {
    if(!caches[0])return;
    stop();
    index=Math.max(0,Math.min(caches[0].frames.length-1,i));
    now=caches[0].frames[index].time;
    selected=id;
    update();
}
function fit() {
    fitCamera(cam,caches,canvas.clientWidth,canvas.clientHeight);
    paint();
}
function summary(c,i) {
    if(!c)return i?'B　未载入':'A　未载入';
    const s=c.summary;
    return (i?'B':'A')+'　'+(s.id??'预览缓存')+'\n'+n(s.start)+'–'+n(s.end)+' s　'+s.frames+' 帧　'+s.tracks+' 粒子　'+s.rows+' 条记录\n'+
        s.scene.blocks+' 方块盒　'+s.scene.entities+' 实体盒　'+s.scene.triangles+' 三角面　'+s.anchors+' 锚点\n'+
        s.contacts+' 接触　'+s.events+' 事件'+(s.omitted?'　已省略 '+s.omitted+' 条记录':'')+
        (s.contactsIncomplete||s.eventsIncomplete?'　标记可能不完整':'')+
        (s.unboundEmitters.length?'\n缺少宿主的外部事件目标 '+s.unboundEmitters.join(' · '):'');
}
function install(next) {
    if(!next[0]&&next[1])next.reverse();
    const [a,b]=next;
    const result=b?comparePreviews(a,b):null;
    caches=next;
    report=result;
    pairs=new Map(result?.pairs.map(p=>[p.a,p]));
    $('a').textContent=summary(a,0);
    $('b').textContent=summary(b,1);
    $('swap').disabled=$('clear-b').disabled=!b;
    $('save').disabled=!a;
    $('worst').disabled=!result?.matched;
    $('stats').textContent=!result?'':[
        result.matched?result.status==='aligned'?'同帧同 ID 对齐':'部分对齐，未配对项另计':'没有可比粒子',
        result.commonFrames+' 共同帧　'+result.matched+' 匹配记录',
        '仅 A / B　'+result.onlyA+' / '+result.onlyB+' 条　未对齐帧 '+result.unmatchedFramesA+' / '+result.unmatchedFramesB,
        '位置偏差　最大 '+n(result.metrics.position.max)+'　RMS '+n(result.metrics.position.rms),
        '速度偏差　最大 '+n(result.metrics.velocity.max)+'　RMS '+n(result.metrics.velocity.rms),
        '接触偏时　'+n(result.metrics.contactTime.max)+' s　事件偏时 '+n(result.metrics.eventTime.max)+' s',
        '同类同序锚点　'+result.anchors.matched+' 项　仅 A / B '+result.anchors.onlyA+' / '+result.anchors.onlyB,
        '锚点最大偏移　'+n(result.metrics.anchorPosition.max)+' 格　旋转 '+n(result.metrics.anchorAngle.max)+' rad'
    ].join('\n');
    const emitters=new Set(next.flatMap(c=>c?[...Object.keys(c.summary.emitters),
        ...c.events.map(m=>m.emitter),...c.contacts.map(m=>m.id.split(':')[0])]:[]));
    $('emitter').replaceChildren(new Option('全部发射器',''),...[...emitters].map(name=>new Option(name,name)));
    markers=[...a.contacts,...a.events].sort((x,y)=>x.time-y.time);
    $('markers').replaceChildren(...markers.map((m,i)=>new Option(n(m.time)+' s · '+(m.type??'接触 #'+m.impact)+' · '+m.id,i)));
    $('jump').disabled=$('markers').disabled=!markers.length;
    $('parent').disabled=!markers[0]?.parent;
    $('filter').value='';
    fitCamera(cam,next,canvas.clientWidth,canvas.clientHeight);
    go(0,'');
    status('离线解析预览 · 实心 A / 空心 B · 紫色接触，黄色事件，橙点为位置差');
}
async function load(files,slot) {
    if(!files.length)return;
    if(files.length>2)return status('最多同时载入两份缓存。',true);
    const request=++generation;
    try {
        const parsed=[];
        for(const file of files) {
            if(file.size>maxPreviewBytes)throw new Error('单份缓存不能超过 32 MiB');
            parsed.push(openPreviewCache(JSON.parse((await file.text()).replace(/^\uFEFF/,''))));
        }
        if(request!==generation)return;
        const next=caches.slice();
        if(parsed.length===2)install(parsed);
        else {next[slot]=parsed[0];install(next);}
    } catch(e) {if(request===generation)message(e);}
}
for(const [slot,k] of ['a','b'].entries()) {
    $('open-'+k).onclick=()=>$('file-'+k).click();
    $('file-'+k).onchange=e=>{load([...e.target.files],slot);e.target.value='';};
}
document.addEventListener('dragover',e=>e.preventDefault());
document.addEventListener('drop',e=>{e.preventDefault();load([...e.dataTransfer.files],caches[0]?1:0);});
$('swap').onclick=()=>{generation++;install(caches.slice().reverse());};
$('clear-b').onclick=()=>{generation++;install([caches[0],null]);};
$('fit').onclick=fit;
$('view').onchange=e=>{
    [cam.yaw,cam.pitch]=({orbit:[.7,.28],front:[0,0],side:[Math.PI/2,0],top:[0,Math.PI/2]})[e.target.value];
    paint();
};
$('focus').onclick=()=>{
    for(const layer of layers()) {
        const row=layer?.cache.lookup(layer.index,selected);
        if(row) {cam.target=row.position.slice();paint();break;}
    }
};
for(const k of ['scene','track','delta','hits'])$(k).onchange=paint;
$('emitter').onchange=()=>go(index,'');
$('filter').oninput=details;
$('rows').onclick=e=>{if(e.target.dataset.id)go(index,e.target.dataset.id);};
$('unpin').onclick=()=>go(index,'');
$('worst').onclick=()=>{
    const {id,time}=report.metrics.position.worst;
    $('emitter').value='';$('filter').value='';
    go(caches[0].indexAt(time),id);$('focus').click();
};
$('markers').onchange=e=>{$('parent').disabled=!markers[e.target.value]?.parent;};
function locate(parent) {
    const m=markers[$('markers').value],id=parent?m.parent:m.id;
    const track=caches[0].tracks.get(id);
    // Prefer a sample where the requested particle is actually visible.
    const sample=track?.samples.reduce((best,r)=>Math.abs(r.time-m.time)<Math.abs(best.time-m.time)?r:best);
    $('emitter').value='';$('filter').value='';
    go(sample?.index??caches[0].indexAt(m.time),id);
    status('标记 '+n(m.time)+' s · '+(sample?'最近记录 '+n(sample.time)+' s':'区间内未采到这个粒子'));
}
$('jump').onclick=()=>locate(false);
$('parent').onclick=()=>locate(true);
$('seek').oninput=e=>go(e.target.valueAsNumber);
$('back').onclick=()=>go(index-1);
$('next').onclick=()=>go(index+1);
$('play').onclick=()=>{
    if(playing) {stop();return;}
    if(!caches[0])return;
    playing=true;
    last=performance.now();
    $('play').textContent='暂停';
};
function tick(time) {
    if(playing) {
        now=activeTime(caches[0],now,(time-last)*.001*Number($('speed').value));
        last=time;
        const next=caches[0].indexAt(now,'previous');
        if(next!==index) {index=next;update();}
    }
    requestAnimationFrame(tick);
}
requestAnimationFrame(tick);
document.addEventListener('visibilitychange',()=>{if(document.hidden)stop();});
document.addEventListener('keydown',e=>{
    if(e.altKey||e.ctrlKey||e.metaKey||e.target.closest('input,select,button,textarea'))return;
    const name=({' ':'play',ArrowLeft:'back',ArrowRight:'next'})[e.key];
    if(name) {e.preventDefault();$(name).click();}
});
timeline.onclick=e=>{
    if(!caches[0])return;
    const {start,end}=caches[0].summary;
    go(caches[0].indexAt(start+(end-start)*e.offsetX/timeline.clientWidth));
};
canvas.onpointerdown=e=>{
    if(e.button||drag)return;
    canvas.setPointerCapture(e.pointerId);
    drag={x:e.clientX,y:e.clientY,id:e.pointerId,moved:false};
};
canvas.onpointermove=e=>{
    if(e.pointerId!==drag?.id)return;
    const dx=e.clientX-drag.x,dy=e.clientY-drag.y;
    if(!drag.moved&&Math.hypot(dx,dy)<3)return;
    Object.assign(drag,{x:e.clientX,y:e.clientY,moved:true});
    if(e.shiftKey)pan(cam,dx,dy);
    else {
        cam.yaw+=dx*.009;
        cam.pitch=Math.min(Math.PI/2,Math.max(-Math.PI/2,cam.pitch+dy*.009));
        $('view').value='orbit';
    }
    paint();
};
canvas.onpointerup=e=>{
    if(e.pointerId===drag?.id&&!drag.moved) {
        const hit=hitTest(targets,e.offsetX,e.offsetY);
        go(index,hit?.row.id??'');
    }
};
canvas.onlostpointercapture=()=>{drag=null;};
canvas.onwheel=e=>{e.preventDefault();zoom(cam,e.deltaY,e.offsetX,e.offsetY);paint();};
new ResizeObserver(()=>{paint();plot();}).observe(canvas);
function download(name,data) {
    const a=document.createElement('a');
    a.href=URL.createObjectURL(new Blob([JSON.stringify(data,null,2)],{type:'application/json'}));
    a.download=name;a.click();
    setTimeout(()=>URL.revokeObjectURL(a.href),5000);
}
$('save').onclick=()=>download('inspection.json',report??caches[0].summary);
function bake(trail,anchors=false) {
    try {
        const options={time:caches[0].frames[index].time,relative:$('relative').checked,
            ...(anchors?{anchors,id:'lfx_study:scene'}:trail?{track:selected,id:'lfx_study:trajectory'}:{emitter:$('emitter').value||undefined})};
        download(anchors?'scene.lfxgraph':trail?'trajectory.lfxgraph':'frame.lfxgraph',previewGraph(caches[0],options));
    } catch(e) {message(e);}
}
$('bake').onclick=()=>bake(false);
$('trail').onclick=()=>bake(true);
$('anchors').onclick=()=>bake(false,true);
for(const mode of ['appearance','contacts','events'])$(mode).onclick=()=>{
    try {
        const options=mode==='appearance'?{time:caches[0].frames[index].time,track:selected}:{emitter:$('emitter').value||undefined};
        download(mode+'.lfxgraph',previewGraph(caches[0],{mode,id:'lfx_study:'+mode,...options}));
    } catch(e) {message(e);}
};

update();
const token=location.hash.slice(1);
if(/^[\da-f-]{36}$/.test(token)) {
    history.replaceState(null,'',location.pathname);
    const channel=new BroadcastChannel('lfx-review-'+token);
    const request=++generation;
    const expiry=setTimeout(()=>channel.close(),20000);
    channel.onmessage=event=>{
        try {
            if(request===generation)install([openPreviewCache(event.data),null]);
            channel.postMessage('received');
        } catch(e) {message(e);}
        finally {clearTimeout(expiry);channel.close();}
    };
    channel.postMessage('ready');
}
