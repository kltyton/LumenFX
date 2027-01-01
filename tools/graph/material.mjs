import {check,record} from './values.mjs';
import {formulaFunctions,emitFormula} from './formula.mjs';
import {beginFragment,endFragment} from './material-interface.mjs';
import {materialNodes,materialLimits,materialSlots,verticalWrap} from './material-nodes.mjs';

const scalar=x=>x.toExponential(8);
const coord={color:'vColor',particle:'effectParticle',custom:'effectCustom',world:'vWorldPos',texture:'texel'};
const channel={time:'uTime',u:'vUv.x',v:'vUv.y',red:'vColor.r',green:'vColor.g',blue:'vColor.b',alpha:'vColor.a'};
const variable=i=>'lfxM'+i;
const glsl=x=>record(x)?variable(x.index):Array.isArray(x)?'vec'+x.length+'('+x.map(scalar).join(', ')+')':
    typeof x==='number'?scalar(x):x;
const decoded=x=>'mix(pow((max('+x+', vec3(0.0)) + 0.055) / 1.055, vec3(2.4)), '+x+' / 12.92, lessThanEqual('+x+', vec3(0.04045)))';
const encoded=x=>'mix(1.055 * pow(max('+x+', vec3(0.0)), vec3(1.0 / 2.4)) - 0.055, '+x+' * 12.92, lessThanEqual('+x+', vec3(0.0031308)))';

// Explicit LOD 0 and addressing keep
// independently transformed lookups deterministic even across sampler states.
export function sampleTexture(p,v,lines) {
    const linear=p.filter==='linear';
    const slot=!p.sampler||p.sampler==='Sampler0'?'uTex':p.sampler;
    const yMode=verticalWrap(p);
    const wrap=(coord,mode)=>mode==='repeat'?'fract('+coord+')':mode==='mirror'?
        '1.0 - abs(mod('+coord+', 2.0) - 1.0)':'clamp('+coord+', 0.0, 1.0)';
    const uv=p.wrap===yMode?wrap(p.uv,p.wrap):
        'vec2('+wrap('('+p.uv+').x',p.wrap)+', '+wrap('('+p.uv+').y',yMode)+')';
    lines.push('vec2 '+v+'Size = vec2(textureSize('+slot+', 0));',
        'vec2 '+v+'Pos = ('+uv+') * '+v+'Size'+(linear?' - 0.5':'')+';');
    const tap=(x,y)=>{
        const name=v+'T'+x+y;
        const pos='floor('+v+'Pos) + vec2('+x+'.0, '+y+'.0)';
        const fetch=(axis,mode)=>{
            const i='('+pos+').'+axis,size=v+'Size.'+axis;
            return mode==='repeat'?'mod('+i+', '+size+')':'clamp('+i+', 0.0, '+size+' - 1.0)';
        };
        const address=p.wrap!==yMode?'vec2('+fetch('x',p.wrap)+', '+fetch('y',yMode)+')':
            p.wrap==='repeat'?'mod('+pos+', '+v+'Size)':'clamp('+pos+', vec2(0.0), '+v+'Size - 1.0)';
        lines.push('vec4 '+name+' = texelFetch('+slot+', ivec2('+address+'), 0);');
        if(p.decode==='srgb')lines.push(name+'.rgb = '+decoded(name+'.rgb')+';');
        return name;
    };
    if(!linear)return tap(0,0);
    return 'mix(mix('+tap(0,0)+', '+tap(1,0)+', fract('+v+'Pos.x)), mix('+tap(0,1)+', '+tap(1,1)+
        ', fract('+v+'Pos.x)), fract('+v+'Pos.y))';
}

// Reuse the editor's scalar keys and RGBA stops. In a cubic segment tangents
// are derivatives with respect to time, so both must be scaled by its duration.
function emitRamp({t,keys,stops},v,lines) {
    const points=keys??stops;
    const value=x=>glsl(keys?x.value:x.color);
    const out=v+'Ramp';
    lines.push((keys?'float ':'vec4 ')+out+' = '+value(points[0])+';');
    for(let i=1;i<points.length;i++) {
        const a=points[i-1],b=points[i],start=scalar(a.time),duration=scalar(b.time-a.time);
        const u=v+'U'+i;
        lines.push('float '+u+' = clamp(('+t+' - '+start+') / '+duration+', 0.0, 1.0);');
        let expr='mix('+value(a)+', '+value(b)+', '+u+')';
        if(keys&&a.interpolation==='constant')expr='('+t+' < '+scalar(b.time)+' ? '+value(a)+' : '+value(b)+')';
        if(keys&&a.interpolation==='cubic') {
            const end=v+'Inv'+i;
            lines.push('float '+end+' = 1.0 - '+u+';');
            expr='mix('+value(a)+', '+value(b)+', smoothstep(0.0, 1.0, '+u+')) + '+u+' * '+end+
                ' * '+duration+' * ('+end+' * '+scalar(a.leave??0)+' - '+u+' * '+scalar(b.arrive??0)+')';
        }
        lines.push(out+' = '+t+' >= '+start+' ? '+expr+' : '+out+';');
    }
    return out;
}

export function generate(op,p,v,lines) {
    const temp=(name,type,expr)=>{lines.push(type+' '+v+name+' = '+expr+';');return v+name;};
    const unit=(x,name='N')=>{
        const n=temp(name,'vec3',x);
        return '(dot('+n+', '+n+') > 1e-12 ? normalize('+n+') : vec3(0.0, 0.0, 1.0))';
    };
    const sat=x=>'clamp('+x+', 0.0, 1.0)';
    const {a,b,mode,uv,color,weight}=p;
    switch(op) {
        case 'channel': {
            const [slot,axis]=p.slot.split('_');
            return axis?coord[slot]+'.'+axis:channel[slot];
        }
        case 'uv':return p.set==='uv1'?'effectUV1':'vUv';
        case 'vertex_data':return coord[p.slot];
        case 'world_position':return 'vWorldPos';
        case 'float2':return 'vec2('+p.x+', '+p.y+')';
        case 'float3':return 'vec3('+p.x+', '+p.y+', '+p.z+')';
        case 'color_rgba':return 'vec4('+p.rgb+', '+p.alpha+')';
        case 'color_rgb':return color+'.rgb';
        case 'split_color':return color+'.'+p.axis;
        case 'split_vector':return p.vector+'.'+p.axis;
        case 'split_uv':return uv+'.'+p.axis;
        case 'uv_transform': {
            const rad=temp('Rad','float','radians('+p.degrees+')');
            return 'mat2(cos('+rad+'), sin('+rad+'), -sin('+rad+'), cos('+rad+')) * (('+uv+' - '+p.pivot+') * '+p.tile+
                ') + '+p.pivot+' + '+p.offset+' + '+p.velocity+' * uTime';
        }
        case 'uv_polar': {
            const d=temp('D','vec2',uv+' - '+p.center);
            return 'vec2(('+d+'.x == 0.0 ? sign('+d+'.y) * 0.25 : atan('+d+'.y, '+d+'.x) / 6.28318530718) * '+p.turns+', length('+d+') * '+p.radius+')';
        }
        case 'uv_warp':return uv+' + '+p.direction+'.xy * '+p.strength;
        case 'uv_project':return p.position+'.'+p.plane;
        case 'tex2d':return sampleTexture(p,v,lines);
        case 'view_direction': {
            const view=temp('Eye','vec3',unit('-vWorldPos','Pos'));
            if(p.space==='world')return view;
            return unit('vec3(dot('+view+', CameraRight.xyz), dot('+view+', CameraUp.xyz), dot('+view+', cross(CameraRight.xyz, CameraUp.xyz)))');
        }
        case 'refraction_offset': {
            const eye=temp('Eye','vec3',unit(p.view,'V')),n=temp('Surface','vec3',unit(p.normal));
            const ray=temp('Ray','vec3','refract(-'+eye+', dot('+eye+', '+n+') < 0.0 ? -'+n+' : '+n+', 1.0 / clamp('+p.ior+', 1.0, 3.0))');
            return '('+ray+'.xy + '+eye+'.xy) * clamp('+p.depth+', 0.0, 1.0)';
        }
        case 'scene_color': {
            // gl_FragCoord and the captured image share row order. The
            // displacement is expressed in the artist's viewport convention.
            const uv=temp('Viewport','vec2','gl_FragCoord.xy * vec2(Geometry.w, CameraUp.w) + '+p.offset+
                ' * vec2(1.0, CameraRight.w > 0.5 ? -1.0 : 1.0)');
            const c=temp('Captured','vec4',sampleTexture({uv,wrap:'clamp',filter:'linear',sampler:'LfxSceneColor'},v,lines));
            return 'vec4(pow(max('+c+'.rgb, vec3(0.0)), vec3(4.0)) * (10.0 * MaterialCamera.z), '+c+'.a)';
        }
        case 'surface_light': {
            // GGX distribution, Schlick Fresnel and correlated Smith visibility.
            const n=temp('N','vec3',unit(p.normal,'Normal')),eye=temp('V','vec3',unit(p.view,'Eye'));
            const l=temp('L','vec3',unit(p.light,'Light')),h=temp('H','vec3',unit(eye+' + '+l,'Half'));
            const cosine=(a,b,name)=>temp(name,'float',sat('dot('+a+', '+b+')'));
            const nl=cosine(n,l,'NL'),nv=cosine(n,eye,'NV'),nh=cosine(n,h,'NH'),vh=cosine(eye,h,'VH');
            const metal=temp('Metal','float',sat(p.metallic));
            const base=temp('C','vec3','max(vec3(0.0), '+p.albedo+'.rgb)');
            const f0=temp('F0','vec3','mix(vec3(0.04), min('+base+', vec3(1.0)), '+metal+')');
            const f=temp('F','vec3',f0+' + (1.0 - '+f0+') * pow(1.0 - '+vh+', 5.0)');
            const a2=temp('Alpha2','float','pow(clamp('+p.roughness+', 0.1, 1.0), 4.0)');
            const d=temp('Denom','float','(1.0 - '+nh+' * '+nh+') + '+nh+' * '+nh+' * '+a2);
            const dist=temp('Dist','float',a2+' / (3.14159265359 * '+d+' * '+d+')');
            const smith=x=>'sqrt('+x+' * '+x+' * (1.0 - '+a2+') + '+a2+')';
            const vis=temp('Vis','float','0.5 / max(1e-5, '+nl+' * '+smith(nv)+' + '+nv+' * '+smith(nl)+')');
            const diff=temp('Diffuse','vec3',base+' * (1.0 - '+metal+')');
            const direct=temp('Direct','vec3','('+diff+' * (1.0 - '+f+') / 3.14159265359 + '+dist+' * '+vis+' * '+f+
                ') * max(vec3(0.0), '+p.radiance+') * '+nl+' * float('+nv+' > 0.0)');
            return 'vec4('+direct+' + '+diff+' * max(vec3(0.0), '+p.ambient+'), '+p.albedo+'.a)';
        }
        case 'transfer':return 'vec4('+(p.convert==='srgb_to_linear'?decoded:encoded)(color+'.rgb')+', '+color+'.a)';
        case 'curve_at':case 'gradient_at':return emitRamp(p,v,lines);
        case 'luminance':return 'dot('+color+'.rgb, vec3(0.2126, 0.7152, 0.0722))';
        case 'vector_metric':return mode==='length'?'length('+a+')':mode+'('+a+', '+b+')';
        case 'vector_op': {
            if(mode==='normalize')return unit(a);
            if(mode==='reflect')return 'reflect('+a+', '+unit(b)+')';
            if(mode==='cross')return 'cross('+a+', '+b+')';
            if(mode==='mix')return 'mix('+a+', '+b+', '+sat(p.factor)+')';
            if(mode==='scale')return a+' * '+p.factor;
            return a+({add:' + ',subtract:' - ',multiply:' * '})[mode]+b;
        }
        case 'unpack_normal': {
            const xy=temp('XY','vec2','('+color+'.rg * 2.0 - 1.0) * vec2(1.0, '+(p.flip_y?'-1.0':'1.0')+')');
            const z=p.encoding==='rg'?'sqrt(max(0.0, 1.0 - dot('+xy+', '+xy+')))':color+'.b * 2.0 - 1.0';
            return unit('vec3('+xy+' * '+p.strength+', '+z+')');
        }
        case 'blend_normal': {
            const n=temp('Base','vec3',unit(p.base,'A')),d=temp('Detail','vec3',unit(p.detail,'B'));
            return unit('vec3('+n+'.xy + '+d+'.xy * '+sat(weight)+', '+n+'.z * mix(1.0, '+d+'.z, '+sat(weight)+'))');
        }
        case 'facing': {
            const ndl=temp('Dot','float','clamp(dot('+unit(p.normal,'N')+', '+unit(p.direction,'D')+'), -1.0, 1.0)');
            return 'pow('+(mode==='rim'?'1.0 - abs('+ndl+')':mode==='diffuse'?'max(0.0, '+ndl+')':'0.5 + 0.5 * '+ndl)+', clamp('+p.power+', 0.001, 128.0))';
        }
        case 'pattern': {
            const q=temp('Q','vec2',uv+' * '+p.repeat+' + '+p.phase);
            if(p.kind==='wave')return '0.5 + 0.5 * sin('+q+'.x * 6.28318530718)';
            if(p.kind==='checker')return 'mod(floor('+q+'.x) + floor('+q+'.y), 2.0)';
            if(p.kind==='noise') {
                // Small periodic polynomial hash. Bounded integer intermediates
                // are exactly representable in a float on both backends.
                const i=temp('I','vec4','mod(floor('+q+'.xyxy) + vec4(0.0, 0.0, 1.0, 1.0), 251.0)');
                const h=temp('H','vec4','mod('+i+'.xzxz * 43.0 + '+i+'.yyww * 179.0, 251.0)');
                const c=temp('C','vec4','mod('+h+' * ('+h+' + 17.0), 251.0) / 250.0');
                const s=temp('S','vec2','smoothstep(0.0, 1.0, fract('+q+'))');
                return 'mix(mix('+c+'.x, '+c+'.y, '+s+'.x), mix('+c+'.z, '+c+'.w, '+s+'.x), '+s+'.y)';
            }
            const d=temp('D','vec2','abs(fract('+q+') - 0.5)');
            const distance={dot:'length('+d+')',stripe:d+'.x',grid:'0.5 - max('+d+'.x, '+d+'.y)',ring:'abs(length('+d+') - 0.35)'}[p.kind];
            const edge=temp('Edge','float','clamp('+p.width+', 0.0, 1.0) * 0.5');
            return '1.0 - smoothstep('+edge+', '+edge+' + max('+p.softness+', 1e-5), '+distance+')';
        }
        case 'color_mix': {
            const {top,bottom}=p;
            if(mode==='over') {
                const fore=temp('Fore','float',sat(top+'.a')+' * '+sat(weight));
                const back=temp('Back','float',sat(bottom+'.a')+' * (1.0 - '+fore+')');
                const alpha=temp('Alpha','float',fore+' + '+back);
                return 'vec4(('+top+'.rgb * '+fore+' + '+bottom+'.rgb * '+back+') / max('+alpha+', 1e-8), '+alpha+')';
            }
            const target={mix:top,multiply:bottom+' * '+top,add:bottom+' + '+top,
                screen:'1.0 - (1.0 - '+bottom+') * (1.0 - '+top+')',
                minimum:'min('+bottom+', '+top+')',maximum:'max('+bottom+', '+top+')'}[mode];
            return 'mix('+bottom+', '+target+', '+sat(weight)+')';
        }
        case 'tint':return color+' * '+p.tint+' * vec4(vec3(max(0.0, '+p.gain+')), '+sat(p.opacity)+')';
        default:return emitFormula(op,Object.values(p));
    }
}

function liveInputs(op,p) {
    if(op==='vector_op') {
        const {a,b,mode,factor}=p;
        if(mode==='normalize')return {mode,a};
        if(mode==='scale')return {mode,a,factor};
        if(mode!=='mix')return {mode,a,b};
    }
    if(op==='vector_metric'&&p.mode==='length')return {mode:p.mode,a:p.a};
    if(op==='pattern'&&['checker','noise','wave'].includes(p.kind))
        return {uv:p.uv,repeat:p.repeat,phase:p.phase,kind:p.kind};
    return p;
}

// Walk only the live operands after formula parsing, e.g. formula("a") does
// not issue the texture connected to input b. References always point backward.
export function materialProgram(p,node,path,origins) {
    const ir=[],memo=new Map(),common=new Map(),lines=[];
    const used=new Set();
    let typed=false,texel=p.base_mode==='multiply',reads=0,sceneColor=false,camera=false;
    function visit(x,depth=0,parent) {
        if(!record(x))return x;
        if(memo.has(x))return memo.get(x);
        check(depth<=materialLimits.instructions,'MATERIAL',path,'Fragment nesting exceeds budget');
        const op=x.slot?'channel':x.op;
        const origin=origins.get(x)??parent;
        if(x.slot?.startsWith('texture_'))texel=true;
        if(x.input)typed=true;
        const operands=x.input?liveInputs(op,x.input):(x.slot?{slot:x.slot}:x.args??[x.a,x.b].slice(0,formulaFunctions[op]));
        const args=Object.fromEntries(Object.entries(operands).map(([key,v])=>[key,visit(v,depth+1,origin)]));
        const signature=JSON.stringify([op,args]);
        let ref=common.get(signature);
        if(!ref) {
            const at=x.path??origin?.path??path;
            if(op==='curve_at'||op==='gradient_at') {
                const key=op==='curve_at'?'keys':'stops',points=args[key];
                check(points.length<=materialLimits.keys,'MATERIAL_KEYS',at+'.in.'+key,'At most 32 keys per fragment ramp');
                check(points.every((point,i)=>!i||Math.fround(point.time)>Math.fround(points[i-1].time)),
                    'MATERIAL_KEYS',at+'.in.'+key,'Neighboring times are identical in shader float precision');
            }
            check(ir.length<materialLimits.instructions,'MATERIAL',at,'Fragment exceeds 128 live instructions');
            if(op==='view_direction'&&args.space==='camera')camera=true;
            if(op==='tex2d'||op==='scene_color') {
                if(op==='scene_color')sceneColor=true;
                else {
                    check(args.sampler==='Sampler0'||Object.hasOwn(p.samplers,args.sampler),'SAMPLER',at+'.in.sampler',
                        'Bind '+args.sampler+' in '+node.id+'.samplers to a PNG resource ID');
                    used.add(args.sampler);
                }
                reads+=op==='scene_color'||args.filter==='linear'?4:1;
                check(reads<=materialLimits.textureReads,'TEXTURE_BUDGET',at,'Fragment exceeds 32 explicit texture reads');
            }
            ref={index:ir.length};
            const output=materialNodes[op]?.output??'fragment';
            const type=output==='fragment'?'float':'vec'+output.at(-1);
            ir.push({op,args,type,node:x.id??origin?.id,path:at});
            common.set(signature,ref);
        }
        memo.set(x,ref);
        return ref;
    }
    const roots=Object.fromEntries(['base','emission','alpha','red','green','blue'].map(k=>[k,visit(p[k])]));
    typed ||= p.base_mode!=='multiply' || Object.hasOwn(node.in??{},'base');
    const info={mask:p.mask,ring:p.ring,softness:p.softness,pulse:p.pulse,gain:p.gain,blend:p.blend,
        baseMode:p.base_mode,texture:p.texture,texel,typed};
    const samplers={Sampler0:p.texture};
    for(const name of materialSlots.slice(1))if(used.has(name))samplers[name]=p.samplers[name];
    const slots=Object.keys(samplers).length+(sceneColor?1:0);
    check(slots<=materialLimits.samplerCount,'SAMPLER_BUDGET',path+'.in.samplers','Scene color and material textures share 16 slots');
    Object.assign(info,{samplers,sceneColor,camera});
    const full=camera||slots>1;
    if(full)beginFragment(lines,info);
    if(texel&&typed) {
        // Driver filtering can quantize interpolation weights. Use the same
        // deterministic taps as tex2d for the default base and channel slots.
        reads+=4;
        check(reads<=materialLimits.textureReads,'TEXTURE_BUDGET',path,
            'Fragment exceeds 32 texture reads including the base. Use replace_texture to skip the base sample');
        const base=sampleTexture({uv:'vUv',wrap:'clamp',filter:'linear',decode:'raw'},'lfxDefault',lines);
        lines.push('vec4 texel = '+base+';');
    } else if(texel)lines.push('vec4 texel = texture(uTex, vUv);');
    for(const [i,step] of ir.entries()) {
        const args=Object.fromEntries(Object.entries(step.args).map(([name,value])=>[name,name==='keys'||name==='stops'?value:glsl(value)]));
        step.line=lines.length+1;
        const expr=generate(step.op,args,variable(i),lines);
        lines.push(step.type+' '+variable(i)+' = '+expr+';');
        step.lastLine=lines.length;
    }
    const {base,emission,alpha,red,green,blue}=Object.fromEntries(Object.entries(roots).map(([k,x])=>[k,glsl(x)]));
    lines.push('fragColor = '+(p.base_mode==='replace'?'':p.base_mode==='multiply'?'vColor * texel * ':'vColor * ')+base+';');
    if(p.mask!=='texture') {
        lines.push('float lfxR = length(vUv * 2.0 - 1.0);');
        if(p.mask==='ring')lines.push('lfxR = abs(lfxR - '+scalar(p.ring)+');');
        const width=scalar(p.softness),edge=p.mask==='ring'?width:'1.0';
        lines.push('fragColor.a *= 1.0 - smoothstep('+edge+' - '+width+', '+edge+', lfxR);');
    }
    if(p.pulse)lines.push('fragColor.a *= 0.75 + 0.25 * sin(6.2831853 * '+scalar(p.pulse)+' * uTime + effectParticle.y * 6.2831853);');
    lines.push('fragColor.rgb *= max(0.0, '+emission+') * max(vec3(0.0), vec3('+red+', '+green+', '+blue+'));',
        'fragColor.a = clamp(fragColor.a * clamp('+alpha+', 0.0, 1.0), 0.0, 1.0);');
    if(p.blend==='premultiplied')lines.push('fragColor.rgb *= fragColor.a;');
    if(full)endFragment(lines);
    const body=lines.join('\n');
    check(body.length<=materialLimits.sourceBytes,'MATERIAL',path,'Fragment source exceeds 64 KiB');
    return {body,reference:{ir,roots,info},summary:{instructions:ir.length,textureReads:reads,implicitSample:texel,
        sampler:p.texture,samplers,sceneColor,camera,samplerCount:slots,
        unusedSamplers:Object.keys(p.samplers).filter(k=>!used.has(k)),mode:p.base_mode,premultiplied:p.blend==='premultiplied',sourceBytes:body.length}};
}
