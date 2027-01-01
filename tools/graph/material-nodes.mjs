// Fragment ports carry either constants or per-fragment values. They never
// feed back into emitter initialization, host expressions or compute stages.
const field=(type,value)=>({type,value});
const select=(value,...rest)=>({type:'enum',value,options:[value,...rest]});
const f=value=>field('fragment',value);
const v2=value=>field('fragment2',value);
const v3=value=>field('fragment3',value);
const v4=value=>field('fragment4',value);
const op=(output,ports)=>({stage:'render',output,ports});
const normal=()=>v3([0,0,1]);
const white=()=>v4([1,1,1,1]);
const sampling=()=>({uv:v2(),wrap:select('repeat','clamp','mirror'),
    wrap_y:select('inherit','repeat','clamp','mirror'),filter:select('linear','nearest')});
export const verticalWrap=p=>!p.wrap_y||p.wrap_y==='inherit'?p.wrap:p.wrap_y;
export const materialSlots=Object.freeze(Array.from({length:16},(_,i)=>'Sampler'+i));
export const materialNodes={
    uv:op('fragment2',{set:select('uv0','uv1')}),
    vertex_data:op('fragment4',{slot:select('color','particle','custom')}),
    world_position:op('fragment3',{}),
    float2:op('fragment2',{x:f(0),y:f(0)}),
    float3:op('fragment3',{x:f(0),y:f(0),z:f(0)}),
    color_rgba:op('fragment4',{rgb:v3([1,1,1]),alpha:f(1)}),
    color_rgb:op('fragment3',{color:white()}),
    split_uv:op('fragment',{uv:v2(),axis:select('x','y')}),
    split_vector:op('fragment',{vector:normal(),axis:select('x','y','z')}),
    split_color:op('fragment',{color:white(),axis:select('r','g','b','a')}),
    uv_transform:op('fragment2',{uv:v2(),pivot:v2([.5,.5]),tile:v2([1,1]),degrees:f(0),
        offset:v2([0,0]),velocity:v2([0,0])}),
    uv_polar:op('fragment2',{uv:v2(),center:v2([.5,.5]),turns:f(1),radius:f(2)}),
    uv_warp:op('fragment2',{uv:v2(),direction:normal(),strength:f(.05)}),
    uv_project:op('fragment2',{position:v3(),plane:select('xy','xz','yz')}),
    tex2d:op('fragment4',{...sampling(),sampler:select(...materialSlots),decode:select('raw','srgb')}),
    view_direction:op('fragment3',{space:select('camera','world')}),
    refraction_offset:op('fragment2',{normal:normal(),view:v3(),ior:f(1.45),depth:f(.08)}),
    scene_color:op('fragment4',{offset:v2([0,0])}),
    surface_light:op('fragment4',{albedo:white(),normal:normal(),view:v3(),light:v3(),radiance:v3([1,1,1]),
        ambient:v3([.06,.06,.06]),roughness:f(.4),metallic:f(0)}),
    transfer:op('fragment4',{color:white(),convert:select('srgb_to_linear','linear_to_srgb')}),
    curve_at:op('fragment',{t:f(.5),keys:field('curve',[{time:0,value:0},{time:1,value:1}])}),
    gradient_at:op('fragment4',{t:f(.5),stops:field('gradient',[{time:0,color:[.05,.2,.5,1]},{time:1,color:[1,.8,.3,1]}])}),
    luminance:op('fragment',{color:white()}),
    vector_op:op('fragment3',{a:normal(),b:v3([0,1,0]),mode:select('add','subtract','multiply','cross','reflect','normalize','scale','mix'),factor:f(.5)}),
    vector_metric:op('fragment',{a:normal(),b:normal(),mode:select('dot','distance','length')}),
    unpack_normal:op('fragment3',{color:v4([.5,.5,1,1]),encoding:select('rgb','rg'),flip_y:field('boolean',false),strength:f(1)}),
    blend_normal:op('fragment3',{base:normal(),detail:normal(),weight:f(1)}),
    facing:op('fragment',{normal:normal(),direction:normal(),mode:select('diffuse','rim','half_lambert'),power:f(1)}),
    pattern:op('fragment',{uv:v2(),kind:select('checker','stripe','grid','dot','ring','wave','noise'),
        repeat:v2([6,6]),width:f(.25),softness:f(.035),phase:f(0)}),
    color_mix:op('fragment4',{bottom:v4([0,0,0,1]),top:white(),weight:f(.5),
        mode:select('mix','over','multiply','screen','add','minimum','maximum')}),
    tint:op('fragment4',{color:white(),tint:white(),gain:f(1),opacity:f(1)})
};
export const materialLimits={keys:32,instructions:128,textureReads:32,sourceBytes:65536,samplerCount:materialSlots.length};
