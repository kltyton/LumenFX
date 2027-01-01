import {beginFragment,endFragment} from './material-interface.mjs';
import {depthFade,noiseSource,refractBillboard,shadeBillboard,vertexSource} from './efk-output.mjs';
import {sampleTexture} from './material.mjs';
import {check,record,resourceOk,finite} from './values.mjs';
import {applyMaterials} from './bind-material.mjs';

const limit=4*1024*1024;
function requireAt(ok,path,message) {
    check(ok,'EFKM',path,message);
}

// Only read editable graph data. Never splice GENE, file names, socket names
// or user text into shader source.
export function readEfkm(bytes) {
    requireAt(bytes instanceof Uint8Array&&bytes.length>=24&&bytes.length<=limit,'file','Expected a 16-byte header and bounded chunks');
    const view=new DataView(bytes.buffer,bytes.byteOffset,bytes.byteLength);
    const text=new TextDecoder('utf-8',{fatal:true});
    const tag=i=>String.fromCharCode(...bytes.subarray(i,i+4));
    const version=view.getInt32(4,true);
    requireAt(tag(0)==='EFKM'&&[1,2,3,1610,1703,1800].includes(version),'file','Expected EFKM 1, 2, 3, 1610, 1703 or 1800');
    let graph;
    for(let i=16;i<bytes.length;) {
        requireAt(i+8<=bytes.length,'file','Incomplete chunk header');
        const id=tag(i),size=view.getUint32(i+4,true);
        i+=8;
        requireAt(i+size<=bytes.length,'file','Truncated chunk');
        if(id==='DATA') {
            requireAt(graph===undefined&&size>0,'DATA','Duplicate or empty DATA');
            try { graph=JSON.parse(text.decode(bytes.subarray(i,i+size-(bytes[i+size-1]===0?1:0)))); }
            catch { requireAt(false,'DATA','Expected a UTF-8 graph'); }
        }
        i+=size;
    }
    requireAt(graph?.Project==='EffekseerMaterial','DATA','Editable material graph missing');
    return graph;
}

const vector=(size,expr)=>({size,expr});
const type=size=>size===1?'float':'vec'+size;
const digits='xyzw';
function literal(value,size,path) {
    const numbers=Array.isArray(value)?value:[value];
    requireAt(numbers.length===size&&numbers.every(finite),path,'Expected '+size+' finite numeric components');
    const text=numbers.map(x=>x.toExponential(8)).join(',');
    return vector(size,size===1?text:type(size)+'('+text+')');
}
function prop(node,index,size,path) {
    return literal(Array.from({length:size},(_,i)=>node.Props[index]?.['Value'+(i+1)]),size,path);
}
function cast(x,n,path) {
    requireAt(x.size>=n||x.size===1,path,'Incompatible vector dimensions');
    if(x.size===n)return x.expr;
    if(x.size===1)return type(n)+'('+x.expr+')';
    return '('+x.expr+').'+digits.slice(0,n);
}
function channel(x,pin,path) {
    if(x.pin) {
        requireAt(pin===x.pin,path,'Expected output '+x.pin);
        return x;
    }
    if(pin==='Output')return x;
    requireAt(['R','G','B','A','RGB','RGBA'].includes(pin)&&x.size===4,path,'Unsupported output '+pin);
    return vector(pin.length,x.expr+'.'+pin.toLowerCase());
}
const ops=new Map([['Multiply','*'],['Subtract','-'],['Add','+'],['Divide','/'],['Min','min'],['Max','max'],['Power','pow']]);

// Key positions are serialized as floats. Keep color/intensity and opacity
// independent and clamp to the endpoints. Reject ambiguous zero-width spans.
function ramp(keys,coordinate,color,path) {
    requireAt(Array.isArray(keys)&&keys.length<=8,path,'Expected up to 8 gradient keys');
    let expr=color?'vec3(1.0)':'1.0',previous=-1;
    for(const key of keys) {
        const at=finite(key?.Position)?Math.fround(key.Position):NaN;
        requireAt(finite(key?.Position)&&at>=0&&at<=1&&at>previous,path,'Expected increasing positions in [0,1]');
        if(color)requireAt([key.R,key.G,key.B,key.Intensity].every(finite),path,'Invalid color or intensity');
        const sample=color?literal([key.R,key.G,key.B].map(c=>c*key.Intensity),3,path):literal(key.Alpha,1,path);
        if(previous<0)expr=sample.expr;
        else {
            const a=literal(previous,1,path).expr,d=literal(at-previous,1,path).expr;
            expr='mix('+expr+','+sample.expr+',clamp(('+coordinate+' - '+a+') / '+d+',0.0,1.0))';
        }
        previous=at;
    }
    return expr;
}

function hsvConversion(kind,source,temp) {
    if(kind==='HsvToRgb') {
        const p=temp(3,'abs(fract('+source+'.xxx + vec3(0.0,2.0/3.0,1.0/3.0))*6.0 - 3.0)');
        return {...vector(3,source+'.z * mix(vec3(1.0),clamp('+p+' - 1.0,0.0,1.0),'+source+'.y)'),pin:'RGB'};
    }
    const x=source;
    const high=temp(1,'max('+x+'.r,max('+x+'.g,'+x+'.b))');
    const diff=temp(1,high+' - min('+x+'.r,min('+x+'.g,'+x+'.b))');
    const sector=temp(1,high+' == '+x+'.r ? '+x+'.g - '+x+'.b : ('+high+' == '+x+'.g ? '+
        x+'.b - '+x+'.r + 2.0*'+diff+' : '+x+'.r - '+x+'.g + 4.0*'+diff+')');
    const h=diff+' > 0.0 ? fract('+sector+'/(6.0*'+diff+')) : 0.0';
    const s=high+' > 0.0 ? '+diff+'/'+high+' : 0.0';
    return {...vector(3,'vec3('+h+','+s+','+high+')'),pin:'HSV'};
}

function indexGraph(doc) {
    requireAt(doc?.Project==='EffekseerMaterial'&&Array.isArray(doc.Nodes)&&doc.Nodes.length<=512&&
        Array.isArray(doc.Links)&&doc.Links.length<=2048,'DATA','Expected up to 512 nodes and 2048 links');
    const nodes=new Map(),links=new Map(),outputs=[];
    for(const n of doc.Nodes) {
        requireAt(record(n)&&Number.isSafeInteger(n.GUID)&&!nodes.has(n.GUID)&&typeof n.Type==='string'&&
            Array.isArray(n.Props)&&n.Props.every(record),'Nodes','Malformed node or duplicate GUID');
        nodes.set(n.GUID,n);
        links.set(n.GUID,new Map());
        if(n.Type==='Output')outputs.push(n);
    }
    for(const l of doc.Links) {
        requireAt(record(l)&&nodes.has(l.InputGUID)&&nodes.has(l.OutputGUID)&&typeof l.OutputPin==='string'&&
            typeof l.InputPin==='string'&&!links.get(l.InputGUID).has(l.InputPin),'Links','Missing endpoint or duplicate input');
        links.get(l.InputGUID).set(l.InputPin,l);
    }
    requireAt(outputs.length===1&&[0,1].includes(outputs[0].Props[0]?.Value),'Output','Expected one lit or unlit output');
    return {nodes,links,root:outputs[0]};
}

export function compileEfkm(doc,options={}) {
    return lowerEfkm(doc,options).material;
}
function lowerEfkm(doc,options,assets) {
    const {nodes,links,root}=indexGraph(doc);
    const valid=['textures','parameters','gradients','customData1','customData2','time','scale','light','cameraPosition','refractionDepth','noise','objectScale','vertex'];
    requireAt(record(options)&&Object.keys(options).every(k=>valid.includes(k)),'options','Unknown binding');
    const {textures={},parameters={},gradients={}}=options;
    const supplied=new Set(Object.keys(options).filter(k=>!['textures','parameters','gradients','light','vertex'].includes(k)));
    function input(key) {
        supplied.delete(key);
        return options[key];
    }
    if(Object.hasOwn(options,'light'))requireAt(record(options.light)&&Object.keys(options.light).length,'light','Expected light bindings');
    requireAt(record(textures)&&record(parameters)&&record(gradients),'options','Expected texture, parameter and gradient maps');
    let needCamera=false,needAge=false,needPixelNormal=false,needDepth=false,noise=false,inVertex=false;
    const lit=root.Props[0].Value===0;
    if(lit)requireAt(record(options.light),'light','Supply Direction, Color and AmbientColor for billboard shading');
    function lightPin(key) {
        requireAt(['Direction','Color','AmbientColor'].includes(key)&&record(options.light)&&Object.hasOwn(options.light,key),
            'light.'+key,'Supply the light vector');
        used.add('light.'+key);
        const val=literal(options.light[key],3,'light.'+key);
        if(key==='Direction')requireAt(Math.hypot(...options.light[key])>1e-6,'light.Direction','Zero direction');
        return val;
    }
    function temp(size,expression) {
        const name='lfxTmp'+body.length;
        body.push(type(size)+' '+name+' = '+expression+';');
        return name;
    }
    function sampleGradient(n,source,coord,path) {
        let keys=n.Props[0];
        if(source) {
            const g=nodes.get(source.OutputGUID);
            requireAt(links.get(g.GUID).size===0,path,'Unexpected gradient inputs');
            if(g.Type==='Gradient'&&source.OutputPin==='Gradient')keys=g.Props[0];
            else {
                requireAt(g.Type==='GradientParameter'&&source.OutputPin==='Output',path,'Expected a gradient connection');
                const key=g.Props[0]?.Value;
                requireAt(typeof key==='string',path,'Missing gradient name');
                keys=g.Props[2];
                if(Object.hasOwn(gradients,key)) {
                    used.add('gradients.'+key);
                    keys=gradients[key];
                }
            }
        }
        requireAt(record(keys),path,'Missing gradient data');
        const rgb=ramp(keys.Colors,coord,true,path+'.Colors');
        const a=ramp(keys.Alphas,coord,false,path+'.Alphas');
        return vector(4,'vec4('+rgb+','+a+')');
    }
    const stack=new Set(),cache=new Map(),used=new Set(),slots=new Map(),samplers={},body=[];
    function texture(n,source,path) {
        let key=n.Props[0]?.Value;
        if(source) {
            const node=nodes.get(source.OutputGUID);
            requireAt(source.OutputPin==='Output'&&node.Type==='TextureObjectParameter'&&
                links.get(node.GUID).size===0,path,'Expected TextureObjectParameter');
            key=node.Props[0]?.Value;
        }
        if(!key)key='#'+n.GUID;
        requireAt(typeof key==='string'&&Object.hasOwn(textures,key),path,'Supply a texture for '+key);
        const id=textures[key];
        requireAt(resourceOk(id)&&id.endsWith('.png'),path,'Invalid texture resource for '+key);
        used.add('textures.'+key);
        if(!slots.has(id)) {
            requireAt(slots.size<16,path,'Exceeded 16 samplers');
            const slot='Sampler'+slots.size;
            slots.set(id,slot);
            samplers[slot]=id;
        }
        return slots.get(id);
    }

    function visit(l) {
        const n=nodes.get(l.OutputGUID);
        const path='Nodes.'+n.GUID+'.'+n.Type;
        if(inVertex)requireAt(!['IsFrontFace','PixelNormalWS','Fresnel','WorldPosition','DepthFade','SimpleNoise','WhiteNoise',
            'CellularNoise'].includes(n.Type),path,'Fragment-only node in vertex offset');
        if(n.Type==='ParticleTime') {
            needAge=true;
            requireAt(!links.get(n.GUID).size&&['Seconds','Normalized'].includes(l.OutputPin),path,'Expected particle time output');
            return vector(1,l.OutputPin==='Seconds'?'(effectParticle.x*effectParticle.z)':'effectParticle.x');
        }
        if(n.Type==='Light') {
            requireAt(!links.get(n.GUID).size,path,'Unexpected light input');
            return lightPin(l.OutputPin);
        }
        if(cache.has(n))return channel(cache.get(n),l.OutputPin,path);
        requireAt(!stack.has(n)&&stack.size<96,path,'Cycle or dependency depth exceeds 96');
        stack.add(n);
        const args=new Map(links.get(n.GUID));
        function get(key,fallback) {
            if(!args.has(key)) {
                requireAt(fallback!==undefined,path+'.'+key,'Missing input');
                return fallback();
            }
            const edge=args.get(key);
            args.delete(key);
            const result=visit(edge);
            const logic=['BoolAnd','BoolOr','BoolNot'].includes(n.Type)||n.Type==='Branch'&&key==='Condition';
            requireAt(!!result.logic===logic,path+'.'+key,logic?'Expected a predicate':'Expected a numeric value');
            return result;
        }
        const value=(key,i,size=1)=>get(key,()=>prop(n,i,size,path));

        const time=()=>input('time')===undefined?vector(1,'uTime'):literal(options.time,1,'time');
        const uv=i=>{
            const set=n.Props[i]?.Value;
            requireAt(set===0||set===1,path,'Expected UV0 or UV1');
            return vector(2,set?'effectUV1':'effectUV');
        };
        function lower() {
            const kind=n.Type,props=n.Props;
            if(/^Constant[1-4]$/.test(kind))return prop(n,0,Number(kind.at(-1)),path);
            if(/^Parameter[1-4]$/.test(kind)) {
                const name=props[0]?.Value,size=Number(kind.at(-1));
                requireAt(typeof name==='string',path,'Missing parameter name');
                if(!Object.hasOwn(parameters,name))return prop(n,2,size,path);
                used.add('parameters.'+name);
                return literal(parameters[name],size,path);
            }
            if(ops.has(kind)) {
                const a=value('Value1',0),b=value('Value2',1),size=Math.max(a.size,b.size);
                const x=cast(a,size,path),y=cast(b,size,path),op=ops.get(kind);
                return vector(size,op.length===1?'('+x+' '+op+' '+y+')':op+'('+x+','+y+')');
            }
            switch(kind) {
                case 'VertexColor':return vector(4,'vColor');
                case 'ObjectScale':return {...literal(input('objectScale'),3,path+'.objectScale'),pin:'XYZ'};
                case 'DepthFade': {
                    needDepth=true;
                    const distance=cast(value('FadeDistance',0),1,path);
                    return {...vector(1,depthFade(body,'lfxDepth'+cache.size,distance)),pin:'Opacity'};
                }
                case 'SimpleNoise':case 'WhiteNoise':case 'CellularNoise': {
                    requireAt(input('noise')==='native',path,'Set noise to native to opt into a different random sequence');
                    noise=true;
                    const uv=cast(get('UV',()=>vector(2,'effectUV')),2,path);
                    let result;
                    if(kind==='WhiteNoise')result='lfxHash(ivec2(floor('+uv+'*65536.0)))';
                    else {
                        const scale=cast(get('Scale'),1,path);
                        result=(kind==='SimpleNoise'?'lfxNoise(':'lfxCells(')+uv+' * '+scale+')';
                    }
                    return {...vector(1,result),pin:'Value'};
                }
                case 'SampleGradient': {
                    const coord=cast(get('Alpha'),1,path);
                    const edge=args.get('Gradient');
                    args.delete('Gradient');
                    return sampleGradient(n,edge,coord,path);
                }
                case 'HsvToRgb':case 'RgbToHsv':
                    return hsvConversion(kind,temp(3,cast(get(kind==='HsvToRgb'?'HSV':'RGB'),3,path)),temp);
                case 'Compare': {
                    const mode=props[2]?.Value;
                    requireAt(Number.isInteger(mode)&&mode>=0&&mode<=5,path,'Invalid comparison');
                    const a=cast(value('A',0),1,path),b=cast(value('B',1),1,path);
                    const op=['<','<=','>','>=','==','!='][mode];
                    return {logic:true,size:1,expr:'('+a+' '+op+' '+b+' ? 1.0 : 0.0)'};
                }
                case 'IsFrontFace':return {logic:true,size:1,expr:'(gl_FrontFacing ? 1.0 : 0.0)'};
                case 'BoolNot':return {logic:true,size:1,expr:'1.0 - '+get('V').expr};
                case 'BoolAnd':case 'BoolOr': {
                    const op=kind==='BoolAnd'?'min':'max';
                    return {logic:true,size:1,expr:op+'('+get('V1').expr+','+get('V2').expr+')'};
                }
                case 'Branch': {
                    const test=get('Condition'),a=value('True',0),b=value('False',1);
                    const width=Math.max(a.size,b.size);
                    return vector(width,test.expr+' != 0.0 ? '+cast(a,width,path)+' : '+cast(b,width,path));
                }
                case 'EffectScale':return literal(input('scale'),1,path+'.scale');
                case 'Sine':case 'Cosine':case 'Normalize': {
                    const x=get('Value');
                    const op=kind==='Normalize'?'normalize':kind==='Sine'?'sin':'cos';
                    return vector(x.size,op+'('+x.expr+')');
                }
                case 'Fmod':case 'DotProduct': {
                    const a=value('Value1',0),b=value('Value2',1),size=Math.max(a.size,b.size);
                    const x=cast(a,size,path),y=cast(b,size,path);
                    if(kind==='DotProduct')return vector(1,'dot('+x+','+y+')');
                    return vector(size,x+' - '+y+' * trunc('+x+' / '+y+')');
                }
                case 'Rotator': {
                    const uv=cast(get('UV',()=>vector(2,'effectUV')),2,path);
                    const pivot=cast(get('Center',()=>vector(2,'vec2(0.5)')),2,path);
                    const angle=temp(1,cast(get('RotationAngle'),1,path)+' * 6.28318');
                    const cs=temp(1,'cos('+angle+')'),sn=temp(1,'sin('+angle+')');
                    return vector(2,pivot+' + mat2('+cs+','+sn+',-'+sn+','+cs+') * ('+uv+' - '+pivot+')');
                }
                case 'PolarCoords': {
                    const pos=temp(2,'effectUV*2.0 - 1.0');
                    const angle=temp(1,'dot('+pos+','+pos+') == 0.0 ? 0.0 : fract(atan('+pos+'.y,'+pos+'.x)/6.283)');
                    const tiling=cast(value('Tile',0,2),2,path),offset=cast(value('Offset',1,2),2,path);
                    const power=cast(value('Pitch',2),1,path);
                    const polar=temp(2,'vec2('+angle+',length('+pos+'))*'+tiling+' + '+offset);
                    return {...vector(2,'vec2('+polar+'.x,pow('+polar+'.y,'+power+'))'),pin:'RadicalCoordinates'};
                }
                case 'VertexNormalWS':needCamera=true;return vector(3,'lfxVertexNormal');
                case 'PixelNormalWS':needPixelNormal=needCamera=true;return vector(3,'lfxNormal');
                case 'WorldPosition':case 'CameraPositionWS': {
                    const at=literal(input('cameraPosition'),3,path+'.cameraPosition').expr;
                    return vector(3,kind==='WorldPosition'?at+' + effectPosition':at);
                }
                case 'Fresnel': {
                    needPixelNormal=needCamera=true;
                    const power=cast(value('Exponent',0),1,path),base=cast(value('BaseReflectFraction',1),1,path);
                    const rim=temp(1,'1.0 - clamp(dot(normalize(-effectPosition),lfxNormal),0.0,1.0)');
                    return vector(1,'mix('+base+',1.0,pow('+rim+','+power+'))');
                }
                case 'TextureCoordinate':return uv(0);
                case 'Time':return time();
                case 'LocalTime':
                    requireAt(options.time!==undefined,path,'Supply local time in seconds');
                    return time();
                case 'Panner': {
                    const base=get('UV',()=>uv(1)),speed=value('Speed',0,2),t=get('Time',time);
                    return vector(2,cast(base,2,path)+' + '+cast(speed,2,path)+' * '+cast(t,1,path));
                }
                case 'SampleTexture': {
                    const coord=get('UV',()=>vector(2,'effectUV'));
                    const sampler=texture(n,args.get('Texture'),path);
                    args.delete('Texture');
                    const mode=props[1]?.Value;
                    requireAt(mode===0||mode===1,path,'Unknown addressing mode');
                    return vector(4,sampleTexture({uv:cast(coord,2,path),wrap:mode?'clamp':'repeat',filter:'linear',sampler},
                        'lfxTex'+cache.size,body));
                }
                case 'CustomData1':case 'CustomData2':case 'ComponentMask': {
                    let a;
                    if(kind==='ComponentMask')a=get('Value');
                    else {
                        const field='customData'+kind.at(-1),setting=input(field);
                        requireAt(setting!==undefined,path,'Specify '+field+' as four constants or an explicit stream');
                        if(setting==='effectCustom'||setting==='effectParticle')a=vector(4,setting);
                        else a=literal(setting,4,path);
                    }
                    const keys=props.map((p,i)=>p.Value===true?digits[i]:'').join('');
                    requireAt(props.length===4&&props.every(p=>typeof p.Value==='boolean')&&keys.length&&
                        [...keys].every(k=>digits.indexOf(k)<a.size),path,'Invalid mask');
                    return vector(keys.length,a.size===1?a.expr:'('+a.expr+').'+keys);
                }
                case 'AppendVector': {
                    const a=get('Value1'),b=get('Value2'),size=a.size+b.size;
                    requireAt(size<=4,path,'Append requires at most four components');
                    return vector(size,type(size)+'('+a.expr+','+b.expr+')');
                }
                case 'OneMinus': {
                    const a=get('Value');
                    return vector(a.size,'1.0 - '+a.expr);
                }
                case 'Step': {
                    const edge=get('Edge'),x=get('Value');
                    return vector(x.size,'step('+cast(edge,x.size,path)+','+x.expr+')');
                }
                case 'SmoothStep': {
                    const x=value('Value',2),lo=value('Edge1',0),hi=value('Edge2',1);
                    return vector(x.size,'smoothstep('+cast(lo,x.size,path)+','+cast(hi,x.size,path)+','+x.expr+')');
                }
                default:requireAt(false,path,'Unsupported connected material node');
            }
        }
        const x=lower();
        requireAt(!args.size,path,'Unsupported input '+[...args.keys()].join(', '));
        const name='lfxE'+cache.size;
        body.push(type(x.size)+' '+name+' = '+x.expr+';');
        const result={...x,expr:name};
        stack.delete(n);
        cache.set(n,result);
        return channel(result,l.OutputPin,path);
    }

    const out=links.get(root.GUID);
    const vertex=out.has('WorldPositionOffset');
    if(vertex) {
        const config=options.vertex;
        requireAt(assets&&record(config)&&Object.keys(config).every(k=>k==='id'||k==='maximumDisplacement')&&
            resourceOk(config.id)&&config.id.split(':')[1].startsWith('effects/')&&
            finite(config.maximumDisplacement)&&config.maximumDisplacement>0,
            'Output.WorldPositionOffset','Use bindEfkmPack with a vertex.id and positive vertex.maximumDisplacement');
        inVertex=true;
        const offset=visit(out.get('WorldPositionOffset'));
        requireAt(!offset.logic&&offset.size===3,'Output.WorldPositionOffset','Expected a 3D offset in blocks');
        const source=vertexSource(body,samplers,offset.expr);
        requireAt(source.length<=65536,'Output.WorldPositionOffset','Compiled vertex shader exceeds 64 KiB');
        const [ns,program]=config.id.split(':');
        assets.push({path:'assets/'+ns+'/shaders/'+program+'.vsh',source});
        cache.clear();
        body.length=0;
        inVertex=needCamera=false;
    }
    requireAt(vertex||options.vertex===undefined,'vertex','No vertex offset to export');
    // A tangent-space normal can affect Fresnel or a PixelNormalWS input.
    // Never accept a connected normal on a graph where it would be ignored.
    let tangentNormal;
    if(out.has('Normal')) {
        const sample=visit(out.get('Normal'));
        requireAt(!needPixelNormal&&!sample.logic,'Output.Normal','Normal depends on the result of normal evaluation');
        tangentNormal=cast(sample,3,'Output.Normal');
    }
    const normalMark=body.length;
    for(const k of out.keys())requireAt((['Emissive','Opacity','OpacityMask','Normal','WorldPositionOffset','Refraction'].includes(k)||
        lit&&['BaseColor','Roughness','Metallic','AmbientOcclusion'].includes(k)),'Output.'+k,'Unsupported output');
    const pin=(name,value,size)=>{
        if(!out.has(name))return value;
        const input=visit(out.get(name));
        requireAt(!input.logic,'Output.'+name,'Expected numeric data');
        if(size===3&&input.size===2)return 'vec3('+input.expr+',0.0)';
        return cast(input,size,'Output.'+name);
    };
    let color=pin('Emissive','vec3(0.0)',3);
    const alpha=pin('Opacity','1.0',1),mask=pin('OpacityMask','1.0',1);
    if(lit) {
        needCamera=needPixelNormal=true;
        const light=Object.fromEntries(['Direction','Color','AmbientColor'].map(k=>[k,lightPin(k).expr]));
        const reflection=shadeBillboard(body,light,pin('BaseColor','vec3(0.0)',3),pin('Roughness','0.5',1),
            pin('Metallic','0.5',1),pin('AmbientOcclusion','1.0',1));
        color+=' + '+reflection;
    }
    const sceneColor=out.has('Refraction');
    if(sceneColor) {
        needCamera=needPixelNormal=true;
        const amount=input('refractionDepth');
        requireAt(finite(amount)&&amount>0&&amount<=1,'refractionDepth','Specify screen refraction depth in (0,1]');
        const screen=refractBillboard(body,pin('Refraction','1.0',1),literal(amount,1,'refractionDepth').expr);
        color+=' + '+screen;
    }
    requireAt(slots.size+Number(sceneColor)+Number(needDepth)<=16,'Output','Sampler budget includes scene depth and color');
    for(const [group,values] of Object.entries({parameters,textures,gradients,light:options.light??{}}))
        for(const k of Object.keys(values))requireAt(used.has(group+'.'+k),group+'.'+k,'Unused binding');
    for(const k of supplied)requireAt(false,k,'Unused binding');
    requireAt(!tangentNormal||needPixelNormal,'Output.Normal','No supported consumer for normal');
    const lines=[];
    beginFragment(lines,{samplers,camera:needCamera,sceneColor,sceneDepth:needDepth,helpers:noise?noiseSource:null});
    if(needCamera) {
        lines.push('vec3 lfxVertexNormal = normalize(cross(CameraRight.xyz, CameraUp.xyz));',
            'vec3 lfxNormal = lfxVertexNormal;');
        if(tangentNormal) {
            const basis='mat3(normalize(CameraRight.xyz),normalize(CameraUp.xyz),lfxNormal)';
            body.splice(normalMark,0,'lfxNormal = normalize('+basis+' * ('+tangentNormal+'*2.0 - 1.0));');
        }
    }
    lines.push(...body,'if ('+mask+' < 0.0) discard;','fragColor = vec4('+color+',clamp('+alpha+',0.0,1.0));');
    endFragment(lines);
    const shader=lines.join('\n');
    requireAt(shader.length<=65536,'Output','Compiled shader exceeds 64 KiB');
    const material={textures:samplers,parameters:[0,1,0,0],custom_glsl:shader,hdr:true};
    if(sceneColor)material.scene_color=true;
    if(needDepth)Object.assign(material,{scene_depth:true,depth_projection:true});
    if(vertex)Object.assign(material,{vertex_material:options.vertex.id,vertex_basis:true,world_position_offset:true,
        maximum_vertex_displacement:options.vertex.maximumDisplacement,previous_clock:false});
    return {needAge,needCamera,lit,material};
}

export function bindEfkm(effect,bytes,options) {
    return bind(effect,bytes,options);
}
export function bindEfkmPack(effect,bytes,options) {
    const assets=[];
    return {effect:bind(effect,bytes,options,assets),assets};
}
function bind(effect,bytes,options,assets) {
    requireAt(record(options)&&typeof options.target==='string'&&record(effect?.materials)&&
        Object.hasOwn(effect.materials,options.target),'target','Specify an existing material slot');
    const {target,...inputs}=options;
    const {material,needAge,needCamera,lit}=lowerEfkm(readEfkm(bytes),inputs,assets);
    if(material.vertex_material||material.scene_depth) {
        requireAt(Array.isArray(effect.emitters)&&effect.emitters.filter(e=>e?.material===target).every(e=>
            e.renderer==='sprite'&&!e.gpu_physics&&e.simulation_policy!=='gpu_required'),
            'target','Depth and vertex materials require a compatible sprite path');
    }
    if(needAge||needCamera)
        requireAt(Array.isArray(effect.emitters)&&effect.emitters.filter(e=>e?.material===target).every(e=>e.renderer==='sprite'),
            'target','Age or billboard normals require ordinary sprites');
    material.blend=effect.materials[target]?.blend;
    return applyMaterials(effect,{imported:material},{[target]:{from:'imported'}},{litMaterials:lit?new Set([material]):undefined});
}
