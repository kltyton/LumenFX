import {check,literal,math,sample} from './values.mjs';
export {sample};

// Shape-preserving Hermite slopes. Turnarounds and flat segments have zero slope.
export function smoothKeys(source) {
    literal(source,{type:'curve'},'keys');
    const widths=source.slice(1).map((k,i)=>k.time-source[i].time);
    const slopes=widths.map((w,i)=>(source[i+1].value-source[i].value)/w);
    const keys=source.map((k,i)=>{
        const a=slopes[i-1], b=slopes[i];
        let tangent=0;
        if(i===0)tangent=b??0;
        else if(i===source.length-1)tangent=a;
        else if(a*b>0) {
            const left=2*widths[i]+widths[i-1], right=widths[i]+2*widths[i-1];
            tangent=(left+right)/(left/a+right/b);
        }
        return {...k,interpolation:'cubic',arrive:tangent,leave:tangent};
    });
    return literal(keys,{type:'curve'},'keys');
}

const focusByTrack=new Map();
function remember(scope,index) {
    focusByTrack.set(scope,index);
    if(focusByTrack.size>128)focusByTrack.delete(focusByTrack.keys().next().value);
}

function eventsOf(keys) {
    literal(keys,{type:'samples'},'keys');
    return math('event_keys',{keys},'keys');
}

// Index always refers to the timeline in ascending time order. Equal-time
// entries remain separate so different probabilities don't get combined.
export function editEventTrack(keys,index,marker) {
    const list=eventsOf(keys);
    check(Number.isInteger(index)&&index>=0&&index<=list.length,'INDEX','keys','Marker index out of range');
    if(marker===null) {
        check(index<list.length&&list.length>1,'EVENT_BUDGET','keys','A track needs at least one marker');
        list.splice(index,1);
        index=Math.min(index,list.length-1);
    } else {
        check(marker&&typeof marker==='object','TYPE','keys','Expected an event marker');
        list[index]=marker;
    }
    const selected=list[index];
    const output=()=>list.flatMap(e=>[e.time,e.count,e.probability]);
    eventsOf(output());
    list.sort((a,b)=>a.time-b.time);
    return {keys:output(),index:list.indexOf(selected)};
}

export function editEventKeys(container,source,save,scope) {
    let events;
    try {events=eventsOf(source);} catch {return;} // Raw array remains editable.
    let active=Math.min(focusByTrack.get(scope)??0,events.length-1);
    const span=Math.max(1,events.at(-1).time);
    const peak=Math.max(4,...events.map(e=>e.count));
    const panel=document.createElement('canvas'),ctx=panel.getContext('2d');
    panel.className='curve';panel.width=500;panel.height=172;
    panel.setAttribute('aria-label','横轴为触发秒数，纵轴为数量，亮度为概率');
    const fields=document.createElement('div'),note=document.createElement('small');
    fields.className='key-fields';
    container.append(panel,note,fields);
    const x=t=>14+t/span*472,y=count=>138-124*count/peak;
    function draw() {
        ctx.fillStyle='#101a27';ctx.fillRect(0,0,500,172);
        ctx.font='17px monospace';ctx.fillStyle='#aebdd1';ctx.strokeStyle='#ffffff30';ctx.lineWidth=1;
        for(let i=0;i<=4;i++) {
            const u=x(span*i/4);
            ctx.beginPath();ctx.moveTo(u,8);ctx.lineTo(u,138);ctx.stroke();
            ctx.textAlign=i===0?'left':i===4?'right':'center';
            ctx.fillText(Number((span*i/4).toPrecision(4))+'s',u,162,99);
        }
        function mark(e,selected) {
            const u=x(e.time),v=y(e.count);
            ctx.globalAlpha=.32+.68*e.probability;
            ctx.fillStyle=selected?'#ffd177':'#65dfc0';
            ctx.fillRect(u-2,v,4,138-v);
            ctx.globalAlpha=1;ctx.beginPath();ctx.arc(u,v,selected?9:5,0,Math.PI*2);ctx.fill();
        }
        events.forEach((e,i)=>{if(i!==active)mark(e,false);});
        mark(events[active],true);
        note.textContent='拖动调整时间和数量，Ctrl 吸附至 60 Hz。单击空白处添加。亮度表示概率。';
    }
    function commit(index,item) {
        const result=editEventTrack(source,index,item);
        remember(scope,result.index);
        save(result.keys);
    }
    function controls() {
        fields.replaceChildren();
        function add(text,tag) {
            const row=document.createElement('label'),entry=document.createElement(tag);
            row.textContent=text;row.append(entry);fields.append(row);
            return entry;
        }
        const select=add('标记','select');
        events.forEach((e,i)=>select.add(new Option('#'+(i+1)+' · '+e.time+' s × '+e.count,i)));
        select.value=active;
        select.onchange=()=>{active=Number(select.value);remember(scope,active);draw();controls();};
        const marker=events[active];
        for(const [key,label,min,max] of [['time','秒',0,1e12],['count','数量',1,65536],['probability','概率',0,1]]) {
            const entry=add(label,'input');
            entry.type='number';entry.min=min;entry.max=max;entry.step=key==='count'?1:'any';
            entry.value=marker[key];entry.required=true;
            entry.onchange=()=>{if(entry.reportValidity())commit(active,{...marker,[key]:entry.valueAsNumber});};
        }
        const copy=document.createElement('button'),remove=document.createElement('button');
        copy.textContent='同刻复制';copy.disabled=events.length===256;
        copy.onclick=()=>commit(events.length,marker);
        remove.textContent='删除标记';remove.disabled=events.length===1;
        remove.onclick=()=>commit(active,null);
        fields.append(copy,remove);
    }
    panel.onpointerdown=e=>{
        if(!e.isPrimary||e.button!==0||panel.onpointermove)return;
        const rect=panel.getBoundingClientRect();
        const point=ev=>[(ev.clientX-rect.left)*500/rect.width,(ev.clientY-rect.top)*172/rect.height];
        const [u,v]=point(e);
        let nearest=-1,distance=17;
        events.forEach((key,i)=>{
            const d=Math.hypot(u-x(key.time),v-y(key.count));
            if(d<distance||d===distance&&i===active){nearest=i;distance=d;}
        });
        const adding=nearest<0;
        if(adding) {
            if(events.length===256){note.textContent='每条轨道最多 256 个标记。';return;}
            nearest=events.length;
        }
        const previous=active;
        active=nearest;
        const initial=adding?{probability:1}:events[active];
        let changed=false;
        function update(ev) {
            if(e.pointerId!==ev.pointerId)return;
            if(!adding&&!changed&&Math.hypot(ev.clientX-e.clientX,ev.clientY-e.clientY)<2)return;
            const [px,py]=point(ev),t=span*Math.min(1,Math.max(0,(px-14)/472));
            const time=!adding&&Math.abs(ev.clientX-e.clientX)<2?initial.time:
                ev.ctrlKey||ev.metaKey?Math.round(t*60)/60:t;
            const count=!adding&&Math.abs(ev.clientY-e.clientY)<2?initial.count:
                Math.min(peak,Math.max(1,Math.round((138-py)*peak/124)));
            events[active]={...initial,time,count};
            changed=true;draw();
            note.textContent=Number(time.toPrecision(6))+' s × '+count;
        }
        if(adding)update(e);else {draw();controls();}
        panel.onpointermove=update;
        panel.onlostpointercapture=()=>{
            panel.onpointermove=panel.onpointerup=panel.onlostpointercapture=null;
            events=eventsOf(source);active=previous;
            draw();controls();
        };
        panel.onpointerup=ev=>{
            if(ev.pointerId!==e.pointerId)return;
            panel.onpointermove=panel.onpointerup=panel.onlostpointercapture=null;
            if(changed)commit(active,events[active]);
            else remember(scope,active);
        };
        panel.setPointerCapture(e.pointerId);
    };
    draw();controls();
}

export function editKeys(container,type,source,save,scope='') {
    try {literal(source,{type},'keys');} catch {return;}
    const keys=structuredClone(source);
    let active=Math.min(focusByTrack.get(scope)??0,keys.length-1);
    function select(i) {
        active=i;
        remember(scope,i);
    }
    const gradient=type==='gradient';
    const panel=document.createElement('canvas'), c=panel.getContext('2d');
    panel.className='curve';
    panel.width=500; panel.height=188;
    container.append(panel);
    const note=document.createElement('small');
    note.textContent='单击添加，拖动修改'+(gradient?'透明度':'数值')+'，右键移除。';
    container.append(note);
    const samples=gradient?[]:Array.from({length:473},(_,i)=>sample(keys,i/472));
    const lo=gradient?0:Math.min(0,...keys.map(k=>k.value),...samples);
    const hi=gradient?1:Math.max(1,...keys.map(k=>k.value),...samples);
    const y=v=>174-(v-lo)/(hi-lo)*160;
    const x=t=>14+t*472;
    const color=t=>[0,1,2,3].map(i=>sample(keys,t,k=>k.color[i]));
    function draw() {
        c.fillStyle='#101a27';c.fillRect(0,0,500,188);
        if(gradient) {
            for(let j=0;j<10;j++)for(let i=0;i<30;i++) {
                c.fillStyle=(i+j)%2?'#263344':'#536475';
                c.fillRect(14+i*16,14+j*16,i===29?9:16,16);
            }
            for(let i=0;i<=472;i++) {
                const [r,g,b,a]=color(i/472);
                c.fillStyle='rgba('+[r*255,g*255,b*255,a]+')';c.fillRect(14+i,14,1,160);
            }
        }
        c.lineWidth=1;c.strokeStyle='#ffffff38';c.beginPath();
        for(let j=0;j<=4;j++) {
            c.moveTo(x(j/4),14);c.lineTo(x(j/4),174);
            c.moveTo(14,14+j*40);c.lineTo(486,14+j*40);
        }
        c.stroke();
        c.beginPath();
        for(let i=0;i<=472;i++)c.lineTo(i+14,y(gradient?color(i/472)[3]:sample(keys,i/472)));
        c.lineWidth=3;c.strokeStyle=gradient?'#0c1828':'#65dfc0';c.stroke();
        for(const [i,k] of keys.entries()) {
            c.beginPath();c.arc(x(k.time),y(gradient?k.color[3]:k.value),i===active?10:7,0,Math.PI*2);
            c.fillStyle=i===active?'#ffd177':'#fff';c.fill();c.stroke();
        }
    }
    function xy(e) {
        const r=panel.getBoundingClientRect();
        return [(e.clientX-r.left)*500/r.width,(e.clientY-r.top)*188/r.height];
    }
    const pick=(u,v)=>keys.findIndex(k=>Math.hypot(x(k.time)-u,y(gradient?k.color[3]:k.value)-v)<17);
    panel.oncontextmenu=e=>{
        e.preventDefault();
        const i=pick(...xy(e));
        if(i>=0&&keys.length>1){keys.splice(i,1);select(Math.min(i,keys.length-1));save(keys);}
    };
    panel.onpointerdown=e=>{
        if(e.button!==0)return;
        const [u,v]=xy(e);
        let index=pick(u,v);
        const adding=index<0;
        if(index<0) {
            const time=Math.min(1,Math.max(0,(u-14)/472));
            if(keys.length>=256||keys.some(k=>Math.abs(k.time-time)<.001))return;
            const key=gradient?{time,color:color(time)}:{time,value:0};
            keys.push(key);keys.sort((a,b)=>a.time-b.time);index=keys.indexOf(key);
        }
        select(index);
        draw();controls();
        let changed=false;
        const update=ev=>{
            if(!changed&&!adding&&Math.hypot(ev.clientX-e.clientX,ev.clientY-e.clientY)<2)return;
            changed=true;
            const [u,v]=xy(ev);
            const left=index?keys[index-1].time+.00001:0;
            const right=index+1===keys.length?1:keys[index+1].time-.00001;
            if(left<=right)keys[index].time=Math.max(left,Math.min(right,Math.round((u-14)/472*10000)/10000));
            const y=Math.min(1,Math.max(0,(174-v)/160));
            if(gradient)keys[index].color[3]=Math.round(y*1000)/1000;
            else keys[index].value=Math.round((lo+y*(hi-lo))*10000)/10000;
            draw();
        };
        panel.setPointerCapture(e.pointerId);
        panel.onpointermove=update;
        panel.onlostpointercapture=()=>{panel.onpointermove=null;if(changed)save(keys);};
        if(adding)update(e);
    };
    const form=document.createElement('div');
    form.className='key-fields';
    container.append(form);
    function controls() {
        form.replaceChildren();
        const k=keys[active];
        const add=(label,tag)=>{
            const row=document.createElement('label');
            row.textContent=label;
            const el=document.createElement(tag);
            row.append(el);form.append(row);
            return el;
        };
        const field=(label,object,key,value=object[key])=>{
            const el=add(label,'input');
            el.type='number';el.step='any';el.value=value;
            el.dataset.key=String(key);
            el.oninput=()=>el.setCustomValidity('');
            el.onchange=()=>{
                const original=object[key];
                object[key]=el.valueAsNumber;
                try {literal(keys,{type},'keys');}
                catch {
                    if(original===undefined)delete object[key];else object[key]=original;
                    el.setCustomValidity(key==='time'?'时间应在 0 至 1 之间，并严格递增':'数值超出范围');
                    el.reportValidity();
                    return;
                }
                save(keys);
            };
        };
        const choice=add('关键点','select');
        choice.className='key-choice';
        keys.forEach((pt,i)=>choice.add(new Option('#'+(i+1)+' · '+pt.time,i)));
        choice.value=active;
        choice.onchange=()=>{select(Number(choice.value));draw();controls();};
        field('时间',k,'time');
        if(gradient) {
            for(const [i,label] of ['红','绿','蓝','透明度'].entries())field(label,k.color,i);
        } else {
            field('数值',k,'value');
            const mode=add('向后插值','select');
            mode.className='interpolation';
            mode.add(new Option('线性','linear'));
            mode.add(new Option('保持','constant'));
            mode.add(new Option('三次','cubic'));
            mode.value=k.interpolation??'linear';
            mode.onchange=()=>{k.interpolation=mode.value;save(keys);};
            field('入切线',k,'arrive',k.arrive??0);field('出切线',k,'leave',k.leave??0);
            const button=document.createElement('button');
            button.textContent='全段平滑';button.disabled=keys.length<2;
            button.onclick=()=>{
                try {save(smoothKeys(keys));}
                catch {note.textContent='切线超出范围，请调整关键点间距。';}
            };
            form.append(button);
        }
        const remove=document.createElement('button');
        remove.textContent='删除此点';remove.disabled=keys.length===1;
        remove.onclick=()=>{keys.splice(active,1);select(Math.min(active,keys.length-1));save(keys);};
        form.append(remove);
    }
    controls();
    draw();
    if(gradient) {
        const colors=document.createElement('div');colors.className='swatches';
        container.append(colors);
        for(const k of keys) {
            const input=document.createElement('input');
            input.type='color';
            input.title='t = '+k.time;
            input.value='#'+k.color.slice(0,3).map(v=>Math.min(255,Math.max(0,Math.round(v*255))).toString(16).padStart(2,'0')).join('');
            input.onchange=()=>{
                select(keys.indexOf(k));
                for(let j=0;j<3;j++)k.color[j]=parseInt(input.value.slice(1+2*j,3+2*j),16)/255;
                save(keys);
            };
            colors.append(input);
        }
    }
}
