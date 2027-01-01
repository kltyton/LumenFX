import {parseTrace,encodeTrace,decodeTrace,csvTrace,analyze} from './trace.mjs';

const $=id=>document.getElementById(id);
const cursor=$('cursor'),canvas=$('chart'),metric=$('metric');
let rows=[],summary,values=[],peak=0,generation=0,line,base;
const ms=n=>(n/1e6).toFixed(4)+' ms', mib=n=>(n/1048576).toFixed(2)+' MiB';
function cards(parent,pairs) {
    $(parent).replaceChildren(...pairs.map(([label,value])=>{
        const entry=document.createElement('div'),number=document.createElement('b');
        number.textContent=value;entry.append(label,number);return entry;
    }));
}
const fraction=i=>i/Math.max(1,rows.length-1);
function plot() {
    if(!rows.length)return;
    const key=metric.value, divisor=key.endsWith('Nanos')?1e6:key==='stagingUploadBytes'?1024:key.endsWith('Bytes')?1048576:1;
    values=rows.map(r=>r[key]/divisor);
    peak=values.reduce((best,v,i)=>v>values[best]?i:best,0);
    const w=Math.max(1,canvas.clientWidth), h=canvas.clientHeight;
    base=document.createElement('canvas');base.width=canvas.width=w*2;base.height=canvas.height=h*2;
    const c=base.getContext('2d');
    c.scale(2,2);c.strokeStyle='#334352';c.fillStyle='#a2b6c7';c.font='12px system-ui';
    const max=values[peak]||1;
    for(let i=0;i<=4;i++) {
        const y=20+(h-36)*i/4;
        c.beginPath();c.moveTo(0,y);c.lineTo(w,y);c.stroke();
        c.fillText(Number((max*(1-i/4)).toPrecision(4)).toString(),5,y-4);
    }
    c.fillStyle='#f8796252';
    for(const x of new Set(summary.alerts.map(i=>Math.floor(fraction(i)*(w-1)))))c.fillRect(x,0,2,h);
    // Preserve narrow peaks and dips when there are more samples than pixels.
    c.strokeStyle='#70e0bf';c.lineWidth=1.3;c.beginPath();
    for(let i=0;i<values.length;) {
        const x=Math.floor(fraction(i)*(w-1));
        let lo=values[i],hi=lo;
        do {lo=Math.min(lo,values[i]);hi=Math.max(hi,values[i]);i++;}
        while(i<values.length&&Math.floor(fraction(i)*(w-1))===x);
        c.lineTo(x,h-16-lo/max*(h-36));c.lineTo(x,h-16-hi/max*(h-36));
    }
    c.stroke();
    line=canvas.getContext('2d');
    select(+cursor.value);
}
function select(index) {
    if(!rows.length)return;
    const i=Math.min(rows.length-1,Math.max(index,0)),r=rows[i];
    cursor.value=i;
    line.drawImage(base,0,0);line.fillStyle='#fff1b4';line.fillRect(fraction(i)*(canvas.width-4),0,4,canvas.height);
    $('back').disabled=i===0;$('forward').disabled=i===rows.length-1;
    const sec=Number(BigInt(r.startedNanos)-BigInt(rows[0].startedNanos))/1e9;
    $('position').textContent='提交 #'+r.sequence+'　+'+sec.toFixed(4)+' s';
    $('value').textContent=metric.selectedOptions[0].textContent+'　'+Number(values[i].toPrecision(6));
    cards('details',[['发射器 / 拒绝',r.emitters+' / '+r.rejected],['计费 / 保留槽',r.solverBudgetUsed+' / '+r.reservedSlots],
        ['求解节点',r.solverNodes],['调度 / 工作组',r.dispatches+' / '+r.workgroups],['绘制批次',r.drawBatches],
        ['出生倍率',r.birthScale],['CPU 提交',ms(r.recordingNanos)],['世界采样',ms(r.worldScanNanos)],
        ['扫描 / 共享窗口',r.worldScans+' / '+r.sharedWindows],['碰撞盒',r.boxes],['暂存上传',r.stagingUploadBytes+' B'],
        ['JSON 缓冲',mib(r.jsonBufferBytes)],['已跟踪分配',mib(r.trackedBytes)],['历史分配峰值',mib(r.trackedPeak)]]);
    const gap=r.sequence-(rows[i-1]?.sequence??0)-1;
    $('issue').textContent=[gap&&('此前缺 '+gap+' 条'),r.rejected&&('拒绝 '+r.rejected+' 个发射器 '+r.firstRejection),
        r.truncated&&'世界窗口截断',r.jsonBufferBytes>r.trackedBytes&&'已跟踪分配低于 JSON 缓冲',
        r.trackedBytes>r.trackedPeak&&'当前分配超过记录峰值'].filter(Boolean).join(' · ');
}
$('file').onchange=async e=>{
    const file=e.target.files[0];
    if(!file)return;
    e.target.value='';
    const ticket=++generation;
    $('body').hidden=true;rows=[];$('name').textContent=file.name;$('count').textContent='';
    $('status').textContent='正在读取…';$('status').className='';
    try {
        if(file.size>32*1024*1024)throw new Error('请选择不超过 32 MiB 的文件');
        const bytes=await file.arrayBuffer();
        if(ticket!==generation)return;
        rows=/\.lftr$/i.test(file.name)?decodeTrace(new Uint8Array(bytes)):parseTrace(new TextDecoder('utf-8',{fatal:true}).decode(bytes));
        $('count').textContent=rows.length+' 条提交';
        if(!rows.length){$('status').textContent='该区间没有提交记录。';return;}
        summary=analyze(rows);
        const {alerts,missing,rejected,truncated,deficit,reduced,p50,p95,p99}=summary;
        $('status').textContent='缺失 '+missing+' 条　拒绝 '+rejected+' 个发射器　窗口截断 '+truncated+' 次　计数异常 '+deficit+' 次　出生倍率降低 '+reduced+' 次';
        $('status').className=alerts.length?'warn':'';
        $('alert').disabled=!alerts.length;
        cards('stats',[['提交 P50',p50.toFixed(4)+' ms'],['提交 P95',p95.toFixed(4)+' ms'],
            ['提交 P99',p99.toFixed(4)+' ms'],['区间分配峰值',mib(summary.peak)],['异常提交',alerts.length]]);
        $('body').hidden=false;cursor.max=rows.length-1;cursor.value=alerts[0]??0;plot();
    } catch(err) {
        rows=[];$('status').className='warn';$('status').textContent=err.message;
    }
};
metric.onchange=plot;
cursor.oninput=()=>select(+cursor.value);
$('peak').onclick=()=>select(peak);
$('alert').onclick=()=>select(summary.alerts.find(i=>i>+cursor.value)??summary.alerts[0]);
$('back').onclick=()=>select(+cursor.value-1);
$('forward').onclick=()=>select(+cursor.value+1);
canvas.onclick=e=>select(Math.round(e.offsetX/canvas.clientWidth*(rows.length-1)));
new ResizeObserver(plot).observe(canvas);
function save(ext,content) {
    const a=document.createElement('a');a.download='submissions.'+ext;
    a.href=URL.createObjectURL(new Blob([content]));a.click();
    setTimeout(()=>URL.revokeObjectURL(a.href),5000);
}
$('json').onclick=()=>save('json',JSON.stringify({version:1,summary,rows}));
$('csv').onclick=()=>save('csv',csvTrace(rows));
$('binary').onclick=()=>save('lftr',encodeTrace(rows));
