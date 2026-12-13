#version 330
#moj_import <lumenfx:material_fog.glsl>

#moj_import <riverlight:niagara_frames.glsl>

void main() {
    vec2 p=effectUV*2.0-1.0;
    float t=EffectClock.x;
    float phase=fract(t*0.32+effectColor.b);
    float span=1.0+0.8*pow(1.0-phase,2.0);
    vec2 uv=turn(effectColor.g*2.22-0.77+0.22*cos(t*0.74))*p*span;
    vec3 layer=play(uv,phase);
    float v=max(max(layer.r,layer.g),layer.b);
    vec3 colour=mix(vec3(0.025,0.45,0.82),vec3(1.0,0.61,0.135),layer.r);
    vec3 wave=colour*(0.36*v+0.30*abs(layer.r-layer.g))+0.043*layer;
    lightField(p,wave*smoothstep(0.0,0.20,phase)*(1.0-smoothstep(0.76,1.0,phase)));
}
