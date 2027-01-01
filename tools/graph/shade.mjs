import {check,finite,record,sample} from './values.mjs';
import {evaluateFormula} from './formula.mjs';
import {verticalWrap} from './material-nodes.mjs';

const saturate=x=>Math.min(Math.max(x,0),1);
const mod=(x,d)=>x-d*Math.floor(x/d);
const fract=x=>x-Math.floor(x);
const mix=(a,b,t)=>a+(b-a)*t;
const smooth=x=>x<=0?0:x>=1?1:x*x*(3-2*x);
const dot=(a,b)=>a[0]*b[0]+a[1]*b[1]+a[2]*b[2];
const unit=x=>dot(x,x)>1e-12?x.map(y=>y/Math.hypot(...x)):[0,0,1];
const decode=x=>x<=.04045?x/12.92:((x+.055)/1.055)**2.4;
const encode=x=>x<=.0031308?x*12.92:1.055*x**(1/2.4)-.055;
const rgba=(color,transfer)=>[transfer(color[0]),transfer(color[1]),transfer(color[2]),color[3]];
const white={width:1,height:1,pixels:[1,1,1,1]};
// Snapshot of the two shipped single-pixel defaults. Explicit overrides win.
const builtins={'lumenfx:textures/misc/white.png':white,
    'lumenfx:textures/misc/flat_normal.png':{width:1,height:1,pixels:[128/255,128/255,1,1]}};
const cross=(a,b)=>a.map((x,i)=>a[(i+1)%3]*b[(i+2)%3]-a[(i+2)%3]*b[(i+1)%3]);
const vectors={cameraRight:[1,0,0],cameraUp:[0,1,0],uv:[.5,.5],uv1:[0,0],position:[0,0,0],color:[1,1,1,1],particle:[0,0,0,0],custom:[0,0,0,0]};
const isVector=(x,n)=>Array.isArray(x)&&x.length===n&&x.every(finite);

// Only local preview images can take the byte path. JSON and the float SDK
// keep full finite-value validation. No caller can replace the checked storage.
const bitmaps=new WeakMap();
const normalized=Float32Array.from({length:256},(_,i)=>i/255);
const linearScene=Float32Array.from({length:256},(_,i)=>decode(i/255));
export const previewPixelLimit=16*1024*1024;
export function previewBytes(width,height,bytes) {
    check([width,height].every(n=>Number.isInteger(n)&&n>0&&n<=4096)&&width*height<=4194304&&
        (bytes instanceof Uint8Array||bytes instanceof Uint8ClampedArray)&&bytes.length===width*height*4,
        'SHADE','bitmap','Expected bounded RGBA8 image');
    const image=Object.freeze({width,height});
    bitmaps.set(image,{width,height,pixels:new Uint8Array(bytes),lookup:normalized});
    return image;
}

function sampler({width,height,pixels,lookup},uv,wrap,linear,srgb,wrapY=wrap) {
    const address=(x,mode)=>mode==='repeat'?fract(x):mode==='mirror'?1-Math.abs(mod(x,2)-1):saturate(x);
    const x=address(uv[0],wrap)*width-(linear?.5:0),y=address(uv[1],wrapY)*height-(linear?.5:0);
    const index=(x,n,mode)=>mode==='repeat'?mod(x,n):Math.min(n-1,Math.max(0,x));
    const tap=(dx,dy)=>{
        const i=(index(Math.floor(x)+dx,width,wrap)+width*index(Math.floor(y)+dy,height,wrapY))*4;
        const c=lookup?[lookup[pixels[i]],lookup[pixels[i+1]],lookup[pixels[i+2]],normalized[pixels[i+3]]]:
            [pixels[i],pixels[i+1],pixels[i+2],pixels[i+3]];
        return srgb?rgba(c,decode):c;
    };
    const a=tap(0,0);
    if(!linear)return a;
    const b=tap(1,0),c=tap(0,1),d=tap(1,1);
    return a.map((v,i)=>mix(mix(v,b[i],fract(x)),mix(c[i],d[i],fract(x)),fract(y)));
}
function pattern({uv,repeat,phase,width,softness,kind}) {
    const [x,y]=uv.map((v,i)=>v*repeat[i]+phase);
    if(kind==='wave')return .5+.5*Math.sin(x*2*Math.PI);
    if(kind==='checker')return mod(Math.floor(x)+Math.floor(y),2);
    if(kind==='noise') {
        const hash=(a,b)=>{
            const h=mod(mod(Math.floor(x)+a,251)*43+mod(Math.floor(y)+b,251)*179,251);
            return mod(h*(h+17),251)/250;
        };
        const u=smooth(fract(x)),v=smooth(fract(y));
        return mix(mix(hash(0,0),hash(1,0),u),mix(hash(0,1),hash(1,1),u),v);
    }
    const a=Math.abs(fract(x)-.5),b=Math.abs(fract(y)-.5);
    const d=kind==='dot'?Math.hypot(a,b):kind==='grid'?.5-Math.max(a,b):kind==='ring'?Math.abs(Math.hypot(a,b)-.35):a;
    return 1-smooth((d-saturate(width)*.5)/Math.max(softness,1e-5));
}
function directLight(p) {
    const v=unit(p.view),n=unit(p.normal),l=unit(p.light),h=unit(v.map((x,i)=>x+l[i]));
    const nl=saturate(dot(n,l)),nv=saturate(dot(n,v)),nh=saturate(dot(n,h)),vh=saturate(dot(v,h));
    const metallic=saturate(p.metallic),a2=Math.max(.1,saturate(p.roughness))**4;
    const d=(1-nh*nh)+nh*nh*a2,dist=a2/(Math.PI*d*d);
    const smith=x=>Math.sqrt(x*x*(1-a2)+a2);
    const vis=.5/Math.max(1e-5,nl*smith(nv)+nv*smith(nl));
    return p.albedo.map((x,i)=>{
        if(i===3)return x;
        const base=Math.max(0,x),diff=base*(1-metallic);
        const f0=mix(.04,Math.min(1,base),metallic),f=f0+(1-f0)*(1-vh)**5;
        const direct=(diff*(1-f)/Math.PI+dist*vis*f)*Math.max(0,p.radiance[i])*nl;
        return (nv>0?direct:0)+diff*Math.max(0,p.ambient[i]);
    });
}
function operation(op,p,frame) {
    const {a,b,mode,uv,color,weight}=p;
    switch(op) {
        case 'channel': {
            const [slot,axis]=p.slot.split('_');
            return axis?frame[slot==='world'?'position':slot==='texture'?'texel':slot][(slot==='texture'?'rgba':'xyzw').indexOf(axis)]:
                slot==='time'?frame.time:slot==='u'?frame.uv[0]:slot==='v'?frame.uv[1]:frame.color[['red','green','blue','alpha'].indexOf(slot)];
        }
        case 'uv':return p.set==='uv1'?frame.uv1:frame.uv;
        case 'world_position':return frame.position;
        case 'vertex_data':return frame[p.slot];
        case 'float2':return [p.x,p.y];
        case 'float3':return [p.x,p.y,p.z];
        case 'color_rgba':return [...p.rgb,p.alpha];
        case 'color_rgb':return color.slice(0,3);
        case 'split_color':return color['rgba'.indexOf(p.axis)];
        case 'split_vector':return p.vector['xyz'.indexOf(p.axis)];
        case 'split_uv':return uv['xy'.indexOf(p.axis)];
        case 'uv_transform': {
            const [x,y]=uv.map((v,i)=>(v-p.pivot[i])*p.tile[i]);
            const angle=p.degrees*Math.PI/180,c=Math.cos(angle),s=Math.sin(angle);
            return [x*c-y*s,x*s+y*c].map((v,i)=>v+p.pivot[i]+p.offset[i]+p.velocity[i]*frame.time);
        }
        case 'uv_polar': {
            const x=uv[0]-p.center[0],y=uv[1]-p.center[1];
            return [(x===0?Math.sign(y)*.25:Math.atan2(y,x)/(2*Math.PI))*p.turns,Math.hypot(x,y)*p.radius];
        }
        case 'uv_warp':return uv.map((x,i)=>x+p.direction[i]*p.strength);
        case 'uv_project':return [...p.plane].map(k=>p.position['xyz'.indexOf(k)]);
        case 'tex2d':return sampler(frame.textures[p.sampler??'Sampler0'],uv,p.wrap,p.filter==='linear',p.decode==='srgb',verticalWrap(p));
        case 'view_direction': {
            const view=unit(frame.position.map(x=>-x)),r=frame.cameraRight,u=frame.cameraUp;
            return p.space==='world'?view:unit([dot(view,r),dot(view,u),dot(view,cross(r,u))]);
        }
        case 'refraction_offset': {
            const v=unit(p.view),n=unit(p.normal),d=dot(n,v),eta=1/Math.max(1,Math.min(3,p.ior));
            const angle=eta*Math.abs(d)-Math.sqrt(Math.max(0,1-eta*eta*(1-d*d)));
            return [0,1].map(i=>((1-eta)*v[i]+angle*(d<0?-n[i]:n[i]))*saturate(p.depth));
        }
        case 'scene_color': {
            const [u,v]=frame.screen??frame.uv;
            const xy=[u+p.offset[0],v+(frame.flipY?-1:1)*p.offset[1]];
            return rgba(sampler(frame.scene,xy,'clamp',true,false),x=>Math.max(0,x)**4*10*frame.exposure);
        }
        case 'surface_light':return directLight(p);
        case 'transfer':return rgba(color,p.convert==='srgb_to_linear'?decode:encode);
        case 'curve_at':return sample(p.keys,p.t);
        case 'gradient_at':return [0,1,2,3].map(i=>sample(p.stops,p.t,key=>key.color[i]));
        case 'luminance':return dot(color,[.2126,.7152,.0722]);
        case 'vector_metric':return mode==='dot'?dot(a,b):Math.hypot(...(mode==='length'?a:a.map((x,i)=>x-b[i])));
        case 'vector_op': {
            if(mode==='normalize')return unit(a);
            if(mode==='reflect') {
                const n=unit(b);
                return a.map((x,i)=>x-2*dot(a,n)*n[i]);
            }
            if(mode==='cross')return cross(a,b);
            return a.map((x,i)=>mode==='add'?x+b[i]:mode==='subtract'?x-b[i]:mode==='multiply'?x*b[i]:
                mode==='scale'?x*p.factor:mix(x,b[i],saturate(p.factor)));
        }
        case 'unpack_normal': {
            const x=color[0]*2-1,y=(color[1]*2-1)*(p.flip_y?-1:1);
            return unit([x*p.strength,y*p.strength,p.encoding==='rg'?Math.sqrt(Math.max(0,1-x*x-y*y)):color[2]*2-1]);
        }
        case 'blend_normal': {
            const [x,y,z]=unit(p.base),d=unit(p.detail),t=saturate(weight);
            return unit([x+d[0]*t,y+d[1]*t,z*mix(1,d[2],t)]);
        }
        case 'facing': {
            const d=Math.min(1,Math.max(-1,dot(unit(p.normal),unit(p.direction))));
            return (mode==='rim'?1-Math.abs(d):mode==='diffuse'?Math.max(0,d):.5+.5*d)**Math.max(.001,Math.min(128,p.power));
        }
        case 'pattern':return pattern(p);
        case 'color_mix': {
            const {top,bottom}=p,t=saturate(weight);
            if(mode==='over') {
                const f=saturate(top[3])*t,b=saturate(bottom[3])*(1-f),alpha=f+b;
                return [...top.slice(0,3).map((x,i)=>(x*f+bottom[i]*b)/Math.max(alpha,1e-8)),alpha];
            }
            return bottom.map((v,i)=>mix(v,mode==='mix'?top[i]:mode==='add'?v+top[i]:mode==='multiply'?v*top[i]:
                mode==='screen'?1-(1-v)*(1-top[i]):mode==='minimum'?Math.min(v,top[i]):Math.max(v,top[i]),t));
        }
        case 'tint':return color.map((v,i)=>v*p.tint[i]*(i===3?saturate(p.opacity):Math.max(0,p.gain)));
        default:return evaluateFormula(op,Object.values(p));
    }
}

// Pre-bind invariant frame inputs once per swatch, including texture validation.
// Programs are trusted compiler results. Images contain normalized raw RGBA,
// row zero is v=0, not an implicit color-managed HTML canvas texture.
export function createShader(result,options={}) {
    check(record(options)&&Object.keys(options).every(k=>['material','time','texture','textures','screen','scene','exposure','flipY',...Object.keys(vectors)].includes(k)),
        'SHADE','options','Expected material, time, texture slots, scene, camera or vertex inputs');
    const table=result.materialPrograms??{},names=Object.keys(table);
    const material=options.material??(names.length===1?names[0]:null);
    check(typeof material==='string'&&Object.hasOwn(table,material),'SHADE','material','Choose material: '+names.join(', '));
    const {ir,roots,info}=table[material],frame={time:options.time??0,textures:{}};
    check(finite(frame.time),'SHADE','time','Expected finite time');
    for(const [k,d] of Object.entries(vectors)) {
        const x=options[k]??d;
        check(isVector(x,d.length),'SHADE',k,'Expected '+d.length+' finite components');
        frame[k]=x.map(Math.fround);
    }
    const slots=info.samplers??{Sampler0:info.texture},textures=options.textures??{};
    check(record(textures)&&Object.keys(textures).every(k=>Object.hasOwn(slots,k)),
        'SHADE','textures','Expected active slots: '+Object.keys(slots).join(', '));
    check(options.texture===undefined||textures.Sampler0===undefined,'SHADE','texture','Specify Sampler0 only once');
    let total=0;
    function image(source,path) {
        const bitmap=bitmaps.get(source);
        const {width,height,pixels}=bitmap??source??{};
        if(!bitmap)check([width,height].every(n=>Number.isInteger(n)&&n>0&&n<=4096)&&width*height<=4194304
            &&(Array.isArray(pixels)||pixels instanceof Float32Array)&&pixels.length===width*height*4&&pixels.every(finite),
            'SHADE',path,'Expected width × height × 4 raw RGBA samples, at most 4 Mi pixels, axes ≤ 4096');
        total+=width*height;
        check(total<=previewPixelLimit,'SHADE',path,'All input textures together may contain at most 16 Mi pixels');
        return bitmap??{width,height,pixels,encoding:source.encoding};
    }
    let fallback=false;
    for(const [slot,id] of Object.entries(slots)) {
        const source=textures[slot]??(slot==='Sampler0'?options.texture:undefined)??builtins[id];
        if(!source) {
            check(slot==='Sampler0'&&Object.keys(slots).length===1&&!info.sceneColor,
                'SHADE','textures.'+slot,'Load '+id+' for '+slot);
            fallback=info.texel||ir.some(x=>x.op==='tex2d');
        }
        frame.textures[slot]=image(source??white,slot==='Sampler0'?'texture':'textures.'+slot);
    }
    frame.texture=frame.textures.Sampler0;
    if(info.camera)check(Math.abs(dot(frame.cameraRight,frame.cameraUp))<1e-4&&
        [frame.cameraRight,frame.cameraUp].every(x=>Math.abs(dot(x,x)-1)<1e-4),
        'SHADE','cameraRight','Expected orthonormal cameraRight and cameraUp');
    if(info.sceneColor) {
        check(options.scene,'SHADE','scene','Scene color requires a background image for preview');
        const scene=image(options.scene,'scene');
        frame.exposure=options.exposure??1;
        frame.flipY=options.flipY??false;
        frame.screen=options.screen;
        check(finite(frame.exposure)&&frame.exposure>=1e-6,'SHADE','exposure','Expected positive scene decode scale');
        check(typeof frame.flipY==='boolean','SHADE','flipY','Expected boolean');
        check(frame.screen===undefined||isVector(frame.screen,2),'SHADE','screen','Expected viewport [u, v]');
        check([undefined,'linear','capture'].includes(scene.encoding),'SHADE','scene.encoding','Expected linear or capture');
        // The runtime linearly filters the encoded capture, then decodes. For
        // linear input convert once here rather than per fragment.
        // Each channel of an 8-bit preview has only 256 possible values.
        frame.scene=scene.lookup?{...scene,lookup:linearScene.map(x=>(x/(10*frame.exposure))**.25)}:
            scene.encoding==='capture'?scene:{...scene,pixels:Float32Array.from(scene.pixels,
            (x,i)=>i%4===3?x:(Math.max(0,x)/(10*frame.exposure))**.25)};
    }
    const locals=[];
    const resolve=x=>record(x)?locals[x.index]:x;
    const steps=ir.map(({op,args,path},i)=>{
        const p={...args},live=Object.keys(args).filter(k=>record(args[k]));
        return ()=>{
            for(const k of live)p[k]=resolve(args[k]);
            const x=operation(op,p,frame);
            const value=Array.isArray(x)?x.map(Math.fround):Math.fround(x);
            check(Array.isArray(value)?value.every(Number.isFinite):Number.isFinite(value),'SHADE',path,'Non-finite '+op+' result');
            locals[i]=value;
        };
    });
    function at(uv=options.uv??vectors.uv,trace=false) {
        check(isVector(uv,2),'SHADE','uv','Expected [u, v]');
        frame.uv=uv.map(Math.fround);
        if(info.texel)frame.texel=sampler(frame.texture,frame.uv,'clamp',true,false);
        for(const step of steps)step();
        const base=resolve(roots.base).map((x,i)=>x*(info.baseMode==='replace'?1:frame.color[i])*
            (info.baseMode==='multiply'?frame.texel[i]:1));
        let mask=1;
        if(info.mask!=='texture') {
            const r=Math.hypot(...frame.uv.map(v=>v*2-1)),ring=info.mask==='ring',end=ring?info.softness:1;
            mask=1-smooth(((ring?Math.abs(r-info.ring):r)-end+info.softness)/info.softness);
        }
        if(info.pulse)mask*=.75+.25*Math.sin(6.2831853*(info.pulse*frame.time+frame.particle[1]));
        let alpha=base[3]*mask*saturate(resolve(roots.alpha));
        if(info.typed)alpha=saturate(alpha);
        const gain=Math.max(0,resolve(roots.emission))*info.gain*(info.blend==='premultiplied'?alpha:1);
        const color=[...['red','green','blue'].map((k,i)=>base[i]*Math.max(0,resolve(roots[k]))*gain),alpha].map(Math.fround);
        check(color.every(Number.isFinite),'SHADE',material,'Non-finite output');
        if(!trace)return color;
        return {material,uv:frame.uv,color,fallback,steps:ir.map(({op,node,line,lastLine},i)=>({node,op,value:locals[i],
            ...(info.typed?{line,lastLine}:{})}))};
    }
    return {at,material,fallback,info};
}
export const shade=(result,options)=>createShader(result,options).at(undefined,true);
export function swatch(result,options={},width=64,height=64) {
    check([width,height].every(x=>Number.isInteger(x)&&x>=1&&x<=512),'SHADE','size','Expected dimensions 1–512');
    const shader=createShader(result,options),pixels=new Float32Array(width*height*4);
    for(let y=0;y<height;y++)for(let x=0;x<width;x++)
        pixels.set(shader.at([(x+.5)/width,(y+.5)/height]),(y*width+x)*4);
    return {width,height,pixels,material:shader.material,fallback:shader.fallback};
}
