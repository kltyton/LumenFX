import {createShader,previewBytes,previewPixelLimit} from './shade.mjs';
import {bitmapBytes} from './bitmap.mjs';

const $=id=>document.getElementById(id);
const panel=$('material-tools'),canvas=$('mat-canvas'),ctx=canvas.getContext('2d');
const selector=$('mat-name'),mode=$('mat-mode'),time=$('mat-time');
const slot=$('mat-slot'),images=new Map();
let result,select,shader,request=0,revision=0,key;
const program=()=>result?.materialPrograms?.[selector.value]?.info;
function binding() {
    const info=program();
    if(!info)return;
    const name=slot.value;
    const resource=name==='Scene'?'场景色 · 预览用 sRGB 图片':info.samplers[name];
    $('mat-binding').textContent=resource+' · '+(images.get(name)?.name??(name==='Scene'?'请选择图片或示意背景':'资源默认值'))+
        (images.get(name)?.approximate?' · 当前设备只能近似读取透明像素的 RGB':'')+
        (shader?.fallback?' · 尚未载入自定义贴图，按白图预览':'')+(info.texel&&!info.typed?' · 旧版纹理采样按线性夹取近似':'');
}
let pixel=[canvas.width>>1,canvas.height>>1];
const number=v=>Math.abs(v)>999?v.toExponential(3):v.toFixed(4);
const display=v=>Array.isArray(v)?v.map(number).join('  '):number(v);
const srgb=x=>x<=.0031308?x*12.92:1.055*x**(1/2.4)-.055;

function sample() {
    if(!shader)return;
    const [x,y]=pixel,uv=[(x+.5)/canvas.width,(y+.5)/canvas.height];
    $('mat-cursor').style.left=(uv[0]*100)+'%';
    $('mat-cursor').style.top=(uv[1]*100)+'%';
    const info=shader.at(uv,true);
    $('mat-color').textContent='UV   '+display(uv)+'\nRGBA '+display(info.color);
    const trace=$('mat-trace');
    trace.replaceChildren();
    for(const {node,op,value,line,lastLine} of info.steps) {
        const target=node;
        const row=document.createElement(target?'button':'small');
        row.textContent=(line?'L'+line+(lastLine>line?'–'+lastLine:'')+'  ':'')+(node??op)+' · '+display(value);
        if(target)row.onclick=()=>select(target,info.material,line);
        trace.append(row);
    }
}
function fail(e) {
    shader=null;
    $('mat-error').textContent=[e.path,e.message].filter(Boolean).join(' · ');
    $('mat-color').textContent='';
    $('mat-trace').replaceChildren();
    ctx.clearRect(0,0,canvas.width,canvas.height);
}
function draw() {
    const token=++revision;
    shader=null;
    if(!panel.open||panel.hidden)return;
    $('mat-error').textContent='';
    binding();
    const {width,height}=canvas;
    const pixels=ctx.createImageData(width,height);
    let y=0;
    function chunk() {
        if(revision!==token)return;
        try {
            const deadline=performance.now()+7;
            do {
                for(let x=0;x<width;x++) {
                    const rgba=shader.at([(x+.5)/width,(y+.5)/height]),a=rgba[3];
                    const back=((x>>3)+(y>>3))%2?.14:.065;
                    for(let i=0;i<3;i++) {
                        const comp=rgba[i]*(shader.info.blend==='premultiplied'?1:a)+back*(1-a);
                        const channel=mode.value==='alpha'?a:mode.value==='raw'?rgba[i]:srgb(mode.value==='rgb'?rgba[i]:comp);
                        pixels.data[4*(x+width*y)+i]=channel*255;
                    }
                    pixels.data[4*(x+width*y)+3]=255;
                }
                y++;
            } while(y<height&&performance.now()<deadline);
            if(y<height)requestAnimationFrame(chunk);
            else ctx.putImageData(pixels,0,0);
        } catch(e){fail(e);}
    }
    try {
        const options=JSON.parse($('mat-inputs').value);
        if(!options||Array.isArray(options)||typeof options!=='object'||Object.keys(options).some(k=>!['color','particle','custom','position','uv1','cameraRight','cameraUp','screen','exposure','flipY'].includes(k)))
            throw new Error('可填 color、particle、custom、position、uv1、cameraRight、cameraUp、screen、exposure 和 flipY');
        const textures=Object.fromEntries([...images].filter(([name])=>name!=='Scene').map(([name,image])=>[name,image.data]));
        const scene=images.get('Scene')?.data;
        if(program().sceneColor&&!scene)throw new Error('为场景色载入背景图片，或选择「使用示意背景」。');
        shader=createShader(result,{...options,material:selector.value,time:Number(time.value),textures,scene});
        $('mat-seconds').textContent=Number(time.value).toFixed(2)+' s';
        binding();
        sample();
        requestAnimationFrame(chunk);
    }catch(e){fail(e);}
}
function resetTexture() {
    request++;
    images.clear();
    $('mat-image').value='';
    const info=program(),names=Object.keys(info?.samplers??{});
    if(info?.sceneColor)names.unshift('Scene');
    slot.replaceChildren(...names.map(name=>new Option(name==='Scene'?'场景色':name,name)));
    $('mat-demo').hidden=!info?.sceneColor;
}
slot.onchange=()=>{request++;binding();};
$('mat-file').onclick=()=>{$('mat-image').value='';$('mat-image').click();};
$('mat-clear').onclick=()=>{request++;images.delete(slot.value);draw();};
$('mat-demo').onclick=()=>{
    request++;
    const width=64,height=64,pixels=new Float32Array(width*height*4);
    for(let y=0;y<height;y++)for(let x=0;x<width;x++) {
        const sky=y<32,light=(x+2*y)%18<3;
        pixels.set(light?[.92,.76,.38,1]:sky?[.1,.35,.61,1]:[.024,.082,.14,1],(y*width+x)*4);
    }
    images.set('Scene',{data:{width,height,pixels},name:'示意背景 · 仅供预览'});
    slot.value='Scene';
    draw();
};
$('mat-image').onchange=async e=>{
    const file=e.target.files[0];
    if(!file)return;
    const token=++request,name=slot.value;
    let image;
    try {
        if(file.size>16*1024*1024||!['image/png','image/jpeg','image/webp'].includes(file.type))
            throw new Error('请选择不超过 16 MiB 的本地 PNG、JPEG 或 WebP');
        image=await createImageBitmap(file,{colorSpaceConversion:'none',premultiplyAlpha:'none'});
        if(token!==request)return;
        const {width,height}=image;
        if(width>4096||height>4096||width*height>4194304)throw new Error('贴图单边上限 4096，最多 4194304 像素');
        let total=width*height;
        for(const [key,{data}] of images)if(key!==name)total+=data.width*data.height;
        if(total>previewPixelLimit)throw new Error('场景色和贴图合计不能超过 16 Mi 像素');
        const raw=bitmapBytes(image);
        images.set(name,{data:previewBytes(width,height,raw.data),name:file.name,approximate:raw.approximate});
        draw();
    }catch(error){if(token===request)$('mat-error').textContent=error.message;}
    finally{image?.close();}
};
canvas.onclick=e=>{
    const rect=canvas.getBoundingClientRect();
    pixel=[(e.clientX-rect.left)/rect.width,(e.clientY-rect.top)/rect.height].map((x,i)=>
        Math.min((i?canvas.height:canvas.width)-1,Math.max(0,Math.floor(x*(i?canvas.height:canvas.width)))));
    try{sample();}catch(error){revision++;fail(error);}
};
$('mat-sync').onclick=()=>{time.value=$('clock').value;draw();};
panel.ontoggle=mode.onchange=time.oninput=$('mat-inputs').onchange=draw;
selector.onchange=()=>showMaterial(result,select);
export function showMaterial(next,locate) {
    result=next;select=locate;
    const names=Object.keys(result?.materialPrograms??{}),prev=selector.value;
    panel.hidden=!names.length;
    selector.replaceChildren(...names.map(id=>new Option(id,id)));
    if(names.includes(prev))selector.value=prev;
    const nextKey=JSON.stringify([result?.report.id,selector.value,program()?.samplers,program()?.sceneColor]);
    if(nextKey!==key) {
        key=nextKey;resetTexture();
        $('mat-inputs').value='{}';
    }
    draw();
}
