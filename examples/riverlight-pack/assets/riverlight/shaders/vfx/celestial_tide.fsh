#version 330
#moj_import <lumenfx:material_fog.glsl>

#moj_import <riverlight:niagara_frames.glsl>

void main() {
    vec2 p = effectUV * 2.0 - 1.0;
    float t = EffectClock.x;
    vec2 q = p * vec2(1.53,1.0);
    float r = length(q), a = atan(q.y,q.x);
    float beat = 0.5 + 0.5*cos(t*2.62);
    vec3 gold = vec3(1.0,0.52,0.105);
    vec3 blue = vec3(0.04,0.55,0.98);
    vec3 c = vec3(0);
    // Oscillating shells radiate from a hollow centre. Each has its own tidal phase.
    for(int i=0;i<6;i++) {
        float j = float(i);
        float angle = a + 0.37*j - t*0.31;
        float swell = 0.06 * sin(5.0*angle+t) + 0.095*sin(2.0*angle+t*1.5);
        float wave = 0.44 + 0.08*j + swell + 0.024*sin(11.0*angle);
        float ds = abs(r-wave);
        float bright = pow(0.55 + 0.45*cos(3.0*angle+j),4.0);
        c += mix(blue,gold,bright) * (0.043*exp(-ds*15.0)+0.90*exp(-ds*280.0)) * (0.21+bright);
    }
    float orb = 0.255 + 0.021*beat;
    float arc = abs(r-orb);
    float etch = 0.5+0.5*sin(a*48.0+sin(3.0*a)*5.0+t*1.2);
    c += gold * (0.33*exp(-arc*25.0)+1.85*exp(-arc*210.0));
    c += gold * pow(etch,9.0)*exp(-abs(r-orb-0.046)*89.0);
    c += blue * exp(-abs(q.y)*100.0-abs(q.x)*1.8) * (0.31+beat);
    c += gold * 1.42*exp(-r*10.0);
    vec2 sky = turn(0.13*sin(0.58*t))*p;
    float f=0.5-0.5*cos(t*1.57);
    c += play(sky,f)*vec3(1.7,1.35,1.0);
    c += play(turn(2.1)*p*0.67,1.0-f)*1.16;
    lightField(p,c);
}
