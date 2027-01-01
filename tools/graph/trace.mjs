// GpuPhysicsTrace.Sample. Preserve signed 64-bit timestamps even after long system uptimes.
export const columns=('sequence startedNanos recordingNanos worldScanNanos emitters rejected firstRejection '+
    'reservedSlots solverBudgetUsed solverNodes dispatches workgroups drawBatches worldScans sharedWindows boxes '+
    'truncated stagingUploadBytes jsonBufferBytes trackedBytes trackedPeak birthScale').split(' ');
const integers=columns.filter(key=>!['firstRejection','truncated','birthScale'].includes(key));
const limit=65536, encoder=new TextEncoder(), decoder=new TextDecoder('utf-8',{fatal:true});
const magic=0x5254464c, width=8*integers.length+11;
function check(ok,msg){if(!ok)throw new Error(msg);}
function accept(rows,row) {
    const last=rows.at(-1), msg='第 '+(rows.length+1)+' 条记录';
    check(rows.length<limit,'单文件最多 65536 条记录');
    for(const key of integers) {
        const raw=row[key];
        check(typeof raw==='string'&&/^-?\d{1,19}$/.test(raw),msg+' · '+key);
        const exact=BigInt(raw);
        check(BigInt.asIntN(64,exact)===exact,msg+' · 计数溢出');
        if(key==='startedNanos') row[key]=exact.toString();
        else {
            check(exact>=0n&&exact<=BigInt(Number.MAX_SAFE_INTEGER),msg+' · 计数超出安全范围');
            row[key]=Number(exact);
        }
    }
    check(row.sequence>(last?.sequence??0)&&(!last||BigInt(row.startedNanos)>=BigInt(last.startedNanos)),msg+' · 序列或时间倒退');
    check(['true','false'].includes(row.truncated),msg+' · 截断标志无效');
    row.truncated=row.truncated==='true';
    check(!/[\u0000-\u001f]/.test(row.firstRejection)&&encoder.encode(row.firstRejection).length<=4096,msg+' · 拒绝原因无效');
    check(typeof row.birthScale==='string'&&/^(?:\d+\.?\d*|\.\d+)(?:e[+-]?\d+)?$/i.test(row.birthScale)&&
        Number(row.birthScale)<=1,msg+' · 出生倍率无效');
    row.birthScale=Number(row.birthScale);
    rows.push(row);
}
export function parseTrace(text) {
    const lines=text.replace(/^\uFEFF/,'').split(/\r?\n/,limit+3);
    if(lines.at(-1)==='')lines.pop();
    check(lines.shift()===columns.join('\t'),'需要 GpuPhysicsTrace 的 TSV 表头');
    check(lines.length<=limit,'单文件最多 65536 条记录');
    const rows=[];
    for(const line of lines) {
        check(line.length<=4096,'记录过长');
        const cells=line.split('\t',columns.length+1);
        check(cells.length===columns.length,'记录列数或长度不正确');
        accept(rows,Object.fromEntries(columns.map((key,i)=>[key,cells[i]])));
    }
    return rows;
}

// LFTR v1, little endian, no padding. Every sample has its own length-prefixed reason.
export function encodeTrace(rows) {
    check(rows.length<=limit,'记录过多');
    const reasons=rows.map(row=>encoder.encode(row.firstRejection));
    const out=new DataView(new ArrayBuffer(12+width*rows.length+reasons.reduce((n,s)=>n+s.length,0)));
    out.setUint32(0,magic,true);out.setUint32(4,1,true);out.setUint32(8,rows.length,true);
    let p=12;
    for(const [i,row] of rows.entries()) {
        for(const key of integers){out.setBigInt64(p,BigInt(row[key]),true);p+=8;}
        out.setFloat64(p,row.birthScale,true);p+=8;
        out.setUint8(p++,Number(row.truncated));
        out.setUint16(p,reasons[i].length,true);p+=2;
        new Uint8Array(out.buffer,p,reasons[i].length).set(reasons[i]);p+=reasons[i].length;
    }
    return new Uint8Array(out.buffer);
}
export function decodeTrace(data) {
    const v=new DataView(data.buffer,data.byteOffset,data.byteLength);
    check(v.byteLength>=12&&v.getUint32(0,true)===magic&&v.getUint32(4,true)===1,'未知 LFTR 格式或版本');
    const n=v.getUint32(8,true), rows=[];
    check(n<=limit&&12+n*width<=v.byteLength,'LFTR 长度或条数不正确');
    let p=12;
    for(let i=0;i<n;i++) {
        check(p+width<=v.byteLength,'LFTR 样本不完整');
        const row={};
        for(const key of integers){row[key]=v.getBigInt64(p,true).toString();p+=8;}
        row.birthScale=String(v.getFloat64(p,true));p+=8;
        const flag=v.getUint8(p++);
        check(flag<=1,'LFTR 截断标志无效');
        row.truncated=String(!!flag);
        const size=v.getUint16(p,true);p+=2;
        check(size<=4096&&p+size<=v.byteLength,'LFTR 文本不完整');
        row.firstRejection=decoder.decode(data.subarray(p,p+size));p+=size;
        accept(rows,row);
    }
    check(p===v.byteLength,'LFTR 尾部存在额外数据');
    return rows;
}
export function csvTrace(rows) {
    const quote=s=>'"'+(/^\s*[=+@-]/.test(s)?"'":'')+s.replaceAll('"','""')+'"';
    return '\uFEFF'+columns.join(',')+'\r\n'+rows.map(r=>columns.map(k=>k==='firstRejection'?quote(r[k]):r[k]).join(',')).join('\r\n');
}
export function analyze(rows) {
    const alerts=[],times=[];
    let last=0,missing=0,rejected=0,truncated=0,deficit=0,peak=0,reduced=0;
    for(const [i,r] of rows.entries()) {
        const gap=r.sequence-last-1;
        const mismatch=r.jsonBufferBytes>r.trackedBytes||r.trackedBytes>r.trackedPeak;
        if(gap||mismatch||r.truncated||r.rejected)alerts.push(i);
        missing+=gap;last=r.sequence;
        rejected+=r.rejected;truncated+=Number(r.truncated);deficit+=Number(mismatch);
        reduced+=Number(r.birthScale<1);peak=Math.max(peak,r.trackedBytes);
        times.push(r.recordingNanos);
    }
    times.sort((a,b)=>a-b);
    const p=q=>times.length?times[Math.floor((times.length-1)*q/100)]/1e6:null;
    return {alerts,missing,rejected,truncated,deficit,reduced,peak,p50:p(50),p95:p(95),p99:p(99)};
}
