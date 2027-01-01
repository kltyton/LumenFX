import {check} from './values.mjs';
import {program,evaluate} from './formula.mjs';

// The previous-state array is immutable for a dispatch. An invocation can only
// write its own output. Linear offsets and grid offsets have distinct boundaries.
const axes='xyzw';
const spatial=['cell_x','cell_y','cell_z','width','height','depth'];
export function centerCell({count,grid}) {
    if(!grid)return Math.floor(count/2);
    const [w,h,d]=grid;
    return Math.floor(w/2)+w*(Math.floor(h/2)+h*Math.floor(d/2));
}

// GLSL integer remainder with a negative operand is not portable. Offsets
// have a magnitude of at most 16, so adding 16 periods is sufficient.
function gridSource(grid,edges) {
    const lines=['const ivec3 lfxSize = ivec3('+grid.join(', ')+');'];
    for(const edge of edges) {
        lines.push('float lfx_'+edge+'(ivec3 p, int component) {');
        if(edge==='wrap')lines.push('    p = (p + 16 * lfxSize) % lfxSize;');
        if(edge==='zero')lines.push('    if (any(lessThan(p, ivec3(0))) || any(greaterThanEqual(p, lfxSize))) return 0.0;');
        if(edge==='clamp')lines.push('    p = clamp(p, ivec3(0), lfxSize - 1);');
        if(edge==='mirror')lines.push('    p = (p + 16 * lfxSize) % (2 * lfxSize);',
            '    p = min(p, 2 * lfxSize - 1 - p);');
        lines.push('    return previous[p.x + lfxSize.x * (p.y + lfxSize.y * p.z)][component];','}');
    }
    return lines;
}
function bound(i,n,edge) {
    if(i>=0&&i<n)return i;
    if(edge==='zero')return -1;
    if(edge==='clamp')return i<0?0:n-1;
    if(edge==='wrap')return (i+16*n)%n;
    const p=(i+16*n)%(2*n);
    return Math.min(p,2*n-1-p);
}
export function kernel(name,p,path,budget) {
    const plane=p.rows*p.layers;
    check(p.count%plane===0,'GRID',path+'.in.count','count must be divisible by rows × layers');
    const grid=[p.count/plane,p.rows,p.layers];
    const edges=new Set();
    let spatialReads=plane>1;
    const groups=Math.ceil(p.count/64);
    const stateBytes=2*p.count*16;
    check(stateBytes<=budget.stateBytes,'BUDGET',path,'Two state buffers exceed stateBytes');
    check(groups*p.steps<=budget.groups,'BUDGET',path,'Kernel steps exceed workgroup budget');
    const channels=new Set();
    function channel({slot,offset,edge}) {
        channels.add(slot);
        if(edge) {
            edges.add(edge);
            spatialReads=true;
            return 'lfx_'+edge+'(lfxCell + ivec3('+offset.join(', ')+'), '+axes.indexOf(slot)+')';
        }
        const dim=spatial.indexOf(slot);
        if(dim!==-1) {
            spatialReads=true;
            return 'float('+(dim<3?'lfxCell':'lfxSize')+'.'+axes[dim%3]+')';
        }
        if(slot.length===1&&axes.includes(slot))
            return offset===0?'previous[id].'+slot:
                'previous[clamp(id + ('+offset+'), 0, count - 1)].'+slot;
        return {time:'frame.x',delta:'frame.y',index:'float(id)',count:'float(count)',seed:'frame.z'}[slot];
    }
    const {lines,values,ir,roots}=program([p.x,p.y,p.z,p.w],channel,path,96);
    const source=[
        'layout(local_size_x = 64) in;',
        'layout(std140, binding = 0) uniform GraphFrame { vec4 frame; };',
        'layout(std430, binding = 1) readonly buffer GraphPrevious { vec4 previous[]; };',
        'layout(std430, binding = 2) writeonly buffer GraphNext { vec4 result[]; };',
        ...(spatialReads?gridSource(grid,edges):[]),
        'void main() {',
        '    const int count = '+p.count+';',
        '    int id = int(gl_GlobalInvocationID.x);',
        '    if (id >= count || id >= result.length() || previous.length() < count) return;',
        ...(spatialReads?['    ivec3 lfxCell = ivec3(id % lfxSize.x, (id / lfxSize.x) % lfxSize.y, id / (lfxSize.x * lfxSize.y));']:[]),
        ...lines.map(line=>'    '+line),
        '    vec4 value = vec4('+values.join(', ')+');',
        '    result[id] = any(isnan(value)) || any(isinf(value)) ? previous[id] : value;',
        '}',''
    ].join('\n');
    const bindings=[
        {name:'GraphFrame',binding:0,layout:'std140',access:'uniform',bytes:16,fields:['time','delta','seed','reserved']},
        {name:'GraphPrevious',binding:1,layout:'std430',access:'read_only',bytes:p.count*16,stride:16},
        {name:'GraphNext',binding:2,layout:'std430',access:'write_only',bytes:p.count*16,stride:16}
    ];
    const dispatches=Array.from({length:p.steps},(_,i)=>({kernel:name,groups,
        reads:[i%2?'B':'A','GraphFrame'],writes:[i%2?'A':'B'],...(i?{after:i-1,barrier:'storage'}:{})}));
    const shape=spatialReads?{grid}:{};
    const graph={...shape,format:'lumenfx.compute',version:1,name,count:p.count,steps:p.steps,bindings,
        workgroup:[64,1,1],opengl:'#version 430 core\n'+source,vulkan:'#version 450\n'+source};
    const plan={...shape,totals:{particles:0,emitters:0,lights:0,stateBytes,groups:groups*p.steps},bindings,dispatches,
        workgroup:64,channels:[...channels],instructions:ir.length,output:p.steps%2?'B':'A'};
    return {graph,plan,reference:{...shape,ir,roots,count:p.count,steps:p.steps}};
}

// CPU reference for external inspection of small state snapshots. This is never
// invoked by the game. Block the UI from simulating an unbounded preview.
export function stepKernel({ir,roots,count,steps,grid},state,{time=0,delta=1/60,seed=0}={}) {
    check(state instanceof Float32Array && state.length===count*4,'STATE','state','Expected count × 4 floats');
    check(Number.isInteger(count)&&count>0&&count<=65536&&Number.isInteger(steps)&&steps>=1&&steps<=8&&
        ir.length<=96&&roots.length===4,'KERNEL','reference','Invalid kernel extents');
    check([time,delta,seed].every(Number.isFinite),'STATE','frame','Non-finite clock or seed');
    const [w,h,d]=grid??[count,1,1];
    check([w,h,d].every(n=>Number.isInteger(n)&&n>0)&&w*h*d===count,'GRID','reference','Invalid grid extents');
    let src=state, dst=new Float32Array(state.length);
    for(let step=0;step<steps;step++) {
        for(let index=0;index<count;index++) {
            const x=index%w,y=Math.floor(index/w)%h,z=Math.floor(index/(w*h));
            const values=evaluate({ir,roots},({slot,offset,edge})=>{
                if(edge) {
                    const i=bound(x+offset[0],w,edge),j=bound(y+offset[1],h,edge),k=bound(z+offset[2],d,edge);
                    if(i<0||j<0||k<0)return 0;
                    return src[4*(i+w*(j+h*k))+axes.indexOf(slot)];
                }
                if(slot.length===1&&axes.includes(slot))
                    return src[Math.min(count-1,Math.max(0,index+offset))*4+axes.indexOf(slot)];
                return {index,count,time,delta,seed,cell_x:x,cell_y:y,cell_z:z,width:w,height:h,depth:d}[slot];
            });
            const base=index*4;
            if(values.every(x=>Number.isFinite(Math.fround(x)))) dst.set(values,base);
            else dst.set(src.subarray(base,base+4),base);
        }
        if(step+1===steps)return dst;
        const next=src===state?new Float32Array(state.length):src;
        src=dst;dst=next;
    }
}
