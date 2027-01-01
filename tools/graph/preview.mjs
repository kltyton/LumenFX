// Bounded analytic thumbnail. Uses no project scripts, texture URLs or game services.
import {createParticlePreview,hostDirection,previewCache} from './particles.mjs';
import {scenePreset} from './scene.mjs';
import {maxCacheBytes,readKernelCache} from './kernel-cache.mjs';
import {section,pickCell,drawSection,pointAt,cellIndex} from './grid-view.mjs';
import {centerCell,stepKernel} from './kernel.mjs';
import {camera,view,sceneObjects,pick,editFields,linkedField,draggedValue,drawScene,measure,projectSplat} from './gizmo.mjs';
import {markers,drawResponse} from './tracks.mjs';
import {previewPost} from './post.mjs';
const $=id=>document.getElementById(id);
const canvas=$('preview'), ctx=canvas.getContext('2d');
let cam=camera(), handles=[], objects=[], current, move;
let field='position';
const fieldLabels={position:'位置',scale:'局部尺度',rotation:'旋转',size:'尺寸',radius:'半径'};
let t=1.65, playing=true, effect, last=performance.now();
let arrows=[],kernel,states=[],frame=0, particles, pinned, drag;
let surface,cloud=[];
let post,still,treated,request=0;
let compiled, replay=null, loadId=0, cell;
let previewAssets=[], keys=[], floor=-1, sceneInput=null;

function hostOptions() {
    switch($('host-path').value) {
        case 'line': return [[0,-2,0,0],[2,2,0,0],[4,-2,0,0],[6,2,0,0],[8,-2,0,0],[10,2,0,0]];
        case 'orbit': return Array.from({length:121},(_,i)=>{
            const a=i*Math.PI/30;
            return [i/12,1.4*Math.cos(a),.45*Math.sin(2*a),1.4*Math.sin(a)];
        });
        case 'jump': return [[0,-1,0,0],[2,1,0,0],[2+1/60,-8,0,0],[5,0,0,0],[10,2,0,0]];
        case 'turn': return Array.from({length:9},(_,i)=>[i*1.25,0,0,0,0,Math.sin(i*Math.PI/4),0,Math.cos(i*Math.PI/4)]);
        case 'manual': return JSON.parse($('path-keys').value);
        default: return [];
    }
}

function eventList() {
    const routes=effect?.emitters.filter(e=>e.gpu_physics?.on_event)??[];
    const cues=particles?.cues??[];
    $('host-tools').hidden=!effect;
    $('event-count').textContent=routes.length?' · '+cues.length+' 次触发':'';
    $('event-jump').hidden=!cues.length;
    const hasPlane=effect?.emitters.some(e=>e.gpu_physics?.world_radius>0);
    $('floor-control').hidden=!hasPlane;
    $('event-cue').replaceChildren(...cues.slice(0,512).map((c,i)=>
        new Option(c.time.toFixed(3)+'s · L'+c.depth+' '+c.type+(c.impact?' #'+c.impact:'')+' · '+c.parent+' → '+c.emitter,i)));
    const proxy=particles?.scene;
    $('scene-note').textContent=proxy?proxy.blocks+' 方块盒 · '+proxy.entities+' 实体盒 · '+proxy.triangles+' 三角面'+
        (effect.emitters.some(proxy.enabled)?'':' · 当前没有可响应的世界空间粒子'):'未加载三维碰撞场景';
    $('host-note').textContent='路径只影响预览，使用 60 Hz 位移采样。'+
        (hasPlane?'平面可多次反弹，清空高度可关闭。':'')+
        (particles?.truncated?' 已达轨迹预算，部分碰撞或触发省略。':'')+
        (cues.length>512?' 列表显示最早的 512 项。':'');
}
function updateHost() {
    $('path-controls').hidden=$('host-path').value!=='manual';
    try {
        if(!$('floor').reportValidity())return;
        const next=hostOptions(), y=$('floor').value===''?null:$('floor').valueAsNumber;
        particles=createParticlePreview(effect,previewAssets,{path:next,floor:y,scene:sceneInput});
        keys=next;
        floor=y;
        pinned=null;
        eventList();
        draw();
    } catch(error) {$('host-note').textContent=error.message;}
}
$('host-path').onchange=$('floor').onchange=$('apply-path').onclick=updateHost;
$('scene-preset').onchange=e=>{
    if(e.target.value)$('scene-input').value=JSON.stringify(scenePreset(e.target.value));
};
$('scene-input').oninput=()=>{$('scene-preset').value='';};
function updateScene(clear) {
    try {
        const raw=$('scene-input').value.trim();
        if(!clear&&raw.length>4194304)throw new Error('请仅粘贴小于 4 MiB 的场景或缓存。');
        const data=clear?null:JSON.parse(raw);
        const next=data?.format==='lumenfx.preview'?data.options?.scene:data;
        if(!clear&&!next)throw new Error('没有找到可用的场景。');
        particles=createParticlePreview(effect,previewAssets,{path:keys,floor,scene:next});
        sceneInput=next;
        if(clear)$('scene-preset').value='';
        $('scene-input').value=next?JSON.stringify(next):'';
        pinned=null;
        eventList();
        draw();
    } catch(error) {$('scene-note').textContent='保留上一个场景。'+error.message;}
}
$('apply-scene').onclick=()=>updateScene(false);
$('clear-scene').onclick=()=>updateScene(true);
export function frameSnapshot() {
    return previewCache(particles,[t],{limit:512});
}
export function rangeSnapshot() {
    const fields=['cache-start','cache-end','cache-rate','cache-limit'].map($);
    if(fields.some(e=>!e.reportValidity()))return;
    const [start,end,rate,limit]=fields.map(e=>e.valueAsNumber);
    if(start>=end)throw new RangeError('缓存终点必须晚于起点。');
    const count=Math.ceil((end-start)*rate-1e-9)+1;
    if(count*limit>16384)throw new RangeError('缓存超过 16384 条，请缩短区间、降低帧率或减少每帧行数。');
    const times=Array.from({length:count},(_,i)=>i===count-1?end:start+i/rate);
    return previewCache(particles,times,{limit});
}
function followCue(parent) {
    const cue=particles?.cues[Number($('event-cue').value)];
    if(!cue)return;
    seek(parent&&cue.type==='death'?Math.max(0,cue.time-1e-6):cue.time);
    const target=targets.find(item=>item.track.id===(parent?cue.parent:cue.id));
    pin(target?.track);
    if(!target)$('host-note').textContent='已定位时刻。当前抽样容量内没有该粒子。';
    else if(parent&&cue.impact)$('contact').value=String(cue.impact);
}
$('locate-event').onclick=()=>followCue(false);
$('locate-parent').onclick=()=>followCue(true);
const plane=()=>$('grid-axis').value;
function expandGrid(expanded) {
    $('grid-expand').setAttribute('aria-pressed',String(expanded));
    $('grid-expand').textContent=expanded?'缩小':'放大';
}
$('grid-expand').onclick=()=>expandGrid($('grid-expand').getAttribute('aria-pressed')!=='true');
$('grid-index').onchange=e=>{
    const id=e.target.valueAsNumber;
    if(!cell)return;
    if(Number.isInteger(id)&&id>=0&&id<kernel.count)cell=pointAt(kernel.grid,id);
    setLayer();draw();
};
function setLayer() {
    $('grid-index').value=cellIndex(kernel.grid,cell);
    $('grid-coordinates').textContent='('+cell.join(', ')+')';
    const {normal}=section(kernel.grid,cell,plane());
    const range=$('grid-depth');
    range.max=kernel.grid[normal]-1;
    range.value=cell[normal];
    range.disabled=kernel.grid[normal]===1;
    $('grid-position').textContent='xyz'[normal]+' '+cell[normal]+' / '+range.max;
}
$('grid-axis').onchange=()=>{setLayer();draw();};
$('grid-channel').onchange=()=>draw();
$('grid-depth').oninput=e=>{
    cell[section(kernel.grid,cell,plane()).normal]=Number(e.target.value);
    setLayer();draw();
};
const duration=()=>replay?(replay.length-1)/60:10;
function setReplay(data,message) {
    replay=data;
    $('leave-cache').disabled=!data;
    $('kernel-status').textContent=message;
    $('clock').max=duration();
    $('clock').step=data?'any':'0.01';
}
$('load-cache').onclick=()=>$('kernel-file').click();
$('leave-cache').onclick=()=>{
    loadId++;
    setReplay(null,'');
    seek(0);
};
$('kernel-file').onchange=async e=>{
    const file=e.target.files[0];
    e.target.value='';
    if(!file||!compiled)return;
    const id=++loadId, source=compiled;
    try {
        if(file.size>maxCacheBytes)throw new Error('LFKC 文件超过 32 MiB');
        const data=await readKernelCache(new Uint8Array(await file.arrayBuffer()),source);
        if(id!==loadId)return;
        setReplay(data,'OpenGL · '+(data.length-1)+' 帧 · 60 Hz');
        seek(0);
    } catch(err) {
        if(id===loadId)$('kernel-status').textContent=(replay?'保留上次回放 · ':'')+err.message;
    }
};
function chart() {
    const c=document.createElement('canvas');
    c.width=640;c.height=390;
    const g=c.getContext('2d');
    const ramp=g.createLinearGradient(0,0,640,0);
    ramp.addColorStop(0,'black');ramp.addColorStop(1,'white');
    g.fillStyle=ramp;g.fillRect(0,0,640,390);
    for(let i=0;i<8;i++) {
        g.fillStyle=['#f4d6a5','#e87161','#fca420','#c8cf4b','#23bd9a','#3b8fdd','#7366ac','#c56292'][i];
        g.fillRect(80*i,0,80,242);
        g.fillStyle='#172032';g.fillRect(80*i,0,80,124);
        g.fillStyle='white';g.beginPath();g.arc(40+80*i,62,26,0,2*Math.PI);g.fill();
        g.fillStyle='#172032';g.beginPath();g.arc(40+80*i,184,26,0,2*Math.PI);g.fill();
        for(let x=i*80;x<(i+1)*80;x+=2*(i+1))g.fillRect(x,318,i+1,72);
    }
    return g.getImageData(0,0,640,390);
}
function compare() {
    still??=chart();
    treated??=new ImageData(previewPost(post,still.data,640,390),640,390);
    const x=Math.round(6.4*Number($('split').value));
    ctx.putImageData(still,0,0);
    if(x<640)ctx.putImageData(treated,0,0,x,0,640-x,390);
    if(x>0&&x<640){ctx.fillStyle='#75ffdb';ctx.fillRect(x-1,0,2,390);}
}
$('split').oninput=()=>{if(post)compare();};
$('chart').onclick=()=>{request++;still=treated=null;draw();};
$('choose-still').onclick=()=>$('still').click();
$('still').onchange=async e=>{
    const [file]=e.target.files;
    e.target.value='';
    if(!file)return;
    const id=++request;
    let image;
    try {
        if(!['image/jpeg','image/png','image/webp'].includes(file.type)||file.size>16*1024*1024)
            throw new Error('请选择 16 MiB 以内的 PNG、JPEG 或 WebP。');
        image=await createImageBitmap(file);
        if(id!==request||!post)return;
        const scale=Math.min(640/image.width,390/image.height);
        const w=image.width*scale,h=image.height*scale;
        ctx.fillStyle='#10151c';ctx.fillRect(0,0,640,390);
        ctx.drawImage(image,(640-w)/2,(390-h)/2,w,h);
        still=ctx.getImageData(0,0,640,390);
        treated=null;
        draw();
    } catch(error) {alert(error.message);}
    finally {image?.close();}
};
const targets=[];
const rows=[];
const life=$('life');
function pin(track) {
    pinned=track;
    const impacts=track?.impacts??[];
    $('contact-jump').hidden=!impacts.length;
    $('contact').replaceChildren(...impacts.map(h=>new Option(
        '#'+h.impact+' · '+h.collider+' · '+fmt(track.born+h.age)+'s · '+fmt(h.speed)+' 格/s',h.impact)));
    if(track)play(false);
    draw();
}
function seek(time) {
    play(false);
    t=Math.min(10,Math.max(0,time));
    draw();
}
$('birth').onclick=()=>seek(pinned.born);
$('death').onclick=()=>seek(pinned.death>10?10:pinned.death-Math.min(1/60,pinned.life/1000));
life.oninput=()=>seek(pinned.born+Number(life.value)*Math.min(pinned.life,10-pinned.born));
$('unpin').onclick=()=>pin(null);
$('seek-contact').onclick=()=>{
    const hit=pinned?.impacts[Number($('contact').value)-1];
    if(hit)seek(pinned.born+hit.age);
};
$('samples-table').ontoggle=()=>draw();
$('wet').oninput=()=>draw();
$('seek').onclick=()=>seek(Number($('cue').value));
export function show(next,reference,nodes=[],selected,onMove,keepTrack=false,fieldArrows=[],assets=[],profile,template,source,anchors=[]) {
    arrows=fieldArrows;
    drag=null;
    effect=next;
    previewAssets=assets;
    particles=effect?createParticlePreview(effect,assets,{path:keys,floor,scene:sceneInput}):null;
    eventList();
    if(!keepTrack)pinned=null;
    $('particle-columns').hidden=true;
    $('particle-rows').replaceChildren();
    rows.length=0;
    kernel=reference;
    compiled=source;
    loadId++;
    setReplay(null,'');
    $('kernel-tools').hidden=!compiled;
    cell=kernel?.grid?.map(n=>Math.floor(n/2));
    $('grid-tools').hidden=$('grid-pick').hidden=!cell;
    if(!cell)expandGrid(false);
    if(cell) {
        $('grid-index').max=kernel.count-1;
        $('grid-axis').value='xy';
        $('grid-channel').value='x';
        setLayer();
    }
    surface=profile;
    post=template;
    treated=null;
    if(!post){request++;still=null;}
    $('post-tools').hidden=!post;
    $('playback').hidden=$('samples-table').hidden=!!surface||!!post;
    $('surface-tools').hidden=!surface;
    $('wet').disabled=!surface?.wetness.enabled;
    const cues=effect?markers(effect):[];
    $('markers').hidden=!cues.length;
    $('cue').replaceChildren(...cues.map(b=>new Option(b.time.toFixed(3)+'s　'+b.emitter+' × '+b.count+
        (b.probability<1?' · '+Math.round(b.probability*100)+'%':''),b.time)));
    move=onMove;
    objects=sceneObjects(nodes,effect);
    const ids=new Map(nodes.map(n=>[n.id,n.op]));
    for(const handle of anchors)if(ids.get(handle.id)===handle.kind)objects.push(handle);
    cloud=effect?.splats?.slice(objects.filter(o=>o.kind==='splat').length)??[];
    $('view-tools').hidden=!!kernel||!!surface||!!post;
    $('scene-row').hidden=!objects.length;
    $('scene').replaceChildren(new Option('选择场景节点…',''),...objects.map(o=>new Option(o.id+' · '+o.kind,o.id)));
    const previous=$('measure').value;
    $('measure').replaceChildren(new Option('距离测量…',''),new Option('到原点',':origin'),
        new Option('到跟踪粒子',':track'),...objects.map(o=>new Option('到 '+o.id,o.id)));
    if(previous&&Array.from($('measure').options).some(o=>o.value===previous))$('measure').value=previous;
    states=[];
    frame=0;
    if(kernel)t=0;
    selectObject(selected);
}
export function selectObject(id) {
    drag=null;
    const previous=current?.id;
    current=objects.find(o=>o.id===id);
    const fields=editFields(current);
    if(previous!==id||!fields.includes(field))field=fields[0];
    $('edit-field').replaceChildren(...fields.map(key=>new Option(fieldLabels[key],key)));
    $('edit-field').value=field;
    $('edit-field').hidden=fields.length<2;
    $('scene').value=current?.id??'';
    $('ruler').hidden=!current;
    for(const option of $('measure').options)option.disabled=option.value===current?.id;
    if(current&&$('measure').value===current.id)$('measure').value='';
    $('focus').disabled=!current;
    canvas.style.cursor=cell?'crosshair':surface||post||kernel?'default':'grab';
    draw();
}
$('edit-field').onchange=e=>{cancel();field=e.target.value;draw();};
$('measure').onchange=()=>draw();
$('view').onchange=e=>{
    const views={front:[0,0],side:[Math.PI/2,0],top:[0,Math.PI/2],orbit:[.7,.28]};
    [cam.yaw,cam.pitch]=views[e.target.value];
    draw();
};
$('focus').onclick=()=>{
    if(!current)return;
    cam.target=current.position.slice();
    cam.center=[320,195];
    draw();
};
$('reset-view').onclick=()=>{cam=camera();$('view').value='orbit';draw();};
function screen(e) {
    const r=canvas.getBoundingClientRect();
    return [(e.clientX-r.left-canvas.clientLeft)*canvas.width/canvas.clientWidth,
        (e.clientY-r.top-canvas.clientTop)*canvas.height/canvas.clientHeight];
}
canvas.onpointerdown=e=>{
    if(cell&&e.isPrimary&&e.button===0&&(replay||states.length)) {
        const hit=pickCell(section(kernel.grid,cell,plane()),cell,screen(e));
        if(hit){cell=hit;setLayer();draw();}
        return;
    }
    if(kernel||surface||post||drag||![0,1].includes(e.button)||!e.isPrimary)return;
    const point=screen(e),pan=e.shiftKey||e.button===1;
    const handle=pan?null:pick(handles,point);
    drag={point,pan,handle,cam:{...cam},moved:false,id:e.pointerId};
    canvas.style.cursor=handle?'move':'grabbing';
    canvas.setPointerCapture(e.pointerId);
    e.preventDefault();
};
canvas.onpointermove=e=>{
    if(surface||post)return;
    const point=screen(e);
    if(!drag){canvas.style.cursor=pick(handles,point)?'move':'grab';return;}
    if(drag.id!==e.pointerId)return;
    const dx=point[0]-drag.point[0],dy=point[1]-drag.point[1];
    drag.moved ||= Math.hypot(dx,dy)>4;
    if(!drag.moved)return;
    if(drag.handle) {
        drag.value=draggedValue(current,field,drag.handle,drag.point,point,e.ctrlKey||e.metaKey);
    }
    else if(drag.pan)cam.center=[drag.cam.center[0]+dx,drag.cam.center[1]+dy];
    else {
        cam.yaw=drag.cam.yaw+dx*.005;
        cam.pitch=Math.min(Math.PI/2,Math.max(-Math.PI/2,drag.cam.pitch+dy*.005));
        $('view').value='orbit';
    }
    draw();
};
canvas.onpointerup=e=>{
    if(!drag||drag.id!==e.pointerId)return;
    const {value,moved,pan,handle}=drag;
    drag=null;canvas.style.cursor='grab';
    if(value!==undefined&&(Array.isArray(value)?value.some((v,i)=>v!==current[field][i]):value!==current[field]))
        move(current.id,value,field);
    else if(!moved&&!pan&&!handle&&particles) {
        const [x,y]=screen(e);
        let closest,distance=Infinity;
        for(const item of targets) {
            const d=Math.hypot(item.x-x,item.y-y);
            if(d<=Math.max(12,item.radius+4)&&d<distance){closest=item;distance=d;}
        }
        if(closest)pin(closest.track);
    }
    draw();
};
function cancel() {
    if(!drag)return;
    drag=null;
    canvas.style.cursor='grab';
    draw();
}
canvas.onpointercancel=canvas.onlostpointercapture=cancel;
window.addEventListener('keydown',e=>{if(e.key==='Escape')cancel();});
canvas.onwheel=e=>{
    if(kernel||surface||post)return;
    e.preventDefault();
    if(drag)return;
    cam.scale=Math.max(10,Math.min(500,cam.scale*Math.exp(-e.deltaY*.001)));
    draw();
};
const play=v=>{playing=v;$('play').textContent=v?'暂停':'播放';};
$('play').onclick=()=>{if(replay&&!playing&&t>=duration())t=0;play(!playing);};
$('step').onclick=()=>{play(false);t=replay?(Math.round(t*60)+1)%replay.length/60:(t+1/60)%10;draw();};
$('clock').oninput=e=>{play(false);t=Number(e.target.value);draw();};
const fmt=x=>Math.abs(x)>=1000?x.toExponential(1):x.toFixed(3);
function trackInfo(project) {
    if(!pinned)return;
    const state=pinned.at(t);
    $('track-name').textContent=pinned.emitter+' · '+pinned.ordinal;
    const until=Math.min(10,pinned.death);
    life.value=until===pinned.born?0:(t-pinned.born)/(until-pinned.born);
    life.disabled=until<=pinned.born;
    $('death').textContent=pinned.death>10?'预览末尾':'末帧';
    const lines=['出生 '+fmt(pinned.born)+' s    寿命 '+fmt(pinned.life)+' s'];
    if(pinned.event)lines.push('来源 '+pinned.event.parent+' · L'+pinned.event.depth+' '+pinned.event.type+
        (pinned.event.impact?' #'+pinned.event.impact+' · '+pinned.event.collider:'')+' · 速度 '+fmt(pinned.event.speed));
    if(pinned.event?.normal)lines.push('接触法线 '+pinned.event.normal.map(fmt).join('  '));
    ctx.strokeStyle='#f8cf79'; ctx.lineWidth=2; ctx.setLineDash([6,5]);ctx.beginPath();
    for(const point of pinned.path())ctx.lineTo(...project(point));
    ctx.stroke();ctx.setLineDash([]);ctx.lineWidth=1;
    for(const hit of pinned.impacts) {
        const [x,y]=project(hit.position);
        ctx.fillStyle='#f8cf79';ctx.fillRect(x-2,y-2,4,4);
        if(hit.collider!=='plane') {
            ctx.beginPath();ctx.moveTo(x,y);
            ctx.lineTo(...project(hit.position.map((v,k)=>v+.18*hit.normal[k])));ctx.stroke();
        }
    }
    if(state) {
        const [x,y]=project(state.position);
        ctx.beginPath();ctx.arc(x,y,11,0,2*Math.PI);ctx.stroke();
        lines.push('年龄 '+fmt(state.age)+' s    '+(state.fraction*100).toFixed(1)+'%',
            '位置 '+state.position.map(fmt).join('  '),
            '速度 '+state.velocity.map(fmt).join('  '),
            '颜色 '+state.color.map(fmt).join(' '),
            '宽高 '+fmt(state.width)+' × '+fmt(state.height)+'　旋转 '+fmt(state.rotation));
        if(state.custom)lines.push('自定义 '+state.custom.map(fmt).join('  '));
        if(state.atlas)lines.push('图集帧 '+state.atlas.index+'　列 '+state.atlas.column+'　行 '+state.atlas.row+'（从 0 起）');
        if(!targets.some(p=>p.track.id===pinned.id))lines.push('不在本帧的抽样内，仅显示解析轨迹');
    } else lines.push(t<pinned.born?'尚未出生':'寿命已结束');
    $('track-data').textContent=lines.join('\n');
}
function table() {
    if(!$('samples-table').open)return;
    $('particle-columns').hidden=!targets.length;
    $('particles').textContent=targets.length?'':'当前没有可见样本';
    for(let i=0;i<Math.min(12,targets.length);i++){
        const {track,state}=targets[i];
        if(!rows[i]) {
            const button=document.createElement('button');
            for(let j=0;j<5;j++)button.append(document.createElement('span'));
            // Keep the same button alive across frames for keyboard focus.
            button.onclick=()=>{if(targets[i])pin(targets[i].track);};
            $('particle-rows').append(button);
            rows.push(button);
        }
        const b=rows[i];
        b.hidden=false;
        b.firstChild.textContent=track.id;
        const values=[...state.position,state.age];
        values.forEach((v,j)=>b.children[j+1].textContent=v.toFixed(2));
        b.title=track.id+' · '+values.map(fmt).join(', ');
        b.setAttribute('aria-pressed',String(track.id===pinned?.id));
    }
    for(let i=targets.length;i<rows.length;i++)rows[i].hidden=true;
}
function drawKernel() {
    const {count,steps,ir}=kernel;
    ctx.font='16px monospace';
    ctx.fillStyle='#c2cedd';
    if(!replay&&(count>512||count*steps*(ir.length+1)>24000)) {
        ctx.fillText('计算预览超出预算，请缩小 count 或 steps',18,40);
        $('particles').textContent='';
        return;
    }
    if(!replay&&!states.length) {
        const initial=new Float32Array(count*4);
        initial[centerCell(kernel)*4]=1;
        states.push(initial);
    }
    const target=Math.min(replay?replay.length-1:600,Math.round(t*60));
    // Keep up to ten seconds of reference states. Scrubbing is incremental
    // so dragging across an uncached interval never blocks a whole second.
    for(let n=0;!replay&&n<4&&target>=states.length;n++) {
        states.push(stepKernel(kernel,states.at(-1),{time:(states.length-1)/60,delta:1/60/steps}));
    }
    const timeline=replay??states;
    frame=Math.min(target,timeline.length-1);
    const state=timeline[frame];
    const label=replay?'GPU 缓存 · ':'CPU · ';
    ctx.fillText(label+count+' × vec4   '+frame+' / '+(replay?replay.length-1:target)+'   初值为中心脉冲',16,27);
    if(cell) {
        const index=drawSection(ctx,state,kernel.grid,cell,plane(),$('grid-channel').selectedIndex);
        const lines=['    id       x       y       z       w'];
        for(let i=Math.max(0,Math.min(index-6,count-12));i<count&&lines.length<13;i++)
            lines.push((i===index?'>':' ')+[i,...Array.from(state.subarray(i*4,i*4+4),x=>fmt(x))]
                .map(x=>String(x).padStart(7)).join(' '));
        $('particles').textContent=lines.join('\n');
        return;
    }
    const colors=['#57d5c9','#faac71','#b695f2','#99c7ff'];
    for(const [axis,color] of colors.entries()) {
        const center=80+axis*84;
        ctx.fillStyle=color;
        ctx.fillText('xyzw'[axis],15,center);
        ctx.fillStyle='#253748';
        ctx.fillRect(36,center,590,1);
        ctx.strokeStyle=color;
        ctx.beginPath();
        for(let i=0;i<count;i++)ctx.lineTo(36+i/Math.max(1,count-1)*590,center-36*Math.tanh(state[4*i+axis]));
        ctx.stroke();
    }
    const lines=['    id       x       y       z       w'];
    for(let i=Math.max(0,Math.floor(count/2)-6);i<count&&lines.length<13;i++)
        lines.push([i,...Array.from(state.slice(i*4,i*4+4),x=>x.toFixed(3))].map(x=>String(x).padStart(8)).join(''));
    $('particles').textContent=lines.join('\n');
}
function ruler(obj,project) {
    const out=$('distance'),key=$('measure').value;
    let text='',inside;
    if(obj&&key) {
        const target=key===':origin'?[0,0,0]:key===':track'?pinned?.at(t)?.position:
            objects.find(item=>item.id===key)?.position;
        if(target) {
            const reading=measure(obj,target);
            inside=reading.inside;
            text=fmt(reading.distance)+' 格'+(inside===undefined?'':inside?' · 半径内':' · 半径外');
            ctx.save();ctx.setLineDash([4,5]);ctx.lineWidth=2;
            ctx.strokeStyle=inside===false?'#ffbe8a':'#bbecdb';
            ctx.beginPath();ctx.moveTo(...project(obj.position));ctx.lineTo(...project(target));ctx.stroke();
            ctx.restore();
        } else if(key===':track')text=pinned?'粒子不在寿命内':'请先点选粒子';
    }
    if(out.textContent!==text)out.textContent=text;
    if(inside===undefined)delete out.dataset.inside;
    else if(out.dataset.inside!==String(inside))out.dataset.inside=String(inside);
}
function draw() {
    $('clock').value=t; $('time').textContent=t.toFixed(2)+'s';
    ctx.fillStyle='#0b1017'; ctx.fillRect(0,0,640,390);
    $('inspect').hidden=!pinned;
    targets.length=0;
    handles=[];
    if(post)return compare();
    if(surface) {
        const amount=surface.wetness.enabled?Number($('wet').value):0;
        $('wet-value').textContent=amount+'%';
        return drawResponse(ctx,surface,amount/100);
    }
    if(kernel)return drawKernel();
    const projection=view(cam);
    const {project,scale}=projection;
    ctx.strokeStyle='#253748';
    ctx.beginPath();
    for(let i=-5;i<=5;i++){
        ctx.moveTo(...project([i,0,-5]));ctx.lineTo(...project([i,0,5]));
        ctx.moveTo(...project([-5,0,i]));ctx.lineTo(...project([5,0,i]));
    }
    ctx.stroke();
    if(particles&&keys.length) {
        ctx.save();
        ctx.strokeStyle='#eeae73';ctx.lineWidth=1.4;ctx.setLineDash([4,4]);
        ctx.beginPath();
        for(const key of keys)ctx.lineTo(...project(key.slice(1,4)));
        ctx.stroke();
        ctx.fillStyle='#ffce83';
        const [x,y]=project(particles.host(t));
        ctx.fillRect(x-4,y-4,8,8);
        if(particles.host.oriented) {
            const pose=particles.host.pose(t),axis=hostDirection(pose,[0,0,.6]);
            ctx.setLineDash([]);ctx.beginPath();ctx.moveTo(x,y);
            ctx.lineTo(...project(pose.position.map((v,n)=>v+axis[n])));ctx.stroke();
        }
        ctx.restore();
    }
    if(particles&&floor!==null&&!$('floor-control').hidden) {
        ctx.save();ctx.strokeStyle='#5796b4';ctx.setLineDash([5,5]);ctx.beginPath();
        for(const [x,z] of [[-2,-2],[-2,2],[2,2],[2,-2],[-2,-2]])ctx.lineTo(...project([x,floor,z]));
        ctx.stroke();ctx.restore();
    }
    if(particles?.scene) {
        ctx.save();
        const lines=particles.scene.outlines(t);
        for(const [kind,color] of [['block','#68a2c4'],['entity','#d59b7a'],['triangle','#a893d8']]) {
            ctx.strokeStyle=color;ctx.beginPath();
            for(const line of lines)if(line.kind===kind) {
                ctx.moveTo(...project(line.points[0]));
                for(let i=1;i<line.points.length;i++)ctx.lineTo(...project(line.points[i]));
            }
            ctx.stroke();
        }
        ctx.restore();
    }
    if(arrows.length) {
        ctx.save();
        ctx.strokeStyle='#52d7c8';
        ctx.lineWidth=1.4;
        ctx.beginPath();
        for(const {position,force} of arrows) {
            const [x,y]=project(position);
            const [a,b]=project(position.map((v,i)=>v+force[i]));
            const d=Math.hypot(a-x,b-y);
            if(d<.1)continue;
            const u=(a-x)/d,v=(b-y)/d,len=22*d/(d+scale);
            const tx=x+u*len,ty=y+v*len;
            ctx.moveTo(x,y);ctx.lineTo(tx,ty);
            if(len<4)continue;
            ctx.lineTo(tx-3*u-2*v,ty-3*v+2*u);
            ctx.moveTo(tx,ty);ctx.lineTo(tx-3*u+2*v,ty-3*v-2*u);
        }
        ctx.stroke();
        ctx.restore();
    }
    const active=drag?.value!==undefined?{...current,[field]:drag.value}:current;
    const scene=active===current?objects:objects.map(o=>o===current?active:o);
    for(const obj of [...cloud,...scene.filter(o=>o.kind==='splat')]) {
        const [x,y]=project(obj.position),color=obj.color;
        const {major,minor,angle}=projectSplat(projection,obj);
        ctx.save();
        ctx.translate(x,y);ctx.rotate(angle);
        ctx.scale(Math.max(1,Math.min(150,major)),Math.max(1,Math.min(150,minor)));
        const grad=ctx.createRadialGradient(0,0,0,0,0,1);
        const rgb=color.slice(0,3).map(c=>255*Math.min(1,Math.max(0,c)));
        grad.addColorStop(0,'rgba('+[...rgb,Math.min(1,Math.max(0,color[3]))]+')');
        grad.addColorStop(1,'rgba('+[...rgb,0]+')');
        ctx.fillStyle=grad;
        ctx.fillRect(-1,-1,2,2);
        ctx.restore();
    }
    for(const {track,state} of particles?.(t)??[]) {
        const [x,y]=project(state.position),c=state.color;
        const rx=Math.min(30,Math.max(1,scale*state.width*.5));
        const ry=Math.min(30,Math.max(1,scale*state.height*.5));
        targets.push({track,state,x,y,radius:Math.max(rx,ry)});
        ctx.fillStyle='rgba('+[...c.slice(0,3).map(v=>v*255),c[3]]+')';
        ctx.beginPath();ctx.ellipse(x,y,rx,ry,-state.rotation,0,Math.PI*2);ctx.fill();
    }
    trackInfo(project);
    ruler(active,project);
    handles=drawScene(ctx,projection,scene,active,drag?.handle?.axis,field);
    const linked=linkedField(active,field);
    const label=!active?'':linked?fieldLabels[field]+'来自 '+linked:
        (active.kind==='shape'?'半尺寸 ':'')+[active[field]].flat().map(fmt).join(' ');
    if($('coordinates').textContent!==label)$('coordinates').textContent=label;
    table();
}
function tick(now) {
    if(now-last>32) {
        if(playing&&(effect||kernel)) {
            t+=Math.min(100,now-last)*.001*Number($('speed').value);
            if(replay&&t>=duration()){t=duration(); play(false);}
            else if(!replay)t%=10;
            draw();
        }
        else if(kernel&&!replay&&states.length&&frame<Math.round(t*60))draw();
        last=now;
    }
    requestAnimationFrame(tick);
}
requestAnimationFrame(tick);
