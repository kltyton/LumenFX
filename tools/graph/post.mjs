import {check} from './values.mjs';

// VfxComponents.factory("/Script/Engine.PostProcessComponent").prepare(template)
export function postTemplate(op,p,path) {
    const s=p.source;
    switch(op) {
        case 'grade': {
            check(p.gamma.every(x=>x>=.01&&x<=16),'GAMMA',path+'.in.gamma','Each gamma channel must be between 0.01 and 16');
            const [X,Y,Z]=p.gamma;
            return p.enabled?{bOverride_ColorGamma:true,ColorGamma:{X,Y,Z,W:p.master}}:{};
        }
        case 'optics':
            check(!s.bOverride_VignetteIntensity,'DUPLICATE_WRITE',path,'Optics already configured');
            return {...s,bOverride_VignetteIntensity:true,VignetteIntensity:p.vignette,
                bOverride_SceneFringeIntensity:true,SceneFringeIntensity:p.fringe};
        case 'film_grain':
            check(!s.bOverride_FilmGrainIntensity,'DUPLICATE_WRITE',path,'Grain already configured');
            return {...s,bOverride_FilmGrainIntensity:true,FilmGrainIntensity:p.intensity,
                bOverride_FilmGrainTexelSize:true,FilmGrainTexelSize:p.texel};
        case 'post_process':
            check(Object.keys(s).length,'EMPTY',path,'Enable grading or connect optics or grain');
            return {Priority:p.priority,BlendWeight:p.weight,bEnabled:true,bUnbound:true,Settings:s};
    }
}

// Single active component. Includes the second blend-weight multiplier that
// PostProcessVolumePass applies to an overridden, manager-blended vignette.
export function postResponse(template) {
    const s=template.Settings,w=template.bEnabled?template.BlendWeight:0;
    const blend=(n,identity)=>identity+w*(n-identity);
    return {
        gamma:['X','Y','Z','W'].map(k=>s.bOverride_ColorGamma?blend(s.ColorGamma[k],1):1),
        vignette:s.bOverride_VignetteIntensity?w*blend(s.VignetteIntensity,.4):0,
        fringe:s.bOverride_SceneFringeIntensity?w*s.SceneFringeIntensity:0,
        grain:s.bOverride_FilmGrainIntensity?w*s.FilmGrainIntensity:0,
        texel:s.bOverride_FilmGrainTexelSize?blend(s.FilmGrainTexelSize,1):1
    };
}

const linear=Float64Array.from({length:256},(_,i)=>{
    const c=i/255;
    return c<=.04045?c/12.92:((c+.055)/1.055)**2.4;
});
const encode=x=>255*(x<.0031308?x*12.92:1.055*x**(1/2.4)-.055);
const clamp=(v,end)=>Math.max(0,Math.min(v,end));

// Fixed-seed sRGB reference, for comparisons in the external editor only.
export function previewPost(template,pixels,width,height) {
    if(!(pixels instanceof Uint8ClampedArray)||!Number.isSafeInteger(width)||!Number.isSafeInteger(height)
        ||width<=0||height<=0||width*height>4194304||pixels.length!==width*height*4)
        throw new RangeError('Expected RGBA8 pixels up to 4 MP');
    const out=pixels.slice();
    const {gamma,vignette,fringe,grain,texel}=postResponse(template);
    if(!vignette&&!fringe&&!grain&&gamma.every(c=>c===1))return out;
    const inv=gamma.slice(0,3).map(c=>1/Math.max(.01,c*gamma[3]));
    function read(x,y,k) {
        x=clamp(x,width-1);y=clamp(y,height-1);
        const i=Math.floor(x),j=Math.floor(y),a=x-i,b=y-j;
        const base=(i+j*width)*4+k,dx=i<width-1?4:0,dy=j<height-1?4*width:0;
        return (linear[pixels[base]]*(1-a)+linear[pixels[base+dx]]*a)*(1-b)
            +(linear[pixels[base+dy]]*(1-a)+linear[pixels[base+dx+dy]]*a)*b;
    }
    for(let y=0;y<height;y++)for(let x=0;x<width;x++) {
        const u=(x+.5)/width-.5,v=(y+.5)/height-.5,d=u*u+v*v;
        const shift=fringe*.0012*Math.sqrt(d);
        const mask=Math.max(0,1-vignette*d)**1.5;
        const hash=Math.sin(Math.floor((x+.5)/texel)*12.9898+Math.floor((height-y-.5)/texel)*78.233)*43758.5453;
        const scale=mask*(1+(hash-Math.floor(hash)-.5)*.16*grain);
        for(let k=0;k<3;k++) {
            const delta=(1-k)*shift;
            const value=read(x+delta*width*u,y+delta*height*v,k);
            out[(y*width+x)*4+k]=encode(value**inv[k]*scale);
        }
    }
    return out;
}
