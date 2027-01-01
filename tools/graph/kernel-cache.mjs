// Offline results only. No shader code or executable metadata is read from a cache.
import {centerCell,stepKernel} from './kernel.mjs';

export const maxCacheBytes=32*1024*1024;
const sha=async bytes=>new Uint8Array(await crypto.subtle.digest('SHA-256',bytes));
const same=(a,b)=>a.length===b.length&&a.every((n,i)=>n===b[i]);
function require(ok,msg) {if(!ok)throw new Error(msg);}

export async function readKernelCache(bytes,graph) {
    require(bytes instanceof Uint8Array&&bytes.length>=88&&bytes.length<=maxCacheBytes,'LFKC 文件过短或超过 32 MiB');
    const v=new DataView(bytes.buffer,bytes.byteOffset,bytes.length);
    const u=i=>v.getUint32(i,true);
    require(u(0)===0x434b464c&&u(4)===1&&u(20)===60,'需要 60 Hz LFKC v1');
    const count=u(8),steps=u(12),frames=u(16);
    require(count>=1&&count<=65536&&steps>=1&&steps<=8&&frames>=1&&frames<=600&&
        bytes.length===88+(frames+1)*count*16,'LFKC 帧数、长度或调度参数错误');
    require(graph?.count===count&&graph.steps===steps&&typeof graph.opengl==='string'&&
        same(await sha(new TextEncoder().encode(graph.opengl)),bytes.subarray(24,56)),'缓存与当前计算图不匹配');
    require(same(await sha(bytes.subarray(0,-32)),bytes.subarray(-32)),'LFKC 数据已损坏');
    const states=[],pulse=4*centerCell(graph);
    let offset=56;
    for(let f=0;f<=frames;f++) {
        const state=new Float32Array(count*4);
        for(let i=0;i<state.length;i++,offset+=4) {
            const x=v.getFloat32(offset,true);
            require(Number.isFinite(x),'LFKC 中存在无效数值');
            if(!f)require(x===(i===pulse?1:0),'LFKC 初始状态错误');
            state[i]=x;
        }
        states.push(state);
    }
    return states;
}

// Compare every component at every step boundary. A small final error may hide a large transient.
export function compareKernelCache(reference,states) {
    const {count,steps,ir}=reference,frames=states.length-1;
    require(frames*count*steps*(ir.length+1)<=25000000,'请减少参考帧数或计算量');
    let previous=states[0],maxError=0,worstFrame=1,index=0,sum=0;
    for(let frame=1;frame<=frames;frame++) {
        previous=stepKernel(reference,previous,{time:(frame-1)/60,delta:1/60/steps});
        const actual=states[frame];
        for(let i=0;i<previous.length;i++) {
            const d=Math.abs(actual[i]-previous[i]);
            if(d>maxError){maxError=d;worstFrame=frame;index=i;}
            sum+=d*d;
        }
    }
    return {frames,count,steps,values:frames*count*4,maxError,worstFrame,index,rmse:Math.sqrt(sum/(frames*count*4))};
}
