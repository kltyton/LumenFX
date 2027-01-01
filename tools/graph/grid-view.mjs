// Orthogonal sections of a row-major compute buffer. The same cursor selects
// the same voxel when the user changes the plane, source, frame or channel.
const axes='xyz';
const channels='xyzw';
const strides=([w,h])=>[1,w,w*h];
export function cellIndex(grid,point) {
    const [x,y,z]=point;
    return x+grid[0]*(y+grid[1]*z);
}
export function pointAt([w,h],id) {
    return [id%w,Math.floor(id/w)%h,Math.floor(id/(w*h))];
}
export function section(grid,point,plane) {
    const u=axes.indexOf(plane[0]),v=axes.indexOf(plane[1]),normal=3-u-v;
    const w=grid[u],h=grid[v],dx=328/w,dy=328/h;
    const step=strides(grid);
    return {u,v,normal,w,h,dx,dy,bottom:372,left:16,
        base:point[normal]*step[normal],du:step[u],dv:step[v]};
}
export function pickCell(view,point,[x,y]) {
    const {u,v,w,h,dx,dy,left,bottom}=view;
    const a=Math.floor((x-left)/dx),b=h-1-Math.floor((y-bottom+328)/dy);
    if(a<0||b<0||a>=w||b>=h)return null;
    const hit=point.slice();
    hit[u]=a;hit[v]=b;
    return hit;
}

function color(t) {
    const c=t<0?[255,148,73]:[62,226,222],f=Math.sqrt(Math.abs(t));
    return 'rgb('+[20,32,48].map((x,i)=>Math.round(x+f*(c[i]-x))).join(',')+')';
}
const ramp=Array.from({length:513},(_,i)=>color((i-256)/256));
const fmt=n=>n===0?'0':Math.abs(n)<.0001||Math.abs(n)>9999?n.toExponential(4):n.toFixed(6);
export function drawSection(ctx,state,grid,point,plane,channel) {
    const {u,v,normal,w,h,dx,dy,left,bottom,base,du,dv}=section(grid,point,plane);
    const index=cellIndex(grid,point);
    let peak=0;
    for(let j=0;j<h;j++)for(let i=0;i<w;i++)
        peak=Math.max(peak,Math.abs(state[4*(base+i*du+j*dv)+channel]));
    ctx.save();
    // Large cached slices can have more columns or rows than display pixels.
    // Preserve isolated impulses by showing the strongest signed value per bin.
    const cols=Math.min(w,328),rows=Math.min(h,328);
    const gap=dx>=8&&dy>=8?1:0;
    for(let j=0;j<rows;j++)for(let i=0;i<cols;i++) {
        let value=0;
        const endU=Math.ceil((i+1)*w/cols),endV=Math.ceil((j+1)*h/rows);
        for(let b=Math.ceil(j*h/rows);b<endV;b++)for(let a=Math.ceil(i*w/cols);a<endU;a++) {
            const raw=state[4*(base+a*du+b*dv)+channel];
            if(Math.abs(raw)>Math.abs(value))value=raw;
        }
        ctx.fillStyle=ramp[256+Math.round(256*value/(peak||1))];
        const x=Math.round(i*328/cols),y=Math.round(j*328/rows);
        const right=Math.round((i+1)*328/cols),top=Math.round((j+1)*328/rows);
        ctx.fillRect(left+x,bottom-top,right-x-gap,top-y-gap);
    }
    const cx=left+(point[u]+.5)*dx,cy=bottom-(point[v]+.5)*dy;
    ctx.strokeStyle='#fff';ctx.lineWidth=2;
    const spanX=Math.max(5,dx-1),spanY=Math.max(5,dy-1);
    ctx.strokeRect(cx-spanX*.5,cy-spanY*.5,spanX,spanY);
    ctx.font='bold 20px monospace';
    ctx.fillStyle='#e1eff5';
    ctx.fillText(plane.toUpperCase()+'   '+w+' × '+h+'   '+axes[normal]+' = '+point[normal],370,67);
    ctx.font='17px monospace';
    ctx.fillStyle='#9ab4c6';
    ctx.fillText('#'+index+'   ('+point.join(', ')+')',370,104);
    for(let i=0;i<4;i++){
        ctx.fillStyle=i===channel?'#fff':'#91aabd';
        ctx.fillText(channels[i]+'   '+fmt(state[4*index+i]),370,148+30*i);
    }
    for(let i=0;i<232;i++) {
        ctx.fillStyle=peak?ramp[Math.round(i/231*512)]:ramp[256];
        ctx.fillRect(370+i,276,1,9);
    }
    ctx.fillStyle='#a9bbcd';
    ctx.fillText('切片峰值  ±'+fmt(peak),370,314);
    ctx.fillText(cols<w||rows<h?'缩略图按绝对峰值显示':'点击单元格查看原值',370,360);
    ctx.restore();
    return index;
}
