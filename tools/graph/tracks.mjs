// Explicitly describe authored markers, not live GPU events. A probability
// gate may reject a marker, and actual particles are also bounded by capacity.
export function markers(effect) {
    return effect.emitters.flatMap(e=>(e.bursts??[]).map(b=>({
        ...b,time:e.delay+b.time,emitter:e.name
    }))).filter(b=>b.time<=10).sort((a,b)=>a.time-b.time).slice(0,512);
}

// Fixed-row selection and signed frame wrapping mirror computeAtlasRect.
export function atlasCell(e,phase) {
    const cols=e.atlas_columns,rows=e.atlas_rows,fixed=e.atlas_row??-1;
    const span=fixed>=0?cols:cols*rows;
    const frame=((Math.floor(phase)%span)+span)%span;
    const column=frame%cols,row=fixed>=0?fixed:Math.floor(frame/cols);
    return {column,row,index:row*cols+column};
}

// Perceptual fallback values from SurfaceMaterialPreset. Native and explicit
// maps are neither downloaded nor inferred by this offline comparison.
const dry={native_labpbr:0,forged_metal:.52,painted_metal:.58,slime:.76,rubber:.22,stone:.18,wood:.28,
    cloth:.12,leather:.32,skin:.3,glass:.94,iron:.52,copper:.6,gold:.68,aluminum:.66,chrome:.82,
    fur:.1,scales:.6,bone:.24,oxidized_copper:.16,foliage:.1,velvet:.08,waxed_canvas:.34,glazed_ceramic:.86};
export function surfaceResponse(surface,amount) {
    const w=surface.wetness;
    const f=w.enabled?Math.min(1,Math.max(0,amount)):0;
    const base=dry[surface.material.preset];
    return {smoothness:base+((w.wet_smoothness_target??base)-base)*f,
        darkening:(w.max_darkening??0)*f,stain:(w.stain_contrast??0)*f,
        droplets:(w.droplet_strength??0)*f,streaks:(w.streak_strength??0)*f};
}

export function drawResponse(ctx,surface,f) {
    const values=surfaceResponse(surface,f),wet=surfaceResponse(surface,1);
    ctx.fillStyle='#96acc3';ctx.font='17px system-ui';
    ctx.fillText('预设参数对照    /    '+surface.material.preset,24,33);
    ctx.fillStyle='#e6f1fb';ctx.font='bold 23px system-ui';
    ctx.fillText(surface.targets.entities[0],24,70,590);
    const bars=[['smoothness','平滑度',1],['darkening','暗化量',1],['stain','水痕对比度',1],
        ['droplets','水珠强度',2.5],['streaks','流痕强度',2]];
    ctx.font='18px system-ui';
    for(const [i,[key,title,max]] of bars.entries()) {
        const y=111+46*i;
        ctx.fillStyle='#cedcea';
        ctx.fillText(title,24,y+6);
        ctx.fillStyle='#243549';ctx.fillRect(154,y-7,360,14);
        ctx.fillStyle='#65dec0';ctx.fillRect(154,y-7,360*values[key]/max,14);
        ctx.fillText(values[key].toFixed(3),542,y+6);
        ctx.fillStyle='#fcbd73';ctx.fillRect(153+360*wet[key]/max,y-10,2,20);
    }
    ctx.fillStyle='#fcbd73';ctx.fillText(surface.wetness.enabled?'竖线为湿态目标':'此图未启用湿态响应',24,355);
    ctx.fillStyle='#96acc3';ctx.fillText('法线 '+surface.material.normal_filter+'   ·   '+(surface.block_merge?.scope??'未合并'),294,355);
}
